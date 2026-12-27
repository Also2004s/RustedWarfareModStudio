package com.rwmodstudio.feature.engine

/**
 * 线路 D：autoTrigger 条件 / 事件 / 动作语义模拟器。
 *
 * 依据（RWX 逆向源码，均只读）：
 * - `logicBooleans/LogicBooleanLoader.java`：表达式词法/语法拆分（and/or、比较符、not、括号、字面量）。
 * - `logicBooleans/LogicBoolean.java`：`AndBoolean/OrBoolean/NotBoolean` 短路语义；
 *   `AbstractNumberBoolean`（greaterThan/lessThan/equalTo/full/empty 参数）；
 *   `TimeBoolean`（laterThanSeconds/withinSeconds 参数，无 laterThanTicks）。
 * - `logicBooleans/LogicBooleanGameFunctions.java`：`self.*` 函数名与读取语义（timeAlive/hp/maxHp/energy/x/y/dir/
 *   teamId/isAlive/isDead/completed/isMoving/isAttacking/overWater 等，行号见各函数注释）。
 * - `UnitEventType.java`：18 个内置事件名。
 * - `CustomUnitConfigParser.java`：`autoTrigger` / `autoTriggerOnEvent` / `autoTriggerCooldownTime` 解析；
 *   事件参数仅支持 withTag / withProjectileTag / withActionTag（2992-3020 行）；`setUnitMemory` /
 *   `alsoTriggerAction` / `addActionCooldownTime` 等动作键。
 * - `CustomUnit.java`：`created` 事件在单位创建时触发（1742 行）；`runAutoTriggerConditions`（4541-4563 行）
 *   条件成立即触发动作，随后写入 autoTriggerCooldownTimer；事件绑定在 `triggerUnitEvent`（4435-4459 行）
 *   按事件名 + requiredTag 匹配。
 *
 * 未在本机模拟范围内的条件 / 动作一律返回 [LogicResult.Unsupported]（带原因），绝不静默当作 false。
 */

// ---------------------------------------------------------------------------
// 三态结果
// ---------------------------------------------------------------------------

/** 布尔条件三态结果：True / False / Unsupported。未支持的条件绝不允许静默返回 false。 */
sealed class LogicResult {
    object True : LogicResult()
    object False : LogicResult()
    /** @param reason 未支持原因，须说明是哪个函数 / 参数 / 动作未实现，以及源码依据。 */
    data class Unsupported(val reason: String) : LogicResult()

    /** 可判定时返回布尔值；未支持返回 null。 */
    fun toBooleanOrNull(): Boolean? = when (this) {
        is True -> true
        is False -> false
        is Unsupported -> null
    }
}

/** 数值表达式结果：Ok(数值) 或 Unsupported(原因)。 */
sealed class NumberResult {
    data class Ok(val value: Double) : NumberResult()
    data class Unsupported(val reason: String) : NumberResult()
}

// ---------------------------------------------------------------------------
// 上下文与宿主接口
// ---------------------------------------------------------------------------

/** 求值上下文：当前 tick、触发事件名、事件参数、事件附带标签。1 tick = 1/60 秒（契约通用工程约定）。 */
data class LogicContext(
    val tick: Int,
    val eventName: String? = null,
    val eventArgs: Map<String, String> = emptyMap(),
    val eventTags: List<String> = emptyList(),
)

/**
 * 宿主接口：由总控模拟器（集成 A/B/C/D）实现。
 * 对应原版 `OrderableUnit` / `CustomUnit` 上被逻辑表达式读取的字段（LogicBooleanGameFunctions 各 Boolean 类）。
 */
interface LogicHost {
    fun getMemoryNumber(name: String): Double?
    fun getMemoryString(name: String): String?
    fun setMemory(name: String, value: String)

    /** 便捷读取（字符串形式）；契约 D 章节 getMemory(name)。 */
    fun getMemory(name: String): String? = getMemoryString(name)

    fun getHp(): Double
    fun getMaxHp(): Double
    fun getX(): Double
    fun getY(): Double
    fun getRotationDeg(): Double
    fun getTeamId(): Int
    fun getTimeAliveTicks(): Int
    fun isAlive(): Boolean
    fun isCompleted(): Boolean
    fun isMoving(): Boolean
    fun isAttacking(): Boolean
    fun isOverWater(): Boolean
    fun getEnergy(): Double

    /** 动作冷却回调（对应 addActionCooldownTime / addActionCooldownFor）。返回是否由宿主处理。 */
    fun addActionCooldown(frames: Int, applyTo: String?): Boolean

    /**
     * 宿主侧自定义动作回调。返回 true 表示已由宿主处理；false 表示引擎未模拟该动作，由 Runner 记录 Unsupported。
     * 覆盖 setUnitStats / teleport / spawnUnit / addWaypoint / setTeam / removeUnit / playSound /
     * setAnimation / 资源增减等原版动作（见 logic/actions/ 目录）。
     */
    fun hostAction(actionKey: String, rawValue: String, params: Map<String, String>): Boolean

    /** 未支持条件 / 动作上报回调。 */
    fun onUnsupported(reason: String)
}

// ---------------------------------------------------------------------------
// 事件定义与匹配
// ---------------------------------------------------------------------------

/** 一个事件触发声明，例如 `queueItemAdded(withActionTag='actionCancel')`。 */
data class EventTriggerSpec(
    val eventName: String,
    val params: Map<String, String>,
    val raw: String,
)

/** 运行时事件：由模拟器在对应时机投递（如单位创建、受伤、入队等）。 */
data class LogicEvent(
    val eventName: String,
    val unitId: String? = null,
    val unitName: String? = null,
    val tags: List<String> = emptyList(),
    val args: Map<String, String> = emptyMap(),
)

/** 事件匹配结果。 */
sealed class EventMatch {
    object Matched : EventMatch()
    data class Mismatch(val reason: String) : EventMatch()
}

/**
 * 内置事件表与事件解析 / 匹配。
 * 依据 `UnitEventType.java` 枚举（共 18 个，与原版 1.15 列表一致）。
 */
object EngineEvents {

    /** 全部内置事件名（小写）。 */
    val EVENT_NAMES: List<String> = listOf(
        "created", "completeandactive", "destroyed", "killedanyunit",
        "queuedunitfinished", "queueitemadded", "queueitemcancelled",
        "teleported", "touchtargetsuccess", "newwaypointgivenbyplayer",
        "teamchanged", "transportingnewunit", "transportunloadedorremovedunit",
        "tookdamage", "enteredtransport", "lefttransport", "newmessage", "attachmentremoved",
    )

    /**
     * 解析 `autoTriggerOnEvent` 原始字符串。
     * 依据 `CustomUnitConfigParser.parseCustomEventEntries`（3404-3446 行）：逗号分隔、`名称(键=值,...)`、
     * 引号剥离；`NONE` / 空值返回空列表。
     */
    fun parseEventTrigger(raw: String?): List<EventTriggerSpec> {
        if (raw == null) return emptyList()
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("NONE", ignoreCase = true)) return emptyList()

        val result = ArrayList<EventTriggerSpec>()
        for (entry in splitOutsideParens(trimmed, ',')) {
            val e = entry.trim()
            if (e.isEmpty()) continue
            val name: String
            val argPart: String?
            val open = e.indexOf('(')
            if (open >= 0) {
                val close = e.lastIndexOf(')')
                if (close <= open) throw IllegalArgumentException("事件参数括号未闭合: $e")
                name = e.substring(0, open).trim()
                argPart = e.substring(open + 1, close).trim()
            } else {
                name = e
                argPart = null
            }
            val params = HashMap<String, String>()
            if (!argPart.isNullOrEmpty()) {
                for (kv in splitOutsideParens(argPart, ',')) {
                    val p = kv.trim()
                    if (p.isEmpty()) continue
                    val eq = p.indexOf('=')
                    if (eq < 0) throw IllegalArgumentException("事件参数格式错误（需 键=值）: $p")
                    params[p.substring(0, eq).trim().lowercase()] =
                        stripQuotes(p.substring(eq + 1).trim())
                }
            }
            result.add(EventTriggerSpec(name.lowercase(), params, e))
        }
        return result
    }

    /** 事件参数中源码确认支持的标签键（CustomUnitConfigParser 2992-3020 行）。 */
    private val TAG_PARAM_KEYS = setOf("withtag", "withprojectiletag", "withactiontag")

    /**
     * 匹配事件声明与运行时事件。
     * 源码语义（`CustomUnit.triggerUnitEvent` 4445 行）：事件名相等，且 requiredTag 为空或命中事件动画标签。
     * 源码不支持的参数会返回 [EventMatch.Mismatch] 并带原因，不会被忽略。
     */
    fun matches(trigger: EventTriggerSpec, event: LogicEvent): EventMatch {
        if (!trigger.eventName.equals(event.eventName, ignoreCase = true)) {
            return EventMatch.Mismatch("事件名不匹配: 声明=${trigger.eventName} 实际=${event.eventName}")
        }
        for ((key, value) in trigger.params) {
            if (key !in TAG_PARAM_KEYS) {
                return EventMatch.Mismatch(
                    "事件「${trigger.eventName}」不支持参数「$key」（源码 CustomUnitConfigParser 2992-3020 仅支持 withTag/withProjectileTag/withActionTag）"
                )
            }
            if (value.isEmpty()) continue
            val hit = event.tags.any { it.equals(value, ignoreCase = true) }
            if (!hit) {
                return EventMatch.Mismatch("事件标签「$value」未命中（实际标签: ${event.tags}）")
            }
        }
        return EventMatch.Matched
    }

    /** Boolean 便捷重载：事件名相同且参数全部满足（契约 D 章节 matches 语义）。 */
    fun match(trigger: EventTriggerSpec, event: LogicEvent): Boolean =
        matches(trigger, event) is EventMatch.Matched
}

// ---------------------------------------------------------------------------
// 解析工具
// ---------------------------------------------------------------------------

/** 括号是否配平（忽略引号）。 */
internal fun balancedParens(text: String): Boolean {
    var depth = 0
    var inQuote = false
    for (ch in text) {
        when {
            ch == '\'' || ch == '"' -> inQuote = !inQuote
            !inQuote && (ch == '(' || ch == '[') -> depth++
            !inQuote && (ch == ')' || ch == ']') -> depth--
        }
        if (depth < 0) return false
    }
    return depth == 0
}

/** 在括号 / 引号之外按分隔符拆分。 */
internal fun splitOutsideParens(text: String, delimiter: Char): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    var depth = 0
    var inQuote = false
    var quoteChar = ' '
    for (ch in text) {
        when {
            ch == '\'' || ch == '"' -> {
                if (inQuote && ch == quoteChar) inQuote = false else if (!inQuote) {
                    inQuote = true
                    quoteChar = ch
                }
                sb.append(ch)
            }
            !inQuote && (ch == '(' || ch == '[') -> { depth++; sb.append(ch) }
            !inQuote && (ch == ')' || ch == ']') -> { depth--; sb.append(ch) }
            !inQuote && ch == delimiter && depth == 0 -> {
                out.add(sb.toString()); sb.clear()
            }
            else -> sb.append(ch)
        }
    }
    out.add(sb.toString())
    return out
}

/** 在括号 / 引号之外按多字符分隔符拆分（用于比较符 == != <= >= 等）。 */
internal fun splitOutsideToken(text: String, token: String): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    var depth = 0
    var inQuote = false
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        when {
            ch == '\'' || ch == '"' -> { inQuote = !inQuote; sb.append(ch) }
            !inQuote && (ch == '(' || ch == '[') -> { depth++; sb.append(ch) }
            !inQuote && (ch == ')' || ch == ']') -> { depth--; sb.append(ch) }
            !inQuote && depth == 0 && text.startsWith(token, i) -> {
                out.add(sb.toString()); sb.clear()
                i += token.length; continue
            }
            else -> sb.append(ch)
        }
        i++
    }
    out.add(sb.toString())
    return out
}

/** 剥离成对单 / 双引号；无引号原样返回。 */
internal fun stripQuotes(text: String): String {
    if (text.length >= 2 && ((text.first() == '\'' && text.last() == '\'') ||
                (text.first() == '"' && text.last() == '"'))) {
        return text.substring(1, text.length - 1)
    }
    return text
}

/** 在括号 / 引号之外按整词拆分（用于 and / or 逻辑连接词）。 */
internal fun splitOnWord(text: String, word: String): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    var depth = 0
    var inQuote = false
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        when {
            ch == '\'' || ch == '"' -> { inQuote = !inQuote; sb.append(ch) }
            !inQuote && (ch == '(' || ch == '[') -> { depth++; sb.append(ch) }
            !inQuote && (ch == ')' || ch == ']') -> { depth--; sb.append(ch) }
            !inQuote && depth == 0 && text.startsWith(word, i) &&
                (i == 0 || !text[i - 1].isLetter()) &&
                (i + word.length == text.length || !text[i + word.length].isLetter()) -> {
                out.add(sb.toString()); sb.clear()
                i += word.length; continue
            }
            else -> sb.append(ch)
        }
        i++
    }
    out.add(sb.toString())
    return out
}

/** 去除 `self.` / `game.` 前缀并归一化为小写键。 */
internal fun normalizeChainKey(raw: String): String {
    var s = raw.trim().lowercase()
    if (s.startsWith("self.")) s = s.substring(5)
    if (s.startsWith("game.")) s = s.substring(5)
    return s
}

// ---------------------------------------------------------------------------
// 动作定义
// ---------------------------------------------------------------------------

/** 一个动作条目：原始动作键 + 原始值 + 参数（键=值 形式从值中提取的部分保留在 rawValue）。 */
data class ActionSpec(
    val actionId: String,
    val rawKey: String,
    val rawValue: String,
    val params: Map<String, String>,
)

/**
 * 触发节定义。一个 `action_<名称>` 节（或含 autoTrigger / autoTriggerOnEvent 的节）对应一条规则。
 *
 * @param condition 条件表达式原始文本；null 表示无条件（事件触发型动作在原版里条件挂在动作上，这里同节合并：
 *   事件发生且条件满足才执行，契约 D 章节确认的组合语义）。
 * @param eventTriggers 事件声明列表；为空表示每 tick 按条件求值（原版 autoTriggerConditions）。
 * @param cooldownTicks 触发后冷却 tick 数（源码 `autoTriggerCooldownTime`，秒 → tick ×60；原版为单位级单一计时器，
 *   这里按节简化，见回报说明）。
 * @param delayTicks 触发延迟 tick 数。源码未发现对应键（无 autoTriggerDelay），属保留扩展，默认 0。
 */
data class TriggerSpec(
    val sectionName: String,
    val condition: String?,
    val eventTriggers: List<EventTriggerSpec>,
    val cooldownTicks: Int,
    val delayTicks: Int,
    val actions: List<ActionSpec>,
)

/** 触发日志。 */
data class TriggerLog(
    val tick: Int,
    val sectionName: String,
    val message: String,
    val unsupported: Boolean,
    val actionKey: String? = null,
)

// ---------------------------------------------------------------------------
// 表达式求值器
// ---------------------------------------------------------------------------

/**
 * 条件 / 数值表达式求值器。
 * 支持：`true`/`false`、`not`、`and`/`or`、括号、比较符（== != < <= > >=）、算术（+ - * / %）、
 * 字面量、`self.*` 只读属性、`memory(...)` 读取、裸事件函数调用（如 `created()`）。
 * 其余函数 / 参数返回 [LogicResult.Unsupported]，原因带源码依据。
 */
class LogicEvaluator(private val host: LogicHost) {

    fun evaluateBoolean(expr: String, ctx: LogicContext): LogicResult {
        val e = prepare(expr) ?: return LogicResult.True
        if (e.equals("true", ignoreCase = true)) return LogicResult.True
        if (e.equals("false", ignoreCase = true)) return LogicResult.False
        return evalOr(e, ctx)
    }

    fun evaluateNumber(expr: String, ctx: LogicContext): NumberResult {
        val e = prepare(expr) ?: return NumberResult.Ok(0.0)
        return evalNumberExpr(e, ctx)
    }

    private fun prepare(expr: String): String? {
        var s = expr.trim()
        if (s.isEmpty()) return null
        // 源码 LogicBoolean.create：以 "if " 开头去掉前缀；否则只接受 true/false。
        if (s.startsWith("if ")) s = s.substring(3).trim()
        return s
    }

    // --- or / and / not / 比较 ---------------------------------------------

    private fun evalOr(e: String, ctx: LogicContext): LogicResult {
        val parts = splitOnWord(e, "or")
        if (parts.size <= 1) return evalAnd(e, ctx)
        var sawUnsupported: LogicResult.Unsupported? = null
        for (p in parts) {
            when (val r = evalAnd(p.trim(), ctx)) {
                is LogicResult.True -> return LogicResult.True
                is LogicResult.False -> Unit
                is LogicResult.Unsupported -> sawUnsupported = r
            }
        }
        return sawUnsupported ?: LogicResult.False
    }

    private fun evalAnd(e: String, ctx: LogicContext): LogicResult {
        val parts = splitOnWord(e, "and")
        if (parts.size <= 1) return evalNot(e, ctx)
        var sawUnsupported: LogicResult.Unsupported? = null
        for (p in parts) {
            when (val r = evalNot(p.trim(), ctx)) {
                is LogicResult.False -> return LogicResult.False
                is LogicResult.True -> Unit
                is LogicResult.Unsupported -> sawUnsupported = r
            }
        }
        return sawUnsupported ?: LogicResult.True
    }

    private fun evalNot(e: String, ctx: LogicContext): LogicResult {
        val s = e.trim()
        if (s.startsWith("not ")) {
            val inner = evalNot(s.substring(4).trim(), ctx)
            return when (inner) {
                is LogicResult.True -> LogicResult.False
                is LogicResult.False -> LogicResult.True
                is LogicResult.Unsupported -> inner
            }
        }
        return evalCompare(e, ctx)
    }

    private fun evalCompare(e: String, ctx: LogicContext): LogicResult {
        val op = findComparisonOperator(e) ?: return evalPrimaryBoolean(e, ctx)
        val sides = splitOutsideToken(e, op)
        if (sides.size != 2) return LogicResult.Unsupported("比较表达式无法解析: $e")
        val left = evalNumberExpr(sides[0].trim(), ctx)
        val right = evalNumberExpr(sides[1].trim(), ctx)
        if (left is NumberResult.Unsupported) return LogicResult.Unsupported(left.reason)
        if (right is NumberResult.Unsupported) return LogicResult.Unsupported(right.reason)
        val l = (left as NumberResult.Ok).value
        val r = (right as NumberResult.Ok).value
        val cmp = when (op) {
            "==" -> l == r
            "!=" -> l != r
            "<" -> l < r
            "<=" -> l <= r
            ">" -> l > r
            ">=" -> l >= r
            else -> false
        }
        return if (cmp) LogicResult.True else LogicResult.False
    }

    private fun findComparisonOperator(e: String): String? {
        for (op in listOf("==", "!=", "<=", ">=", "<", ">")) {
            val idx = indexOutsideParens(e, op)
            if (idx >= 0) return op
        }
        return null
    }

    private fun indexOutsideParens(e: String, token: String): Int {
        var depth = 0
        var inQuote = false
        var i = 0
        while (i < e.length) {
            val ch = e[i]
            when {
                ch == '\'' || ch == '"' -> inQuote = !inQuote
                !inQuote && (ch == '(' || ch == '[') -> depth++
                !inQuote && (ch == ')' || ch == ']') -> depth--
                !inQuote && depth == 0 && e.startsWith(token, i) -> return i
            }
            i++
        }
        return -1
    }

    // --- 主项 ---------------------------------------------------------------

    private fun evalPrimaryBoolean(e: String, ctx: LogicContext): LogicResult {
        val s = e.trim()
        // 括号
        if (s.startsWith("(") && s.endsWith(")")) {
            val inner = s.substring(1, s.length - 1).trim()
            if (balancedParens(inner)) return evalOr(inner, ctx)
        }
        val call = parseCall(s)
        if (call != null) return evalCallBoolean(call, ctx)
        // 字面量 true/false 已在入口处理；数值 / 字符串在布尔上下文按源码约定：数值型无过滤条件视为 true
        when (val n = evalNumberExpr(s, ctx)) {
            is NumberResult.Ok -> return LogicResult.True
            is NumberResult.Unsupported -> return LogicResult.Unsupported(n.reason)
        }
    }

    private fun evalNumberExpr(e: String, ctx: LogicContext): NumberResult {
        val s = e.trim()
        // 括号包裹的算术
        if (s.startsWith("(") && s.endsWith(")") && balancedParens(s.substring(1, s.length - 1))) {
            return evalNumberExpr(s.substring(1, s.length - 1).trim(), ctx)
        }
        // 算术运算（+ - * / %），按优先级先乘除后加减
        val addParts = splitOutsideParens(s, '+')
        if (addParts.size > 1) {
            var acc = 0.0
            for (p in addParts) {
                val v = evalNumberExpr(p.trim(), ctx)
                if (v is NumberResult.Unsupported) return v
                acc += (v as NumberResult.Ok).value
            }
            return NumberResult.Ok(acc)
        }
        val subParts = splitOutsideParens(s, '-')
        if (subParts.size > 1 && !isNegativeNumber(s)) {
            var acc = evalNumberExpr(subParts[0].trim(), ctx).let {
                if (it is NumberResult.Unsupported) return it; (it as NumberResult.Ok).value
            }
            for (p in subParts.drop(1)) {
                val v = evalNumberExpr(p.trim(), ctx)
                if (v is NumberResult.Unsupported) return v
                acc -= (v as NumberResult.Ok).value
            }
            return NumberResult.Ok(acc)
        }
        val mulParts = splitOutsideParens(s, '*')
        if (mulParts.size > 1) {
            var acc = 1.0
            for (p in mulParts) {
                val v = evalNumberExpr(p.trim(), ctx)
                if (v is NumberResult.Unsupported) return v
                acc *= (v as NumberResult.Ok).value
            }
            return NumberResult.Ok(acc)
        }
        val divParts = splitOutsideParens(s, '/')
        if (divParts.size > 1) {
            var acc = evalNumberExpr(divParts[0].trim(), ctx).let {
                if (it is NumberResult.Unsupported) return it; (it as NumberResult.Ok).value
            }
            for (p in divParts.drop(1)) {
                val v = evalNumberExpr(p.trim(), ctx)
                if (v is NumberResult.Unsupported) return v
                val d = (v as NumberResult.Ok).value
                if (d == 0.0) return NumberResult.Unsupported("除零: $e")
                acc /= d
            }
            return NumberResult.Ok(acc)
        }
        val modParts = splitOutsideParens(s, '%')
        if (modParts.size > 1) {
            val l = evalNumberExpr(modParts[0].trim(), ctx)
            if (l is NumberResult.Unsupported) return l
            val r = evalNumberExpr(modParts[1].trim(), ctx)
            if (r is NumberResult.Unsupported) return r
            return NumberResult.Ok((l as NumberResult.Ok).value % (r as NumberResult.Ok).value)
        }
        return evalNumberPrimary(s, ctx)
    }

    private fun isNegativeNumber(s: String): Boolean {
        val t = s.trim()
        return t.startsWith("-") && t.drop(1).trim().toDoubleOrNull() != null
    }

    private fun evalNumberPrimary(s: String, ctx: LogicContext): NumberResult {
        // 数字字面量
        s.toDoubleOrNull()?.let { return NumberResult.Ok(it) }
        // 字符串字面量
        if ((s.startsWith('\'') && s.endsWith('\'')) || (s.startsWith('"') && s.endsWith('"'))) {
            return NumberResult.Unsupported("字符串字面量不能作为数值参与运算: ${stripQuotes(s)}")
        }
        val call = parseCall(s)
        if (call != null) return evalCallNumber(call, ctx)
        // 无括号属性访问：self.hp / self.x / self.dir / self.teamId 等（原版 ini 的 setUnitMemory/addActionCooldownTime 值里很常见）
        val bareName = normalizeChainKey(s)
        if (bareName.isNotEmpty() && bareName.all { it.isLetterOrDigit() || it == '_' }) {
            return evalCallNumber(Call(bareName, emptyMap(), s, s), ctx)
        }
        // 裸标识符（如 memory 名）按未识别处理
        return NumberResult.Unsupported("无法解析的数值表达式: $s")
    }

    // --- 函数调用 -----------------------------------------------------------

    private data class Call(val name: String, val args: Map<String, String>, val raw: String, val rawName: String = name)

    private fun parseCall(s: String): Call? {
        val t = s.trim()
        val open = t.indexOf('(')
        if (open < 0) return null
        val close = t.lastIndexOf(')')
        if (close <= open) return null
        val rawName = t.substring(0, open).trim()
        val name = normalizeChainKey(rawName)
        val argPart = t.substring(open + 1, close).trim()
        val args = HashMap<String, String>()
        if (argPart.isNotEmpty()) {
            for (kv in splitOutsideParens(argPart, ',')) {
                val p = kv.trim()
                if (p.isEmpty()) continue
                val eq = p.indexOf('=')
                if (eq >= 0) {
                    args[p.substring(0, eq).trim().lowercase()] = stripQuotes(p.substring(eq + 1).trim())
                } else {
                    args["__pos${args.size}"] = stripQuotes(p)
                }
            }
        }
        return Call(name, args, t, rawName)
    }

    /** 裸事件函数调用（created() / completeAndActive() 等）：与当前上下文事件名比对。 */
    private fun isEventFunction(name: String): Boolean = name in EngineEvents.EVENT_NAMES

    private fun evalCallBoolean(call: Call, ctx: LogicContext): LogicResult {
        if (isEventFunction(call.name)) {
            return if (call.name.equals(ctx.eventName, ignoreCase = true)) LogicResult.True
            else LogicResult.False
        }
        when (call.name) {
            // --- 时间类（LogicBoolean.TimeBoolean 布尔语义，LogicBoolean.java 747-758 行） ---
            "timealive", "lastconverted", "customtimer", "hastakendamage" -> {
                val aliveSeconds = host.getTimeAliveTicks() / 60.0
                if ("laterthanticks" in call.args || "withinticks" in call.args) {
                    return LogicResult.Unsupported(
                        "timeAlive 不支持 laterThanTicks/withinTicks：源码 LogicBoolean.TimeBoolean 仅实现 laterThanSeconds/withinSeconds（LogicBoolean.java 699-703 行）"
                    )
                }
                val laterThanSeconds = call.args["laterthanseconds"]?.toDoubleOrNull()
                val withinSeconds = call.args["withinseconds"]?.toDoubleOrNull()
                var ok = true
                if (laterThanSeconds != null && aliveSeconds < laterThanSeconds) ok = false
                if (withinSeconds != null && aliveSeconds >= withinSeconds) ok = false
                return boolResult(ok, call)
            }
            "isalive", "alive" -> return boolResult(host.isAlive(), call)
            "isdead", "dead" -> return boolResult(!host.isAlive(), call)
            "completed" -> return boolResult(host.isCompleted(), call)
            "ismoving" -> return boolResult(host.isMoving(), call)
            "isattacking" -> return boolResult(host.isAttacking(), call)
            "overwater", "isoverwater", "overliquid", "isoverliquid" ->
                return boolResult(host.isOverWater(), call)
            else -> Unit
        }
        // 数值型属性（AbstractNumberBoolean 语义：支持 greaterThan/lessThan/equalTo/full/empty）
        val numberResult = evalCallNumber(call, ctx)
        when (numberResult) {
            is NumberResult.Unsupported -> return LogicResult.Unsupported(numberResult.reason)
            is NumberResult.Ok -> {
                val value = numberResult.value
                val maxValue = numberMaxValue(call.name)
                val greaterThan = call.args["greaterthan"]?.toDoubleOrNull()
                val lessThan = call.args["lessthan"]?.toDoubleOrNull()
                val equalTo = call.args["equalto"]?.toDoubleOrNull()
                val full = call.args["full"]?.equals("true", ignoreCase = true) == true
                val empty = call.args["empty"]?.equals("true", ignoreCase = true) == true
                var ok = true
                if (full && value < maxValue) ok = false
                if (empty && value > 0.0) ok = false
                if (greaterThan != null && value <= greaterThan) ok = false
                if (lessThan != null && value >= lessThan) ok = false
                if (equalTo != null && kotlin.math.abs(value - equalTo) > 1.0E-4) ok = false
                // 源码 AbstractNumberBoolean 未给比较参数时，布尔 read() 默认 true；数值取值走 evaluateNumber。
                return boolResult(ok, call)
            }
        }
    }

    private fun boolResult(value: Boolean, call: Call): LogicResult =
        if (value) LogicResult.True else LogicResult.False

    private fun numberMaxValue(name: String): Double = when (name) {
        "hp", "maxhp", "energy", "maxenergy", "shield", "ammo" -> host.getMaxHp()
        else -> Double.POSITIVE_INFINITY
    }

    private fun evalCallNumber(call: Call, ctx: LogicContext): NumberResult {
        // --- 时间类（LogicBoolean.TimeBoolean：laterThanSeconds / withinSeconds；无 laterThanTicks） ---
        when (call.name) {
            "timealive", "lastconverted", "customtimer", "hastakendamage" -> {
                val aliveTicks = host.getTimeAliveTicks().toDouble()
                if ("laterthanticks" in call.args || "withinticks" in call.args) {
                    return NumberResult.Unsupported(
                        "timeAlive 不支持 laterThanTicks/withinTicks：源码 LogicBoolean.TimeBoolean 仅实现 laterThanSeconds/withinSeconds（LogicBoolean.java 699-703 行）"
                    )
                }
                return NumberResult.Ok(aliveTicks / 60.0)
            }
            "hp" -> return NumberResult.Ok(host.getHp())
            "maxhp" -> return NumberResult.Ok(host.getMaxHp())
            "energy" -> return NumberResult.Ok(host.getEnergy())
            "x" -> return NumberResult.Ok(host.getX())
            "y" -> return NumberResult.Ok(host.getY())
            "dir", "rotation" -> return NumberResult.Ok(host.getRotationDeg())
            "teamid" -> return NumberResult.Ok(host.getTeamId().toDouble())
            "memory", "readunitmemory" -> {
                val name = call.args["name"] ?: call.args["__pos0"]
                if (name == null) return NumberResult.Unsupported("memory() 缺少记忆名称参数")
                host.getMemoryNumber(name)?.let { return NumberResult.Ok(it) }
                host.getMemoryString(name)?.let {
                    return NumberResult.Unsupported("memory($name) 为字符串类型，不能作为数值: $it")
                }
                val def = call.args["default"]?.toDoubleOrNull()
                return NumberResult.Ok(def ?: 0.0)
            }
            else -> Unit
        }
        return NumberResult.Unsupported(
            "self.${call.rawName.removePrefix("self.")} 未实现：源码 LogicBooleanGameFunctions 中该函数不在本机模拟范围（或参数不支持）"
        )
    }
}

// ---------------------------------------------------------------------------
// 触发规则解析
// ---------------------------------------------------------------------------

/** 触发节解析：从合并后的配置（节名小写 → 归一化键 → 值）提取 autoTrigger 规则。 */
object TriggerParser {

    /** 控制键（不作为动作条目）。键已归一化（小写、去下划线）。 */
    private val CONTROL_KEYS = setOf(
        // 触发条件 / 事件
        "autotrigger", "requireconditional", "autotriggeronevent", "autotriggercooldown",
        "autotriggercooldowntime", "autotriggerdelay", "autotriggercheckrate",
        "autotriggeroneventrecursionlimit", "autotriggercooldowntimeallowdangeroushighcpu",
        "autotriggercheckwhilenotbuilt",
        // 动作可见性 / 展示属性（非执行动作）
        "isvisible", "visible", "text", "description", "displaytype", "isactive",
        "unitspechinui", "islockedmessage", "islockedaltmessage", "islockedalt2message",
        "descriptionaddfromunit", "descriptionaddunitstats", "textaddunitname",
        "tags", "buildspeed", "pos", "iconextraimage", "iconextracolor", "price",
        "name", "icon",
    )

    /** 源码确认的动作键（logic/actions/ 目录 + 真实 ini 出现项），其余动作键仍生成 ActionSpec 并在执行时标 Unsupported。 */
    private val KNOWN_ACTION_KEYS = setOf(
        "setunitmemory", "alsotriggeraction", "addactioncooldowntime", "addactioncooldownfor",
        "addactioncooldownapplytoactions", "setunitstats", "deleteself", "removeself",
        "switchtoteam", "switchtoneutralteam", "switchtoagressiveteam", "teleportto",
        "teleporttoactiontarget", "setbodyrotation", "setheight", "clearallactioncooldowns",
        "addallactioncooldowntime", "addallactioncooldownsfor", "refundallqueueditems",
        "removeallqueueditemswithoutrefund", "setbuilt", "spawnunit", "addwaypoint",
        "fireturretxatground", "setanimation", "playsound", "addglobalresource",
        "setglobalresource", "converto", "setunittarget", "showmessagetoplayer",
        "showmessagetoallplayers", "showquickwarlogtoplayer", "debugmessage",
        "addresources", "addenergy", "setenergy", "addshield", "setshield",
    )

    /**
     * 解析全部触发节。
     * @param merged `BuiltInValidator.mergeInherited` 输出：节名（小写）→ 归一化键 → 值。
     */
    fun parse(merged: Map<String, Map<String, String>>): List<TriggerSpec> {
        val specs = ArrayList<TriggerSpec>()
        for ((section, rawProps) in merged) {
            // 兼容调用方传入未归一化的键（如 "spawnUnit" / "autoTriggerOnEvent"）：统一小写去下划线后与 merged 键口径一致
            val props = LinkedHashMap<String, String>(rawProps.size)
            for ((k, v) in rawProps) props[k.lowercase().replace("_", "")] = v
            // 条件键：autoTrigger（检测条件，CustomUnitConfigParser 3030 行）与
            // requireConditional（动作执行门槛，CustomActionDef.requireConditional，解析于 2739 行）。
            val condition = props["autotrigger"] ?: props["requireconditional"]
            val eventRaw = props["autotriggeronevent"]
            // [action_*]/[hiddenAction_*] 即使没有自身触发器也要收录：可能被其它节的 alsoTriggerAction 联动调用
            val isActionDef = section.startsWith("action_") || section.startsWith("hiddenaction_")
            if (condition == null && eventRaw == null && !isActionDef) continue

            val events = EngineEvents.parseEventTrigger(eventRaw)
            // autoTriggerCooldownTime：秒 → tick（×60）。源码 CustomUnitConfigParser 1476 行；别名 autoTriggerCooldown 兼容旧写法。
            val cooldownSeconds = props["autotriggercooldowntime"]?.toDoubleOrNull()
                ?: props["autotriggercooldown"]?.toDoubleOrNull() ?: 0.0
            val cooldownTicks = (cooldownSeconds * 60.0).toInt()
            // autoTriggerDelay：源码无对应键，保留扩展，默认 0。
            val delayTicks = props["autotriggerdelay"]?.toIntOrNull() ?: 0

            val actions = ArrayList<ActionSpec>()
            for ((key, value) in props) {
                if (key in CONTROL_KEYS) continue
                val params = extractParams(value)
                actions.add(ActionSpec(section, key, value.trim(), params))
            }
            specs.add(
                TriggerSpec(
                    sectionName = section,
                    condition = condition?.trim(),
                    eventTriggers = events,
                    cooldownTicks = cooldownTicks,
                    delayTicks = delayTicks,
                    actions = actions,
                )
            )
        }
        return specs
    }

    /** 从动作值中提取 `key=value` 参数（当前仅保留整段原始值；动作专用参数在执行器内解析）。 */
    private fun extractParams(rawValue: String): Map<String, String> {
        val out = HashMap<String, String>()
        val eq = rawValue.indexOf('=')
        if (eq >= 0) {
            out["__raw__"] = rawValue
        }
        return out
    }

    /** 供外部判断某键是否为已知动作键（校验器 / 日志用）。 */
    fun isKnownActionKey(key: String): Boolean = key in KNOWN_ACTION_KEYS
}

// ---------------------------------------------------------------------------
// 动作执行器与 Runner
// ---------------------------------------------------------------------------

/** 单节运行时状态。 */
private class SectionState {
    var cooldownRemaining: Int = 0
    var lastFiredTick: Int = -1
    var pendingDelayTick: Int? = null
}

/**
 * 触发规则运行器。
 *
 * 语义对齐源码：
 * - 无条件事件：每 tick 由 `onTick` 求值条件（原版 `updateAutoTriggers` → `runAutoTriggerConditions`，
 *   CustomUnit.java 4503-4563 行）；
 * - 事件型：`onEvent` 投递事件后按事件名 + 标签匹配（`triggerUnitEvent` 4435-4459 行）；
 * - 条件成立且冷却结束才执行动作；执行后进入冷却（原版为单位级计时器，这里按节简化）。
 */
class TriggerRunner(
    val specs: List<TriggerSpec>,
    private val evaluator: LogicEvaluator,
    private val host: LogicHost,
) {
    private val state: HashMap<String, SectionState> = HashMap()
    private val actionIndex: HashMap<String, List<ActionSpec>> = HashMap()
    val logs: ArrayList<TriggerLog> = ArrayList()

    init {
        for (spec in specs) {
            state[spec.sectionName] = SectionState()
            actionIndex[spec.sectionName] = spec.actions
        }
    }

    /** 每 tick 调用：求值无条件（autoTriggerConditions）规则。 */
    fun onTick(tick: Int, ctx: LogicContext) {
        for (spec in specs) {
            if (spec.eventTriggers.isNotEmpty()) continue
            val st = state[spec.sectionName]!!
            if (st.cooldownRemaining > 0) {
                st.cooldownRemaining--
                continue
            }
            // 既无事件也无条件的纯动作定义节（[action_*]）不自动触发，只能被 alsoTriggerAction 联动调用
            if (spec.condition == null) continue
            when (val r = evaluator.evaluateBoolean(spec.condition, ctx)) {
                is LogicResult.True -> fire(spec, ctx, tick, depth = 0)
                is LogicResult.False -> Unit
                is LogicResult.Unsupported -> {
                    host.onUnsupported(r.reason)
                    logs.add(TriggerLog(tick, spec.sectionName, "条件未支持: ${r.reason}", unsupported = true))
                }
            }
        }
    }

    /** 事件投递：匹配事件型规则。 */
    fun onEvent(event: LogicEvent, tick: Int) {
        val ctx = LogicContext(
            tick = tick,
            eventName = event.eventName,
            eventArgs = event.args,
            eventTags = event.tags,
        )
        for (spec in specs) {
            if (spec.eventTriggers.isEmpty()) continue
            val st = state[spec.sectionName]!!
            if (st.cooldownRemaining > 0) continue
            var matched = false
            var mismatchReason = "无匹配事件"
            for (trigger in spec.eventTriggers) {
                when (val m = EngineEvents.matches(trigger, event)) {
                    is EventMatch.Matched -> { matched = true; break }
                    is EventMatch.Mismatch -> mismatchReason = m.reason
                }
            }
            if (!matched) {
                logs.add(TriggerLog(tick, spec.sectionName, "事件未匹配: $mismatchReason", unsupported = false))
                continue
            }
            if (spec.condition != null) {
                when (val r = evaluator.evaluateBoolean(spec.condition, ctx)) {
                    is LogicResult.True -> Unit
                    is LogicResult.False -> continue
                    is LogicResult.Unsupported -> {
                        host.onUnsupported(r.reason)
                        logs.add(TriggerLog(tick, spec.sectionName, "条件未支持: ${r.reason}", unsupported = true))
                        continue
                    }
                }
            }
            fire(spec, ctx, tick, depth = 0)
        }
    }

    private fun fire(spec: TriggerSpec, ctx: LogicContext, tick: Int, depth: Int) {
        val st = state[spec.sectionName]!!
        // 延迟触发：源码无对应键，保留扩展（delayTicks > 0 时记录待触发 tick）。
        if (spec.delayTicks > 0 && st.pendingDelayTick == null) {
            st.pendingDelayTick = tick + spec.delayTicks
        }
        if (st.pendingDelayTick != null && tick < st.pendingDelayTick!!) return

        for (action in spec.actions) {
            executeAction(action, ctx, tick, depth)
        }
        st.lastFiredTick = tick
        st.cooldownRemaining = spec.cooldownTicks
        st.pendingDelayTick = null
        logs.add(TriggerLog(tick, spec.sectionName, "动作已执行: ${spec.actions.joinToString { it.rawKey }}", unsupported = false))
    }

    private fun executeAction(action: ActionSpec, ctx: LogicContext, tick: Int, depth: Int) {
        when (action.rawKey) {
            "setunitmemory" -> executeSetUnitMemory(action, ctx)
            "alsotriggeraction" -> {
                val targetId = action.rawValue.trim()
                if (depth >= 10) {
                    logs.add(TriggerLog(tick, action.actionId, "alsoTriggerAction 链式触发深度超限（10）: $targetId", unsupported = true, action.rawKey))
                    host.onUnsupported("alsoTriggerAction 递归深度超限: $targetId")
                    return
                }
                val targetActions = actionIndex[targetId]
                if (targetActions == null) {
                    logs.add(TriggerLog(tick, action.actionId, "alsoTriggerAction 找不到动作节: $targetId", unsupported = true, action.rawKey))
                    host.onUnsupported("alsoTriggerAction 目标动作节不存在: $targetId")
                    return
                }
                logs.add(TriggerLog(tick, action.actionId, "联动触发动作节: $targetId", unsupported = false, action.rawKey))
                for (ta in targetActions) executeAction(ta, ctx, tick, depth + 1)
            }
            "addactioncooldowntime", "addactioncooldownfor" -> {
                val frames = action.rawValue.trim().toIntOrNull() ?: 0
                val applyTo = action.params["applyto"]
                if (!host.addActionCooldown(frames, applyTo)) {
                    logs.add(TriggerLog(tick, action.actionId, "addActionCooldown 未被宿主处理: ${action.rawValue}", unsupported = true, action.rawKey))
                }
            }
            "updateunitmemory" -> {
                // updateUnitMemory 是 [core] 级周期写内存键（CustomUnitConfigParser 1549 行），不是动作；
                // 动作内写内存唯一支持的键是 setUnitMemory（MemoryAction 42 行）。
                val reason = "updateUnitMemory 为 [core] 周期写内存键，不是动作；动作写内存请用 setUnitMemory（源码 CustomUnitConfigParser 1549 行）"
                logs.add(TriggerLog(tick, action.actionId, reason, unsupported = true, action.rawKey))
                host.onUnsupported(reason)
            }
            else -> {
                val handled = host.hostAction(action.rawKey, action.rawValue, action.params)
                if (!handled) {
                    val reason = "未模拟动作「${action.rawKey}」: ${action.rawValue}"
                    logs.add(TriggerLog(tick, action.actionId, reason, unsupported = true, action.rawKey))
                    host.onUnsupported(reason)
                }
            }
        }
    }

    private fun executeSetUnitMemory(action: ActionSpec, ctx: LogicContext) {
        val raw = action.rawValue.trim()
        val eq = raw.indexOf('=')
        if (eq < 0) {
            logs.add(TriggerLog(0, action.actionId, "setUnitMemory 缺少赋值号: $raw", unsupported = true, action.rawKey))
            host.onUnsupported("setUnitMemory 格式错误（需 名称=表达式）: $raw")
            return
        }
        val name = raw.substring(0, eq).trim()
        val expr = raw.substring(eq + 1).trim()
        // 表达式求值：数字 / 字符串 / self.hp / self.x 等
        val num = evaluator.evaluateNumber(expr, ctx)
        when (num) {
            is NumberResult.Ok -> host.setMemory(name, formatNumber(num.value))
            is NumberResult.Unsupported -> {
                // 退化为字符串字面量
                val str = stripQuotes(expr)
                if (str != expr || !expr.startsWith("self.")) {
                    host.setMemory(name, str)
                } else {
                    logs.add(TriggerLog(0, action.actionId, "setUnitMemory 表达式未支持: ${num.reason}", unsupported = true, action.rawKey))
                    host.onUnsupported(num.reason)
                }
            }
        }
    }

    private fun formatNumber(v: Double): String {
        return if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
    }
}
