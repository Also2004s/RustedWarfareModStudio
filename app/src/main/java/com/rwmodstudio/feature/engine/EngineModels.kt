package com.rwmodstudio.feature.engine

import java.io.File
import java.util.Locale

enum class IssueSeverity(val label: String) {
    ERROR("错误"), WARNING("警告"), UNSUPPORTED("未模拟"), INFO("提示")
}

data class ValidationIssue(
    val severity: IssueSeverity,
    val path: String,
    val line: Int,
    val section: String,
    val message: String,
    val ruleId: String
)

data class ValidationReport(
    val issues: List<ValidationIssue>,
    val unsupported: List<ValidationIssue>,
    val checkedFiles: Int,
    val durationMs: Long
) {
    val errors: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.ERROR }
    val warnings: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.WARNING }
    val infos: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.INFO }
    val hasErrors: Boolean get() = errors.isNotEmpty()
}

data class IniProp(
    val key: String,
    val rawKey: String,
    val value: String,
    val line: Int
)

data class IniSection(
    val name: String,
    val rawName: String,
    val line: Int,
    val props: List<IniProp>
) {
    fun value(key: String): String? = props.lastOrNull { it.key == normalizeIniKey(key) }?.value
    fun prop(key: String): IniProp? = props.lastOrNull { it.key == normalizeIniKey(key) }
}

internal fun normalizeIniKey(key: String): String =
    key.trim().lowercase(Locale.ROOT).replace("_", "")

data class IniDocument(
    val file: File,
    val relativePath: String,
    val lines: List<String>,
    val sections: List<IniSection>,
    val propertiesOutsideSection: List<IniProp>,
    val syntaxIssues: List<ValidationIssue>
) {
    fun section(name: String): IniSection? = sections.lastOrNull { it.name.equals(name, ignoreCase = true) }
    fun allProps(): List<IniProp> = propertiesOutsideSection + sections.flatMap { it.props }
    fun copyFromValue(): String? = section("core")?.value("copyFrom")?.takeIf { it.isNotBlank() }
}

object IniParser {
    fun parse(file: File, relativePath: String, text: String): IniDocument {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val issues = mutableListOf<ValidationIssue>()
        val sectionBuilders = mutableListOf<SectionBuilder>()
        val outsideProps = mutableListOf<IniProp>()
        var current: SectionBuilder? = null
        var inTriple = false
        var tripleStartLine = 0
        var inCommentSection = false

        fun addIssue(severity: IssueSeverity, line: Int, section: String, message: String, ruleId: String) {
            issues.add(ValidationIssue(severity, file.absolutePath, line, section, message, ruleId))
        }

        for ((index, raw) in lines.withIndex()) {
            val lineNo = index + 1
            val trimmed = raw.trim()
            if (inTriple) {
                if (countTripleQuotes(trimmed) % 2 == 1) inTriple = false
                continue
            }
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            if (trimmed.startsWith("[")) {
                inCommentSection = false
                val close = trimmed.indexOf(']')
                val secName: String
                if (close < 0) {
                    addIssue(IssueSeverity.ERROR, lineNo, "", "节名缺少右方括号 ]", "syntax-section")
                    secName = trimmed.substring(1).trim().ifEmpty { "section_$lineNo" }
                } else {
                    secName = trimmed.substring(1, close).trim()
                    val tail = trimmed.substring(close + 1).trim()
                    if (tail.isNotEmpty() && !tail.startsWith("#")) {
                        addIssue(IssueSeverity.WARNING, lineNo, secName, "节名后存在多余内容：$tail", "syntax-section-tail")
                    }
                    if (secName.isEmpty()) {
                        addIssue(IssueSeverity.ERROR, lineNo, "", "节名不能为空", "syntax-section-empty")
                    }
                }
                if (secName.startsWith("comment_", ignoreCase = true)) {
                    // Rusted Warfare 官方约定：comment_ 开头的节整节都是注释，不解析内容
                    current = null
                    inCommentSection = true
                    continue
                }
                val builder = SectionBuilder(secName.ifEmpty { "section_$lineNo" }, secName, lineNo)
                sectionBuilders.add(builder)
                current = builder
                continue
            }
            if (inCommentSection) continue

            val asciiColon = trimmed.indexOf(':')
            val fullColon = trimmed.indexOf('：')
            if (fullColon >= 0 && (asciiColon < 0 || fullColon < asciiColon)) {
                addIssue(IssueSeverity.ERROR, lineNo, current?.rawName ?: "", "使用了全角冒号「：」，游戏只识别英文半角冒号「:」", "syntax-fullwidth-colon")
                continue
            }
            if (asciiColon <= 0) {
                addIssue(IssueSeverity.WARNING, lineNo, current?.rawName ?: "", "无法识别的行（缺少 key: value 冒号）：${trimmed.take(60)}", "syntax-unknown-line")
                continue
            }
            val rawKey = trimmed.substring(0, asciiColon).trim()
            val value = trimmed.substring(asciiColon + 1).trim()
            if (rawKey.isEmpty()) {
                addIssue(IssueSeverity.WARNING, lineNo, current?.rawName ?: "", "属性名为空", "syntax-empty-key")
                continue
            }
            if (!rawKey.startsWith("@") && rawKey.any { it.isWhitespace() }) {
                addIssue(IssueSeverity.WARNING, lineNo, current?.rawName ?: "", "属性名包含空白字符：$rawKey", "syntax-key-space")
            }
            val prop = IniProp(normalizeIniKey(rawKey), rawKey, value, lineNo)
            if (current == null) {
                outsideProps.add(prop)
                addIssue(IssueSeverity.WARNING, lineNo, "", "属性位于任何 [节] 之外：$rawKey", "syntax-outside-section")
            } else {
                current.props.add(prop)
            }
            if (countTripleQuotes(value) % 2 == 1) {
                inTriple = true
                tripleStartLine = lineNo
            } else if (!value.startsWith("\"\"\"") && (value.contains("\${") || value.contains("%{"))) {
                checkLogicBraces(value, lineNo, current?.rawName ?: "") { sev, msg, rule ->
                    addIssue(sev, lineNo, current?.rawName ?: "", msg, rule)
                }
            }
        }
        if (inTriple) {
            addIssue(IssueSeverity.ERROR, tripleStartLine, "", "三引号 \"\"\" 文本没有闭合", "syntax-triple-quote")
        }
        val sections = sectionBuilders.map { it.build() }
        return IniDocument(file, relativePath, lines, sections, outsideProps, issues)
    }

    private fun countTripleQuotes(s: String): Int {
        var count = 0
        var i = 0
        while (i + 2 < s.length) {
            if (s[i] == '"' && s[i + 1] == '"' && s[i + 2] == '"') {
                count++
                i += 3
            } else i++
        }
        return count
    }

    private fun checkLogicBraces(
        value: String,
        line: Int,
        section: String,
        report: (IssueSeverity, String, String) -> Unit
    ) {
        val stack = ArrayDeque<Pair<Char, Int>>()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if ((c == '$' || c == '%') && i + 1 < value.length && value[i + 1] == '{') {
                stack.addLast(c to i)
                i += 2
                continue
            }
            if (c == '{' && stack.isNotEmpty() && i > 0 && (value[i - 1] == '$' || value[i - 1] == '%')) {
                i++
                continue
            }
            if (c == '}' && stack.isNotEmpty()) {
                stack.removeLast()
            } else if (c == '}' && stack.isEmpty()) {
                val before = value.take(i).trimEnd()
                if (before.isNotEmpty() && !before.endsWith("}")) {
                    // 普通花括号不报，只有明显属于逻辑表达式时才报
                    if (value.contains("\${") || value.contains("%{")) {
                        report(IssueSeverity.WARNING, "逻辑表达式存在多余的右花括号 }", "logic-brace")
                    }
                }
            }
            i++
        }
        if (stack.isNotEmpty()) {
            val (kind, pos) = stack.last()
            report(IssueSeverity.ERROR, "逻辑表达式未闭合：$kind{（位置 $pos）：${value.take(70)}", "logic-unclosed")
        }
    }

    private class SectionBuilder(val name: String, val rawName: String, val line: Int) {
        val props = mutableListOf<IniProp>()
        fun build() = IniSection(name.lowercase(Locale.ROOT), rawName, line, props.toList())
    }
}

class ProjectIndex(
    val root: File,
    val currentFile: File,
    val currentDoc: IniDocument,
    val documents: List<IniDocument>
) {
    val byPath: Map<String, IniDocument> = buildMap {
        documents.forEach { put(it.file.absolutePath.lowercase(Locale.ROOT), it) }
        put(currentDoc.file.absolutePath.lowercase(Locale.ROOT), currentDoc)
    }
    val byStem: Map<String, IniDocument> = buildMap {
        documents.forEach { d ->
            val stem = d.file.nameWithoutExtension.lowercase(Locale.ROOT)
            if (d.file.absolutePath != currentDoc.file.absolutePath) putIfAbsent(stem, d)
        }
        put(currentDoc.file.nameWithoutExtension.lowercase(Locale.ROOT), currentDoc)
    }
    val byRelativePath: Map<String, IniDocument> = buildMap {
        documents.forEach { put(it.relativePath.lowercase(Locale.ROOT), it) }
        put(currentDoc.relativePath.lowercase(Locale.ROOT), currentDoc)
    }

    fun resolveUnitRef(raw: String): IniDocument? {
        val target = raw.trim().trim('"', '\'').substringBefore(',').trim()
        if (target.isEmpty()) return null
        val noPrefix = target.removePrefix("ROOT:").removePrefix("root:").replace('\\', '/')
        val noExt = noPrefix.removeSuffix(".ini").removeSuffix(".template").lowercase(Locale.ROOT)
        val stem = noExt.substringAfterLast('/')
        return byRelativePath[noExt]
            ?: byRelativePath["$noExt.ini"]
            ?: byStem[stem]
            ?: byPath.values.firstOrNull {
                it.file.nameWithoutExtension.equals(stem, ignoreCase = true)
            }
    }

    fun fileForUnit(raw: String): File? = resolveUnitRef(raw)?.file

    fun hasProjectAsset(raw: String): Boolean {
        val ref = raw.trim().trim('"', '\'')
        if (ref.isEmpty()) return false
        val lower = ref.lowercase(Locale.ROOT)
        if (lower == "auto" || lower == "none" || lower.startsWith("#")) return true
        if (ref.startsWith("CORE:", true) || ref.startsWith("SHARED:", true) || ref.startsWith("SHADOW:", true)) return true
        if (ref.contains("\$") || ref.contains("%")) return true
        val rel = ref.removePrefix("ROOT:").removePrefix("root:").replace('\\', '/')
        val candidates = listOf(
            File(root, rel),
            File(currentFile.parentFile, rel),
            File(root, "units/$rel")
        )
        if (candidates.any { it.isFile }) return true
        // 若引用的是原版/共享目录常见路径，直接认为由内置资源兜底
        if (rel.startsWith("units/", true)) return true
        return false
    }
}

object EngineProjectLoader {
    private val projectMarkers = listOf("mod-info.txt", "mod-info.ini", "mod_info.txt", "mod_info.ini", "mod-info")

    fun findProjectRoot(filePath: String, providedRoot: String): File {
        val provided = providedRoot.trim()
        if (provided.isNotEmpty()) {
            val f = File(provided)
            if (f.isDirectory) return f
        }
        val file = File(filePath)
        var dir: File? = if (file.isDirectory) file else file.parentFile
        var depth = 0
        var fallback: File? = null
        while (dir != null && depth < 5) {
            if (fallback == null) fallback = dir
            if (projectMarkers.any { File(dir, it).isFile }) return dir
            if (File(dir, "units").isDirectory) return dir
            dir = dir.parentFile
            depth++
        }
        return fallback ?: File(".")
    }

    fun load(filePath: String, currentText: String, providedRoot: String): ProjectIndex {
        val currentFile = File(filePath)
        val root = findProjectRoot(filePath, providedRoot)
        val docs = mutableListOf<IniDocument>()
        var readErrors = 0
        try {
            if (root.isDirectory) {
                root.walkTopDown()
                    .maxDepth(5)
                    .onEnter { d -> d == root || !d.name.startsWith(".") }
                    .filter { it.isFile && (it.extension.equals("ini", true) || it.extension.equals("template", true)) }
                    .take(1200)
                    .forEach { f ->
                        if (f.absolutePath == currentFile.absolutePath) return@forEach
                        try {
                            val rel = f.relativeTo(root).path.replace('\\', '/')
                            val text = f.readText()
                            docs.add(IniParser.parse(f, rel, text))
                        } catch (_: Throwable) {
                            readErrors++
                        }
                    }
            }
        } catch (_: Throwable) {
            readErrors++
        }
        val relCurrent = try {
            if (currentFile.absolutePath.startsWith(root.absolutePath)) {
                currentFile.relativeTo(root).path.replace('\\', '/')
            } else currentFile.name
        } catch (_: Throwable) { currentFile.name }
        val currentDoc = IniParser.parse(currentFile, relCurrent, currentText)
        return ProjectIndex(root, currentFile, currentDoc, docs)
    }
}

object BuiltInValidator {
    /**
     * 事件名表，依据 RWX 逆向源码 `UnitEventType.java`（core/.../game/units/UnitEventType.java），
     * 解析入口见 `CustomUnitConfigParser.java` 2977 行 `IniFile.parseEnum(..., UnitEventType.class)`。
     * 源码枚举共 18 项，与下表一一对应（归一化：小写、去下划线）。
     */
    private val eventNames = setOf(
        "created", "completeandactive", "destroyed", "killedanyunit",
        "queuedunitfinished", "queueitemadded", "queueitemcancelled",
        "teleported", "touchtargetsuccess", "newwaypointgivenbyplayer",
        "teamchanged", "transportingnewunit", "transportunloadedorremovedunit",
        "tookdamage", "newmessage", "enteredtransport", "lefttransport", "attachmentremoved"
    )

    /**
     * 移动类型枚举，依据 RWX `UnitMovementType.java`（core/.../game/units/UnitMovementType.java）：
     * NONE / LAND / BUILDING / AIR / WATER / HOVER / OVER_CLIFF / OVER_CLIFF_WATER。
     * ini 解析入口 `CustomUnitConfigParser.java` 1883 行 `UnitMovementType.fromString(...)`（值先转大写）。
     */
    private val movementTypes = setOf(
        "NONE", "LAND", "BUILDING", "AIR", "WATER", "HOVER", "OVER_CLIFF", "OVER_CLIFF_WATER"
    )

    /**
     * 攻击机动行为枚举，依据 RWX `UnitBehaviorType.java`：normal / strafing / moveaway / bomber。
     * ini 键为 `attackMovement`（`CustomUnitConfigParser.java` 2016-2026 行），解析时忽略大小写。
     */
    private val attackMovementTypes = setOf("normal", "strafing", "moveaway", "bomber")

    private val numericRules: Map<String, NumericRule> = mapOf(
        "maxhp" to NumericRule(min = 0.0, exclusiveMin = true, int = false, label = "最大生命值"),
        "radius" to NumericRule(min = 0.0, int = false, label = "碰撞半径"),
        "displayradius" to NumericRule(min = 0.0, int = false, label = "显示半径"),
        "movespeed" to NumericRule(min = 0.0, int = false, label = "移动速度"),
        "maxturnspeed" to NumericRule(min = 0.0, int = false, label = "最大转向速度"),
        "turnacceleration" to NumericRule(min = 0.0, int = false, label = "转向加速度"),
        "moveaccelerationspeed" to NumericRule(min = 0.0, int = false, label = "移动加速度"),
        "movedecelerationspeed" to NumericRule(min = 0.0, int = false, label = "移动减速度"),
        "maxattackrange" to NumericRule(min = 0.0, int = false, label = "最大攻击距离"),
        "shootdelay" to NumericRule(min = 0.0, int = false, label = "射击间隔"),
        "turretsize" to NumericRule(min = 0.0, int = false, label = "炮塔尺寸"),
        "turretturnspeed" to NumericRule(min = 0.0, int = false, label = "炮塔转向速度"),
        "life" to NumericRule(min = 0.0, int = false, label = "存活时间"),
        "speed" to NumericRule(min = 0.0, int = false, label = "速度"),
        "directdamage" to NumericRule(min = 0.0, int = false, label = "直接伤害"),
        "imagescale" to NumericRule(min = 0.0, exclusiveMin = true, int = false, label = "贴图缩放"),
        "turretimagescale" to NumericRule(min = 0.0, exclusiveMin = true, int = false, label = "炮塔贴图缩放"),
        "totalframes" to NumericRule(min = 1.0, int = true, label = "总帧数"),
        "framewidth" to NumericRule(min = 1.0, int = true, label = "帧宽度"),
        "frameheight" to NumericRule(min = 1.0, int = true, label = "帧高度"),
        "animationmovingstart" to NumericRule(min = 0.0, int = true, label = "移动动画起始帧"),
        "animationmovingend" to NumericRule(min = 0.0, int = true, label = "移动动画结束帧"),
        "animationmovingspeed" to NumericRule(min = 0.0, int = false, label = "移动动画速度")
    )

    private val imageKeys = setOf(
        "image", "image_turret", "image_shadow", "image_wreak", "image_banner",
        "image_icon", "image_glow", "image_legs", "image_turret_legs"
    ).map { it.replace("_", "") }.toSet()

    /**
     * 内存变量类型，依据 RWX `VariableScope.getUserType(...)`（core/.../logicBooleans/VariableScope.java 931-948 行）：
     * boolean/bool、unit、number/float、text/string，以及数组形式 number[]/float[]、bool[]/boolean[]、unit[]。
     * 源码不接受 `int`，故不在此表内。
     */
    private val memoryTypes = setOf(
        "number", "boolean", "string", "unit", "bool", "float", "text",
        "number[]", "float[]", "bool[]", "boolean[]", "unit[]", "string[]", "text[]"
    )

    private val unsupportedKeys = linkedMapOf(
        "spawnunit" to "spawnUnit 生成单位",
        "spawnunits" to "spawnUnits 批量生成单位",
        "addwaypoint" to "addWaypoint 添加路径点",
        "setunitmemory" to "setUnitMemory 单位内存写入",
        "updateunitmemory" to "updateUnitMemory 单位内存更新",
        "setunitstats" to "setUnitStats 修改单位属性",
        "teleport" to "teleport 传送",
        "convertto" to "convertTo 单位变形",
        "addglobalresource" to "addGlobalResource 全局资源操作",
        "setglobalresource" to "setGlobalResource 全局资源设置",
        "setteam" to "setTeam 切换阵营",
        "setunittarget" to "setUnitTarget 设置攻击目标",
        "addactioncooldown" to "addActionCooldown 动作冷却",
        "alsotriggeraction" to "alsoTriggerAction 联动触发",
        "fireturretxatground" to "fireTurretXAtGround 指定炮塔对地射击"
    )

    private val mediaKeys = setOf("shoot_sound", "move_sound", "death_sound", "spawn_sound", "shoot_flame")
        .map { it.replace("_", "") }.toSet()

    fun validate(index: ProjectIndex): ValidationReport {
        val start = System.currentTimeMillis()
        val doc = index.currentDoc
        val path = doc.file.absolutePath
        val issues = mutableListOf<ValidationIssue>()
        val unsupported = mutableListOf<ValidationIssue>()

        fun add(sev: IssueSeverity, line: Int, section: String, msg: String, rule: String, targetPath: String = path) {
            issues.add(ValidationIssue(sev, targetPath, line, section, msg, rule))
        }

        issues.addAll(doc.syntaxIssues)

        // 重复节 / 重复键
        val seenSections = mutableMapOf<String, Int>()
        for (s in doc.sections) {
            val firstLine = seenSections[s.name]
            if (firstLine != null) {
                add(IssueSeverity.WARNING, s.line, s.rawName, "重复的节 [${s.rawName}]（第一次出现在第 $firstLine 行），后面的同名节会覆盖前面的值", "duplicate-section")
            } else seenSections[s.name] = s.line
            val seenKeys = mutableMapOf<String, Int>()
            for (p in s.props) {
                val first = seenKeys[p.key]
                if (first != null) {
                    add(IssueSeverity.WARNING, p.line, s.rawName, "节内重复属性 ${p.rawKey}（第一次出现在第 $first 行），后者覆盖前者", "duplicate-key")
                } else seenKeys[p.key] = p.line
            }
        }

        // copyFrom 目标与循环引用检查
        checkCopyFrom(index, doc, issues)
        // 合并继承链，后续检查合并后的必要配置
        val merged = mergeInherited(index, doc, mutableSetOf(), mutableListOf())
        // 模板（dont_load: true）不会作为独立单位被游戏加载，原版模板里可以出现不存在的占位图片名（如 mechs_small top.png）
        val isTemplate = merged["core"]?.get("dontload")?.equals("true", ignoreCase = true) == true ||
            merged["core"]?.get("dont_load")?.equals("true", ignoreCase = true) == true

        val reportedUnsupported = mutableMapOf<String, Int>()
        for (s in doc.sections) {
            for (p in s.props) {
                val key = p.key
                val value = p.value
                val sec = s.rawName

                numericRules[key]?.let { rule ->
                    if (!containsLogicPlaceholder(value)) {
                        val d = parseEngineNumber(value)
                        if (d == null) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule.label}）应为数字，当前为「${value.take(40)}」", "numeric-invalid")
                        } else if (rule.int && d != d.toInt().toDouble()) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule.label}）应为整数，当前为「$value」", "numeric-int")
                        } else if ((rule.exclusiveMin && d <= rule.min) || (!rule.exclusiveMin && d < rule.min)) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule.label}）取值不合理：$value", "numeric-range")
                        }
                    }
                }

                if (key == "autotriggeronevent") {
                    validateEvents(value, p.line, sec, p.rawKey) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                    if (!parenBalanceOk(value)) {
                        add(IssueSeverity.ERROR, p.line, sec, "autoTriggerOnEvent 表达式括号未配对：${value.take(60)}", "logic-paren")
                    }
                }

                if (key == "autotrigger") {
                    if (value.isBlank()) {
                        add(IssueSeverity.WARNING, p.line, sec, "autoTrigger 条件为空", "autotrigger-empty")
                    } else if (!parenBalanceOk(value)) {
                        add(IssueSeverity.ERROR, p.line, sec, "autoTrigger 表达式括号未配对：${value.take(60)}", "logic-paren")
                    }
                }

                if (key == "movementtype" && !isPlaceholderValue(value)) {
                    val mv = value.trim().uppercase(Locale.ROOT)
                    if (mv !in movementTypes) {
                        add(IssueSeverity.WARNING, p.line, sec, "movementType「$value」不在源码枚举内（可选：${movementTypes.joinToString("/")}）", "movement-type-unknown")
                    }
                }

                if (key == "attackmovement" && !isPlaceholderValue(value)) {
                    val av = value.trim().lowercase(Locale.ROOT)
                    if (av !in attackMovementTypes) {
                        add(IssueSeverity.WARNING, p.line, sec, "attackMovement「$value」不在源码枚举内（可选：${attackMovementTypes.joinToString("/")}）", "attack-movement-unknown")
                    }
                }

                if (key.startsWith("@memory")) {
                    // 源码：@memory <名字>: <类型>（VariableScope.getUserType 支持的类型集合见 memoryTypes）
                    val typeToken = value.substringAfter(':', value).trim().substringBefore(' ').lowercase(Locale.ROOT)
                    if (typeToken.isEmpty()) {
                        add(IssueSeverity.WARNING, p.line, sec, "@memory 格式应为「名字: 类型」，当前为「$value」", "memory-format")
                    } else if (typeToken !in memoryTypes) {
                        add(IssueSeverity.WARNING, p.line, sec, "@memory 类型「$typeToken」未识别（常见：number/boolean/string/unit/文本，及对应数组形式）", "memory-type")
                    }
                }

                if (key in imageKeys) {
                    if (!isTemplate && !index.hasProjectAsset(value)) {
                        add(IssueSeverity.WARNING, p.line, sec, "${p.rawKey} 指向的图片未找到：$value（相对项目根/单位目录找不到，CORE:/SHARED: 由内置原版资源兜底）", "image-missing")
                    }
                }

                if (s.name.startsWith("hiddenaction") && key == "isvisible") {
                    add(IssueSeverity.WARNING, p.line, sec, "hiddenAction 节写 isVisible 无效（该节定义上就是隐藏动作，不会显示在面板）", "hidden-isvisible")
                }

                if (key == "addactioncooldownapplytoactions" && value.equals("true", true) &&
                    s.prop("addActionCooldownTime") == null) {
                    add(IssueSeverity.WARNING, p.line, sec, "启用了 addActionCooldownApplyToActions，但当前节没有 addActionCooldownTime", "action-cooldown")
                }
                if (key == "alsotriggeractionrepeat" && s.prop("alsoTriggerAction") == null) {
                    add(IssueSeverity.WARNING, p.line, sec, "设置了 alsoTriggerActionRepeat，但当前节没有 alsoTriggerAction", "also-trigger")
                }

                unsupportedKeys[key]?.let { label ->
                    if (reportedUnsupported[key] == null) {
                        reportedUnsupported[key] = p.line
                        unsupported.add(
                            ValidationIssue(IssueSeverity.UNSUPPORTED, path, p.line, sec, "未模拟：$label（验证器可识别，但内置模拟内核不会执行该行为）", "unsupported-$key")
                        )
                    }
                }
                if (key in mediaKeys) {
                    if (reportedUnsupported["media"] == null) {
                        reportedUnsupported["media"] = p.line
                        unsupported.add(
                            ValidationIssue(IssueSeverity.UNSUPPORTED, path, p.line, sec, "未模拟：音效/火焰特效（$p.rawKey）", "unsupported-media")
                        )
                    }
                }
            }
        }

        // 图形动画参数一致性
        val g = merged["graphics"].orEmpty()
        val totalFrames = g["totalframes"]?.trim()?.toIntOrNull()
        val animStart = g["animationmovingstart"]?.trim()?.toIntOrNull()
        val animEnd = g["animationmovingend"]?.trim()?.toIntOrNull()
        if (totalFrames != null && totalFrames > 0) {
            if (animStart != null && (animStart < 0 || animStart >= totalFrames)) {
                add(IssueSeverity.WARNING, doc.section("graphics")?.prop("animation_moving_start")?.line ?: 1, "graphics", "animation_moving_start=$animStart 超出 total_frames=$totalFrames 范围", "anim-start-range")
            }
            if (animEnd != null && (animEnd < 0 || animEnd >= totalFrames)) {
                add(IssueSeverity.WARNING, doc.section("graphics")?.prop("animation_moving_end")?.line ?: 1, "graphics", "animation_moving_end=$animEnd 超出 total_frames=$totalFrames 范围", "anim-end-range")
            }
            if (animStart != null && animEnd != null && animStart > animEnd) {
                add(IssueSeverity.WARNING, doc.section("graphics")?.prop("animation_moving_start")?.line ?: 1, "graphics", "animation_moving_start=$animStart 大于 animation_moving_end=$animEnd，移动动画区间无效", "anim-range-order")
            }
        }
        // 炮塔投射物引用检查：依据 RWX `TurretConfig.java` 472-492 行，`projectile`/`altProjectile` 按
        // `[projectile_<名字>]` 节名引用；继承自父模板的投射物由 mergeInherited 合并进 merged。
        val projectileNames = merged.keys
            .filter { it.startsWith("projectile_") }
            .map { it.substring("projectile_".length) }
            .toSet()
        for (s in doc.sections) {
            if (!s.name.startsWith("turret_")) continue
            checkTurretProjectileRef(s, "projectile", projectileNames, "turret-projectile-missing") { sev, line, msg, rule -> add(sev, line, s.rawName, msg, rule) }
            checkTurretProjectileRef(s, "altProjectile", projectileNames, "turret-alt-projectile-missing") { sev, line, msg, rule -> add(sev, line, s.rawName, msg, rule) }
        }

        // 有攻击距离但无炮塔/投射物：源码在无炮塔时会补一个默认炮塔（CustomUnitConfigParser.java 2107-2114 行），
        // 故此处仅出 INFO，不作为违规；近战（isMelee）与继承父模板的槽位不在此提示。
        val attackMerged = merged["attack"].orEmpty()
        val attackRange = parseEngineNumber(attackMerged["maxattackrange"])
        val hasTurret = merged.keys.any { it.startsWith("turret_") }
        val hasProjectile = projectileNames.isNotEmpty()
        val isMelee = attackMerged["ismelee"]?.equals("true", ignoreCase = true) == true
        if (attackRange != null && attackRange > 0 && !hasTurret && !hasProjectile && !isMelee) {
            add(
                IssueSeverity.INFO, doc.section("attack")?.prop("maxAttackRange")?.line ?: 1, "attack",
                "单位配置了攻击距离但当前（含继承）未定义炮塔或投射物，可能依赖父模板或默认炮塔", "attack-no-turret"
            )
        }

        val core = merged["core"].orEmpty()
        val c1 = core["copyfrom"]
        if (c1.isNullOrBlank() && doc.copyFromValue().isNullOrBlank()) {
            // 根单位未声明 copyFrom 不一定是错误（例如自定义单位可完整定义）
        }

        val sorted = issues.sortedWith(compareBy<ValidationIssue> { severityRank(it.severity) }.thenBy { it.line })
        return ValidationReport(
            issues = sorted,
            unsupported = unsupported.sortedBy { it.line },
            checkedFiles = index.documents.size + 1,
            durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1)
        )
    }

    private fun severityRank(s: IssueSeverity): Int = when (s) {
        IssueSeverity.ERROR -> 0
        IssueSeverity.WARNING -> 1
        IssueSeverity.UNSUPPORTED -> 2
        IssueSeverity.INFO -> 3
    }

    private fun containsLogicPlaceholder(v: String): Boolean =
        v.contains("\$") || v.contains("%") || v.startsWith("if ") || v.startsWith("(")

    /** 值为占位表达式（$... / %... / 括号表达式）时跳过枚举与数值校验，避免误报。 */
    private fun isPlaceholderValue(v: String): Boolean {
        val t = v.trim()
        return t.isEmpty() || t.startsWith("$") || t.startsWith("%") || t.startsWith("(")
    }

    /** 表达式圆括号配对检查（忽略引号内字符）。 */
    private fun parenBalanceOk(v: String): Boolean {
        var depth = 0
        var quote: Char? = null
        for (c in v) {
            if (quote != null) {
                if (c == quote) quote = null
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth < 0) return false
                }
            }
        }
        return depth == 0
    }

    /** 提取炮塔 projectile/altProjectile 引用的投射物名；占位表达式返回 null。 */
    private fun resolveProjectileRef(raw: String?): String? {
        val v = raw?.trim() ?: return null
        if (v.isEmpty()) return null
        if (v.startsWith("$") || v.startsWith("%") || v.startsWith("(")) return null
        val token = v.substringBefore(',').trim().trim('"', '\'')
        return token.ifEmpty { null }
    }

    /**
     * 校验炮塔对投射物的引用是否存在（依据 `TurretConfig.java` 472-492 行）。
     * 源码特例：当仅有一个名为 "1" 的投射物时，允许写 `projectile: 0`（476 行）。
     */
    private fun checkTurretProjectileRef(
        section: IniSection,
        keyRaw: String,
        projectileNames: Set<String>,
        ruleId: String,
        report: (IssueSeverity, Int, String, String) -> Unit
    ) {
        val prop = section.prop(keyRaw) ?: return
        val token = resolveProjectileRef(prop.value) ?: return
        if (token == "0") return
        if (token.lowercase(Locale.ROOT) !in projectileNames) {
            report(
                IssueSeverity.ERROR, prop.line,
                "炮塔 ${section.rawName} 引用的投射物「$token」未找到对应的 [projectile_$token] 节", ruleId
            )
        }
    }

    private fun validateEvents(
        raw: String,
        line: Int,
        section: String,
        rawKey: String,
        report: (IssueSeverity, String, String) -> Unit
    ) {
        val parts = splitTopLevel(raw, ',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) {
            report(IssueSeverity.WARNING, "$rawKey 为空", "event-empty")
            return
        }
        for (part in parts) {
            val event = normalizeIniKey(part.substringBefore('('))
            if (event.isNotEmpty() && event !in eventNames) {
                report(IssueSeverity.WARNING, "$rawKey 中的事件「$event」不在源码 UnitEventType 枚举内（可能是新版本事件或拼写错误）", "event-unknown")
            }
            if (part.contains('(') && !part.endsWith(")")) {
                report(IssueSeverity.ERROR, "$rawKey 事件参数括号未闭合：$part", "event-paren")
            }
        }
    }

    private fun splitTopLevel(s: String, delimiter: Char): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var depth = 0
        var quote: Char? = null
        for (c in s) {
            if (quote != null) {
                sb.append(c)
                if (c == quote) quote = null
                continue
            }
            when (c) {
                '\'', '"' -> { quote = c; sb.append(c) }
                '(', '[', '{' -> { depth++; sb.append(c) }
                ')', ']', '}' -> { if (depth > 0) depth--; sb.append(c) }
                delimiter -> if (depth == 0) { out.add(sb.toString()); sb.clear() } else sb.append(c)
                else -> sb.append(c)
            }
        }
        out.add(sb.toString())
        return out
    }

    private fun checkCopyFrom(index: ProjectIndex, doc: IniDocument, issues: MutableList<ValidationIssue>) {
        // 1) [core] copyFrom：文件级继承，指向另一个单位/模板文件
        val copyProp = doc.section("core")?.prop("copyFrom")
        val raw = copyProp?.value?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val target = index.resolveUnitRef(raw)
            if (target == null) {
                issues.add(
                    ValidationIssue(
                        IssueSeverity.ERROR, doc.file.absolutePath, copyProp!!.line, "core",
                        "copyFrom 指向的模板/单位「$raw」未在项目中找到（检查文件名、路径或是否缺少原版/其他模组依赖）", "copyfrom-missing"
                    )
                )
            } else {
                // 沿文件级继承链检查循环引用与链中缺失
                val visited = mutableSetOf(doc.file.absolutePath.lowercase(Locale.ROOT), target.file.absolutePath.lowercase(Locale.ROOT))
                var cur: IniDocument? = target
                var guard = 0
                while (cur != null && guard++ < 16) {
                    val nextRaw = cur.copyFromValue()?.trim().orEmpty()
                    if (nextRaw.isEmpty()) break
                    val next = index.resolveUnitRef(nextRaw)
                    if (next == null) {
                        issues.add(
                            ValidationIssue(
                                IssueSeverity.WARNING, cur.file.absolutePath, cur.section("core")?.prop("copyFrom")?.line ?: 1, "core",
                                "继承链中的 copyFrom「$nextRaw」未找到（来自 ${cur.file.name}）", "copyfrom-chain-missing"
                            )
                        )
                        break
                    }
                    if (!visited.add(next.file.absolutePath.lowercase(Locale.ROOT))) {
                        issues.add(
                            ValidationIssue(
                                IssueSeverity.ERROR, cur.file.absolutePath, cur.section("core")?.prop("copyFrom")?.line ?: 1, "core",
                                "copyFrom 继承链存在循环引用（涉及 ${next.file.name}）", "copyfrom-cycle"
                            )
                        )
                        break
                    }
                    cur = next
                }
            }
        }

        // 2) 普通节里的 copyFrom：指向同一个文件内的另一个节，按完整节名或后缀匹配
        //    例如 [leg_2] copyFrom: 1 -> [leg_1]；[turret_cannon2] copyFrom: cannon1 -> [turret_cannon1]
        for (s in doc.sections) {
            if (s.name == "core") continue
            val cp = s.prop("copyFrom") ?: continue
            val target = resolveLocalSection(doc, s, cp.value)
            if (target == null) {
                issues.add(
                    ValidationIssue(
                        IssueSeverity.ERROR, doc.file.absolutePath, cp.line, s.rawName,
                        "节内 copyFrom 指向同文件的节「${cp.value}」未找到（按完整节名或 _后缀 匹配）", "copyfrom-section-missing"
                    )
                )
            } else {
                val seen = mutableSetOf(s.name)
                var cur: IniSection? = target
                var guard = 0
                while (cur != null && guard++ < 16) {
                    if (!seen.add(cur.name)) {
                        issues.add(
                            ValidationIssue(
                                IssueSeverity.ERROR, doc.file.absolutePath, cp.line, s.rawName,
                                "节内 copyFrom 存在循环引用：[${s.rawName}] -> [${cur.rawName}]", "copyfrom-section-cycle"
                            )
                        )
                        break
                    }
                    val next = cur.prop("copyFrom") ?: break
                    cur = resolveLocalSection(doc, cur, next.value)
                }
            }
        }
    }

    /** 节内 copyFrom 解析：同文件内精确节名，或 "xxx_<值>" 后缀匹配（取最后一个匹配节） */
    fun resolveLocalSection(doc: IniDocument, from: IniSection, rawValue: String): IniSection? {
        val v = rawValue.trim().trim('"', '\'').lowercase(Locale.ROOT)
        if (v.isEmpty()) return null
        val candidates = doc.sections.filter { it.name != from.name && (it.name == v || it.name.endsWith("_$v")) }
        return candidates.lastOrNull()
    }

    /** 合并继承链：父级先、子级覆盖，返回 节名小写 -> (属性名小写 -> 值)；同时处理同文件节内 copyFrom */
    fun mergeInherited(
        index: ProjectIndex,
        doc: IniDocument,
        stack: MutableSet<String>,
        errors: MutableList<ValidationIssue>
    ): Map<String, Map<String, String>> {
        val key = doc.file.absolutePath.lowercase(Locale.ROOT)
        if (!stack.add(key)) return emptyMap()
        val parentMerged: Map<String, Map<String, String>> = doc.copyFromValue()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { index.resolveUnitRef(it) }
            ?.takeIf { it.file.absolutePath.lowercase(Locale.ROOT) != key }
            ?.let { mergeInherited(index, it, stack, errors) }
            ?: emptyMap()

        val result = linkedMapOf<String, MutableMap<String, String>>()
        for ((sec, props) in parentMerged) result[sec] = props.toMutableMap()

        val localCache = mutableMapOf<String, MutableMap<String, String>>()
        val visiting = mutableSetOf<String>()
        fun resolveSection(s: IniSection): MutableMap<String, String> {
            localCache[s.name]?.let { return it }
            if (!visiting.add(s.name)) return linkedMapOf()
            val m = linkedMapOf<String, String>()
            // 父文件同名节作为基底
            parentMerged[s.name]?.let { m.putAll(it) }
            // 同文件节内 copyFrom：先继承来源节
            if (s.name != "core") {
                val cp = s.prop("copyFrom")
                if (cp != null) {
                    val src = resolveLocalSection(doc, s, cp.value)
                    if (src != null && src.name != s.name) m.putAll(resolveSection(src))
                }
            }
            for (p in s.props) {
                if (p.key != "copyfrom") m[p.key] = p.value
            }
            visiting.remove(s.name)
            localCache[s.name] = m
            return m
        }
        for (s in doc.sections) {
            result[s.name] = resolveSection(s)
        }
        stack.remove(key)
        return result
    }
}

internal fun parseEngineNumber(raw: String?): Double? {
    val t = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
    if (t.isEmpty()) return null
    if (t.endsWith("s")) {
        val n = t.dropLast(1).trim().toDoubleOrNull() ?: return null
        return n * 60.0 // Rusted Warfare 的 5s / 2.00s 表示秒，统一换算成 tick
    }
    return t.toDoubleOrNull()
}

data class NumericRule(
    val min: Double,
    val exclusiveMin: Boolean = false,
    val int: Boolean = false,
    val label: String
)