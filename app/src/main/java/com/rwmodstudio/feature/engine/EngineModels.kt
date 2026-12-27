package com.rwmodstudio.feature.engine

import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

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

/**
 * 文档来源分层。覆盖优先序对齐原版：当前模组 > 额外模组（次要能力，按传入顺序）> 原版。
 * 依据 RWX 逆向源码：
 * - `MergedFileLoader.java` 24-29 行：fileLoader1（模组层）构造在前、fileLoader2（原版层）在后；
 *   `openAssetSteam`（189-191 行）优先取主加载器，主加载器未命中再走兜底层。
 * - `FileHelper.openFileByPath`（FileHelper.java 219-221 行）委托当前 FileLoader，模组 zip 加载器在
 *   `FileLoaderFactory` 中先于内置 assets 注册（FileLoader.java 429-469 行 openAssetSteam 先查 zip 加载器再查 assets）。
 */
enum class DocOrigin(val label: String) {
    CURRENT("当前模组"), EXTRA("额外模组"), VANILLA("原版")
}

/**
 * 项目/模组/原版单位索引。
 *
 * 旧字段与方法（root/currentFile/currentDoc/documents/byPath/byStem/byRelativePath/resolveUnitRef/
 * fileForUnit/hasProjectAsset）签名与行为保持不变；新增 vanillaDocs/extraDocs/allDocs/origin/vanillaAssetPaths
 * 与分层解析能力。
 *
 * 前缀语义依据 RWX `CustomUnitConfigParser.java`：
 * - `ROOT:`：相对模组自身根目录（modInfo.sourceFolder/common.ini 的父目录）；无 modInfo 时退到 `units/common.ini`。
 *   见 348-355 行（copyFrom）、3069-3075 行（resolveTexturePath）、3144-3150 行（loadTextureInternal）。
 * - `CORE:`：相对原版 `units/`（`units/common.ini` 的父目录）。见 356-357 行、3065-3067 行、3140-3142 行。
 * - `SHARED:`：相对原版 `units/shared/`（`units/shared/common.ini` 的父目录）。见 3061-3063 行、3136-3138 行。
 * - `SHADOW:`：仅图片/阴影贴图前缀，单位文件引用不识别；见 3132-3135 行、3152-3155 行。
 */
class ProjectIndex(
    val root: File,
    val currentFile: File,
    val currentDoc: IniDocument,
    val documents: List<IniDocument>,
    val vanillaDocs: List<IniDocument> = emptyList(),
    val extraDocs: List<IniDocument> = emptyList(),
    val vanillaAssetPaths: Set<String> = emptySet(),
    val origin: Map<String, DocOrigin> = emptyMap()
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

    // ---- 分层索引：额外模组先于原版兜底；同名先注册先命中 ----
    private val extraLayer = buildLayer(extraDocs)
    private val vanillaLayer = buildLayer(vanillaDocs)

    /** 全部可解析文档：当前文档 + 模组文档 + 额外模组 + 原版，按覆盖优先序排列。 */
    val allDocs: List<IniDocument> = listOf(currentDoc) + documents + extraDocs + vanillaDocs

    fun originOf(doc: IniDocument): DocOrigin =
        origin[doc.file.absolutePath.lowercase(Locale.ROOT)] ?: DocOrigin.CURRENT

    fun resolveUnitRef(raw: String): IniDocument? {
        val rawRef = raw.trim().trim('"', '\'').substringBefore(',').trim().replace('\\', '/')
        if (rawRef.isEmpty()) return null
        val (prefix, rest0) = splitUnitPrefix(rawRef)
        val rest = rest0.trimStart('/')
        val noExt = rest.removeSuffix(".ini").removeSuffix(".template").lowercase(Locale.ROOT)
        val stem = noExt.substringAfterLast('/')

        // 1) 当前模组
        matchLayer(byRelativePath, byStem, byPath, noExt, stem, prefix)?.let { return it }
        // 2) 额外模组（次要能力）
        matchLayer(extraLayer, noExt, stem, prefix)?.let { return it }
        // 3) 原版兜底
        matchLayer(vanillaLayer, noExt, stem, prefix)?.let { return it }
        return null
    }

    fun fileForUnit(raw: String): File? = resolveUnitRef(raw)?.file

    /**
     * 资源引用是否可解析。
     *
     * 修复点：旧实现对 `units/` 开头的引用直接判真（放水），现已移除。判定规则：
     * - `auto`/`none`/`#颜色`/`$`/`%` 占位表达式：可解析（与旧行为一致；源码 `loadTextureInternal` 3128 行对 NONE 直接返回 null）。
     * - 本地候选：项目根、单位所在目录、项目 `units/` 目录（源码相对路径拼接见 `joinAssetPath` 3315-3326 行）。
     * - 原版资源：按 `vanillaAssetPaths`（相对 `assets/engine/vanilla/` 的小写路径）做全路径/basename 匹配。
     * - `vanillaAssetPaths` 为空（Android 侧尚未打包原版清单）时，CORE:/SHARED:/SHADOW: 这类无法在本地核实的
     *   原版前缀引用不误报缺失；普通项目相对路径仍然只看本地文件，不放水。
     */
    fun hasProjectAsset(raw: String): Boolean {
        val ref = raw.trim().trim('"', '\'')
        if (ref.isEmpty()) return false
        val lower = ref.lowercase(Locale.ROOT)
        if (lower == "auto" || lower == "none" || lower.startsWith("#")) return true
        if (ref.contains("$") || ref.contains("%")) return true

        var s = ref
        var shadow = false
        if (s.startsWith("SHADOW:", true)) {
            shadow = true
            s = s.substring(7)
        }
        val prefix = when {
            s.startsWith("CORE:", true) -> AssetPrefix.CORE.also { s = s.substring(6) }
            s.startsWith("SHARED:", true) -> AssetPrefix.SHARED.also { s = s.substring(7) }
            s.startsWith("ROOT:", true) -> AssetPrefix.ROOT.also { s = s.substring(5) }
            else -> AssetPrefix.BARE
        }
        val rest = s.replace('\\', '/').trimStart('/')

        // 本地候选（ROOT: 在源码中首先指向模组自身；CORE:/SHARED: 模组也可能覆盖同名文件）
        val localHit = listOf(
            File(root, rest),
            File(currentFile.parentFile, rest),
            File(root, "units/$rest")
        ).any { it.isFile }
        if (localHit) return true

        if (vanillaAssetPaths.isEmpty()) {
            // 未提供原版清单：原版前缀 / 阴影引用无法核实，不误报；普通裸路径不在本地命中即视为缺失
            return when (prefix) {
                AssetPrefix.CORE, AssetPrefix.SHARED -> true
                AssetPrefix.ROOT, AssetPrefix.BARE -> shadow
            }
        }

        if (matchesVanillaAsset(rest, prefix)) return true
        // SHADOW: 剥离前缀后若裸名未命中本地、原版清单也没有，按缺失处理（旧逻辑无条件放行已移除）
        return false
    }

    private fun matchesVanillaAsset(rest: String, prefix: AssetPrefix): Boolean {
        if (rest.isEmpty()) return false
        val leaf = rest.substringAfterLast('/').lowercase(Locale.ROOT)
        val restLower = rest.lowercase(Locale.ROOT)
        val relCandidates = buildSet {
            add(restLower)
            when (prefix) {
                AssetPrefix.CORE, AssetPrefix.ROOT -> add("units/$restLower")
                AssetPrefix.SHARED -> add("units/shared/$restLower")
                AssetPrefix.BARE -> add(restLower)
            }
            if (leaf.isNotEmpty()) add(leaf)
        }
        return vanillaAssetPaths.any { p ->
            p in relCandidates || p.substringAfterLast('/').lowercase(Locale.ROOT) == leaf
        }
    }

    private fun matchLayer(
    layer: LayerIndex,
    noExt: String,
    stem: String,
    prefix: String
    ): IniDocument? = matchLayer(layer.rel, layer.stem, layer.path, noExt, stem, prefix)

    private fun matchLayer(
        relMap: Map<String, IniDocument>,
        stemMap: Map<String, IniDocument>,
        pathMap: Map<String, IniDocument>,
        noExt: String,
        stem: String,
        prefix: String
    ): IniDocument? {
        val relCandidates = buildSet {
            add(noExt)
            val noUnits = if (noExt.startsWith("units/")) noExt.substring("units/".length) else noExt
            add(noUnits)
            if (prefix == "SHARED") {
                val shared = if (noUnits.startsWith("shared/")) noUnits.substring("shared/".length) else noUnits
                add("shared/$shared")
                add(shared)
            }
            add("$noExt.ini")
            add("$noUnits.ini")
        }
        relCandidates.firstNotNullOfOrNull { relMap[it] }?.let { return it }
        stemMap[stem]?.let { return it }
        return pathMap.values.firstOrNull {
            it.file.nameWithoutExtension.equals(stem, ignoreCase = true)
        }
    }

    private enum class AssetPrefix { CORE, SHARED, ROOT, BARE }

    private data class LayerIndex(
        val rel: Map<String, IniDocument>,
        val stem: Map<String, IniDocument>,
        val path: Map<String, IniDocument>
    )

    private fun buildLayer(docs: List<IniDocument>): LayerIndex {
        val rel = LinkedHashMap<String, IniDocument>()
        val stem = LinkedHashMap<String, IniDocument>()
        val path = LinkedHashMap<String, IniDocument>()
        docs.forEach { d ->
            rel.putIfAbsent(d.relativePath.lowercase(Locale.ROOT), d)
            stem.putIfAbsent(d.file.nameWithoutExtension.lowercase(Locale.ROOT), d)
            path.putIfAbsent(d.file.absolutePath.lowercase(Locale.ROOT), d)
        }
        return LayerIndex(rel, stem, path)
    }
}

private fun splitUnitPrefix(ref: String): Pair<String, String> = when {
    ref.startsWith("ROOT:", true) -> "ROOT" to ref.substring(5)
    ref.startsWith("CORE:", true) -> "CORE" to ref.substring(6)
    ref.startsWith("SHARED:", true) -> "SHARED" to ref.substring(7)
    ref.startsWith("SHADOW:", true) -> "BARE" to ref.substring(7) // SHADOW: 仅图片前缀，单位引用按裸名处理
    else -> "BARE" to ref
}

object EngineProjectLoader {
    private val projectMarkers = listOf("mod-info.txt", "mod-info.ini", "mod_info.txt", "mod_info.ini", "mod-info")
    private val iniExtensions = setOf("ini", "template")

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

    /**
     * 加载项目索引。旧 3 参调用（filePath, currentText, providedRoot）保持兼容；
     * vanillaInis / extraModRoots / vanillaAssetPaths 均带默认值。
     *
     * @param vanillaInis 原版单位 ini 文本；key 为相对原版 `units/` 的路径（如 `tanks/tank.ini`、`tank.ini`），
     *   也兼容带 `units/` 前缀的 key（如 `units/tanks/tank.ini`）。
     * @param extraModRoots 额外模组目录或 zip 包（.zip 结尾，次要能力）；按传入顺序参与覆盖，优先序次于当前模组、高于原版。
     * @param vanillaAssetPaths 相对 `assets/engine/vanilla/` 的小写资源路径集合（图片/音效等），用于原版资源存在性校验。
     */
    fun load(
        filePath: String,
        currentText: String,
        providedRoot: String,
        vanillaInis: Map<String, String> = emptyMap(),
        extraModRoots: List<String> = emptyList(),
        vanillaAssetPaths: Set<String> = emptySet()
    ): ProjectIndex {
        val currentFile = File(filePath)
        val root = findProjectRoot(filePath, providedRoot)
        val docs = mutableListOf<IniDocument>()
        try {
            if (root.isDirectory) {
                root.walkTopDown()
                    .maxDepth(5)
                    .onEnter { d -> d == root || !d.name.startsWith(".") }
                    .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in iniExtensions }
                    .take(1200)
                    .forEach { f ->
                        if (f.absolutePath == currentFile.absolutePath) return@forEach
                        try {
                            val rel = f.relativeTo(root).path.replace('\\', '/')
                            docs.add(IniParser.parse(f, rel, f.readText()))
                        } catch (_: Throwable) {
                            // 单个文件读取失败跳过
                        }
                    }
            }
        } catch (_: Throwable) {
            // 目录遍历失败不阻断加载
        }

        val relCurrent = try {
            if (currentFile.absolutePath.startsWith(root.absolutePath)) {
                currentFile.relativeTo(root).path.replace('\\', '/')
            } else currentFile.name
        } catch (_: Throwable) { currentFile.name }
        val currentDoc = IniParser.parse(currentFile, relCurrent, currentText)

        val vanillaDocs = vanillaInis.map { (key, text) ->
            val rel = normalizeVanillaRel(key)
            IniParser.parse(File("vanilla", rel), rel, text)
        }
        val extraDocs = readExtraModRoots(extraModRoots)

        val origin = buildMap {
            put(currentDoc.file.absolutePath.lowercase(Locale.ROOT), DocOrigin.CURRENT)
            docs.forEach { put(it.file.absolutePath.lowercase(Locale.ROOT), DocOrigin.CURRENT) }
            extraDocs.forEach { put(it.file.absolutePath.lowercase(Locale.ROOT), DocOrigin.EXTRA) }
            vanillaDocs.forEach { put(it.file.absolutePath.lowercase(Locale.ROOT), DocOrigin.VANILLA) }
        }

        return ProjectIndex(
            root = root,
            currentFile = currentFile,
            currentDoc = currentDoc,
            documents = docs,
            vanillaDocs = vanillaDocs,
            extraDocs = extraDocs,
            vanillaAssetPaths = vanillaAssetPaths,
            origin = origin
        )
    }

    /**
     * 读取原版 units 目录下全部 ini/.template，key 为相对 `units/` 的路径（如 `tank.ini`、`tanks/tank.ini`）。
     * 目录不存在时返回空 Map（不抛异常）。
     */
    fun readVanillaInisFromDir(dir: File): Map<String, String> {
        val out = mutableMapOf<String, String>()
        if (!dir.isDirectory) return out
        dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in iniExtensions }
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

    /**
     * 读取 zip 包内的 ini/.template 文本。key 为包内条目路径（`/` 分隔，保留 `units/` 前缀，解析时会再归一化）。
     * 不支持：嵌套 zip、加密 zip、zip 内目录符号链接；损坏条目跳过。
     */
    fun readZipInis(zipFile: File): Map<String, String> {
        val out = mutableMapOf<String, String>()
        if (!zipFile.isFile) return out
        try {
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry: ZipEntry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/')
                    if (!name.lowercase(Locale.ROOT).endsWith(".ini") &&
                        !name.lowercase(Locale.ROOT).endsWith(".template")
                    ) continue
                    try {
                        val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                        out[name] = text
                    } catch (_: Throwable) {
                        // 条目读取失败跳过
                    }
                }
            }
        } catch (_: Throwable) {
            // zip 损坏/加密：返回已读到的部分（可能为空），不抛异常
        }
        return out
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

    private fun readExtraModRoots(roots: List<String>): List<IniDocument> {
        val out = mutableListOf<IniDocument>()
        for (raw in roots) {
            val root = raw.trim()
            if (root.isEmpty()) continue
            val f = File(root)
            try {
                if (f.isFile && f.name.lowercase(Locale.ROOT).endsWith(".zip")) {
                    readZipInis(f).forEach { (rel, text) ->
                        val normalized = normalizeVanillaRel(rel)
                        out.add(IniParser.parse(File("extra", normalized), normalized, text))
                    }
                } else if (f.isDirectory) {
                    f.walkTopDown()
                        .maxDepth(5)
                        .onEnter { d -> d == f || !d.name.startsWith(".") }
                        .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in iniExtensions }
                        .take(1200)
                        .forEach { ini ->
                            try {
                                val rel = ini.relativeTo(f).path.replace('\\', '/')
                                out.add(IniParser.parse(File("extra", rel), rel, ini.readText()))
                            } catch (_: Throwable) {
                                // 跳过失败条目
                            }
                        }
                }
            } catch (_: Throwable) {
                // 单个额外模组失败不影响其余模组
            }
        }
        return out
    }

    private fun normalizeVanillaRel(key: String): String {
        var rel = key.trim().replace('\\', '/').trimStart('/')
        if (rel.startsWith("units/")) rel = rel.substring("units/".length)
        return rel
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
