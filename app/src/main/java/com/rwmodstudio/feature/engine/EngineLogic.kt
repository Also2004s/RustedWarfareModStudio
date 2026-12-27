package com.rwmodstudio.feature.engine

/**
 * 线路 G：逻辑 / 触发子任务。autoTrigger 条件、事件、动作语义模拟器。
 *
 * 依据（RWX 逆向源码，均只读，行号见各注释）：
 * - `UnitEventType.java`（5-24 行）：18 个内置事件名。
 * - `logicBooleans/LogicBooleanGameFunctions.java`：`self.*` 函数注册（22-96 行）与各读取类
 *   （HpBoolean 915-930、MaxHpBoolean 933、EnergyBoolean 861-876、PositionX 1075、PositionY 1093、
 *   RotationBoolean 1111、TeamIdBoolean 1057、CompletedBoolean 488、MovingBoolean 286、
 *   OverWaterBoolean 412、IsAttackingBoolean 1858、TimeAliveBoolean 1806、LastConvertedBoolean 1819、
 *   CustomTimerBoolean 1832、HasTakenDamage 1845）。
 * - `logicBooleans/LogicBoolean.java`：`AbstractNumberBoolean`（611-695 行，参数 greaterThan/lessThan/
 *   equalTo/full/empty）、`TimeBoolean`（697-756 行，参数 laterThanSeconds/withinSeconds；无 tick 参数）。
 * - `logicBooleans/LogicNumberFunction.java`：int/sqrt/cos/sin/distance/direction/rnd/max/min/length
 *   等数值函数（75-617 行）。
 * - `logicBooleans/LogicBooleanLoader.java`：表达式词法拆分（and/or、比较符、not、括号、true/false，
 *   75、177、574-577 行）。
 * - `CustomUnit.java`：单位级共享冷却字段 `autoTriggerCooldownTimer`（120 行）；`updateAutoTriggers`
 *   （4503-4538，冷却非 0 直接返回）；`runAutoTriggerConditions`（4541-4563，任一条件触发后置
 *   `autoTriggerCooldownTimer = unitConfig.autoTriggerCooldownTime`，4557 行）；事件绑定在
 *   `triggerUnitEvent`（4435-4459，按事件名 + requiredTag 匹配，不经过冷却）；`executeCustomAction`
 *   （3245-3258，`requireConditional` 为假则跳过该动作）；`alsoTriggerActionRepeat` 循环
 *   （3358-3369，repeat 上限 10000）；递归深度上限 10（3248 行）。
 * - `CustomUnitConfigParser.java`：`autoTrigger`（3030 行）、`autoTriggerOnEvent`（2961-3029）、
 *   `requireConditional`（2739 行）、`autoTriggerCooldownTime`（1476 行）、`alsoTriggerAction`
 *   （2622、2902-2915）、`alsoTriggerActionRepeat`（2623、2910-2913）；事件参数白名单
 *   （2992-3009：withTag 仅 tookDamage/newMessage；withProjectileTag 仅 tookDamage；
 *   withActionTag 仅 queueItemAdded/queueItemCancelled；其余参数报错）。
 * - `logic/actions/UnitStatsAction.java`：addActionCooldownTime/addActionCooldownFor（142-144，
 *   getTimeAsFrames 取帧）、addActionCooldownApplyToActions（146、230-235）。
 * - `logic/actions/MemoryAction.java`：setUnitMemory（42-45、77-79）；`updateUnitMemory` 是
 *   `CustomUnitConfigParser` 1549 行的 [core] 级周期写内存键，不是动作。
 *
 * 未在本机模拟范围内的条件 / 动作一律返回 [LogicResult.Unsupported] / 记录 Unsupported（带原因），
 * 绝不静默当作 false 或假成功。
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

/** 求值上下文：当前 tick、触发事件名、事件参数、事件附带标签、事件消息文本。1 tick = 1/60 秒（契约工程约定）。 */
data class LogicContext(
    val tick: Int,
    val eventName: String? = null,
    val eventArgs: Map<String, String> = emptyMap(),
    val eventTags: List<String> = emptyList(),
    val message: String? = null,
)

/**
 * 宿主接口：由总控模拟器（集成 A/B/C/D）实现。
 * 对应原版 `OrderableUnit` / `CustomUnit` 上被逻辑表达式读取的字段（LogicBooleanGameFunctions 各 Boolean 类）。
 * 新增方法均为接口默认实现，避免破坏现有 SimLogicHost / FakeHost。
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

    // --- 下列为 Wave 2 模拟器可按需覆盖的取值，默认值对应源码“无数据”情形 ---

    /** 对应 `maxEnergy`（EnergyBoolean.getMaxValue，LogicBooleanGameFunctions 873 行）。默认 0。 */
    fun getMaxEnergy(): Double = 0.0

    /** 对应 `self.shield`（ShieldBoolean，LogicBooleanGameFunctions 1165 行）。默认 0。 */
    fun getShield(): Double = 0.0

    /** 对应 `lastConverted` 时间戳（LastConvertedBoolean.getTime，1826 行）。默认 0。 */
    fun getLastConvertedTicks(): Int = 0

    /** 对应 `customTimer` 时间戳（CustomTimerBoolean.getTime，1839 行）。默认 0。 */
    fun getCustomTimerTicks(): Int = 0

    /** 对应 `hasTakenDamage`（HasTakenDamage，1845 行；源码为 TimeBoolean，本机以布尔标记暴露）。默认 false。 */
    fun hasTakenDamage(): Boolean = false

    /** 动作冷却回调（对应 addActionCooldownTime / addActionCooldownFor / addActionCooldownApplyToActions）。返回是否由宿主处理。 */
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
    val message: String? = null,
)

/** 事件匹配结果。 */
sealed class EventMatch {
    object Matched : EventMatch()
    data class Mismatch(val reason: String) : EventMatch()
}

/**
 * 内置事件表与事件解析 / 匹配。
 * 依据 `UnitEventType.java` 枚举（5-24 行，共 18 个）。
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
     * 依据 `CustomUnitConfigParser.parseCustomEventEntries`（2971-3029 行）：逗号分隔、`名称(键=值,...)`、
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

    /**
     * 事件参数白名单（CustomUnitConfigParser 2992-3009 行）：
     * - `withTag`：仅 tookDamage、newMessage；
     * - `withProjectileTag`：仅 tookDamage；
     * - `withActionTag`：仅 queueItemAdded、queueItemCancelled；
     * - 源码无 `withMessage` / 文本匹配参数（newMessage 仅按 sendMessageWithTags 标签匹配，
     *   见 SendMessageAction.java 57 行）。
     */
    fun paramAllowed(key: String, eventName: String): Boolean = when (key.lowercase()) {
        "withtag" -> eventName in setOf("tookdamage", "newmessage")
        "withprojectiletag" -> eventName == "tookdamage"
        "withactiontag" -> eventName in setOf("queueitemadded", "queueitemcancelled")
        else -> false
    }

    /** 源码确认支持的标签参数键。 */
    private val TAG_PARAM_KEYS = setOf("withtag", "withprojectiletag", "withactiontag")

    /**
     * 匹配事件声明与运行时事件。
     * 源码语义（`CustomUnit.triggerUnitEvent` 4445 行）：事件名相等，且 requiredTag 为空或命中事件动画标签；
     * 事件参数不被源码允许时返回 [EventMatch.Mismatch] 并带原因，不会被忽略。
     */
    fun matches(trigger: EventTriggerSpec, event: LogicEvent): EventMatch {
        if (!trigger.eventName.equals(event.eventName, ignoreCase = true)) {
            return EventMatch.Mismatch("事件名不匹配: 声明=${trigger.eventName} 实际=${event.eventName}")
        }
        for ((key, value) in trigger.params) {
            if (key !in TAG_PARAM_KEYS) {
                return EventMatch.Mismatch(
                    "事件「${trigger.eventName}」不支持参数「$key」（源码 CustomUnitConfigParser 2992-3009 仅支持 " +
                        "withTag/withProjectileTag/withActionTag；源码无 withMessage 文本匹配）"
                )
            }
            if (!paramAllowed(key, trigger.eventName)) {
                return EventMatch.Mismatch(
                    "事件「${trigger.eventName}」不支持参数「$key」（源码 CustomUnitConfigParser 2992-3009 白名单）"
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

    /** Boolean 便捷重载：事件名相同且参数全部满足（契约 G 章节 matches 语义）。 */
    fun match(trigger: EventTriggerSpec, event: LogicEvent): Boolean =
        matches(trigger, event) is EventMatch.Matched
}

// ---------------------------------------------------------------------------
// 解析工具
// ---------------------------------------------------------------------------

/** 括号 / 花括号是否配平（忽略引号）。 */
internal fun balancedParens(text: String): Boolean {
    var depth = 0
    var inQuote = false
    for (ch in text) {
        when {
            ch == '\'' || ch == '"' -> inQuote = !inQuote
            !inQuote && (ch == '(' || ch == '[' || ch == '{') -> depth++
            !inQuote && (ch == ')' || ch == ']' || ch == '}') -> depth--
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
            !inQuote && (ch == '(' || ch == '[' || ch == '{') -> { depth++; sb.append(ch) }
            !inQuote && (ch == ')' || ch == ']' || ch == '}') -> { depth--; sb.append(ch) }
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
            !inQuote && (ch == '(' || ch == '[' || ch == '{') -> { depth++; sb.append(ch) }
            !inQuote && (ch == ')' || ch == ']' || ch == '}') -> { depth--; sb.append(ch) }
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
            !inQuote && (ch == '(' || ch == '[' || ch == '{') -> { depth++; sb.append(ch) }
            !inQuote && (ch == ')' || ch == ']' || ch == '}') -> { depth--; sb.append(ch) }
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

/** 去掉最外层成对的 `(...)` / `[...]` / `{...}`；无外层包裹则原样返回。 */
internal fun stripOuterBrackets(text: String): String {
    var s = text.trim()
    if (s.length < 2) return s
    val open = s.first()
    val close = s.last()
    val pair = when (open) {
        '(' -> ')'
        '[' -> ']'
        '{' -> '}'
        else -> return s
    }
    if (close != pair) return s
    val inner = s.substring(1, s.length - 1)
    return if (balancedParens(inner)) inner.trim() else s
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
 * @param condition 周期条件表达式（源码 `autoTrigger`，CustomUnitConfigParser 3030 行）；null 表示无周期条件。
 * @param requireConditional 动作执行门槛（源码 `requireConditional`，2739 行；在 executeCustomAction
 *   3256 行判定，为假则跳过该动作）。与 [condition] 相互独立：autoTrigger 不写在 requireConditional 上。
 * @param eventTriggers 事件声明列表；为空表示每 tick 按条件求值（原版 autoTriggerConditions）。
 * @param cooldownTicks 触发后单位级共享冷却 tick 数（源码 `autoTriggerCooldownTime`，1476 行；
 *   CustomUnit.java 120 行单一计时器，4557 行任一周期条件触发后重置；事件型动作不经过该冷却）。
 * @param delayTicks 触发延迟 tick 数。源码未发现对应键（无 autoTriggerDelay），属保留扩展，默认 0。
 * @param alsoTriggerActionRepeat 源码 `alsoTriggerActionRepeat`（2623、2910-2913 行）；数值表达式，默认 1。
 */
data class TriggerSpec(
    val sectionName: String,
    val condition: String?,
    val eventTriggers: List<EventTriggerSpec>,
    val cooldownTicks: Int,
    val delayTicks: Int,
    val actions: List<ActionSpec>,
    val requireConditional: String? = null,
    val alsoTriggerActionRepeat: String? = null,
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
 * 支持：`true`/`false`/`always`/`never`、`not`、`and`/`or`、括号 / 花括号分组、比较符（== != < <= > >=）、
 * 算术（+ - * / %）、字面量、`self.*` 只读属性、`memory(...)` 读取、裸事件函数调用（如 `created()`）。
 * 其余函数 / 参数返回 [LogicResult.Unsupported]，原因带源码依据。
 */
class LogicEvaluator(private val host: LogicHost) {

    fun evaluateBoolean(expr: String, ctx: LogicContext): LogicResult {
        val e = prepare(expr) ?: return LogicResult.True
        if (e.equals("true", ignoreCase = true) || e.equals("always", ignoreCase = true)) return LogicResult.True
        if (e.equals("false", ignoreCase = true) || e.equals("never", ignoreCase = true)) return LogicResult.False
        return evalOr(e, ctx)
    }

    fun evaluateNumber(expr: String, ctx: LogicContext): NumberResult {
        val e = prepare(expr) ?: return NumberResult.Ok(0.0)
        return evalNumberExpr(e, ctx)
    }

    private fun prepare(expr: String): String? {
        var s = expr.trim()
        if (s.isEmpty()) return null
        // 源码 LogicBooleanLoader 574-577 / LogicBoolean.create：以 "if " 开头去掉前缀；否则只接受 true/false。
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
                !inQuote && (ch == '(' || ch == '[' || ch == '{') -> depth++
                !inQuote && (ch == ')' || ch == ']' || ch == '}') -> depth--
                !inQuote && depth == 0 && e.startsWith(token, i) -> return i
            }
            i++
        }
        return -1
    }

    // --- 主项 ---------------------------------------------------------------

    private fun evalPrimaryBoolean(e: String, ctx: LogicContext): LogicResult {
        val s = stripOuterBrackets(e.trim())
        if (s != e.trim()) return evalOr(s, ctx)
        val call = parseCall(s)
        if (call != null) return evalCallBoolean(call, ctx)
        // 无括号属性读取：self.completed / self.isMoving / self.overWater 等（源码注册名见 LogicCatalog；
        // 与带括号写法 self.completed() 等价，均走同一宿主读取）。
        val bare = normalizeChainKey(s)
        readBooleanProperty(bare)?.let { return boolResult(it) }
        // 字面量 true/false 已在入口处理；数值 / 字符串在布尔上下文按源码约定：数值型无过滤条件视为 true
        when (val n = evalNumberExpr(s, ctx)) {
            is NumberResult.Ok -> return LogicResult.True
            is NumberResult.Unsupported -> return LogicResult.Unsupported(n.reason)
        }
    }

    private fun evalNumberExpr(e: String, ctx: LogicContext): NumberResult {
        val s0 = e.trim()
        // 括号 / 花括号包裹的算术
        val s = stripOuterBrackets(s0)
        if (s != s0) return evalNumberExpr(s, ctx)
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
        // --- 时间类（LogicBoolean.TimeBoolean，LogicBoolean.java 697-756 行） ---
        if (call.name in setOf("timealive", "lastconverted", "customtimer", "hastakendamage")) {
            return evalTimeBoolean(call)
        }
        // --- 布尔读取类（注册名见 LogicCatalog） ---
        readBooleanProperty(call.name)?.let { return boolResult(it) }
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
                return boolResult(ok)
            }
        }
    }

    /** TimeBoolean 语义：laterThanSeconds / withinSeconds；源码无 laterThanTicks/withinTicks。 */
    private fun evalTimeBoolean(call: Call): LogicResult {
        val seconds = when (call.name) {
            "timealive" -> host.getTimeAliveTicks() / 60.0
            "lastconverted" -> host.getLastConvertedTicks() / 60.0
            "customtimer" -> host.getCustomTimerTicks() / 60.0
            "hastakendamage" -> if (host.hasTakenDamage()) host.getTimeAliveTicks() / 60.0 else 0.0
            else -> 0.0
        }
        if ("laterthanticks" in call.args || "withinticks" in call.args) {
            return LogicResult.Unsupported(
                "${call.name} 不支持 laterThanTicks/withinTicks：源码 LogicBoolean.TimeBoolean 仅实现 " +
                    "laterThanSeconds/withinSeconds（LogicBoolean.java 699-703 行）"
            )
        }
        val laterThanSeconds = call.args["laterthanseconds"]?.toDoubleOrNull()
        val withinSeconds = call.args["withinseconds"]?.toDoubleOrNull()
        var ok = true
        if (laterThanSeconds != null && seconds < laterThanSeconds) ok = false
        if (withinSeconds != null && seconds >= withinSeconds) ok = false
        return boolResult(ok)
    }

    /** 布尔属性读取（归一化小写键 → 宿主取值）；非布尔属性返回 null。 */
    private fun readBooleanProperty(name: String): Boolean? = when (name) {
        "isalive", "alive" -> host.isAlive()
        "isdead", "dead" -> !host.isAlive()
        "completed" -> host.isCompleted()
        "ismoving" -> host.isMoving()
        "isattacking" -> host.isAttacking()
        // 源码别名：self.overwater/self.isOverwater（注册 33 行）；self.isOverLiquid（34 行）；
        // 本机模拟器无独立液面判断，overliquid 与 overwater 共用 isOverWater 取值。
        "overwater", "isoverwater", "overliquid", "isoverliquid" -> host.isOverWater()
        else -> null
    }

    private fun boolResult(value: Boolean): LogicResult =
        if (value) LogicResult.True else LogicResult.False

    private fun numberMaxValue(name: String): Double = when (name) {
        "hp", "maxhp" -> host.getMaxHp()
        "energy" -> host.getEnergy()
        "maxenergy" -> host.getMaxEnergy()
        "shield" -> host.getShield()
        else -> Double.POSITIVE_INFINITY
    }

    private fun evalCallNumber(call: Call, ctx: LogicContext): NumberResult {
        // 布尔属性在数值上下文按 1/0 取值（源码其为 LogicBoolean；本机数值兼容）
        readBooleanProperty(call.name)?.let { return NumberResult.Ok(if (it) 1.0 else 0.0) }
        // --- 时间类（TimeBoolean.readNumber 返回时间；本机以秒暴露） ---
        when (call.name) {
            "timealive" -> return NumberResult.Ok(host.getTimeAliveTicks() / 60.0)
            "lastconverted" -> return NumberResult.Ok(host.getLastConvertedTicks() / 60.0)
            "customtimer" -> return NumberResult.Ok(host.getCustomTimerTicks() / 60.0)
            "hastakendamage" ->
                return NumberResult.Ok(if (host.hasTakenDamage()) host.getTimeAliveTicks() / 60.0 else 0.0)
            "hp" -> return NumberResult.Ok(host.getHp())
            "maxhp" -> return NumberResult.Ok(host.getMaxHp())
            "energy" -> return NumberResult.Ok(host.getEnergy())
            "maxenergy" -> return NumberResult.Ok(host.getMaxEnergy())
            "shield" -> return NumberResult.Ok(host.getShield())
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
            // --- LogicNumberFunction 位置参数数值函数（LogicNumberFunction.java） ---
            "max" -> return twoPositional(call) { a, b -> if (a > b) a else b }
            "min" -> return twoPositional(call) { a, b -> if (a < b) a else b }
            "rnd" -> {
                val min = call.args["min"] ?: call.args["__pos0"]
                val max = call.args["max"] ?: call.args["__pos1"]
                if (min == null || max == null) {
                    return NumberResult.Unsupported("rnd(min, max) 需要两个位置参数（LogicNumberFunction.FunctionRnd，509-543 行）")
                }
                val a = min.toDoubleOrNull() ?: return NumberResult.Unsupported("rnd 最小值不是数值: $min")
                val b = max.toDoubleOrNull() ?: return NumberResult.Unsupported("rnd 最大值不是数值: $max")
                return NumberResult.Ok((a + b) / 2.0) // 本机模拟器不实现随机种子，返回区间中点；真实随机由宿主后续接入
            }
            else -> Unit
        }
        // 源码存在但本机模拟器不具备单位 / 地图上下文的数值函数，显式 Unsupported 而非假结果
        val unsupportedInHost = setOf(
            "int", "sqrt", "cos", "sin", "distance", "direction",
            "distancesquared", "distancebetween", "distancebetweensquared",
            "directionbetween", "length", "speed", "maxspeed", "ammo",
        )
        if (call.name in unsupportedInHost) {
            return NumberResult.Unsupported(
                "self.${call.name} 未在本机模拟器实现（源码 LogicNumberFunction / LogicBooleanGameFunctions 存在，" +
                    "但需要单位 / 地图上下文，当前无宿主取值）"
            )
        }
        return NumberResult.Unsupported(
            "self.${call.rawName.removePrefix("self.")} 未实现：源码 LogicBooleanGameFunctions 中该函数不在本机模拟范围（或参数不支持）"
        )
    }

    private fun twoPositional(call: Call, op: (Double, Double) -> Double): NumberResult {
        val a = call.args["a"] ?: call.args["__pos0"]
        val b = call.args["b"] ?: call.args["__pos1"]
        if (a == null || b == null) {
            return NumberResult.Unsupported("${call.name}(a, b) 需要两个位置参数")
        }
        val av = a.toDoubleOrNull() ?: return NumberResult.Unsupported("${call.name} 第一参数不是数值: $a")
        val bv = b.toDoubleOrNull() ?: return NumberResult.Unsupported("${call.name} 第二参数不是数值: $b")
        return NumberResult.Ok(op(av, bv))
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
        "autotriggercheckwhilenotbuilt", "alsotriggeractionrepeat",
        // 动作可见性 / 展示属性（非执行动作）
        "isvisible", "visible", "text", "description", "displaytype", "isactive",
        "unitspechinui", "islockedmessage", "islockedaltmessage", "islockedalt2message",
        "descriptionaddfromunit", "descriptionaddunitstats", "textaddunitname",
        "tags", "buildspeed", "pos", "iconextraimage", "iconextracolor", "price",
        "name", "icon",
    )

    /** 源码确认的动作键（logic/actions/ 目录 + 真实 ini 出现项），其余动作键仍生成 ActionSpec 并在执行时标 Unsupported。 */
    internal val KNOWN_ACTION_KEYS = setOf(
        "setunitmemory", "alsotriggeraction", "alsotriggeractionrepeat", "addactioncooldowntime",
        "addactioncooldownfor", "addactioncooldownapplytoactions", "setunitstats", "deleteself",
        "removeself", "switchtoteam", "switchtoneutralteam", "switchtoagressiveteam", "teleportto",
        "teleporttoactiontarget", "setbodyrotation", "setheight", "clearallactioncooldowns",
        "addallactioncooldowntime", "addallactioncooldownsfor", "refundallqueueditems",
        "removeallqueueditemswithoutrefund", "setbuilt", "spawnunit", "produceunits", "spawnunits",
        "addwaypoint", "fireturretxatground", "setanimation", "playsound", "addglobalresource",
        "setglobalresource", "converto", "setunittarget", "showmessagetoplayer",
        "showmessagetoallplayers", "showquickwarlogtoplayer", "debugmessage",
        "addresources", "addenergy", "setenergy", "addshield", "setshield", "sendmessageto",
        "sendmessagewithdata", "sendmessagewithtags",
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
            // 条件键区分：autoTrigger（周期检测条件，CustomUnitConfigParser 3030 行）与
            // requireConditional（动作执行门槛，2739 行；CustomActionDef.requireConditional）。
            val condition = props["autotrigger"]
            val requireConditional = props["requireconditional"]
            val eventRaw = props["autotriggeronevent"]
            // [action_*]/[hiddenAction_*] 即使没有自身触发器也要收录：可能被其它节的 alsoTriggerAction 联动调用
            val isActionDef = section.startsWith("action_") || section.startsWith("hiddenaction_")
            if (condition == null && requireConditional == null && eventRaw == null && !isActionDef) continue

            val events = EngineEvents.parseEventTrigger(eventRaw)
            // autoTriggerCooldownTime：源码 IniFile.parseUnitValue（761-779 行）：带 's' 后缀 ×60，裸数字按帧；
            // （CustomUnitConfigParser 1476 行 getTime，默认 60、上限 120 帧 ≈ 2 秒）。
            val cooldownTicks = parseTimeToTicks(
                props["autotriggercooldowntime"] ?: props["autotriggercooldown"]
            )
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
                    requireConditional = requireConditional?.trim(),
                    alsoTriggerActionRepeat = props["alsotriggeractionrepeat"]?.trim(),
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
    fun isKnownActionKey(key: String): Boolean = key.lowercase() in KNOWN_ACTION_KEYS

    /**
     * 时间值解析（对齐 IniFile.parseUnitValue，761-779 行）：
     * 带 `s` 后缀按秒 ×60 帧；裸数字按帧；无法解析返回 0。
     */
    internal fun parseTimeToTicks(raw: String?): Int {
        val t = raw?.trim() ?: return 0
        val seconds = t.endsWith("s", ignoreCase = true)
        val num = if (seconds) t.dropLast(1) else t
        val value = num.toDoubleOrNull() ?: return 0
        return if (seconds) (value * 60.0).toInt() else value.toInt()
    }
}

// ---------------------------------------------------------------------------
// 目录（供验证器 / 文档使用）
// ---------------------------------------------------------------------------

/** 函数参数规格（供 LogicCatalog 导出）。 */
data class ArgSpec(
    val argNames: List<String>,
    val source: String,
)

/**
 * 逻辑函数 / 事件 / 动作键目录。由源码注册表提取（见各字段注释），供验证器与文档查询；
 * 本机模拟器未实现的函数 / 动作在 [LogicEvaluator] / [TriggerRunner] 中返回 Unsupported（带原因）。
 */
object LogicCatalog {

    /** 全部内置事件名（对齐 UnitEventType 5-24 行，共 18 个）。 */
    val eventNames: List<String> = EngineEvents.EVENT_NAMES

    /**
     * 布尔函数目录（键为归一化小写函数名）。
     * 源码依据：LogicBooleanGameFunctions.java 22-96 行注册；参数来自 LogicBoolean.AbstractNumberBoolean
     * （611-695：greaterThan/lessThan/equalTo/full/empty）与 TimeBoolean（697-756：laterThanSeconds/withinSeconds）。
     */
    val booleanFunctions: Map<String, ArgSpec> = mapOf(
        "timealive" to ArgSpec(listOf("laterThanSeconds", "withinSeconds"), "LogicBooleanGameFunctions 1806; LogicBoolean 699-703"),
        "lastconverted" to ArgSpec(listOf("laterThanSeconds", "withinSeconds"), "LogicBooleanGameFunctions 1819"),
        "customtimer" to ArgSpec(listOf("laterThanSeconds", "withinSeconds"), "LogicBooleanGameFunctions 1832"),
        "hastakendamage" to ArgSpec(listOf("laterThanSeconds", "withinSeconds"), "LogicBooleanGameFunctions 1845"),
        "isalive" to ArgSpec(emptyList(), "便利别名（ref 源码未注册 self.isAlive；读取宿主 isAlive）"),
        "isdead" to ArgSpec(emptyList(), "便利别名（ref 源码未注册 self.isDead；读取宿主 !isAlive）"),
        "completed" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 64: self.completed"),
        "ismoving" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 26: self.isMoving"),
        "isattacking" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 81: self.isAttacking"),
        "overwater" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 33: self.overwater / self.isOverwater"),
        "overliquid" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 34: self.isOverLiquid（本机 overliquid 为便利别名，共用 isOverWater 取值）"),
        "hp" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo", "full", "empty"), "LogicBooleanGameFunctions 915; AbstractNumberBoolean 611-695"),
        "maxhp" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo", "full", "empty"), "LogicBooleanGameFunctions 933"),
        "energy" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo", "full", "empty"), "LogicBooleanGameFunctions 861"),
        "maxenergy" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo", "full", "empty"), "宿主 getMaxEnergy（EnergyBoolean.getMaxValue 873）"),
        "shield" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo", "full", "empty"), "LogicBooleanGameFunctions 1165"),
        "x" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo"), "LogicBooleanGameFunctions 1075"),
        "y" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo"), "LogicBooleanGameFunctions 1093"),
        "dir" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo"), "LogicBooleanGameFunctions 1111"),
        "teamid" to ArgSpec(listOf("greaterThan", "lessThan", "equalTo"), "LogicBooleanGameFunctions 1057"),
    )

    /**
     * 数值函数目录（键为归一化小写函数名）。
     * 源码依据：LogicNumberFunction.java（75-617 行）与 LogicBooleanGameFunctions 数值读取类。
     */
    val numberFunctions: Map<String, ArgSpec> = mapOf(
        "hp" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 915"),
        "maxhp" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 933"),
        "energy" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 861"),
        "maxenergy" to ArgSpec(emptyList(), "宿主 getMaxEnergy"),
        "shield" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1165"),
        "x" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1075"),
        "y" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1093"),
        "dir" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1111"),
        "rotation" to ArgSpec(emptyList(), "dir 别名"),
        "teamid" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1057"),
        "timealive" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1806（秒）"),
        "lastconverted" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1819（秒）"),
        "customtimer" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1832（秒）"),
        "hastakendamage" to ArgSpec(emptyList(), "LogicBooleanGameFunctions 1845"),
        "memory" to ArgSpec(listOf("name", "default"), "VariableScope.ReadUnitMemoryLogicBoolean 1086"),
        "max" to ArgSpec(listOf("a", "b"), "LogicNumberFunction.FunctionMax 546"),
        "min" to ArgSpec(listOf("a", "b"), "LogicNumberFunction.FunctionMin 572"),
        "rnd" to ArgSpec(listOf("min", "max"), "LogicNumberFunction.FunctionRnd 509"),
    )

    /** 源码确认的动作键（归一化小写）。未列入的动作键执行时走 hostAction / Unsupported。 */
    val actionKeys: List<String> = TriggerParser.KNOWN_ACTION_KEYS.toList()
}

// ---------------------------------------------------------------------------
// 动作执行器与 Runner
// ---------------------------------------------------------------------------

/** 单节运行时状态（每节保留触发记录；冷却计时器为单位级共享，见 TriggerRunner）。 */
private class SectionState {
    var lastFiredTick: Int = -1
    var pendingDelayTick: Int? = null
}

/**
 * 触发规则运行器。
 *
 * 语义对齐源码：
 * - 周期型（autoTrigger）：每 tick 由 `onTick` 求值条件（原版 `updateAutoTriggers` →
 *   `runAutoTriggerConditions`，CustomUnit.java 4503-4563 行）；单位级共享冷却计时器
 *   （120 行 `autoTriggerCooldownTimer`，4508-4514 非 0 直接返回，4557 触发后重置）。
 * - 事件型：`onEvent` 投递事件后按事件名 + 标签匹配（`triggerUnitEvent` 4435-4459 行）；
 *   事件型动作不经过单位级冷却（源码事件绑定直接入队执行）。
 * - 条件成立且冷却结束才执行动作；`requireConditional` 为独立执行门槛（executeCustomAction 3256 行）。
 */
class TriggerRunner(
    val specs: List<TriggerSpec>,
    private val evaluator: LogicEvaluator,
    private val host: LogicHost,
) {
    private val state: HashMap<String, SectionState> = HashMap()
    private val actionIndex: HashMap<String, List<ActionSpec>> = HashMap()
    val logs: ArrayList<TriggerLog> = ArrayList()

    /** 单位级共享冷却剩余 tick（源码 CustomUnit.autoTriggerCooldownTimer，120 行）。 */
    private var cooldownRemaining: Int = 0

    init {
        for (spec in specs) {
            state[spec.sectionName] = SectionState()
            actionIndex[spec.sectionName] = spec.actions
        }
    }

    /** 每 tick 调用：求值无条件（autoTriggerConditions）规则。 */
    fun onTick(tick: Int, ctx: LogicContext) {
        // 单位级共享冷却：冷却非 0 时本轮所有周期条件都跳过（CustomUnit.java 4508-4514）。
        if (cooldownRemaining > 0) {
            cooldownRemaining--
            return
        }
        for (spec in specs) {
            if (spec.eventTriggers.isNotEmpty()) continue
            // 既无周期条件也无 requireConditional 的纯动作定义节（[action_*]）不自动触发，只能被 alsoTriggerAction 联动调用
            if (spec.condition == null) continue
            // 单位级共享冷却：本轮已有周期规则触发后，冷却期内跳过同单位其余周期规则
            if (cooldownRemaining > 0) continue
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
            message = event.message,
        )
        for (spec in specs) {
            if (spec.eventTriggers.isEmpty()) continue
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
            // requireConditional 独立门槛（源码 executeCustomAction 3256 行：为假跳过该动作）
            if (!passesRequireConditional(spec, ctx)) continue
            fire(spec, ctx, tick, depth = 0)
        }
    }

    /** 求值 requireConditional；null 视为通过。Unsupported 记日志并按不通过处理。 */
    private fun passesRequireConditional(spec: TriggerSpec, ctx: LogicContext): Boolean {
        val rc = spec.requireConditional ?: return true
        return when (val r = evaluator.evaluateBoolean(rc, ctx)) {
            is LogicResult.True -> true
            is LogicResult.False -> false
            is LogicResult.Unsupported -> {
                host.onUnsupported(r.reason)
                logs.add(TriggerLog(ctx.tick, spec.sectionName, "requireConditional 未支持: ${r.reason}", unsupported = true))
                false
            }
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
        // 单位级共享冷却：任一周期条件触发后重置为该节冷却值（CustomUnit.java 4557 行）。
        cooldownRemaining = spec.cooldownTicks
        st.pendingDelayTick = null
        logs.add(TriggerLog(tick, spec.sectionName, "动作已执行: ${spec.actions.joinToString { it.rawKey }}", unsupported = false))
    }

    private fun executeAction(action: ActionSpec, ctx: LogicContext, tick: Int, depth: Int) {
        when (action.rawKey) {
            "setunitmemory" -> executeSetUnitMemory(action, ctx)
            "updateunitmemory" -> {
                // 源码中 updateUnitMemory 是 [core] 级周期写内存键（CustomUnitConfigParser 1549 行），不是动作；
                // 本机模拟器按 setUnitMemory 同一路径写表达式（动作级），差异见回报说明。
                executeSetUnitMemory(action, ctx)
            }
            "alsotriggeraction" -> {
                val targetId = action.rawValue.trim()
                if (depth >= 10) {
                    logs.add(TriggerLog(tick, action.actionId, "alsoTriggerAction 链式触发深度超限（10）: $targetId", unsupported = true, action.rawKey))
                    host.onUnsupported("alsoTriggerAction 递归深度超限: $targetId（源码 CustomUnit.java 3248 行）")
                    return
                }
                val targetActions = actionIndex[targetId]
                if (targetActions == null) {
                    logs.add(TriggerLog(tick, action.actionId, "alsoTriggerAction 找不到动作节: $targetId", unsupported = true, action.rawKey))
                    host.onUnsupported("alsoTriggerAction 目标动作节不存在: $targetId")
                    return
                }
                val repeat = resolveRepeat(specOf(action), ctx, tick, action)
                logs.add(TriggerLog(tick, action.actionId, "联动触发动作节: $targetId（repeat=$repeat）", unsupported = false, action.rawKey))
                for (i in 0 until repeat) {
                    for (ta in targetActions) executeAction(ta, ctx, tick, depth + 1)
                }
            }
            "addactioncooldowntime", "addactioncooldownfor" -> {
                // 源码 UnitStatsAction 142-144：getTimeAsFrames 取帧；addActionCooldownApplyToActions 146/230-235 指定目标动作。
                val frames = action.rawValue.trim().toIntOrNull() ?: 0
                val applyTo = action.params["applyto"]
                if (!host.addActionCooldown(frames, applyTo)) {
                    logs.add(TriggerLog(tick, action.actionId, "addActionCooldown 未被宿主处理: ${action.rawValue}", unsupported = true, action.rawKey))
                }
            }
            "addactioncooldownapplytoactions" -> {
                // 源码指定目标动作节列表（逗号分隔）；冷却时长由同节 addActionCooldownTime 提供，本机仅回传目标列表给宿主。
                val applyTo = action.rawValue.trim()
                if (!host.addActionCooldown(0, applyTo)) {
                    logs.add(TriggerLog(tick, action.actionId, "addActionCooldownApplyToActions 未被宿主处理: $applyTo", unsupported = true, action.rawKey))
                }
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

    /** 由动作所在节解析 alsoTriggerActionRepeat（源码 2623、2910-2913 行）；默认 1，上限 10000（3363-3365）。 */
    private fun resolveRepeat(spec: TriggerSpec?, ctx: LogicContext, tick: Int, action: ActionSpec): Int {
        val expr = spec?.alsoTriggerActionRepeat ?: return 1
        when (val r = evaluator.evaluateNumber(expr, ctx)) {
            is NumberResult.Ok -> {
                val n = r.value.toInt()
                return when {
                    n < 0 -> 0
                    n > 10000 -> 10000
                    else -> n
                }
            }
            is NumberResult.Unsupported -> {
                logs.add(TriggerLog(tick, action.actionId, "alsoTriggerActionRepeat 未支持: ${r.reason}", unsupported = true, action.rawKey))
                host.onUnsupported(r.reason)
                return 1
            }
        }
    }

    /** 反查动作所属节（用于取 repeat 表达式）。 */
    private fun specOf(action: ActionSpec): TriggerSpec? =
        specs.firstOrNull { it.sectionName == action.actionId }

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
