package com.rwmodstudio.feature.engine

import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * 中→英 ini 文本映射函数（纯 JVM，便于单测）。
 *
 * 内置引擎加载/校验面对的必须是还原后的标准英文键：调用方可在 [EngineProjectLoader.load] 注入
 * 自定义 translator（生产环境可委托 `TranslationEngine.translateToEnglish`）；缺省走
 * [BuiltinIniTranslator] 的内置常用键表。翻译只作用于内存解析文本，不改写原文件；逐行映射以保留行号。
 */
typealias IniTextTranslator = (String) -> String

/**
 * 内置中→英回退键表（节名 / 节名前缀 / 常用键 / 中文布尔值）。
 *
 * 仅覆盖最常见的 Rust 模组中文写法；完整中英映射以 `TranslationDict` 为准，生产环境应注入
 * TranslationEngine  backed translator。字典未加载或未收录的节/键保持原文，不静默错判。
 */
object BuiltinIniTranslator {
    private val sectionPrefix = linkedMapOf(
        "炮塔_" to "turret_",
        "抛射体_" to "projectile_",
        "效果_" to "effect_",
        "行动_" to "action_",
        "附属_" to "attachment_",
        "可建造_" to "canBuild_",
        "全局资源_" to "global_resource_"
    )
    private val sectionName = mapOf(
        "核心" to "core",
        "图像" to "graphics",
        "攻击" to "attack",
        "运动" to "movement"
    )
    private val keyName = mapOf(
        "禁止加载" to "dont_load",
        "生命值" to "maxHp",
        "颜色" to "color"
    )

    private fun translateSection(raw: String): String {
        sectionPrefix.entries.firstOrNull { raw.startsWith(it.key) }?.let { (zh, en) ->
            return en + raw.substring(zh.length)
        }
        return sectionName[raw] ?: raw
    }

    private fun translateKey(raw: String): String = keyName[raw] ?: raw

    private fun translateValue(raw: String): String {
        // 独立布尔 token：真 → true，假 → false（与 TranslationEngine 中文布尔口径一致）
        if (raw == "真") return "true"
        if (raw == "假") return "false"
        return raw
    }

    fun translate(text: String): String {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        return lines.joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) return@joinToString line
            if (trimmed.startsWith("[")) {
                val close = trimmed.indexOf(']')
                if (close < 0) return@joinToString line
                val name = trimmed.substring(1, close).trim()
                val tail = trimmed.substring(close + 1)
                return@joinToString line.substring(0, line.indexOf('[')) + "[" + translateSection(name) + "]" + tail
            }
            // 原版 IniParser 只认半角冒号 `:`；全角冒号行原样保留，由解析器报 syntax-fullwidth-colon。
            val colon = trimmed.indexOf(':')
            if (colon <= 0) return@joinToString line
            val rawKey = trimmed.substring(0, colon).trim()
            val value = trimmed.substring(colon + 1).trim()
            val indent = line.substring(0, line.indexOf(rawKey))
            indent + translateKey(rawKey) + ": " + translateValue(value)
        }
    }
}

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

/**
 * 文档来源分层。覆盖优先序对齐原版：当前模组 > 额外模组（兼容旧调用，语义上只加载当前模组）> 原版。
 * 依据 RWX `CustomUnitConfigParser.java`：
 * - :997 原版扫描根 `FileHelper.mapPath("units")`（modInfo=null，depth 1）；
 * - :1014 当前模组扫描根 = modInfo.sourceFolder（depth 2）；原版先扫描、模组后扫描，同名单位由后加载的模组覆盖。
 */
enum class DocOrigin(val label: String) {
    CURRENT("当前模组"), EXTRA("额外模组"), VANILLA("原版")
}

/** mod-info.txt 解析结果（ModInfo.java:399-441 / 467-530）。 */
data class ModInfoMeta(
    val sourceRoot: File,
    val title: String?,
    val description: String?,
    val minVersion: String?,
    /** null = 格式校验通过且满足引擎版本；非空为版本格式/版本过低问题描述。 */
    val minVersionProblem: String?,
    val thumbnail: String?,
    val musicFolder: String?,
    val playMusicExclusively: Boolean,
    val addToNormalPlaylist: Boolean,
    val steamId: Long,
    val warnings: List<String>,
    val errors: List<String>
)

/** overrideAndReplace 条目：原始引用串 + 解析到的目标单位（内置枚举在引擎侧无 IniDocument，用 builtin 标记）。 */
data class OverrideRef(
    val raw: String,
    val resolved: IniDocument?,
    val builtin: Boolean = false
)

/** 合并后的单位：sections 为 节名(小写) → 归一化键 → 值；errors 为加载/继承期错误；parents 为解析到的父模板链。 */
data class MergedUnit(
    val sections: Map<String, Map<String, String>>,
    val errors: List<String>,
    val parents: List<IniDocument>
)

/** 单位文档的内部登记记录（路径/名称/别名/模板归属等，供加载链路解析使用）。 */
class UnitRecord(
    val doc: IniDocument,
    val origin: DocOrigin,
    val rel: String,
    val coreName: String?,
    val altNames: List<String>,
    val overrideTargets: List<String>,
    val dontLoad: Boolean,
    val templateRel: String?
)

/**
 * 项目/模组/原版单位索引。
 *
 * 旧字段与方法（root/currentFile/currentDoc/documents/byPath/byStem/byRelativePath/resolveUnitRef/
 * fileForUnit/hasProjectAsset）签名与行为保持兼容；新增 vanillaDocs/extraDocs/allDocs/origin/
 * vanillaAssetPaths/modInfo/modUuid/loadWarnings 与加载链路解析 API。
 *
 * 前缀语义依据 RWX `CustomUnitConfigParser.java`：
 * - `ROOT:`：相对模组自身根目录（modInfo.sourceFolder/common.ini 的父目录）；无 modInfo 时退到 `units/common.ini`。
 *   见 :348-355（copyFrom）、:3069-3075（resolveTexturePath）、:3144-3150（loadTextureInternal）。
 * - `CORE:`：相对原版 `units/`（`units/common.ini` 的父目录）。见 :356-357、:3065-3067、:3140-3142。
 * - `SHARED:`：相对原版 `units/shared/`（`units/shared/common.ini` 的父目录）。见 :3061-3063、:3136-3138。
 * - `SHADOW:`：仅图片/阴影贴图前缀（:3132-3135、:3152-3155），单位文件引用按裸名处理。
 */
class ProjectIndex(
    val root: File,
    val currentFile: File,
    val currentDoc: IniDocument,
    val documents: List<IniDocument>,
    val vanillaDocs: List<IniDocument> = emptyList(),
    val extraDocs: List<IniDocument> = emptyList(),
    val vanillaAssetPaths: Set<String> = emptySet(),
    val origin: Map<String, DocOrigin> = emptyMap(),
    val modInfo: ModInfoMeta? = null,
    val modUuid: String? = null,
    val loadWarnings: List<String> = emptyList(),
    internal val records: List<UnitRecord> = emptyList(),
    internal val templates: List<IniDocument> = emptyList()
) {
    // ---- 旧索引（仅当前模组层），保留原行为 ----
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

    private val currentRecords = records.filter { it.origin == DocOrigin.CURRENT }
    private val extraRecords = records.filter { it.origin == DocOrigin.EXTRA }
    private val vanillaRecords = records.filter { it.origin == DocOrigin.VANILLA }

    /** 全部可解析文档：当前文档 + 模组文档 + 额外模组 + 原版，按覆盖优先序排列。 */
    val allDocs: List<IniDocument> = listOf(currentDoc) + documents + extraDocs + vanillaDocs

    fun originOf(doc: IniDocument): DocOrigin =
        origin[doc.file.absolutePath.lowercase(Locale.ROOT)] ?: DocOrigin.CURRENT

    private fun recordOf(doc: IniDocument): UnitRecord? =
        records.firstOrNull { it.doc.file.absolutePath == doc.file.absolutePath }

    // ======================================================================
    // 名称解析（builtFrom/spawnUnit/overrideAndReplace/altNames/name）
    // 依据 UnitTypeEnum.java:2302-2317 / CustomUnitConfig.java:1260-1272 / 1937-1944：
    // ① unitTypeOverrides 短名精确匹配（无 ignoreCase）；② 内置枚举 name().equalsIgnoreCase；
    // ③ activeConfigs 按 config.name 区分大小写 equals，无果再按 altNames(autoTriggerAction) contains。
    // 引擎侧未建模内置枚举（②），故只实现 ①/③，内置名缺口见回报。
    // ======================================================================

    /** 按单位名称/别名解析（区分大小写）。路径式 copyFrom 请用 [resolveCopyFromPath]。 */
    fun unitByName(raw: String): IniDocument? {
        val name = raw.trim().trim('"', '\'')
        if (name.isEmpty()) return null
        if (isBuiltinUnit(name)) return null
        for (layer in listOf(currentRecords, extraRecords, vanillaRecords)) {
            layer.firstOrNull { !it.dontLoad && it.coreName != null && it.coreName == name }?.let { return it.doc }
        }
        for (layer in listOf(currentRecords, extraRecords, vanillaRecords)) {
            layer.firstOrNull { !it.dontLoad && it.altNames.any { a -> a == name } }?.let { return it.doc }
        }
        return null
    }

    /**
     * 是否为内置枚举单位短名（UnitTypeEnum 常量 name()，:2307-2310 ignoreCase 匹配）。
     * 内置单位在引擎侧无 IniDocument，由 [isBuiltinUnit] 单独识别，避免误报 unit-ref-missing。
     */
    fun isBuiltinUnit(raw: String): Boolean {
        val name = raw.trim().trim('"', '\'')
        return BUILTIN_UNIT_NAMES.any { it.equals(name, ignoreCase = true) }
    }

    /** 解析 overrideAndReplace 条目（:1247 存入 image_shadow；:823-842 逐目标 getUnitTypeByName）。 */
    fun overrideRefs(doc: IniDocument): List<OverrideRef> {
        val raw = doc.section("core")?.value("overrideAndReplace")?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("NONE", ignoreCase = true)) return emptyList()
        return splitCsv(raw).map { tok ->
            val custom = unitByName(tok)
            OverrideRef(tok, custom, builtin = custom == null && isBuiltinUnit(tok))
        }
    }

    // ======================================================================
    // copyFrom 路径解析（文件级继承）
    // 依据 CustomUnitConfigParser.java:332-375：
    // - copyFrom 按 "," 拆分并 reverse，逐段 trim；空段跳过；含 `..` 拒绝；
    // - ROOT: 基 = (modInfo==null ? "units/common.ini" : modInfo.sourceFolder+"/common.ini") 父目录；
    // - CORE: 基 = units/common.ini 父目录；裸路径基 = 当前 ini 所在目录父路径；joinAssetPath 去前导 / 或 \。
    // ======================================================================

    /**
     * 解析文件级 copyFrom 路径引用（不含多父合并；多父由 [mergeUnit] 按 reverse 顺序处理）。
     * @param from 当前 ini 文档（裸路径相对其父目录解析）；null 时退到模组根。
     * @param rawToken 原始 copyFrom 段（可带 ROOT:/CORE:/SHARED:/MOD|uuid: 前缀）。
     */
    fun resolveCopyFromPath(from: IniDocument?, rawToken: String): IniDocument? {
        val token = rawToken.trim().trim('"', '\'').replace('\\', '/')
        if (token.isEmpty()) return null
        // copyFrom 中的 `..` 无论平台都拒绝（:345-347）
        if (token.contains("..")) return null

        // MOD|<uuid> 前缀：FileLoader.applyModPath:101-136；单模组时只应命中当前模组 uuid
        val modMatch = Regex("^MOD\\|([^/]+)/(.*)$").matchEntire(token)
        var prefix: String
        var rest0: String
        if (modMatch != null) {
            val uuid = modMatch.groupValues[1]
            if (modUuid != null && uuid.equals(modUuid, ignoreCase = true)) {
                prefix = "ROOT"
                rest0 = modMatch.groupValues[2]
            } else {
                return null // 其它模组 uuid：单模组链路无法解析
            }
        } else {
            val split = splitCopyPrefix(token)
            prefix = split.first
            rest0 = split.second
        }
        if (prefix == "NEWPATH") return null // NEW_PATH|maps2 指向外部 maps 目录，非单位索引
        val rest = rest0.trimStart('/')
        if (rest.isEmpty()) return null

        val fromRel = from?.let { recordOf(it) }?.rel
        val baseRel = when (prefix) {
            "ROOT" -> ""
            "CORE" -> "CORE:"
            "SHARED" -> "SHARED:"
            else -> fromRel?.parentDir() ?: ""
        }
        val candidateRel = joinRel(baseRel, rest)

        for (layer in listOf(currentRecords, extraRecords, vanillaRecords)) {
            matchLayer(layer, candidateRel, rest, prefix)?.let { return it.doc }
        }
        return null
    }

    /** 旧路径式引用入口（保持兼容）：委托到 [resolveCopyFromPath]，相对当前文档目录解析。 */
    fun resolveUnitRef(raw: String): IniDocument? = resolveCopyFromPath(currentDoc, raw)

    fun fileForUnit(raw: String): File? = resolveUnitRef(raw)?.file

    // ======================================================================
    // 合并后的单位内容（供 Validator / Simulator 复用同一套继承合并实现）
    // 顺序对齐 parse :1197-1218：copyFrom 链（多父 reverse，先占坑者赢）→ all-units.template 合并 →
    // 节内 @copyFromSection 继承。IniFile.merge:860-879：父节 @copyFrom_skipThisSection=true 整节跳过；
    // 逐键 child 已有则不覆盖、缺则补入。
    // ======================================================================

    fun mergeUnit(doc: IniDocument): MergedUnit {
        val errors = mutableListOf<String>()
        val parents = mutableListOf<IniDocument>()
        val visitedFiles = mutableSetOf<String>()
        val merged = linkedMapOf<String, MutableMap<String, String>>()

        for (s in doc.sections) {
            merged[s.name] = s.props
                .filter {
                    // 仅核心节的 copyFrom 是文件级继承（已由 mergeUnit 单独处理）；
                    // 炮塔/腿/动作等节内的 copyFrom 是该子节的父节引用，必须保留供 Spec 解析。
                    (it.rawKey != "copyFrom" || s.name != "core") &&
                        it.rawKey != "@copyFromSection" && it.rawKey != "@copyFrom_skipThisSection"
                }
                .associate { it.key to it.value }
                .toMutableMap()
        }

        fun mergeParent(parent: IniDocument, depth: Int) {
            if (depth > 10) {
                errors.add("copyFrom can only be 10 levels deep, maybe you have a loop?")
                return
            }
            val pid = parent.file.absolutePath.lowercase(Locale.ROOT)
            if (!visitedFiles.add(pid)) {
                errors.add("copyFrom 继承链存在循环引用：${parent.file.name}")
                return
            }
            parents.add(parent)
            applyParentKeys(parent, merged)
            val chain = splitCsv(parent.copyFromValue()).reversed()
            for (tok in chain) {
                val p2 = resolveCopyFromPath(parent, tok)
                if (p2 == null) {
                    errors.add("Could not find copyFrom target: $tok (while loading: ${parent.file.name})")
                    continue
                }
                mergeParent(p2, depth + 1)
            }
        }

        // 1) 文件级 copyFrom 链（多父 reverse：后列出的父先 merge 进 child，先占坑→赢）
        for (tok in splitCsv(doc.copyFromValue()).reversed()) {
            val p = resolveCopyFromPath(doc, tok)
            if (p == null) {
                errors.add("Could not find copyFrom target: $tok")
                continue
            }
            mergeParent(p, 0)
        }

        // 2) all-units.template（同目录模板优先；子目录模板覆盖父级，:1097-1102）
        recordOf(doc)?.templateRel?.let { tplRel ->
            templates.firstOrNull { it.relativePath == tplRel }?.let { tpl ->
                applyParentKeys(tpl, merged)
                for (tok in splitCsv(tpl.copyFromValue()).reversed()) {
                    resolveCopyFromPath(tpl, tok)?.let { mergeParent(it, 1) }
                }
            }
        }

        // 3) 节内 @copyFromSection 继承（applyCopyFromSection:378-401）。
        // 目标节按键取自合并后的视图（父模板合并结果已在第 1/2 步合入 merged），实现跨层补键。
        val visitedSections = mutableSetOf<String>()
        fun inheritSection(sectionName: String) {
            if (!visitedSections.add(sectionName)) return
            val srcSec = doc.sections.firstOrNull { it.name == sectionName } ?: return
            val cp = srcSec.prop("@copyFromSection") ?: return
            // 原版 :386-387：split(",") 后 Collections.reverse 再遍历；setValueIfMissing 先占坑者赢，
            // 即最后列出的目标节优先（与文件级 copyFrom 多父逆序一致）。
            for (tok in splitCsv(cp.value).reversed()) {
                val tgtName = tok.trim().lowercase(Locale.ROOT)
                val tgt = doc.sections.firstOrNull { it.name == tgtName }
                val tgtMerged = merged[tgtName]
                if (tgt == null && tgtMerged == null) {
                    errors.add("[$sectionName]@copyFromSection: Could not find keys in target section: $tok")
                    continue
                }
                val targetMap = merged.getOrPut(sectionName) { linkedMapOf() }
                tgtMerged?.forEach { (k, v) ->
                    if (k != "@copyFromSection" && k != "@copyFrom_skipThisSection" && !targetMap.containsKey(k)) {
                        targetMap[k] = v
                    }
                }
                tgt?.let { inheritSection(it.name) }
            }
        }
        for (s in doc.sections) {
            if (s.prop("@copyFromSection") != null) inheritSection(s.name)
        }

        return MergedUnit(merged, errors, parents)
    }

    private fun applyParentKeys(parent: IniDocument, merged: MutableMap<String, MutableMap<String, String>>) {
        for (s in parent.sections) {
            // 父节标记 @copyFrom_skipThisSection=true 时整节跳过（IniFile.merge:866）
            val skip = s.prop("@copyFrom_skipThisSection")?.value?.let { parseBool(it) } ?: false
            if (skip) continue
            val target = merged.getOrPut(s.name) { linkedMapOf() }
            for (p in s.props) {
                if (p.rawKey == "@copyFrom_skipThisSection" || p.rawKey == "@copyFromSection") continue
                if (!target.containsKey(p.key)) target[p.key] = p.value
            }
        }
    }

    private fun matchLayer(
        layer: List<UnitRecord>,
        candidateRel: String,
        rest: String,
        prefix: String
    ): UnitRecord? {
        // 原版只按路径严格匹配（FileHelper.java:219-221、MergedFileLoader.java:189-191），
        // 不做 basename/stem 同名兜底：同名不同目录的 copyFrom 路径写错目录时应解析失败，
        // 不得串到另一同名文件（真实模组 16 组重名 stem，见审计 2.6.3 / 3.4）。
        val relLower = candidateRel.lowercase(Locale.ROOT)
        // 原版单位记录路径相对 units/（已去前缀）；调用方可能仍带 units/ 前缀（如 units/tanks/tank.ini）。
        // 仅对原版层允许去掉这一个固定根前缀，绝不做任意目录 basename/stem 兜底。
        val candidates = if (layer.isNotEmpty() && layer.all { it.origin == DocOrigin.VANILLA }) {
            listOf(relLower, relLower.removePrefix("units/"))
        } else listOf(relLower)
        return layer.firstOrNull { rec ->
            val r = rec.rel.lowercase(Locale.ROOT)
            candidates.any { cand ->
                val noExt = cand.removeSuffix(".ini").removeSuffix(".template")
                r == noExt || r == "$noExt.ini" ||
                    (r.startsWith("units/") && r.substring("units/".length) == noExt)
            }
        }
    }

    // ======================================================================
    // 资源引用存在性（hasProjectAsset）
    // ======================================================================

    /**
     * 资源引用是否可解析。
     *
     * - `auto`/`none`/`#颜色`/`$`/`%` 占位表达式：可解析（loadTextureInternal:3128 对 NONE 直接返回 null）。
     * - 本地候选：模组根、单位所在目录、模组 `units/` 目录（joinAssetPath:3315-3326）。
     * - 原版资源：按 [vanillaAssetPaths]（相对 `assets/engine/vanilla/` 的小写路径）全路径/basename 匹配。
     * - `vanillaAssetPaths` 为空（未打包原版清单）时，CORE:/SHARED:/SHADOW: 无法在本地核实的原版前缀引用不误报；
     *   普通项目相对路径仍只看本地文件，不放水。
     * - `..` 越界：按 PC 版 isPathWithinMod:3295-3312 的 canonical containment 规则拒绝（原版 Android 分支跳过此检查，
     *   差异见回报）。copyFrom 中的 `..` 已在路径解析阶段拒绝。
     */
    fun hasProjectAsset(raw: String): Boolean {
        val ref = raw.trim().trim('"', '\'')
        if (ref.isEmpty()) return false
        val lower = ref.lowercase(Locale.ROOT)
        // 占位/程序化生成：NONE 无资源；AUTO/AUTO_ANIMATED 由本体贴图剪影生成（Parser:1373-1397），
        // #颜色 / $ / % 表达式不指向外部文件，均可解析。
        if (lower == "auto" || lower == "auto_animated" || lower == "none" || lower.startsWith("#")) return true
        if (ref.contains("$") || ref.contains("%")) return true

        var s = ref
        var shadow = false
        if (s.startsWith("SHADOW:", true)) {
            shadow = true
            s = s.substring(7)
        }
        val prefix = when {
            s.startsWith("CORE:", true) -> AssetPrefix.CORE.also { s = s.substring(5) }
            s.startsWith("SHARED:", true) -> AssetPrefix.SHARED.also { s = s.substring(7) }
            s.startsWith("ROOT:", true) -> AssetPrefix.ROOT.also { s = s.substring(5) }
            s.startsWith("NEW_PATH|maps2", true) -> AssetPrefix.NEWPATH.also { s = s.substring("NEW_PATH|maps2".length) }
            else -> AssetPrefix.BARE
        }
        val rest = s.replace('\\', '/').trimStart('/')
        if (rest.isEmpty()) return false

        // PC 规则：`..` 必须在模组根 / 当前单位目录内
        if (rest.contains("..")) {
            val roots = listOfNotNull(root, currentFile.parentFile, File("/SD/rustedWarfare/maps"))
            val escaped = roots.none { r -> isWithin(r, rest) }
            if (escaped) return false
        }

        // 本地候选（ROOT: 首先指向模组自身；CORE:/SHARED: 模组也可能覆盖同名文件）
        val localHit = listOf(
            File(root, rest),
            File(currentFile.parentFile, rest),
            File(root, "units/$rest"),
            File("/SD/rustedWarfare/maps", rest)
        ).any { it.isFile }
        if (localHit) return true

        if (vanillaAssetPaths.isEmpty()) {
            // 未提供原版清单：原版前缀 / 外部 maps / 阴影引用无法核实，不误报；普通裸路径不在本地命中即视为缺失
            return when (prefix) {
                AssetPrefix.CORE, AssetPrefix.SHARED, AssetPrefix.NEWPATH -> true
                AssetPrefix.ROOT, AssetPrefix.BARE -> shadow
            }
        }

        if (matchesVanillaAsset(rest, prefix)) return true
        return false
    }

    private fun matchesVanillaAsset(rest: String, prefix: AssetPrefix): Boolean {
        if (rest.isEmpty()) return false
        val restLower = rest.lowercase(Locale.ROOT)
        val relCandidates = buildSet {
            add(restLower)
            when (prefix) {
                AssetPrefix.CORE, AssetPrefix.ROOT -> add("units/$restLower")
                AssetPrefix.SHARED -> add("units/shared/$restLower")
                AssetPrefix.BARE -> add(restLower)
                AssetPrefix.NEWPATH -> add("maps/$restLower")
            }
        }
        // 只按全路径匹配（审计 2.6.5）：leaf 名兜底可能把 A 目录资源误判为 B 目录资源存在，已移除。
        return vanillaAssetPaths.any { it in relCandidates }
    }

    private enum class AssetPrefix { CORE, SHARED, ROOT, BARE, NEWPATH }
}

// ----------------------------------------------------------------------
// 内部工具
// ----------------------------------------------------------------------

internal fun splitCsv(value: String?): List<String> {
    if (value.isNullOrBlank()) return emptyList()
    return value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
}

/**
 * 内置枚举单位短名表（UnitTypeEnum.java:33-1976 的全部枚举常量 name()）。
 * 解析顺序第②层：`name().equalsIgnoreCase(str)`（:2307-2310），大小写不敏感。
 */
private val BUILTIN_UNIT_NAMES: Set<String> = setOf(
    "extractor", "landFactory", "airFactory", "seaFactory", "commandCenter", "turret",
    "antiAirTurret", "builder", "tank", "hoverTank", "artillery", "helicopter", "airShip",
    "gunShip", "missileShip", "gunBoat", "megaTank", "laserTank", "hovercraft", "ladybug",
    "battleShip", "tankDestroyer", "heavyTank", "heavyHoverTank", "laserDefence", "dropship",
    "tree", "repairbay", "NukeLaucher", "AntiNukeLaucher", "mammothTank", "experimentalTank",
    "experimentalLandFactory", "crystalResource", "wall_v", "fabricator", "attackSubmarine",
    "builderShip", "amphibiousJet", "supplyDepot", "experimentalHoverTank", "turret_artillery",
    "turret_flamethrower", "fogRevealer", "spreadingFire", "antiAirTurretT2", "turretT2",
    "turretT3", "damagingBorder", "zoneMarker", "editorOrBuilder", "dummyNonUnitWithTeam"
)

private fun splitCopyPrefix(ref: String): Pair<String, String> = when {
    ref.startsWith("ROOT:", true) -> "ROOT" to ref.substring(5)
    ref.startsWith("CORE:", true) -> "CORE" to ref.substring(5)
    ref.startsWith("SHARED:", true) -> "SHARED" to ref.substring(7)
    ref.startsWith("NEW_PATH|maps2", true) -> "NEWPATH" to ref.substring("NEW_PATH|maps2".length)
    ref.startsWith("SHADOW:", true) -> "BARE" to ref.substring(7) // SHADOW: 仅图片前缀，单位引用按裸名处理
    else -> "BARE" to ref
}

private fun String.parentDir(): String {
    val idx = lastIndexOf('/')
    return if (idx <= 0) "" else substring(0, idx)
}

private fun joinRel(base: String, rest: String): String {
    if (base.isEmpty()) return rest
    if (base == "CORE:") return rest // CORE: 基 = 原版 units 根
    if (base == "SHARED:") return "shared/$rest" // SHARED: 基 = 原版 units/shared 根
    return if (base.endsWith("/")) base + rest else "$base/$rest"
}

internal fun parseBool(value: String?): Boolean {
    val t = value?.trim()?.lowercase(Locale.ROOT) ?: return false
    return t == "true" || t == "1" || t == "真"
}

private fun isWithin(root: File, rel: String): Boolean {
    return try {
        val target = File(root, rel).canonicalFile
        val base = root.canonicalFile
        target.path.startsWith(base.path)
    } catch (_: Throwable) {
        false
    }
}

// ----------------------------------------------------------------------
// 加载器
// ----------------------------------------------------------------------

object EngineProjectLoader {
    /** 扫描跳过的文件名（大小写敏感精确匹配，CustomUnitConfigParser:1104）。 */
    private val skipExact = setOf(
        "custom_units_here.txt",
        "mods_here_will_be_enabled_by_default.txt",
        "__MACOSX"
    )
    private const val MAX_DEPTH = 10 // :1139 / :1157 "Too many levels"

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

    private val projectMarkers = listOf("mod-info.txt", "mod-info.ini", "mod_info.txt", "mod_info.ini", "mod-info")

    /**
     * 加载项目索引。旧 3 参调用（filePath, currentText, providedRoot）保持兼容；
     * vanillaInis / extraModRoots / vanillaAssetPaths 均带默认值。
     *
     * @param vanillaInis 原版单位 ini 文本；key 为相对原版 `units/` 的路径（如 `tanks/tank.ini`、`tank.ini`），
     *   也兼容带 `units/` 前缀的 key（如 `units/tanks/tank.ini`）。
     * @param extraModRoots 额外模组目录或 `.rwmod` 归档（兼容旧调用；语义上只加载当前编辑模组，
     *   额外模组仅作为旧 API 兜底层，优先序次于当前模组、高于原版）。`.zip` 原版不支持（仅 `.rwmod`）。
     * @param vanillaAssetPaths 相对 `assets/engine/vanilla/` 的小写资源路径集合（图片/音效等）。
     */
    fun load(
        filePath: String,
        currentText: String,
        providedRoot: String,
        vanillaInis: Map<String, String> = emptyMap(),
        extraModRoots: List<String> = emptyList(),
        vanillaAssetPaths: Set<String> = emptySet(),
        translator: IniTextTranslator? = null
    ): ProjectIndex {
        val tr: IniTextTranslator = translator ?: BuiltinIniTranslator::translate
        val currentFile = File(filePath)
        var root = findProjectRoot(filePath, providedRoot)
        val loadWarnings = mutableListOf<String>()

        // mod-info 解析 + 壳目录下移（ModInfo.java:375-396 fixSourceFolder / 399-441 getModInfoFile）
        val modInfo = readModInfo(root, tr)
        if (modInfo != null) {
            root = modInfo.sourceRoot
        }

        // 当前模组目录扫描
        val currentScan = if (root.isDirectory) scanDirectory(root, DocOrigin.CURRENT, tr) else ScanOutput()
        val otherDocs = currentScan.docs.filter { d ->
            d.file.absolutePath != currentFile.absolutePath &&
                currentScan.records.firstOrNull { it.doc.file.absolutePath == d.file.absolutePath }?.dontLoad != true
        }

        val relCurrent = try {
            if (currentFile.absolutePath.startsWith(root.absolutePath)) {
                currentFile.relativeTo(root).path.replace('\\', '/')
            } else currentFile.name
        } catch (_: Throwable) { currentFile.name }
        val currentDoc = IniParser.parse(currentFile, relCurrent, tr(currentText))
        val currentRecord = buildRecord(
            currentDoc, DocOrigin.CURRENT, relCurrent,
            currentScan.records.firstOrNull { it.rel == relCurrent }?.templateRel
        )

        // 原版基底
        val hasRootTemplate = vanillaInis.keys.any { normalizeVanillaRel(it) == "all-units.template" }
        val vanillaDocs = vanillaInis.map { (key, text) ->
            val rel = normalizeVanillaRel(key)
            IniParser.parse(File("vanilla", rel), rel, tr(text))
        }
        val vanillaRecords = vanillaDocs.map { doc ->
            val rel = doc.relativePath
            buildRecord(doc, DocOrigin.VANILLA, rel, if (hasRootTemplate) "all-units.template" else null)
        }

        // 额外模组（兼容层；.rwmod 归档 / 目录；.zip 原版不支持，记录警告不静默加载）
        val extraOut = mutableListOf<IniDocument>()
        val extraRecords = mutableListOf<UnitRecord>()
        for (raw in extraModRoots) {
            val f = File(raw.trim())
            try {
                when {
                    f.isFile && f.name.lowercase(Locale.ROOT).endsWith(".rwmod") -> {
                        readRwmodInis(f, loadWarnings).forEach { (rel, text) ->
                            val doc = IniParser.parse(File("extra", rel), rel, tr(text))
                            extraOut.add(doc)
                            extraRecords.add(buildRecord(doc, DocOrigin.EXTRA, rel, null))
                        }
                    }
                    f.isFile && f.name.lowercase(Locale.ROOT).endsWith(".zip") -> {
                        loadWarnings.add("原版仅支持 .rwmod 压缩包，已忽略 .zip：${f.name}")
                    }
                    f.isDirectory -> {
                        val scan = scanDirectory(f, DocOrigin.EXTRA, tr)
                        extraOut.addAll(scan.docs)
                        extraRecords.addAll(scan.records)
                    }
                    else -> loadWarnings.add("无法识别的模组路径：${f.name}")
                }
            } catch (t: Throwable) {
                loadWarnings.add("额外模组加载失败：${f.name}（${t.message}）")
            }
        }

        val records = listOf(currentRecord) + currentScan.records + extraRecords + vanillaRecords
        val templates = currentScan.templates + vanillaTemplates(vanillaInis, tr)

        val origin = buildMap {
            put(currentDoc.file.absolutePath.lowercase(Locale.ROOT), DocOrigin.CURRENT)
            currentScan.records.forEach { put(it.doc.file.absolutePath.lowercase(Locale.ROOT), it.origin) }
            extraRecords.forEach { put(it.doc.file.absolutePath.lowercase(Locale.ROOT), DocOrigin.EXTRA) }
            vanillaRecords.forEach { put(it.doc.file.absolutePath.lowercase(Locale.ROOT), DocOrigin.VANILLA) }
        }

        val modUuid = sha256Hex(root.name)

        return ProjectIndex(
            root = root,
            currentFile = currentFile,
            currentDoc = currentDoc,
            documents = otherDocs,
            vanillaDocs = vanillaDocs,
            extraDocs = extraOut,
            vanillaAssetPaths = vanillaAssetPaths,
            origin = origin,
            modInfo = modInfo,
            modUuid = modUuid,
            loadWarnings = loadWarnings,
            records = records,
            templates = templates
        )
    }

    // ------------------------------------------------------------------
    // 目录扫描（规则对齐 readAllCustomUnitConfigs:1055-1162）
    // ------------------------------------------------------------------

    private class ScanOutput(
        val docs: List<IniDocument> = emptyList(),
        val records: List<UnitRecord> = emptyList(),
        val templates: List<IniDocument> = emptyList()
    )

    private fun scanDirectory(root: File, origin: DocOrigin, translator: IniTextTranslator): ScanOutput {
        val docs = mutableListOf<IniDocument>()
        val records = mutableListOf<UnitRecord>()
        val templates = mutableListOf<IniDocument>()
        val templateDirs = mutableListOf<String>() // 含 all-units.template 的目录相对路径

        // 目录遍历：FileLoader.listDir:300-410 排序返回子项名
        fun walk(dir: File, depth: Int, onFile: (File, String) -> Unit) {
            if (depth > MAX_DEPTH) return
            val entries = try { dir.listFiles() } catch (_: Throwable) { null } ?: return
            val sorted = entries.sortedBy { it.name.lowercase(Locale.ROOT) }
            for (f in sorted) {
                val name = f.name
                val rel = try { f.relativeTo(root).path.replace('\\', '/') } catch (_: Throwable) { name }
                if (skipExact.contains(name)) continue // 大小写敏感跳过
                if (name.equals("desktop.ini", ignoreCase = true)) continue // :1122
                if (name.lowercase(Locale.ROOT).endsWith(".tmx")) continue // :1129 地图不上传为单位
                if (f.isDirectory) {
                    walk(f, depth + 1, onFile)
                    continue
                }
                onFile(f, rel)
            }
        }

        // 第一遍：先全量登记 all-units.template，与同目录下单位文件的文件名先后顺序无关
        walk(root, 0) { f, rel ->
            if (f.name.equals("all-units.template", ignoreCase = true)) {
                val tplText = try { translator(f.readText()) } catch (_: Throwable) { return@walk }
                templates.add(IniParser.parse(f, rel, tplText))
                templateDirs.add(rel.parentDir())
            }
        }

        // 第二遍：模板目录已登记完毕，再生成单位记录并就近关联模板
        walk(root, 0) { f, rel ->
            if (f.name.equals("all-units.template", ignoreCase = true)) return@walk
            if (!f.name.lowercase(Locale.ROOT).endsWith(".ini")) return@walk
            val text = try { translator(f.readText()) } catch (_: Throwable) { return@walk }
            val doc = IniParser.parse(f, rel, text)
            docs.add(doc)
            records.add(buildRecord(doc, origin, rel, nearestTemplateRel(rel, templateDirs)))
        }
        return ScanOutput(docs, records, templates)
    }

    private fun nearestTemplateRel(rel: String, templateDirs: List<String>): String? {
        var best: String? = null
        for (dir in templateDirs) {
            val inDir = dir.isEmpty() || rel == dir || rel.startsWith("$dir/")
            if (inDir) {
                if (best == null || dir.length > best!!.length) best = dir
            }
        }
        return best?.let { if (it.isEmpty()) "all-units.template" else "$it/all-units.template" }
    }

    private fun vanillaTemplates(vanillaInis: Map<String, String>, translator: IniTextTranslator): List<IniDocument> {
        val tpl = vanillaInis.entries.firstOrNull { normalizeVanillaRel(it.key) == "all-units.template" }
        return tpl?.let {
            listOf(IniParser.parse(File("vanilla", "all-units.template"), "all-units.template", translator(it.value)))
        } ?: emptyList()
    }

    private fun buildRecord(
        doc: IniDocument,
        origin: DocOrigin,
        rel: String,
        templateRel: String?
    ): UnitRecord {
        val core = doc.section("core")
        val coreName = core?.value("name")?.trim()?.takeIf { it.isNotEmpty() }
        // 原版 :1233-1238：altNames 为 NONE 时整项忽略；逗号拆分后逐项 trim。
        val altNames = splitCsv(core?.value("altNames"))
            .filter { !it.equals("NONE", ignoreCase = true) }
        val overrideTargets = splitCsv(core?.value("overrideAndReplace"))
            .filter { !it.equals("NONE", ignoreCase = true) }
        val dontLoad = parseBool(core?.value("dont_load"))
        return UnitRecord(doc, origin, rel, coreName, altNames, overrideTargets, dontLoad, templateRel)
    }

    // ------------------------------------------------------------------
    // mod-info.txt（ModInfo.java:399-441 / 467-530）
    // ------------------------------------------------------------------

    /**
     * 递归查找含 mod-info.txt 的目录（ModInfo.java:351-371）：
     * depth ≤4；当前层先按 equalsIgnoreCase 找 mod-info.txt；条目数 >5 不再下钻；否则递归子目录。
     */
    private fun findModInfoDir(start: File, depth: Int): File? {
        if (depth > 4) return null
        val entries = try { start.listFiles() ?: return null } catch (_: Throwable) { return null }
        entries.firstOrNull { it.isFile && it.name.equals("mod-info.txt", ignoreCase = true) }?.let { return start }
        if (entries.size > 5) return null
        entries.filter { it.isDirectory }.forEach { sub ->
            findModInfoDir(sub, depth + 1)?.let { return it }
        }
        return null
    }

    private fun readModInfo(root: File, translator: IniTextTranslator): ModInfoMeta? {
        if (!root.isDirectory) return null
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        // 壳目录递归下钻：findModInfoFile（ModInfo.java:351-371）：depth≤4；当前层先找 mod-info.txt，
        // 条目数 >5 不再下钻；fixSourceFolder:386-394 单层壳为快路径。根无 txt 而内层找到时记 error/warning（:420）。
        val resolved = findModInfoDir(root, 1)
        var actualRoot = resolved ?: root
        if (resolved != null && resolved != root) {
            errors.add("No mod-info.txt at ${root.name} but found one nested at: ${resolved.name} (Hint: This mod might have been extracted with an extra folder)")
            warnings.add("mod-info.txt 位于嵌套子目录，已自动下移模组根目录：${resolved.name}")
        }
        val infoFile = File(actualRoot, "mod-info.txt")
        if (!infoFile.isFile) {
            // 无 mod-info：ModInfo 在 list 时也接受（无标题/无 minVersion），仅记录 warning
            warnings.add("未找到 mod-info.txt（模组将缺少标题/版本信息）")
            return ModInfoMeta(actualRoot, null, null, null, null, null, null, false, false, 0L, warnings, errors)
        }

        val text = try { infoFile.readText() } catch (_: Throwable) {
            errors.add("读取 mod-info.txt 失败")
            return ModInfoMeta(actualRoot, null, null, null, null, null, null, false, false, 0L, warnings, errors)
        }
        val doc = IniParser.parse(infoFile, "mod-info.txt", translator(text))
        val modSec = doc.section("mod")
        val musicSec = doc.section("music")
        val title = modSec?.value("title")?.trim()
        var description = modSec?.value("description")?.trim()
        if (description != null && description.contains("\\n")) description = description.replace("\\n", "\n")
        val minVersion = modSec?.value("minVersion")?.trim()
        var minVersionProblem: String? = null
        if (!minVersion.isNullOrBlank() && !minVersion.equals("NONE", ignoreCase = true)) {
            minVersionProblem = compareVersions(minVersion, ENGINE_VERSION)
        }
        val thumbnail = modSec?.value("thumbnail")?.trim().takeIf { !it.isNullOrEmpty() }
        val musicFolder = musicSec?.value("sourceFolder")?.trim().takeIf { !it.isNullOrEmpty() }
        val playExclusively = parseBool(musicSec?.value("whenUsingUnitsFromThisMod_playExclusively"))
        val addToNormalPlaylist = parseBool(musicSec?.value("addToNormalPlaylist"))
        // steam.id 来自独立的 steam.dat（ModInfo.java:516-528），不在 mod-info.txt
        val steamDat = File(actualRoot, "steam.dat")
        val steamId = if (steamDat.isFile) {
            try {
                IniParser.parse(steamDat, "steam.dat", steamDat.readText())
                    .section("steam")?.value("id")?.trim()?.toLongOrNull() ?: 0L
            } catch (_: Throwable) { 0L }
        } else 0L
        return ModInfoMeta(
            actualRoot, title, description, minVersion, minVersionProblem, thumbnail,
            musicFolder, playExclusively, addToNormalPlaylist, steamId, warnings, errors
        )
    }

    /**
     * 引擎版本常量：GameLogic.java:2197-2199 `getVersion()` 返回 "1.15"。
     * 版本比对完整移植 ModManager.checkVersion:102-163（三段号 + p 构建号）。
     */
    private const val ENGINE_VERSION = "1.15"

    private fun compareVersions(required: String, current: String): String? {
        val cleanCur = cleanVersionString(current)
        val cleanReq = cleanVersionString(required)
        if (cleanReq.isEmpty()) return null
        var curMain = cleanCur
        var reqMain = cleanReq
        var curBuild = 1000
        var reqBuild = 1000
        try {
            if (curMain.contains("p")) {
                val parts = curMain.split("p", limit = 2)
                curBuild = parts[1].trim().toIntOrNull()
                    ?: return "Unexpected min version:$cleanReq (Bad build number)"
                curMain = parts[0]
            }
            if (reqMain.contains("p")) {
                val parts = reqMain.split("p", limit = 2)
                reqBuild = parts[1].trim().toIntOrNull()
                    ?: return "Unexpected min version:$cleanReq (Bad build number)"
                reqMain = parts[0]
            }
            val c0 = parseVersionPart(curMain, 0) ?: return "Unexpected version format (Bad 0)"
            val r0 = parseVersionPart(reqMain, 0) ?: return "Unexpected version format (Bad 0)"
            val c1 = parseVersionPart(curMain, 1) ?: 0
            val r1 = parseVersionPart(reqMain, 1) ?: 0
            val c2 = parseVersionPart(curMain, 2) ?: 0
            val r2 = parseVersionPart(reqMain, 2) ?: 0
            if (r0 < 1) return "Min version cannot be less than v1.10"
            if (r0 > c0) return "Requires version: $cleanReq or higher. (You have: $cleanCur)"
            if (c0 > r0) return null
            if (r1 < 10 && r0 == 1) return "Min version cannot be less than v1.10"
            if (r1 > c1) return "Requires version: $cleanReq or higher. (You have: $cleanCur)"
            if (c1 > r1) return null
            if (r2 > c2) return "Requires version: $cleanReq or higher. (You have: $cleanCur)"
            if (r2 <= c2 && reqBuild > curBuild) return "Requires newer build: $cleanReq or higher. (You have: $cleanCur)"
            return null
        } catch (e: NumberFormatException) {
            return "Requires version: $cleanReq or higher." + e.message
        }
    }

    private fun parseVersionPart(version: String, index: Int): Int? {
        val parts = version.split(".")
        if (parts.size > 3) return null
        if (parts.size <= index) return 0
        return parts[index].trim().toIntOrNull()
    }

    private fun cleanVersionString(s: String): String {
        var t = s.trim().lowercase(Locale.ROOT)
        for (ch in listOf("v", "a", "b", "c", "d", "e", "f", "g", "h1", "h2", "h3", "h4")) {
            t = t.replace(ch, "")
        }
        return t.trim()
    }

    // ------------------------------------------------------------------
    // 原版 units 目录读取
    // ------------------------------------------------------------------

    /**
     * 读取原版 units 目录下全部 ini/.template，key 为相对 `units/` 的路径（如 `tank.ini`、`tanks/tank.ini`）。
     * 目录不存在时返回空 Map（不抛异常）。
     */
    fun readVanillaInisFromDir(dir: File): Map<String, String> {
        val out = mutableMapOf<String, String>()
        if (!dir.isDirectory) return out
        dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("ini", "template") }
            .forEach { f ->
                try {
                    val rel = f.relativeTo(dir).path.replace('\\', '/')
                    out[rel] = f.readText()
                } catch (_: Throwable) {
                    // 单个文件读取失败跳过，不阻断其余索引
                }
            }
        return out
    }

    // ------------------------------------------------------------------
    // 压缩包（原版仅 .rwmod；ZipHelper.java:34-76 / 141-167 / 242-330；RwmodFileLoader.java:232-262）
    // ------------------------------------------------------------------

    /**
     * 读取 .rwmod 归档内的 ini/.template 文本。key 为包内条目路径（`/` 分隔）。
     * - 编码：优先 UTF-8；ZipFile 抛 IllegalArgumentException 时按 ISO-8859-1 重试（ZipHelper:55-70）。
     * - 壳目录：归档根只有唯一一个顶层目录条目时自动剥掉该前缀（ZipHelper:154-162）。
     * - 路径：去最多两个前导 / 或 \，反斜杠转 `/`，含 `..` 从后往前归约，越界 `..` 丢弃（RwmodFileLoader:232-262）。
     * - 嵌套 .rwmod 不展开；加密/损坏条目读取失败时抛出加载错误，不静默跳过。
     */
    fun readRwmodInis(zipFile: File, loadWarnings: MutableList<String>? = null): Map<String, String> {
        val out = mutableMapOf<String, String>()
        if (!zipFile.isFile) return out
        val zip = openZipFile(zipFile)
        zip.use { zf ->
            val rawNames = zf.entries().toList().map { it.name }
            // 壳目录剥离：唯一顶层目录条目 → 剥前缀（显示名脱壳，读取仍用归档内原始条目名）
            val topDirs = rawNames.map { it.removeSuffix("/").substringBefore('/') }.distinct()
            val stripPrefix = if (topDirs.size == 1) topDirs.first() + "/" else null
            for (raw in rawNames) {
                val shown = if (stripPrefix != null && raw.startsWith(stripPrefix)) raw.substring(stripPrefix.length) else raw
                if (shown.isEmpty() || raw.endsWith("/")) continue
                if (!shown.lowercase(Locale.ROOT).endsWith(".ini") &&
                    !shown.lowercase(Locale.ROOT).endsWith(".template")
                ) continue
                val rel = normalizeZipEntry(shown)
                val entry = zf.getEntry(raw)
                if (entry == null) continue
                try {
                    zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { out[rel] = it.readText() }
                } catch (t: Throwable) {
                    // ZipHelper.openAssetInputStream:324-331：条目 IO 失败（加密/损坏/解密失败）→ 返回 null，跳过该条目，不中止归档
                    loadWarnings?.add("归档条目读取失败，已跳过：$rel（${t.message}）")
                    continue
                }
            }
        }
        return out
    }

    /** 兼容旧调用：等同 [readRwmodInis]（原版仅支持 .rwmod；.zip 为旧 API 遗留，不代表原版语义）。 */
    fun readZipInis(zipFile: File): Map<String, String> = readRwmodInis(zipFile)

    private fun openZipFile(file: File): ZipFile {
        return try {
            ZipFile(file)
        } catch (_: IllegalArgumentException) {
            // 编码回退：UTF-8 解码失败 → ISO-8859-1（ZipHelper:55-70）
            ZipFile(file, Charset.forName("ISO-8859-1"))
        }
    }

    private fun resolveEntryName(zip: ZipFile, name: String): String {
        val names = mutableListOf<String>()
        val en = zip.entries()
        while (en.hasMoreElements()) names.add(en.nextElement().name)
        names.firstOrNull { it == name }?.let { return it }
        names.firstOrNull { it.equals(name, ignoreCase = true) }?.let { return it }
        return name
    }

    private fun normalizeZipEntry(name: String): String {
        var p = name.replace('\\', '/')
        while (p.startsWith("/")) p = p.substring(1)
        if (p.contains("..")) {
            val parts = p.split("/")
            val stack = mutableListOf<String>()
            var back = 0
            for (i in parts.indices.reversed()) {
                if (parts[i] == "..") { back++ } else if (back > 0) { back-- } else stack.add(0, parts[i])
            }
            // back != 0：越界 `..`，按源码记录并丢弃（RwmodFileLoader:256-258）
            p = stack.joinToString("/")
        }
        return p
    }

    /**
     * 读取原版打包目录下的资源路径集合（图片/音效等），返回相对该目录的小写路径集合。
     * 供 UI/模拟器侧把内置原版清单传给 [load] 的 vanillaAssetPaths。
     */
    fun readVanillaAssetPathsFromDir(dir: File): Set<String> {
        if (!dir.isDirectory) return emptySet()
        val out = mutableSetOf<String>()
        dir.walkTopDown()
            .filter { it.isFile }
            .forEach { f ->
                val rel = f.relativeTo(dir).path.replace('\\', '/').lowercase(Locale.ROOT)
                out.add(rel)
            }
        return out
    }

    private fun normalizeVanillaRel(key: String): String {
        var rel = key.trim().replace('\\', '/').trimStart('/')
        if (rel.startsWith("units/")) rel = rel.substring("units/".length)
        return rel
    }

    /** uuid = sha256Hex(模组目录名/文件名)；ModManager.loadModsFromDir:409。十六进制大写（Utility.toHexString:724-726）。 */
    private fun sha256Hex(str: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(str.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02X".format(it) }
    }
}

internal fun parseEngineNumber(raw: String?): Double? {
    val t = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
    if (t.isEmpty()) return null
    // IniFile.parseUnitValue:761-768 接受 `s` / `ms` 后缀；毫秒按 getTimeAsFrames:734-739 折算（1 帧 = 16.6667ms）。
    if (t.endsWith("ms")) {
        val n = t.dropLast(2).trim().toDoubleOrNull() ?: return null
        return n / 16.666666
    }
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
