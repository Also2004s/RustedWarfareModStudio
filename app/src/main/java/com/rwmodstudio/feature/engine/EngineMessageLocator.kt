package com.rwmodstudio.feature.engine

import java.io.File
import java.util.Locale

/**
 * 一条加载错误/警告对应的可跳转位置（1-based 行号 + 行内高亮列范围，列范围左闭右开）。
 * [exact] 表示行号是否由明确行号或内容关键字命中；false 时仅能打开对应文件兜底。
 */
data class EngineMessageLocation(
    val file: File,
    val line: Int,
    val columnStart: Int,
    val columnEnd: Int,
    val lineText: String,
    val exact: Boolean,
    val reason: String = "",
)

/**
 * 把原版加载报告里的错误/警告文本定位到模组内的真实文件与行号。
 *
 * 原版常见消息：
 * - `加载单位失败：<相对路径>（模组：X）：\n[section]key：<原因> （节：section，键：key）`
 * - `找不到：key在配置文件的 [section]` / `在配置文件节 “section” 中找不到 key`
 * - `找不到节：[section] 在配置文件中`
 * - `键：key在 [section] 被设为 IGNORE…`
 * - `重复的键：key=value`
 * - `跳过该行，格式无法识别：'<原文>'`（警告）
 *
 * 定位优先级：
 * 1. 明确的 "line N" / "第 N 行" / `xxx.ini:12` 行号；
 * 2. 结构化的 `[section]key` / `节：X，键：Y` 键行（键名与行首键完全一致或层级后缀匹配），
 *    同级键以节名消歧；
 * 3. 引号原文、配置键/标识符在目标文件中的命中行；
 * 4. 节标题仅作兜底，不压过具体键行；
 * 5. 消息里没有路径时，在模组全部 .ini/.template/.txt 中按同样规则全局匹配；
 * 6. 仍无法命中时打开最相关的文件（优先 mod-info.txt）并标记 exact=false。
 */
object EngineMessageLocator {

    private val TEXT_EXTENSIONS = setOf("ini", "template", "txt")

    /** 配置节/键名允许的字符：ASCII + 中文（模组常以中文键位书写，见 translation.txt 回译表）。 */
    private const val NAME_CHARS = "A-Za-z0-9_.\\-一-龥"
    /** 原版 core 节与 copyFrom 键的中英别名（`[core]`= `[核心]`、`copyFrom` = `复制与`）。 */
    private val CORE_SECTION_ALIASES = setOf("core", "核心")
    private val COPYFROM_KEY_ALIASES = setOf("copyfrom", "复制与")

    private val PATH_REGEX = Regex(
        """[^\s"'“”‘’：:，,；;（）()【】\n]+\.(?:ini|template|txt)""",
        RegexOption.IGNORE_CASE
    )
    private val EXPLICIT_LINE_REGEXES = listOf(
        Regex("""\bline\s*[:：]?\s*(\d+)""", RegexOption.IGNORE_CASE),
        Regex("""第\s*(\d+)\s*行"""),
        Regex("""\.(?:ini|template|txt)\s*[:：]\s*(\d+)""", RegexOption.IGNORE_CASE),
    )
    private val SECTION_REGEX = Regex("""\[([${NAME_CHARS}]+)]""")
    private val SECTION_MENTION_REGEX = Regex(
        """(?:section|节)\s*[:：]?\s*["'“”‘’「【\[]?([${NAME_CHARS}]+)""",
        RegexOption.IGNORE_CASE
    )
    private val KEY_MENTION_REGEX = Regex(
        """(?:key|键)\s*[:：]?\s*["'“”‘’「【]?([${NAME_CHARS}]+)""",
        RegexOption.IGNORE_CASE
    )
    /** 原版 IniFile 报错最常见的 `[section]key：…` 前缀。 */
    private val BRACKET_KEY_REGEX = Regex(
        """\[([${NAME_CHARS}]+)]\s*([A-Za-z_一-龥][${NAME_CHARS}]*)"""
    )
    /** `[section]@copyFromSection：在目标节中找不到对应键：targetSection`（原版 applyCopyFromSection 报错）。 */
    private val COPY_FROM_SECTION_REGEX = Regex(
        """\[([${NAME_CHARS}]+)]@copyFromSection"""
    )
    private val COPY_FROM_SECTION_TARGET_REGEX = Regex(
        """在目标节中找不到对应键\s*[:：]\s*([${NAME_CHARS}]+)"""
    )
    private val NOT_FOUND_KEY_IN_SECTION_REGEX = Regex(
        """找不到\s*[:：]\s*([${NAME_CHARS}]+)\s*在配置文件的?\s*\[([${NAME_CHARS}]+)]"""
    )
    private val NOT_FOUND_IN_SECTION_REGEX = Regex(
        """在配置文件节\s*[“"「]([${NAME_CHARS}]+)[”"」]\s*中找不到\s*([${NAME_CHARS}]+)"""
    )
    private val IGNORE_KEY_REGEX = Regex(
        """键\s*[:：]\s*([${NAME_CHARS}]+)\s*在\s*\[([${NAME_CHARS}]+)]"""
    )
    private val DUPLICATE_KEY_REGEX = Regex("""重复的键\s*[:：]\s*([${NAME_CHARS}]+)""")
    private val SINGLE_QUOTE_REGEX = Regex("""'([^'\n]{2,100})'""")
    private val DOUBLE_QUOTE_REGEX = Regex(""""([^"\n]{2,100})"""")
    private val CHINESE_QUOTE_REGEX = Regex("""[“「【]([^”」】\n]{2,100})[”」】]""")
    private val IDENTIFIER_REGEX = Regex("""[A-Za-z_][A-Za-z0-9_]{2,}""")
    private val ASSIGNMENT_REGEX = Regex("""^\s*([${NAME_CHARS}]+)\s*[=:]""")
    private val SECTION_HEADER_REGEX = Regex("""^\s*\[([^\]]+)]\s*$""")

    /**
     * 仅用于过滤“结构化键位”捕获到的明显英文句子词（如 `[core] Cannot use ...` 中的 Cannot）。
     * 不能用 STOP_WORDS：display / name / logic 等都是真实配置键，必须保留。
     */
    private val KEY_STOP_WORDS = setOf(
        "key", "keys", "section", "sections", "line", "lines", "true", "false", "null",
        "and", "or", "not", "the", "to", "of", "in", "on", "is", "are", "was", "be", "it",
        "this", "that", "with", "from", "at", "by", "for", "cannot", "can", "only", "requires",
        "require", "use", "used", "unexpected", "unknown", "unsupported", "missing", "invalid",
        "supported", "expected", "error", "warning", "unit", "units",
    )

    private const val SCORE_KEY_EXACT = 55
    private const val SCORE_KEY_CHILD = 48
    private const val SCORE_KEY_SEGMENT = 44
    private const val SCORE_KEY_PARENT = 40
    private const val SCORE_KEY_INLINE = 12
    private const val SCORE_SECTION_MATCH_BONUS = 10
    private const val SCORE_SECTION_MISMATCH_PENALTY = -15
    private const val SCORE_PHRASE = 30
    private const val SCORE_SECTION_HEADER = 4
    private const val SCORE_IN_SECTION = 1
    private const val EXACT_THRESHOLD = 20

    private val STOP_WORDS = setOf(
        "error", "errors", "loading", "load", "loaded", "unit", "units", "unittype", "failed", "fail",
        "cannot", "can", "not", "found", "find", "missing", "invalid", "expected", "expect", "value",
        "values", "key", "keys", "section", "sections", "line", "lines", "file", "files", "ini",
        "template", "txt", "json", "properties", "warning", "warnings", "warn", "mod", "mods", "modinfo",
        "the", "for", "to", "be", "is", "are", "was", "were", "with", "from", "at", "of", "and", "or",
        "by", "this", "that", "it", "if", "too", "big", "keep", "under", "use", "used", "using", "only",
        "currently", "supported", "support", "when", "while", "both", "same", "time", "must", "set",
        "true", "false", "got", "number", "string", "type", "types", "unknown", "unsupported", "parse",
        "parser", "reading", "read", "open", "opened", "core", "meta", "on", "in", "no", "has", "have",
        "but", "which", "into", "than", "then", "them", "they", "there", "here", "also", "would",
        "could", "should", "will", "may", "might", "more", "less", "one", "two", "first", "last",
        "you", "your", "please", "check", "see", "about", "after", "before", "between", "within",
        "contains", "contain", "does", "doesn", "don", "wasn", "isn", "aren", "being", "been", "has",
        "had", "its", "their", "our", "out", "up", "down", "off", "over", "again", "further", "once",
        "other", "some", "such", "any", "all", "each", "few", "most", "much", "many", "very", "just",
        "too", "where", "why", "how", "what", "who", "whom", "whose", "when", "example", "examples",
        "note", "hint", "possibly", "likely", "possible", "require", "requires", "required", "needed",
        "need", "needs", "allow", "allowed", "disallow", "deny", "wrong", "bad", "good", "old", "new",
        "later", "earlier", "above", "below", "inside", "outside", "because", "since", "though",
        "although", "however", "therefore", "according", "based", "directly", "indirectly", "always",
        "never", "sometimes", "usually", "unexpected", "format", "redirectdamagetoparent", "requires",
        "resource", "resources", "display", "name", "names", "text", "image", "images", "sound",
        "sounds", "animation", "animations", "logic", "action", "actions", "trigger", "triggers",
        "condition", "conditions", "event", "events", "memory", "variable", "variables", "projectile",
        "projectiles", "effect", "effects", "turret", "turrets", "leg", "legs", "body", "glow",
        "movement", "speed", "health", "shield", "armour", "armor", "attack", "price", "credits",
        "builder", "factory", "build", "built", "max", "min", "default", "defaults", "option", "entry",
        "entries", "config", "configs", "configuration", "path", "paths", "folder", "directory",
        "yet", "reload", "enabled", "disabled", "enable", "disable", "ignore", "ignored",
    )

    fun locate(message: String, modDir: File?): EngineMessageLocation? {
        if (modDir == null || !modDir.isDirectory) return null
        val files = collectTextFiles(modDir)
        if (files.isEmpty()) return null
        return locateWith(message, modDir, files, HashMap(), HashMap())
    }

    /**
     * 批量定位（应在 IO 线程调用）：共享文件列表与文件内容缓存，
     * 避免列表滚动时为每条消息重复遍历目录、重复读文件。
     */
    fun locateAll(messages: List<String>, modDir: File?): List<EngineMessageLocation?> {
        if (modDir == null || !modDir.isDirectory) return List(messages.size) { null }
        val files = collectTextFiles(modDir)
        if (files.isEmpty()) return List(messages.size) { null }
        val lineCache = HashMap<File, List<String>>()
        val sourceChainCache = HashMap<File, List<File>>()
        return messages.map { locateWith(it, modDir, files, lineCache, sourceChainCache) }
    }

    private fun locateWith(
        message: String,
        modDir: File,
        files: List<File>,
        lineCache: MutableMap<File, List<String>>,
        sourceChainCache: MutableMap<File, List<File>>,
    ): EngineMessageLocation? {
        val targetFile = resolveFileFromMessage(message, modDir, files, lineCache)
        val explicitLine = parseExplicitLine(message)
        val cues = parseCues(message, targetFile, modDir)

        if (targetFile != null) {
            val lines = readLinesCached(targetFile, lineCache)
            if (lines.isNotEmpty()) {
                if (explicitLine != null) {
                    val line = explicitLine.coerceIn(1, lines.size)
                    return buildLocation(targetFile, lines, line, 0, lines[line - 1].length.coerceAtLeast(1), exact = true, reason = "按报告行号定位")
                }
                val hit = findBestLine(lines, cues)
                if (hit != null && hit.score >= EXACT_THRESHOLD) {
                    return buildLocation(
                        targetFile, lines, hit.line, hit.columnStart, hit.columnEnd,
                        exact = true,
                        reason = "按关键字定位"
                    )
                }
                // 原版加载单位时，会先把 copyFrom 链和所在目录（或上级目录）的 all-units.template
                // 合并进单位 IniFile 再解析；合并会丢失来源文件与行号，所以报错里只留下单位配置路径。
                // 目标文件没有精确命中时，按原版真实的继承来源顺序回查模版文件。
                val sourceLocation = findSourceLocation(cues, targetFile, modDir, files, lineCache, sourceChainCache, hit?.score ?: 0)
                if (sourceLocation != null) return sourceLocation
                if (hit != null) {
                    return buildLocation(
                        targetFile, lines, hit.line, hit.columnStart, hit.columnEnd,
                        exact = false,
                        reason = "未找到具体键，已定位到相关位置"
                    )
                }
                return buildLocation(targetFile, lines, 1, 0, lines[0].length.coerceAtLeast(1), exact = false, reason = "未解析到具体行，已打开文件")
            }
        }

        // 消息里没有可用路径：在模组全部文本文件中按同样规则全局匹配。
        var bestHit: LineHit? = null
        var bestFile: File? = null
        var bestScore = 0
        for (file in files) {
            val lines = readLinesCached(file, lineCache)
            if (lines.isEmpty()) continue
            val hit = findBestLine(lines, cues) ?: continue
            if (hit.score > bestScore) {
                bestScore = hit.score
                bestHit = hit
                bestFile = file
            }
        }
        val hitFile = bestFile
        val hit = bestHit
        if (hitFile != null && hit != null && bestScore > 0) {
            val lines = readLinesCached(hitFile, lineCache)
            val exact = bestScore >= EXACT_THRESHOLD
            return buildLocation(
                hitFile, lines, hit.line, hit.columnStart, hit.columnEnd,
                exact = exact,
                reason = if (exact) "按内容匹配定位" else "未找到具体键，已定位到相关位置"
            )
        }

        // 兜底：打开最相关的文件（优先 mod-info.txt）并选中首行，exact=false 由宿主提示。
        val fallback = files.firstOrNull { it.name.equals("mod-info.txt", ignoreCase = true) } ?: files.first()
        val lines = readLinesCached(fallback, lineCache)
        if (lines.isEmpty()) return null
        return buildLocation(fallback, lines, 1, 0, lines[0].length.coerceAtLeast(1), exact = false, reason = "未定位到具体位置，已打开相关文件")
    }

    /**
     * 按原版真实继承来源查找出错的键/行。
     *
     * 原版模版不限定扩展名：`copyFrom` 可以指向任意 `.ini` / `.txt` / `.template` 等文件，
     * 所在目录（或最近上级目录）的 `all-units.template` 也会自动合并进来。
     * 来源顺序与 `CustomUnitConfigParser.parse` 一致：
     * 1. 单位自身的 `copyFrom` 链（按原版倒序合并）；
     * 2. 最近的 `all-units.template` 及其 `copyFrom` 链。
     */
    private fun findSourceLocation(
        cues: MessageCues,
        targetFile: File,
        modDir: File,
        files: List<File>,
        lineCache: MutableMap<File, List<String>>,
        sourceChainCache: MutableMap<File, List<File>>,
        minExclusiveScore: Int,
    ): EngineMessageLocation? {
        if (cues.tokens.isEmpty() && cues.phrases.isEmpty() && cues.sections.isEmpty() && cues.keyPairs.isEmpty()) return null
        var bestFile: File? = null
        var bestHit: LineHit? = null
        for (file in collectSourceChain(targetFile, modDir, files, lineCache, sourceChainCache)) {
            val lines = readLinesCached(file, lineCache)
            if (lines.isEmpty()) continue
            val hit = findBestLine(lines, cues) ?: continue
            if (hit.score < EXACT_THRESHOLD || hit.score <= minExclusiveScore) continue
            if (bestHit == null || hit.score > bestHit.score) {
                bestHit = hit
                bestFile = file
            }
        }
        val hit = bestHit ?: return null
        val file = bestFile ?: return null
        return buildLocation(
            file, readLinesCached(file, lineCache), hit.line, hit.columnStart, hit.columnEnd,
            exact = true,
            reason = "按模版来源定位"
        )
    }

    private fun collectSourceChain(
        targetFile: File,
        modDir: File,
        files: List<File>,
        lineCache: MutableMap<File, List<String>>,
        sourceChainCache: MutableMap<File, List<File>>,
    ): List<File> = sourceChainCache.getOrPut(targetFile) {
        val out = ArrayList<File>()
        val visited = HashSet<File>()
        visited.add(targetFile.canonicalOrSelf())
        appendCopyFromChain(targetFile, modDir, files, lineCache, visited, out, 0)

        // 原版 readAllCustomUnitConfigs 会沿目录向下继承最近的 all-units.template。
        val root = modDir.canonicalOrSelf()
        val insideMod = isUnderRoot(targetFile.parentFile, root)
        var dir = targetFile.parentFile?.canonicalOrSelf()
        while (dir != null) {
            val template = dir.listFiles()?.firstOrNull {
                it.isFile && it.name.equals("all-units.template", ignoreCase = true)
            }
            if (template != null) {
                val canonical = template.canonicalOrSelf()
                if (visited.add(canonical)) {
                    out.add(template)
                    appendCopyFromChain(template, modDir, files, lineCache, visited, out, 1)
                }
                break
            }
            if (!insideMod || dir == root) break
            dir = dir.parentFile?.canonicalOrSelf()
        }
        out
    }

    private fun appendCopyFromChain(
        currentFile: File,
        modDir: File,
        files: List<File>,
        lineCache: MutableMap<File, List<String>>,
        visited: MutableSet<File>,
        out: MutableList<File>,
        depth: Int,
    ) {
        if (depth > 10) return
        val targets = parseCopyFromTargets(currentFile, lineCache)
        if (targets.isEmpty()) return
        // 原版 Collections.reverse(strArrSplit) 后逐个合并。
        for (token in targets.asReversed()) {
            val source = resolveCopyFromTarget(token, currentFile, modDir, files) ?: continue
            val canonical = source.canonicalOrSelf()
            if (!visited.add(canonical)) continue
            out.add(source)
            appendCopyFromChain(source, modDir, files, lineCache, visited, out, depth + 1)
        }
    }

    private fun parseCopyFromTargets(file: File, lineCache: MutableMap<File, List<String>>): List<String> {
        val lines = readLinesCached(file, lineCache)
        if (lines.isEmpty()) return emptyList()
        var inCore = false
        var inMulti = false
        val valueBuf = StringBuilder()
        val rawValues = ArrayList<String>()
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith(";")) continue
            val header = SECTION_HEADER_REGEX.matchEntire(trimmed)
            if (header != null) {
                inCore = CORE_SECTION_ALIASES.contains(header.groupValues[1].trim().lowercase(Locale.ROOT))
                inMulti = false
                continue
            }
            if (!inCore) continue

            // 三引号多行值（原版 IniFile 以 """ 包裹，跨行拼接，无换行符）。
            if (inMulti) {
                valueBuf.append(rawLine)
                if (rawLine.contains("\"\"\"")) inMulti = false
                if (!inMulti) {
                    rawValues.add(stripTripleQuotes(valueBuf.toString()))
                    valueBuf.clear()
                }
                continue
            }

            val match = ASSIGNMENT_REGEX.find(rawLine) ?: continue
            val key = match.groupValues[1].trim().lowercase(Locale.ROOT)
            if (key !in COPYFROM_KEY_ALIASES) continue
            val colonOrEquals = rawLine.indexOfAny(charArrayOf(':', '='), match.groupValues[1].length)
            if (colonOrEquals < 0) continue
            var v = rawLine.substring(colonOrEquals + 1).trim()
            // 去掉常见行尾注释（配置值本身不含 //）
            val commentIdx = v.indexOf("//")
            if (commentIdx >= 0) v = v.substring(0, commentIdx).trim()
            if (v.startsWith("\"\"\"")) {
                if (v.split("\"\"\"").size - 1 >= 2) {
                    rawValues.add(stripTripleQuotes(v))
                } else {
                    inMulti = true
                    valueBuf.append(v.removePrefix("\"\"\""))
                }
            } else if (v.isNotEmpty()) {
                rawValues.add(v)
            }
        }
        return rawValues
            .flatMap { it.split(',', '，') }
            .map { it.trim().trim('"', '\'').trim() }
            .filter { it.isNotEmpty() }
    }

    private fun stripTripleQuotes(raw: String): String =
        raw.trim().removePrefix("\"\"\"").removeSuffix("\"\"\"").trim().trim('"', '\'')

    private fun resolveCopyFromTarget(
        token: String,
        currentFile: File,
        modDir: File,
        files: List<File>,
    ): File? {
        var raw = token.trim().trim('"', '\'')
        if (raw.isEmpty()) return null
        if (raw.contains("..")) return null
        if (raw.startsWith("CORE:", ignoreCase = true)) return null // 内置单位资源，不在模组目录
        // 纯数字/裸名是炮塔/腿的序号或名称引用（非文件继承），不进文件来源链。
        if (raw.matches(Regex("""\d+"""))) return null
        if (raw.startsWith("ROOT:", ignoreCase = true)) {
            val rel = raw.substring("ROOT:".length).trimStart('/', '\\')
            val direct = File(modDir, rel)
            if (direct.isFile) return direct
            return findByRelativeIgnoreCase(modDir, rel)
        }
        val rel = raw.replace('\\', '/').trimStart('/')
        val parent = currentFile.parentFile ?: return null
        val direct = File(parent, rel)
        if (direct.isFile) return direct
        findByRelativeIgnoreCase(parent, rel)?.let { return it }
        // 裸路径原版还会按 mod 根兜底检索一次。
        val rootDirect = File(modDir, rel)
        if (rootDirect.isFile) return rootDirect
        findByRelativeIgnoreCase(modDir, rel)?.let { return it }
        return resolveBySuffix(rel, modDir, files).firstOrNull()
    }

    private fun findByRelativeIgnoreCase(base: File, rel: String): File? {
        val segments = rel.split('/', '\\').filter { it.isNotBlank() && it != "." }
        var cur = base
        for (segment in segments) {
            val direct = File(cur, segment)
            if (direct.exists()) {
                cur = direct
                continue
            }
            val match = cur.listFiles()?.firstOrNull { it.name.equals(segment, ignoreCase = true) } ?: return null
            cur = match
        }
        return cur.takeIf { it.isFile }
    }

    private fun File.canonicalOrSelf(): File = runCatching { canonicalFile }.getOrDefault(absoluteFile)

    private fun isUnderRoot(file: File?, root: File): Boolean {
        var cur = file?.canonicalOrSelf() ?: return false
        while (true) {
            if (cur == root) return true
            cur = cur.parentFile?.canonicalOrSelf() ?: return false
        }
    }

    private data class LineHit(
        val line: Int,
        val score: Int,
        val columnStart: Int,
        val columnEnd: Int,
    )

    private data class MessageCues(
        val sections: Set<String>,
        /** 键名（小写）→ 可选的所属节（小写）。 */
        val keyPairs: List<Pair<String, String?>>,
        val phrases: List<String>,
        val tokens: List<Pair<String, Int>>,
        val preferLast: Boolean,
    )

    private fun parseCues(message: String, targetFile: File?, modDir: File): MessageCues {
        val sections = LinkedHashSet<String>()
        val keyPairs = ArrayList<Pair<String, String?>>()
        val seenPairs = HashSet<Pair<String, String?>>()

        fun addSection(raw: String?) {
            val s = raw?.trim()?.trim('[', ']', '“', '”', '"', '\'')?.lowercase(Locale.ROOT).orEmpty()
            if (s.isNotEmpty() && s.length <= 64) sections.add(s)
        }
        fun addKey(raw: String?, section: String?) {
            val k = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (k.length < 2) return
            if (k in KEY_STOP_WORDS) return
            if (!k.any { it.isLetter() }) return
            val pair = k to section?.lowercase(Locale.ROOT)
            if (seenPairs.add(pair)) keyPairs.add(pair)
        }

        // 1) 原版 IniFile 的 `[section]key` 前缀
        BRACKET_KEY_REGEX.findAll(message).forEach { m ->
            val sec = m.groupValues[1].lowercase(Locale.ROOT)
            val key = m.groupValues[2].lowercase(Locale.ROOT)
            addSection(sec)
            addKey(key, sec)
        }
        // 2) `找不到：key在配置文件的 [section]`
        NOT_FOUND_KEY_IN_SECTION_REGEX.findAll(message).forEach { m ->
            val key = m.groupValues[1]
            val sec = m.groupValues[2]
            addSection(sec)
            addKey(key, sec)
        }
        // 3) `在配置文件节 “section” 中找不到 key`
        NOT_FOUND_IN_SECTION_REGEX.findAll(message).forEach { m ->
            val sec = m.groupValues[1]
            val key = m.groupValues[2]
            addSection(sec)
            addKey(key, sec)
        }
        // 4) `键：key在 [section] 被设为 IGNORE…`
        IGNORE_KEY_REGEX.findAll(message).forEach { m ->
            val key = m.groupValues[1]
            val sec = m.groupValues[2]
            addSection(sec)
            addKey(key, sec)
        }
        // 4b) `[section]@copyFromSection：在目标节中找不到对应键：targetSection`
        COPY_FROM_SECTION_REGEX.findAll(message).forEach { m -> addSection(m.groupValues[1]) }
        COPY_FROM_SECTION_TARGET_REGEX.findAll(message).forEach { m -> addSection(m.groupValues[1]) }
        // 5) `重复的键：key=value`
        DUPLICATE_KEY_REGEX.findAll(message).forEach { m ->
            addKey(m.groupValues[1], null)
        }
        // 6) 通用 `键：xxx` / `节：xxx`（含 `（节：core，键：str3）` 元数据后缀）
        KEY_MENTION_REGEX.findAll(message).forEach { m ->
            val key = m.groupValues[1]
            if (key.isNotEmpty()) addKey(key, null)
        }
        SECTION_REGEX.findAll(message).forEach { addSection(it.groupValues[1]) }
        SECTION_MENTION_REGEX.findAll(message).forEach { m ->
            addSection(m.groupValues[1].trim().trim('[', ']'))
        }

        val preferLast = message.contains("repeated", ignoreCase = true) ||
            message.contains("duplicate", ignoreCase = true) ||
            message.contains("重复")

        val stripped = removePathTokens(message, targetFile, modDir)
        val phrases = extractQuotedPhrases(message)
        val tokens = extractTokens(stripped).filter { (token, _) -> keyPairs.none { it.first == token } }
        return MessageCues(sections, keyPairs, phrases, tokens, preferLast)
    }

    private fun buildLocation(
        file: File,
        lines: List<String>,
        line1: Int,
        columnStart: Int,
        columnEnd: Int,
        exact: Boolean,
        reason: String,
    ): EngineMessageLocation {
        val idx = (line1 - 1).coerceIn(0, lines.lastIndex)
        val text = lines[idx]
        val len = text.length.coerceAtLeast(1)
        val start = columnStart.coerceIn(0, (len - 1).coerceAtLeast(0))
        val end = columnEnd.coerceIn(start + 1, len)
        return EngineMessageLocation(
            file = file,
            line = idx + 1,
            columnStart = start,
            columnEnd = end,
            lineText = text,
            exact = exact,
            reason = reason,
        )
    }

    private fun collectTextFiles(modDir: File): List<File> = runCatching {
        modDir.walkTopDown()
            .maxDepth(8)
            .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in TEXT_EXTENSIONS }
            .filter { !it.name.startsWith(".") }
            .take(600)
            .toList()
    }.getOrDefault(emptyList())

    private data class PathCandidate(
        val raw: String,
        val file: File,
        val start: Int,
        val end: Int,
    )

    private fun resolveFileFromMessage(
        message: String,
        modDir: File,
        files: List<File>,
        lineCache: MutableMap<File, List<String>>,
    ): File? {
        val candidates = collectPathCandidates(message, modDir, files)
        if (candidates.isEmpty()) return null
        val explicitLine = parseExplicitLineInfo(message)
        if (explicitLine != null) {
            val (lineNumber, lineRange) = explicitLine
            val ordered = candidates.sortedBy { distanceToRange(it, lineRange) }
            // 消息里同时出现单位配置路径和模版路径时，行号属于离“第 N 行”最近、且行号真实存在的那份文件。
            val withLine = ordered.firstOrNull { candidate ->
                lineNumber <= readLinesCached(candidate.file, lineCache).size
            }
            return (withLine ?: ordered.first()).file
        }
        // 原版加载模版/继承文件失败（扩展名不限，copyFrom 可指向 .ini/.txt/.template 等）：
        // `加载单位失败：单位配置：\n加载“xxx”失败：...`
        // 外层单位路径在前，真正出错的是被加载失败的模版文件。
        val templateFailure = candidates.firstOrNull { candidate ->
            isLoadFailureAt(message, candidate.start, candidate.end)
        }
        if (templateFailure != null) return templateFailure.file
        return candidates.first().file
    }

    private fun collectPathCandidates(message: String, modDir: File, files: List<File>): List<PathCandidate> {
        val out = ArrayList<PathCandidate>()
        val seen = HashSet<File>()
        for (match in PATH_REGEX.findAll(message)) {
            val raw = match.value
            val file = resolveSinglePath(raw, modDir, files) ?: continue
            if (seen.add(file)) {
                out.add(PathCandidate(raw, file, match.range.first, match.range.last + 1))
            }
        }
        return out
    }

    private fun resolveSinglePath(raw: String, modDir: File, files: List<File>): File? {
        val rawTrimmed = raw.trim().trim('"', '\'', ',', ';', ')', '(', '：', ':')
        if (rawTrimmed.isNotBlank()) {
            val rawDirect = File(rawTrimmed)
            if (rawDirect.isAbsolute && rawDirect.isFile) return rawDirect
        }
        val cleaned = cleanPath(raw)
        if (cleaned.isBlank()) return null
        val direct = File(cleaned)
        if (direct.isAbsolute && direct.isFile) return direct
        // 绝对路径或相对 modDir 的路径
        val byRelative = File(modDir, cleaned)
        if (byRelative.isFile) return byRelative
        val byParent = modDir.parentFile?.let { File(it, cleaned) }
        if (byParent != null && byParent.isFile) return byParent
        return resolveBySuffix(cleaned, modDir, files).firstOrNull()
    }

    private fun distanceToRange(candidate: PathCandidate, range: IntRange): Int = when {
        candidate.end <= range.first -> range.first - candidate.end
        candidate.start > range.last -> candidate.start - range.last
        else -> 0
    }

    private fun isLoadFailureAt(message: String, start: Int, end: Int): Boolean {
        val before = message.substring(maxOf(0, start - 12), start)
        val after = message.substring(end, minOf(message.length, end + 12))
        val loadMarker = before.contains("加载") || before.contains("load", ignoreCase = true)
        val failMarker = after.contains("失败") || after.contains("fail", ignoreCase = true)
        return loadMarker && failMarker
    }

    private fun cleanPath(raw: String): String {
        var p = raw.trim().trim('"', '\'', ',', ';', ')', '(', '：', ':')
        p = p.replace("[INTERNAL-PATH]", "")
        p = p.replace('\\', '/')
        p = p.removePrefix("[mod]/")
        p = p.trimStart('/')
        return p.trimEnd(':', '.')
    }

    private fun resolveBySuffix(path: String, modDir: File, files: List<File>): List<File> {
        val segments = path.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return emptyList()
        val modName = modDir.name
        val normalized = segments.dropWhile { it.equals(modName, ignoreCase = true) }.joinToString("/")
        if (normalized.isBlank()) return emptyList()
        val lower = normalized.lowercase(Locale.ROOT)
        val exactSuffix = files.filter { file ->
            val rel = runCatching { file.relativeTo(modDir).invariantSeparatorsPath }.getOrDefault(file.name).lowercase(Locale.ROOT)
            rel == lower || rel.endsWith("/$lower")
        }
        if (exactSuffix.isNotEmpty()) {
            return exactSuffix.sortedBy { it.relativeTo(modDir).invariantSeparatorsPath.length }
        }
        // 仅文件名匹配（路径前缀被截断时）
        val fileName = segments.last().lowercase(Locale.ROOT)
        val byName = files.filter { it.name.lowercase(Locale.ROOT) == fileName }
        return byName.sortedBy {
            runCatching { it.relativeTo(modDir).invariantSeparatorsPath.length }.getOrDefault(Int.MAX_VALUE)
        }
    }

    private fun parseExplicitLine(message: String): Int? = parseExplicitLineInfo(message)?.first

    private fun parseExplicitLineInfo(message: String): Pair<Int, IntRange>? {
        for (regex in EXPLICIT_LINE_REGEXES) {
            val match = regex.find(message) ?: continue
            val n = match.groupValues[1].toIntOrNull() ?: continue
            if (n > 0) return n to match.range
        }
        return null
    }

    /** 去掉消息中出现的文件路径/文件名中的片段，避免把文件名错误匹配到某一行内容。 */
    private fun removePathTokens(message: String, targetFile: File?, modDir: File): String {
        var text = message
        PATH_REGEX.findAll(message).map { it.value }.forEach { text = text.replace(it, " ") }
        targetFile?.name?.let { text = text.replace(it, " ") }
        modDir.name.takeIf { it.isNotBlank() }?.let { text = text.replace(it, " ") }
        return text
    }

    private fun extractQuotedPhrases(message: String): List<String> {
        val out = LinkedHashSet<String>()
        SINGLE_QUOTE_REGEX.findAll(message).forEach { m ->
            val s = m.groupValues[1].trim()
            if (s.length >= 2) out.add(s)
        }
        DOUBLE_QUOTE_REGEX.findAll(message).forEach { m ->
            val s = m.groupValues[1].trim()
            if (s.length >= 2) out.add(s)
        }
        CHINESE_QUOTE_REGEX.findAll(message).forEach { m ->
            val s = m.groupValues[1].trim()
            if (s.length >= 2) out.add(s)
        }
        return out.toList()
    }

    private fun extractTokens(message: String): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        for (m in IDENTIFIER_REGEX.findAll(message)) {
            val raw = m.value
            val lower = raw.lowercase(Locale.ROOT)
            if (lower in STOP_WORDS) continue
            if (raw.length < 3 && !raw.contains('_')) continue
            // 带下划线/数字/长词权重更高
            val weight = when {
                raw.contains('_') -> 5
                raw.any { it.isDigit() } -> 3
                raw.length >= 6 -> 3
                else -> 2
            }
            counts[lower] = maxOf(counts[lower] ?: 0, weight)
        }
        return counts.entries.map { it.key to it.value }
    }

    /**
     * 返回最佳匹配行（1-based 行号、得分、行内高亮列范围）；忽略纯注释行。
     * 键行权重（≥40）远高于节标题（4），因此只定位到具体出错键，节标题仅在该键确实不存在时兜底。
     */
    private fun findBestLine(lines: List<String>, cues: MessageCues): LineHit? {
        if (cues.tokens.isEmpty() && cues.phrases.isEmpty() && cues.sections.isEmpty() && cues.keyPairs.isEmpty()) return null
        var currentSection = ""
        var best: LineHit? = null
        var bestScore = 0
        for ((index, rawLine) in lines.withIndex()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val headerMatch = SECTION_HEADER_REGEX.matchEntire(trimmed)
            if (headerMatch != null) {
                currentSection = headerMatch.groupValues[1].trim().lowercase(Locale.ROOT)
                if (currentSection in cues.sections && SCORE_SECTION_HEADER > bestScore) {
                    bestScore = SCORE_SECTION_HEADER
                    best = LineHit(index + 1, SCORE_SECTION_HEADER, 0, rawLine.length.coerceAtLeast(1))
                }
                continue
            }
            if (trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith(";")) continue
            val lower = rawLine.lowercase(Locale.ROOT)
            var score = 0
            val fullLen = rawLine.length.coerceAtLeast(1)
            var hiStart = 0
            var hiEnd = fullLen
            var hiScore = 0
            fun mark(start: Int, len: Int, strength: Int) {
                if (strength > hiScore && start >= 0 && len > 0) {
                    hiScore = strength
                    hiStart = start.coerceIn(0, fullLen - 1)
                    hiEnd = (start + len).coerceIn(hiStart + 1, fullLen)
                }
            }

            val assignmentMatch = ASSIGNMENT_REGEX.find(rawLine)
            val lineKey = assignmentMatch?.groupValues?.get(1)?.lowercase(Locale.ROOT).orEmpty()

            // 1) 结构化键（[section]key / 节：X，键：Y ...）
            for ((key, sec) in cues.keyPairs) {
                val keyScore = matchKeyScore(lineKey, key)
                if (keyScore > 0) {
                    var s = keyScore
                    if (sec != null && currentSection.isNotEmpty()) {
                        s += if (sec == currentSection) SCORE_SECTION_MATCH_BONUS else SCORE_SECTION_MISMATCH_PENALTY
                    }
                    if (s > 0) {
                        score += s
                        val span = locateKeySpan(rawLine, lineKey, key)
                        mark(span.first, span.second, s)
                    }
                } else {
                    val idx = indexOfKeyWord(lower, key)
                    if (idx >= 0) {
                        val s = SCORE_KEY_INLINE + (if (sec != null && sec == currentSection) 4 else 0)
                        score += s
                        mark(idx, key.length, s)
                    }
                }
            }

            // 2) 引号原文
            for (phrase in cues.phrases) {
                val lowerPhrase = phrase.lowercase(Locale.ROOT)
                val idx = lower.indexOf(lowerPhrase)
                if (idx >= 0) {
                    score += SCORE_PHRASE
                    mark(idx, phrase.length, SCORE_PHRASE)
                }
            }

            // 3) 标识符 / 配置键 token
            for ((token, weight) in cues.tokens) {
                val idx = indexOfKeyWord(lower, token)
                if (idx < 0) continue
                var s = weight
                val keyHit = lineKey == token || lineKey.endsWith(".$token")
                if (lineKey == token) s += 10 else if (lineKey.endsWith(".$token")) s += 8
                s += 1
                score += s
                if (keyHit) {
                    val kIdx = rawLine.indexOf(lineKey, ignoreCase = true).let { if (it >= 0) it else idx }
                    mark(kIdx, lineKey.length, s + 5)
                } else {
                    mark(idx, token.length, s)
                }
            }

            if (score <= 0) continue
            if (currentSection.isNotEmpty() && currentSection in cues.sections) score += SCORE_IN_SECTION

            val better = score > bestScore ||
                (cues.preferLast && score == bestScore && score > 0) ||
                (cues.preferLast && best == null && score > 0)
            if (better) {
                bestScore = score
                best = LineHit(index + 1, score, hiStart, hiEnd)
            }
        }
        return best
    }

    /** 行首键与消息键的匹配强度；0 表示不匹配。 */
    private fun matchKeyScore(lineKey: String, key: String): Int {
        if (lineKey.isEmpty() || key.isEmpty()) return 0
        if (lineKey == key) return SCORE_KEY_EXACT
        if (lineKey.endsWith(".$key")) return SCORE_KEY_CHILD
        val lastSegment = key.substringAfterLast('.')
        if (lastSegment != key && lineKey == lastSegment) return SCORE_KEY_SEGMENT
        if (key.endsWith(".$lineKey") && lineKey.length >= 3 && lineKey !in STOP_WORDS) return SCORE_KEY_PARENT
        return 0
    }

    private fun locateKeySpan(rawLine: String, lineKey: String, key: String): Pair<Int, Int> {
        val lower = rawLine.lowercase(Locale.ROOT)
        if (lineKey.isNotEmpty()) {
            val idx = lower.indexOf(lineKey)
            if (idx >= 0) return idx to lineKey.length
        }
        val idx = lower.indexOf(key)
        if (idx >= 0) return idx to key.length
        return 0 to rawLine.length.coerceAtLeast(1)
    }

    private fun indexOfKeyWord(lower: String, key: String): Int {
        var from = 0
        while (true) {
            val idx = lower.indexOf(key, from)
            if (idx < 0) return -1
            if (isWordBoundary(lower, idx, key.length)) return idx
            from = idx + 1
        }
    }

    private fun isWordBoundary(lower: String, start: Int, length: Int): Boolean {
        val end = start + length
        val beforeOk = start == 0 || !isIdentChar(lower[start - 1])
        val afterOk = end >= lower.length || !isIdentChar(lower[end])
        return beforeOk && afterOk
    }

    private fun isIdentChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '.'

    private fun readLinesSafe(file: File): List<String> = runCatching {
        file.readLines(Charsets.UTF_8)
    }.getOrElse { emptyList() }

    private fun readLinesCached(file: File, cache: MutableMap<File, List<String>>): List<String> =
        cache.getOrPut(file) { readLinesSafe(file) }
}