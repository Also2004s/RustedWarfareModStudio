package com.rwmodstudio.core.translation

import android.content.Context
import android.util.Log
import com.rwmodstudio.RwModApplication
import com.rwmodstudio.core.InheritanceCache
import com.rwmodstudio.core.InheritanceResolver
import com.rwmodstudio.core.RwmodPaths
import com.rwmodstudio.core.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class TranslationEngine private constructor() {

    companion object {
        private const val TAG = "TranslationEngine"
        // awaitReady 专职重试加载的最大次数与间隔（毫秒）。未加载成功前绝不返回就绪，防止半就绪状态写缓存。
        private const val LOAD_RETRY = 3
        private const val LOAD_RETRY_DELAY = 150L
        private val SECTION_PATTERN = Regex("""^(\s*)\[([^\]]+)\](\s*)$""")
        private val KV_PATTERN = Regex("""^(\s*)([^:=#\[]+?)([:=])(.*?)(\s*)$""")
        private val DEFINE_PATTERN = Regex("""^(\s*)@(define|global)\s+(\S+?)\s*:\s*(.*?)(\s*)$""", RegexOption.IGNORE_CASE)
        private val PERCENT_VARIABLE_REGEX = Regex("""%\{((?:[^$}]|\$\{[^}]*\})*?)\}""")
        private val EN_BOOLEANS = setOf("true", "false")
        private val ZH_BOOLEANS = setOf("真", "假")
        // 匹配作为独立 token 出现的中文布尔值（前面是 = 、( 、, 或行首，后面是 , 、) 、} 或行尾）
        // 用于翻译 spawnUnits 等参数列表及 %{...} 插值内的 真/假，如 gridAlign=真, skipIfOverlapping=真)、incompleteBuildings=真}
        private val ZH_BOOL_TOKEN_REGEX = Regex("""(?<=[=,\(])\s*(真|假)\s*(?=[,\)\}])""")
        // 匹配作为独立 token 出现的英文布尔值（不区分大小写）
        // 用于反向翻译 spawnUnits 等参数列表及 %{...} 插值内的 true/false，如 gridAlign=true, skipIfOverlapping=true)
        private val EN_BOOL_TOKEN_REGEX = Regex("""(?<=[=,\(])\s*(true|false)\s*(?=[,\)\}])""", RegexOption.IGNORE_CASE)
        // %{} 内部翻译时先把外层花括号从文本里摘掉，因此末尾的 真/假、true/false 右边直接是「块结尾」；
        // 这里补一个行尾边界，其余边界与上面保持一致。
        private val ZH_BOOL_TOKEN_AT_BLOCK_END_REGEX = Regex("""(?<=[=,\(])\s*(真|假)\s*(?=[,\)\}]|$)""")
        private val EN_BOOL_TOKEN_AT_BLOCK_END_REGEX = Regex("""(?<=[=,\(])\s*(true|false)\s*(?=[,\)\}]|$)""", RegexOption.IGNORE_CASE)
        private const val BLOCK_PH_OPEN = '\uE102'
        private const val BLOCK_PH_CLOSE = '\uE103'

        private var instance: TranslationEngine? = null

        fun getInstance(): TranslationEngine {
            return instance ?: TranslationEngine().also { instance = it }
        }
    }

    private val translationDict = TranslationDict()
    private val codeReference = CodeReferenceRepository()
    private val snippetRepo = SnippetRepository()
    private var blocklist = TranslationBlocklist()

    @Volatile
    private var appContext: Context? = null

    /** 返回已加载的应用 Context（未加载时为 null），供补全表生成等读取 assets 数据 */
    fun getAppContext(): Context? = appContext

    private val loadMutex = Mutex()

    val isLoaded: Boolean get() = translationDict.isLoaded
    val isReferenceLoaded: Boolean get() = codeReference.isLoaded
    val isSnippetLoaded: Boolean get() = snippetRepo.isLoaded

    var stats = TranslationStats()
        private set

    data class TranslationStats(
        var filesProcessed: Int = 0, var sectionsTranslated: Int = 0,
        var keysTranslated: Int = 0, var linesTranslated: Int = 0
    )

    suspend fun load(context: Context) {
        if (isLoaded) return
        loadMutex.withLock {
            if (isLoaded) return
            withContext(Dispatchers.IO) {
                appContext = context.applicationContext
                // 先载翻译字典再读屏蔽词：屏蔽词加载时会按字典做中英去重，需字典先就绪
                translationDict.loadFromAssets(context)
                loadBlocklist(context)
                // 查重禁用词 / 资源名白名单：必须在字典加载后注入（setter 内部会重编译匹配规则）
                applyTranslationBlockSettings()
                migrateTranslationBlockDefaults()
                ensureCodeReferenceGenerated(context)
                codeReference.loadFromAssets(context)
                snippetRepo.load(context)
            }
        }
    }

    /**
     * 把「翻译禁用管理」的设置注入字典：查重禁用词 + 资源名白名单开关。
     * 开关/白名单变更后由调用方重新调用本方法，并配合缓存重建。
     */
    fun applyTranslationBlockSettings() {
        // 一次性注入（禁用词 + 资源名开关 + 白名单），只重编译一次匹配规则
        translationDict.setTranslationBlocks(
            DisabledWords.words(),
            com.rwmodstudio.core.SettingsManager.devTranslationBlockResource,
            ResourceNameWhitelist.names()
        )
    }

    /**
     * 一次性迁移：四类「禁用翻译」默认开启 / 白名单语义调整后，旧设置下生成的翻译缓存
     * 仍含旧规则的译文，必须清掉并按新规则重建。
     * 清理全部成功后才写版本号，失败留待下次启动重试。
     */
    private fun migrateTranslationBlockDefaults() {
        if (SettingsManager.translationBlockDefaultsVersion >= 2) return
        try {
            SearchTranslationCache.clearTranslationOnly()
            InheritanceCache.clearAll()
            InheritanceResolver.clearSymbolMemo()
            SettingsManager.translationBlockDefaultsVersion = 2
        } catch (e: Exception) {
            Log.w(TAG, "migrate translation block defaults failed: ${e.message}")
        }
    }

    /**
     * 等待翻译引擎完全加载就绪。
     *
     * - 已就绪：立即返回 true。
     * - 未就绪：阻塞等待/触发 [load]，[load] 幂等 + Mutex 串行可重入，并发调用者会在锁上排队，
     *   前一个加载完成后统一放行（等而非跳过）。
     * - 加载失败/仍未就绪：自动重新触发加载重试 [LOAD_RETRY] 次，每次间隔 [LOAD_RETRY_DELAY]。
     * - 判定依据是 [isLoaded] 真实就绪标志，绝不返回半就绪状态。
     *
     * 调用方必须在此返回 true 后才允许执行翻译并写入缓存；返回 false 表示专职重试后仍未就绪，
     * 调用方只能回退原文、严禁把英文/原文当作缓存写入。
     */
    suspend fun awaitReady(): Boolean {
        if (isLoaded) return true
        val ctx = appContext ?: RwModApplication.getInstance().applicationContext
        repeat(LOAD_RETRY) { attempt ->
            if (isLoaded) return true
            try {
                load(ctx)
            } catch (e: Exception) {
                Log.w(TAG, "awaitReady load attempt ${attempt + 1}/$LOAD_RETRY failed: ${e.message}")
            }
            if (!isLoaded) delay(LOAD_RETRY_DELAY)
        }
        Log.e(TAG, "awaitReady: engine NOT ready after $LOAD_RETRY attempts")
        return false
    }

    /**
     * 若验证码不匹配或 files/data/code_reference.json 不存在，
     * 则直接把 assets/data/code_reference.json（中文主表）复制到 files 目录。
     * 不再从 data/raw/ 英文 raw 数据生成。
     */
    private suspend fun ensureCodeReferenceGenerated(context: Context) {
        try {
            val filesRef = RwmodPaths.codeReferenceFile
            val code = SettingsManager.readVerifyCode(SettingsManager.VERIFY_CODE_REFERENCE)
            if (code != SettingsManager.CODE_REFERENCE_VERIFY_CODE || !filesRef.exists()) {
                filesRef.parentFile?.mkdirs()
                context.assets.open("data/code_reference.json").use { input ->
                    filesRef.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                SettingsManager.writeVerifyCode(SettingsManager.VERIFY_CODE_REFERENCE, SettingsManager.CODE_REFERENCE_VERIFY_CODE)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to ensure code reference generated", e)
        }
    }

    fun loadBlocklist(context: Context) {
        blocklist = TranslationBlocklist.load(context)
    }

    fun resetBlocklist(context: Context): Boolean {
        val default = TranslationBlocklist()
        val ok = TranslationBlocklist.save(context, default)
        if (ok) blocklist = default
        return ok
    }

    fun getBlocklist(): TranslationBlocklist = blocklist

    fun setBlocklistEnabled(context: Context, enabled: Boolean): Boolean {
        val updated = blocklist.copy(enabled = enabled)
        val ok = TranslationBlocklist.save(context, updated)
        if (ok) blocklist = updated
        return ok
    }

    fun updateBlocklistKeys(context: Context, keys: List<String>): Boolean {
        val updated = blocklist.copy(keys = keys)
        val ok = TranslationBlocklist.save(context, updated)
        if (ok) blocklist = updated
        return ok
    }

    fun updateBlocklistCategories(
        context: Context,
        textFieldKeys: List<String>,
        propertyKeys: List<String>
    ): Boolean {
        val updated = blocklist.copy(
            textFieldKeys = textFieldKeys.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            propertyKeys = propertyKeys.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            categoryVersion = BlocklistCategories.VERSION
        )
        val ok = TranslationBlocklist.save(context, updated)
        if (ok) blocklist = updated
        return ok
    }

    fun updateBlocklistFlags(
        context: Context,
        blockVariables: Boolean,
        blockAtTokens: Boolean,
        blockFileNames: Boolean,
        blockQuotedDictWords: Boolean,
        forcePercentVariables: Boolean,
        textFieldOptimize: Boolean = blocklist.textFieldOptimize,
        propertyMisplacementBlock: Boolean = blocklist.propertyMisplacementBlock
    ): Boolean {
        val updated = blocklist.copy(
            blockVariables = blockVariables,
            blockAtTokens = blockAtTokens,
            blockFileNames = blockFileNames,
            blockQuotedDictWords = blockQuotedDictWords,
            forcePercentVariables = forcePercentVariables,
            textFieldOptimize = textFieldOptimize,
            propertyMisplacementBlock = propertyMisplacementBlock
        )
        val ok = TranslationBlocklist.save(context, updated)
        if (ok) blocklist = updated
        return ok
    }

    /** 单独开关属性错位屏蔽（查重提示里一键开启用） */
    fun setPropertyMisplacementBlock(context: Context, enabled: Boolean): Boolean {
        val updated = blocklist.copy(propertyMisplacementBlock = enabled)
        val ok = TranslationBlocklist.save(context, updated)
        if (ok) blocklist = updated
        return ok
    }

    fun isEnglishIni(text: String): Boolean {
        val lines = text.lines().filter { val t = it.trim(); t.isNotEmpty() && !t.startsWith("#") }
        if (lines.isEmpty()) return false
        var englishCount = 0; var chineseCount = 0
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                val baseName = trimmed.substring(1, trimmed.length - 1).split("_").firstOrNull() ?: trimmed
                if (translationDict.getSectionTranslation(baseName) != baseName) englishCount++
                else if (translationDict.getSectionTranslationBack(baseName) != baseName) chineseCount++
                continue
            }
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx > 0) {
                val key = trimmed.substring(0, colonIdx).trim()
                if (translationDict.getTranslation(key) != key) englishCount++
                else if (translationDict.getTranslationBack(key) != key) chineseCount++
            }
        }
        return englishCount > chineseCount
    }

    fun translateToChinese(englishText: String, autoSpace: Boolean = true): String {
        stats = TranslationStats()
        return processLines(englishText.lines(), autoSpace, enToZh = true)
            .joinToString("\n")
    }

    /**
     * 强制翻译单行（英→中），忽略屏蔽词。
     * 用于行尾灯泡点亮后的即时翻译。
     */
    fun translateLineToChineseForce(line: String, autoSpace: Boolean = true): String {
        val stripped = line.trim()
        if (stripped.isEmpty() || stripped.startsWith("#") || stripped.startsWith(";")) return line
        val sectionMatch = SECTION_PATTERN.matchEntire(line)
        if (sectionMatch != null) return translateSectionToChinese(sectionMatch)
        val kvMatch = KV_PATTERN.matchEntire(line)
        if (kvMatch != null) return translateKVToChinese(kvMatch, autoSpace, force = true)
        return line
    }

    private fun translateSectionToChinese(match: MatchResult): String {
        val (indent, sectionName, trailing) = match.destructured
        var cleanName = sectionName; var comment = ""
        if (sectionName.contains("#")) {
            val p = sectionName.split("#", limit = 2)
            cleanName = p[0].trim()
            comment = "#" + p[1]
        }
        if (cleanName.startsWith("global_resource_")) { translationDict.recordEntry(cleanName); stats.sectionsTranslated++; return "${indent}[全局资源_${cleanName.removePrefix("global_resource_")}]${trailing}${comment}" }
        val translated = translateSectionName(cleanName)
        if (translated != cleanName) { translationDict.recordEntry(cleanName); stats.sectionsTranslated++; return "${indent}[${translated}]${trailing}${comment}" }
        return "${indent}[${cleanName}]${trailing}${comment}"
    }

    /** 引擎已有的节名翻译逻辑：查字典 → 按_拆分翻译前缀（与translateSectionToChinese一致） */
    private fun translateSectionName(name: String): String {
        val direct = translationDict.getSectionTranslation(name)
        if (direct != name) return direct
        if (name.contains("_")) {
            val p = name.split("_", limit = 2)
            val tp = translationDict.getSectionTranslation(p[0])
            if (tp != p[0]) return "${tp}_${p[1]}"
        }
        return name
    }

    /** 中→英 节名反向翻译（与translateSectionToEnglish一致） */
    private fun translateSectionNameBack(name: String): String {
        val direct = translationDict.getSectionTranslationBack(name)
        if (direct != name) return direct
        if (name.contains("_")) {
            val p = name.split("_", limit = 2)
            val tp = translationDict.getSectionTranslationBack(p[0])
            if (tp != p[0]) return "${tp}_${p[1]}"
        }
        return name
    }

    private fun translateKVToChinese(
        match: MatchResult,
        autoSpace: Boolean = true,
        force: Boolean = false,
        block: NameProtector.Options = NameProtector.Options.current(),
        shieldFix: Boolean = isShieldFixEnabled()
    ): String {
        val (indent, key, separator, value, trailing) = match.destructured
        val cleanKey = key.trim(); var cleanValue = value.trim(); var comment = ""
        val commentCut = if (shieldFix) TranslationDomainProcessor.findCommentStart(cleanValue) else cleanValue.indexOf('#')
        if (commentCut >= 0) {
            val rawValue = cleanValue
            cleanValue = rawValue.substring(0, commentCut).trim()
            comment = "#" + rawValue.substring(commentCut + 1)
        }
        // 资源名/标签/内存名/变量名原位保护：翻译链路里这些名字出现的位置保持原文
        val (protectedValue, namePh) = NameProtector.protect(cleanValue, englishKeyOf(cleanKey), block, ::isWhitelistedResourceName)
        val translatedKey = translationDict.getTranslation(cleanKey)
        if (translatedKey != cleanKey) {
            translationDict.recordEntry(cleanKey)
            stats.keysTranslated++
        }
        // @copyFromSection / 复制节 的值是节名，走引擎已有的节名翻译逻辑（两种语言形式都匹配）
        val translatedValue = if (cleanKey == "@copyFromSection" || cleanKey == "复制节") {
            val sectionName = translateSectionName(cleanValue)
            if (sectionName != cleanValue) translationDict.recordEntry(cleanValue)
            sectionName
        } else if (shouldProtectValue(cleanKey, block)) {
            // 标签/内存名/变量名禁用翻译：值整体保持原文（键照常翻译）
            protectedValue
        } else if (shieldFix) {
            translateKvValueShieldFix(cleanKey, protectedValue, true, autoSpace, force)
        } else if (blocklist.enabled && blocklist.textFieldOptimize && isTextFieldKey(cleanKey)) {
            // 文本域命中：外层不翻，只按文本域规则处理 %{} 内部（str 引用字符串保护，其余代码照常翻）
            if (blocklist.forcePercentVariables) translatePercentVariablesForTextField(protectedValue, true) else protectedValue
        } else if (!force && shouldBlockKey(cleanKey)) {
            // key 被屏蔽时 value 整体不翻译；若开启 %{} 强制翻译，则仅翻译 %{} 内部
            if (blocklist.forcePercentVariables) translatePercentVariables(protectedValue, true, autoSpace) else protectedValue
        } else {
            translateValue(protectedValue, true, autoSpace)
        }
        return "${indent}${translatedKey}${separator}${NameProtector.restore(translatedValue, namePh)}${comment}"
    }

    /** 判断 key 是否命中「文本域」分类（支持中英双向、语言后缀、编号段归一） */
    private fun isTextFieldKey(key: String): Boolean {
        val raw = key.trim()
        if (raw.isEmpty()) return false
        val keys = blocklist.textFieldKeys
        if (keys.isEmpty()) return false
        val en = translationDict.getTranslationBackUnfiltered(raw)
        if (BlocklistCategories.matchesTextField(raw, keys)) return true
        if (en != raw && en.isNotBlank() && BlocklistCategories.matchesTextField(en, keys)) return true
        val zh = translationDict.getTranslation(raw)
        if (zh != raw && zh.isNotBlank() && BlocklistCategories.matchesTextField(zh, keys)) return true
        return false
    }

    /**
     * 判断 key 是否需要屏蔽 value 翻译。
     * 不仅检查 key 本身是否在屏蔽词列表中，还检查其中文或英文翻译形式。
     */
    private fun shouldBlockKey(key: String): Boolean {
        if (!blocklist.enabled) return false
        val trimmed = key.trim()
        if (trimmed in blocklist.keys) return true
        val translatedZh = translationDict.getTranslation(trimmed)
        if (translatedZh != trimmed && translatedZh in blocklist.keys) return true
        val translatedEn = translationDict.getTranslationBack(trimmed)
        if (translatedEn != trimmed && translatedEn in blocklist.keys) return true
        // 对 @xxx aaa 或 @xxx aaa:aaa 形式的 key，直接屏蔽其 value 翻译
        if (Regex("""@\w+\s+\S+""").matches(trimmed)) return true
        return false
    }

    /**
     * 「翻译禁用管理」按声明位置保护：命中时该行的 value 整体保持原文（key 照常翻译）。
     *
     * - 标签：标签属性（中英键名都识别）的值是标签名；
     * - 内存：`@memory 名字:类型` 行、`defineUnitMemory` 行的变量名；
     * - 变量：`@global` / `@define` 声明的变量名（值里出现的变量名也不翻译）。
     */
    private fun shouldProtectValue(key: String, block: NameProtector.Options): Boolean {
        val raw = key.trim()
        if (raw.isEmpty()) return false
        // 属性类型判定用「不过滤」的反查：白名单/禁用词不应影响属性识别
        val en = translationDict.getTranslationBackUnfiltered(raw).removePrefix("@").trim()
        val isTag = block.tag && CompletionShared.isTagProperty(en)
        val isMemory = block.memory &&
            (raw.startsWith("@memory", ignoreCase = true) || en.equals("defineUnitMemory", ignoreCase = true))
        val isVariable = block.variable &&
            (en.equals("defineUnitMemory", ignoreCase = true) ||
                raw.startsWith("@define", ignoreCase = true) ||
                raw.startsWith("@global", ignoreCase = true))
        return isTag || isMemory || isVariable
    }

    fun translateToEnglish(chineseText: String, autoSpace: Boolean = true): String {
        return processLines(chineseText.lines(), autoSpace, enToZh = false)
            .joinToString("\n")
    }

    /**
     * 中→英翻译，支持指定行号强制翻译（跳过屏蔽词）。
     *
     * @param forcedLineIndices 0-based 行号集合，这些行会忽略屏蔽词进行翻译。
     */
    fun translateToEnglish(chineseText: String, autoSpace: Boolean = true, forcedLineIndices: Set<Int>): String {
        return processLines(chineseText.lines(), autoSpace, enToZh = false, forcedLineIndices)
            .joinToString("\n")
    }

    /**
     * 统一处理所有行：识别 key:"""...""" 多行字符串，保持真实换行并走完整 value 翻译流程。
     */
    private fun processLines(
        lines: List<String>,
        autoSpace: Boolean,
        enToZh: Boolean,
        forcedLineIndices: Set<Int> = emptySet(),
        blockOverride: NameProtector.Options? = null
    ): List<String> {
        val result = mutableListOf<String>()
        // 四个开关一次取齐，整份文件翻译共用（避免每个值重复读设置、放大锁竞争）
        val block = blockOverride ?: NameProtector.Options.current()
        val shieldFix = isShieldFixEnabled()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            // 统计时记录当前行号（无收集器时为空操作）
            translationDict.setCollectLine(i + 1)
            val force = i in forcedLineIndices

            // 空行 / 注释
            val stripped = line.trim()
            if (stripped.isEmpty() || stripped.startsWith("#") || stripped.startsWith(";")) {
                result.add(line)
                i++
                continue
            }

            // Section
            val sectionMatch = SECTION_PATTERN.matchEntire(line)
            if (sectionMatch != null) {
                result.add(
                    if (enToZh) translateSectionToChinese(sectionMatch)
                    else translateSectionToEnglish(sectionMatch)
                )
                i++
                continue
            }

            // @define / @global name:value
            val defineMatch = DEFINE_PATTERN.matchEntire(line)
            if (defineMatch != null) {
                val (indent, keyword, name, value, trailing) = defineMatch.destructured
                val (protectedValue, namePh) = NameProtector.protect(value, "@$keyword", block, ::isWhitelistedResourceName)
                val translatedRaw = if (shieldFix) translateValueShieldFix(protectedValue, enToZh, autoSpace)
                    else translateValue(protectedValue, enToZh, autoSpace)
                val translatedValue = NameProtector.restore(translatedRaw, namePh)
                result.add("${indent}@${keyword} ${name}:${translatedValue}${trailing}")
                i++
                continue
            }

            // Key-value
            val kvMatch = KV_PATTERN.matchEntire(line)
            if (kvMatch != null) {
                val (indent, key, separator, value, trailing) = kvMatch.destructured
                val trimmedValue = value.trimStart()

                // 普通 key-value（不以 """ 开头）
                if (!trimmedValue.startsWith("\"\"\"")) {
                    result.add(
                        if (enToZh) translateKVToChinese(kvMatch, autoSpace, force, block, shieldFix)
                        else translateKVToEnglish(kvMatch, autoSpace, force, block, shieldFix)
                    )
                    i++
                    continue
                }

                // 多行字符串 key:"""..."""
                val translatedKey = translateKey(key.trim(), enToZh)
                val openLen = 3
                val firstCloseIdx = trimmedValue.indexOf("\"\"\"", startIndex = openLen)

                if (firstCloseIdx != -1) {
                    // 同一行内闭合
                    val content = trimmedValue.substring(openLen, firstCloseIdx)
                    val rest = trimmedValue.substring(firstCloseIdx + openLen)
                    val translatedContent = translateMultilineContent(content, key.trim(), enToZh, block, shieldFix)
                    result.add("${indent}${translatedKey}${separator}\"\"\"${translatedContent}\"\"\"${rest}${trailing}")
                    i++
                    continue
                }

                // 跨真实换行：收集完整内容后统一翻译，再按原始行结构还原
                val collected = StringBuilder(trimmedValue.substring(openLen))
                var j = i + 1
                while (j < lines.size) {
                    val cont = lines[j]
                    collected.append('\n').append(cont)
                    if (cont.contains("\"\"\"")) break
                    j++
                }
                val fullContent = collected.toString()
                val closeIdx = fullContent.indexOf("\"\"\"")
                if (closeIdx == -1) {
                    // 未找到闭合，按原样保留整行
                    result.add(line)
                    i++
                    continue
                }
                val beforeClose = fullContent.substring(0, closeIdx)
                val afterClose = fullContent.substring(closeIdx + openLen)
                val translatedBeforeClose = translateMultilineContent(beforeClose, key.trim(), enToZh, block, shieldFix)
                val translatedLines = translatedBeforeClose.lines()
                when (translatedLines.size) {
                    0 -> result.add("${indent}${translatedKey}${separator}\"\"\"\"\"\"${afterClose}${trailing}")
                    1 -> result.add("${indent}${translatedKey}${separator}\"\"\"${translatedLines[0]}\"\"\"${afterClose}${trailing}")
                    else -> {
                        result.add("${indent}${translatedKey}${separator}\"\"\"${translatedLines[0]}")
                        for (k in 1 until translatedLines.size - 1) {
                            result.add(translatedLines[k])
                        }
                        result.add("${translatedLines.last()}\"\"\"${afterClose}${trailing}")
                    }
                }
                i = j + 1
                continue
            }

            // 未匹配任何规则（非标准 INI 行），用词典做文本级翻译
            // 名字位置（资源名/标签/内存名/变量名）同样保护，避免自由文本里的引用被译掉
            val (protectedLine, namePh) = NameProtector.protect(line, "", block, ::isWhitelistedResourceName)
            val translatedLine = if (shieldFix) translateSingleValueShieldFix(protectedLine, enToZh)
                else translationDict.translateInText(protectedLine, enToZh)
            result.add(NameProtector.restore(translatedLine, namePh))
            i++
        }
        return result
    }

    private fun translateKey(key: String, enToZh: Boolean): String {
        return if (enToZh) translationDict.getTranslation(key) else translationDict.getTranslationBack(key)
    }

    private fun translateSectionToEnglish(match: MatchResult): String {
        val (indent, sectionName, trailing) = match.destructured
        var cleanName = sectionName; var comment = ""
        if (sectionName.contains("#")) {
            val p = sectionName.split("#", limit = 2)
            cleanName = p[0].trim()
            comment = "#" + p[1]
        }
        if (cleanName.startsWith("全局资源_")) { translationDict.recordEntry(cleanName); return "${indent}[global_resource_${cleanName.removePrefix("全局资源_")}]${trailing}${comment}" }
        val translated = translationDict.getSectionTranslationBack(cleanName)
        if (translated != cleanName) { translationDict.recordEntry(cleanName); return "${indent}[${translated}]${trailing}${comment}" }
        if (cleanName.contains("_")) { val p = cleanName.split("_", limit = 2); val tp = translationDict.getSectionTranslationBack(p[0]); if (tp != p[0]) return "${indent}[${tp}_${p[1]}]${trailing}${comment}" }
        return "${indent}[${cleanName}]${trailing}${comment}"
    }

    private fun translateKVToEnglish(
        match: MatchResult,
        autoSpace: Boolean = true,
        force: Boolean = false,
        block: NameProtector.Options = NameProtector.Options.current(),
        shieldFix: Boolean = isShieldFixEnabled()
    ): String {
        val (indent, key, separator, value, trailing) = match.destructured
        val cleanKey = key.trim(); var cleanValue = value.trim(); var comment = ""
        val commentCut = if (shieldFix) TranslationDomainProcessor.findCommentStart(cleanValue) else cleanValue.indexOf('#')
        if (commentCut >= 0) {
            val rawValue = cleanValue
            cleanValue = rawValue.substring(0, commentCut).trim()
            comment = "#" + rawValue.substring(commentCut + 1)
        }
        // 资源名/标签/内存名/变量名原位保护：翻译链路里这些名字出现的位置保持原文
        val (protectedValue, namePh) = NameProtector.protect(cleanValue, englishKeyOf(cleanKey), block, ::isWhitelistedResourceName)
        val translatedKey = translationDict.getTranslationBack(cleanKey)
        if (translatedKey != cleanKey) translationDict.recordEntry(cleanKey)
        // @copyFromSection / 复制节 的值是节名，走引擎已有的节名反向翻译逻辑（两种语言形式都匹配）
        val translatedValue = if (cleanKey == "复制节" || cleanKey == "@copyFromSection") {
            val sectionName = translateSectionNameBack(cleanValue)
            if (sectionName != cleanValue) translationDict.recordEntry(cleanValue)
            sectionName
        } else if (shouldProtectValue(cleanKey, block)) {
            // 标签/内存名/变量名禁用翻译：值整体保持原文（键照常翻译）
            protectedValue
        } else if (shieldFix) {
            translateKvValueShieldFix(cleanKey, protectedValue, false, autoSpace, force)
        } else if (blocklist.enabled && blocklist.textFieldOptimize && isTextFieldKey(cleanKey)) {
            // 文本域命中：外层不翻，只按文本域规则处理 %{} 内部（str 引用字符串保护，其余代码照常翻）
            if (blocklist.forcePercentVariables) translatePercentVariablesForTextField(protectedValue, false) else protectedValue
        } else if (!force && shouldBlockKey(cleanKey)) {
            // key 被屏蔽时 value 整体不翻译；若开启 %{} 强制翻译，则仅翻译 %{} 内部
            if (blocklist.forcePercentVariables) translatePercentVariables(protectedValue, false, autoSpace) else protectedValue
        } else {
            translateValue(protectedValue, false, autoSpace)
        }
        // 保留原始分隔符（含空格），autoSpace关闭时不做任何修改
        return "${indent}${translatedKey}${separator}${NameProtector.restore(translatedValue, namePh)}${comment}"
    }

    /**
     * 多行字符串内容翻译：与单行 value 的屏蔽逻辑对齐。
     * key 被屏蔽时，根据「跳过对 %{} 屏蔽」开关决定是否仅翻译 %{} 内部；
     * key 未被屏蔽时，走完整 value 翻译流程。
     */
    private fun translateMultilineContent(
        content: String,
        key: String,
        enToZh: Boolean,
        block: NameProtector.Options,
        shieldFix: Boolean = isShieldFixEnabled()
    ): String {
        // 多行文本里同样可能引用资源名/内存名/变量，先做名字保护再翻译
        val (protectedContent, namePh) = NameProtector.protect(content, englishKeyOf(key), block, ::isWhitelistedResourceName)
        val translated = if (shieldFix) {
            if (shouldProtectValue(key, block)) {
                protectedContent
            } else if (blocklist.enabled && blocklist.textFieldOptimize &&
                (isTextFieldKey(key) || BlocklistCategories.isCustomTextFieldValue(protectedContent))) {
                translateTextFieldValueShieldFix(protectedContent, enToZh)
            } else if (shouldBlockKey(key)) {
                translateTextFieldValueShieldFix(protectedContent, enToZh)
            } else {
                translateSingleValueShieldFix(protectedContent, enToZh)
            }
        } else if (blocklist.enabled && blocklist.textFieldOptimize &&
            (isTextFieldKey(key) || BlocklistCategories.isTextFieldValue(protectedContent))) {
            if (blocklist.forcePercentVariables) translatePercentVariablesForTextField(protectedContent, enToZh) else protectedContent
        } else if (shouldBlockKey(key)) {
            if (blocklist.forcePercentVariables) translatePercentVariableSingle(protectedContent, enToZh)
            else protectedContent
        } else {
            translateSingleValue(protectedContent, enToZh)
        }
        return NameProtector.restore(translated, namePh)
    }

    /** 属性名转英文（用于判断资源/内存等属性上下文；不过滤禁用词/白名单，翻译不了的保持原样） */
    private fun englishKeyOf(key: String): String =
        translationDict.getTranslationBackUnfiltered(key.trim()).removePrefix("@").trim()

    /** 白名单里的资源名允许翻译：英文名直接命中，中文名先反查英文再判断 */
    private fun isWhitelistedResourceName(token: String): Boolean {
        val t = token.trim()
        if (t.isEmpty()) return false
        if (t.lowercase() in ResourceNameWhitelist.names()) return true
        val en = translationDict.getTranslationBackUnfiltered(t)
        return en != t && en.lowercase() in ResourceNameWhitelist.names()
    }

    /**
     * 统计一段 INI 文本按「英→中」翻译时的词条数，并列出被四类禁用保护跳过的词条。
     * 与真实翻译共用行分类、属性保护与禁用判断；不生成译文。
     */
    data class SkippedOccurrence(val word: String, val line: Int, val category: String)

    data class EntryCountResult(
        val translated: Int,
        val skipped: Int,
        /** 被跳过的词条，每出现一次一条（line 为文件内 1 基行号） */
        val skippedOccurrences: List<SkippedOccurrence>
    )

    fun countEnToZhEntriesDetailed(text: String): EntryCountResult {
        if (text.isEmpty()) return EntryCountResult(0, 0, emptyList())
        val onBlock = NameProtector.Options.current()
        val offBlock = NameProtector.Options(false, false, false, false)
        val lines = text.lines()

        // 真实翻译两遍（英→中）：开关全开 / 全关
        val onEnZh = translateCollected(text, onBlock, enToZh = true)
        val offEnZh = translateCollected(text, offBlock, enToZh = true)
        // 中→英方向也要算：中文名字在“显示中文”时不会被翻，但保存反译时会被禁用跳过
        val onZhEn = translateCollected(text, onBlock, enToZh = false)
        val offZhEn = translateCollected(text, offBlock, enToZh = false)

        val skipped = mutableListOf<SkippedOccurrence>()
        collectSkipped(offEnZh, onEnZh, lines, onBlock, skipped)
        collectSkipped(offZhEn, onZhEn, lines, onBlock, skipped)
        return EntryCountResult(onEnZh.size, skipped.size, skipped)
    }

    private fun collectSkipped(
        offHits: List<Pair<String, Int>>,
        onHits: List<Pair<String, Int>>,
        lines: List<String>,
        block: NameProtector.Options,
        out: MutableList<SkippedOccurrence>
    ) {
        val remaining = HashMap<String, Int>()
        onHits.forEach { (word, _) -> remaining[word] = (remaining[word] ?: 0) + 1 }
        for ((word, line) in offHits) {
            val c = remaining[word] ?: 0
            if (c > 0) remaining[word] = c - 1
            else out.add(
                SkippedOccurrence(
                    word,
                    line,
                    classifySkipped(word, lines.getOrNull(line - 1) ?: "", block)
                )
            )
        }
    }

    /** 用真实翻译跑一遍并收集实际应用的词条（开关由 block 决定，不写盘/不读写缓存） */
    private fun translateCollected(
        text: String,
        block: NameProtector.Options,
        enToZh: Boolean
    ): List<Pair<String, Int>> {
        translationDict.startEntryCollection()
        return try {
            processLines(text.lines(), false, enToZh = enToZh, blockOverride = block)
            translationDict.finishEntryCollection()
        } catch (e: Exception) {
            translationDict.finishEntryCollection()
            throw e
        }
    }

    /** 按词条在行内的位置/所属属性判定跳过来源，供页面按来源拆分显示 */
    private fun classifySkipped(word: String, line: String, block: NameProtector.Options): String {
        val esc = Regex.escape(word)
        if (Regex("(?:资源|resource)\\s*\\.\\s*$esc", RegexOption.IGNORE_CASE).containsMatchIn(line)) return "资源名"
        if (Regex("(?:内存|memory)\\s*\\.\\s*$esc", RegexOption.IGNORE_CASE).containsMatchIn(line)) return "内存名"
        if (line.contains("\${$word}") || line.contains("\${$word.")) return "变量名"
        if (Regex("(有标签|需标签|有全局标签|行动标签|消息标签|withTag|withActionTag|includes|hasTag|globalTag|messageTag|actionTag)\\s*=\\s*['\"]?$esc", RegexOption.IGNORE_CASE).containsMatchIn(line)) return "标签"

        KV_PATTERN.matchEntire(line)?.let { m ->
            val key = m.groupValues[2].trim()
            val en = englishKeyOf(key)
            if (shouldProtectValue(key, block)) {
                if (CompletionShared.isTagProperty(en)) return "标签"
                if (en.equals("defineUnitMemory", true) || key.startsWith("@memory", true)) return "内存名"
                if (key.startsWith("@define", true) || key.startsWith("@global", true)) return "变量名"
            }
            if (CompletionShared.isResourceProperty(en)) return "资源名"
            if (en.equals("setUnitMemory", true) || en.equals("updateUnitMemory", true)) return "内存名"
        }
        // 白名单词在任意位置被词典过滤，都归资源名来源
        if (word.lowercase() in ResourceNameWhitelist.names()) return "资源名"
        return "其他"
    }

    /**
     * 仅翻译 value 中的 %{...} 变量内部内容，其余部分保持不变。
     * 用于开启「跳过%{}变量」后，在被屏蔽的 key 中仍能强制翻译 %{} 内部。
     * 注意：不再按逗号切分，因为 %{} 内部可能包含逗号（如 select/max 表达式）。
     */
    private fun translatePercentVariables(value: String, enToZh: Boolean, autoSpace: Boolean): String {
        if (blocklist.enabled && blocklist.textFieldOptimize && BlocklistCategories.isTextFieldValue(value)) {
            return translatePercentVariablesForTextField(value, enToZh)
        }
        return translatePercentVariableSingle(value, enToZh)
    }

    private fun translatePercentVariableSingle(value: String, enToZh: Boolean): String {
        val matches = PERCENT_VARIABLE_REGEX.findAll(value).toList()
        if (matches.isEmpty()) return value
        val sb = StringBuilder()
        var lastEnd = 0
        for (match in matches) {
            sb.append(value.substring(lastEnd, match.range.first))
            val inner = match.groupValues[1]
            val translatedInner = translationDict.translateInText(inner, enToZh)
            // 翻译插值内部的内嵌布尔 token（如 incompleteBuildings=真}）：translateInText 的 \b
            // 边界对单字 真/假 不可靠，且 true/false 在 valueTranslations 而非 enToZh 字典，
            // 与 translateSingleValue 的布尔补救逻辑对齐。
            val boolInner = if (!enToZh) {
                ZH_BOOL_TOKEN_REGEX.replace(translatedInner) { match2 ->
                    translationDict.recordEntry(match2.groupValues[1])
                    translationDict.getValueTranslationBack(match2.groupValues[1])
                }
            } else {
                EN_BOOL_TOKEN_REGEX.replace(translatedInner) { match2 ->
                    translationDict.recordEntry(match2.groupValues[1])
                    translationDict.getValueTranslation(match2.groupValues[1].lowercase())
                }
            }
            sb.append("%{${boolInner}}")
            lastEnd = match.range.last + 1
        }
        sb.append(value.substring(lastEnd))
        return sb.toString()
    }

    /**
     * 文本域命中的 value：仅翻译 %{} 内部。
     * %{} 内部先套用现有保护开关（引号内翻译库词、${}、@xxx、扩展名），
     * 再加文本域专属保护：保护 str(...) 引用的字符串（不扩大到所有引号），
     * 最后套属性错位屏蔽；翻译完成后按相反顺序还原。
     */
    private fun translatePercentVariablesForTextField(value: String, enToZh: Boolean): String {
        val matches = PERCENT_VARIABLE_REGEX.findAll(value).toList()
        if (matches.isEmpty()) return value
        val sb = StringBuilder()
        var lastEnd = 0
        for (match in matches) {
            sb.append(value.substring(lastEnd, match.range.first))
            val inner = match.groupValues[1]
            val (strProtected, strPh) = BlocklistCategories.protectStrStrings(inner)
            val (quoteProtected, quotePh) = blocklist.protectQuotedDictWords(strProtected, ::isDictWord)
            val (fragProtected, fragPh) = blocklist.protectFragments(quoteProtected)
            val (propProtected, propPh) = if (blocklist.enabled && blocklist.propertyMisplacementBlock) {
                BlocklistCategories.maskMisplacedProperties(fragProtected, blocklist.propertyKeys)
            } else fragProtected to emptyMap()
            val translatedInner = translationDict.translateInText(propProtected, enToZh)
            val boolInner = if (!enToZh) {
                ZH_BOOL_TOKEN_REGEX.replace(translatedInner) { match2 ->
                    translationDict.recordEntry(match2.groupValues[1])
                    translationDict.getValueTranslationBack(match2.groupValues[1])
                }
            } else {
                EN_BOOL_TOKEN_REGEX.replace(translatedInner) { match2 ->
                    translationDict.recordEntry(match2.groupValues[1])
                    translationDict.getValueTranslation(match2.groupValues[1].lowercase())
                }
            }
            var restored = blocklist.restoreProtected(boolInner, propPh)
            restored = blocklist.restoreProtected(restored, fragPh)
            restored = blocklist.restoreProtected(restored, quotePh)
            restored = blocklist.restoreProtected(restored, strPh)
            sb.append("%{${restored}}")
            lastEnd = match.range.last + 1
        }
        sb.append(value.substring(lastEnd))
        return sb.toString()
    }

    private fun isShieldFixEnabled(): Boolean = SettingsManager.devTranslationShieldFix

    /**
     * 新屏蔽系统：key-value 的 value 入口。
     * 保持原有优先级：文本域字段 > 自定义屏蔽词字段 > 普通值。
     */
    private fun translateKvValueShieldFix(
        key: String,
        value: String,
        enToZh: Boolean,
        autoSpace: Boolean,
        force: Boolean
    ): String {
        if (blocklist.enabled && blocklist.textFieldOptimize && isTextFieldKey(key)) {
            return translateTextFieldValueShieldFix(value, enToZh)
        }
        if (!force && shouldBlockKey(key)) {
            // 自定义屏蔽词字段：外层不翻译；「跳过 %{} 变量」开启时只翻译 %{} 内部
            return translateTextFieldValueShieldFix(value, enToZh)
        }
        return translateValueShieldFix(value, enToZh, autoSpace)
    }

    /**
     * 新屏蔽系统：外层固定不翻译，只按开关处理 %{} 内部。
     * 用于文本域字段、值以 custom: 开头的普通值、被屏蔽 key 的值。
     */
    private fun translateTextFieldValueShieldFix(value: String, enToZh: Boolean): String {
        if (!blocklist.enabled) return translateSingleValueShieldFix(value, enToZh)
        if (!blocklist.forcePercentVariables) return value
        val masked = TranslationDomainProcessor.mask(
            value = value,
            initialRegion = TranslationDomainProcessor.Region.TEXT_FIELD,
            forcePercentVariables = true,
            textFieldOptimize = blocklist.textFieldOptimize,
            protectVariables = blocklist.blockVariables
        )
        val translated = translateMaskedValue(masked.text, enToZh)
        return TranslationDomainProcessor.restore(translated, masked.placeholders)
    }

    private fun translateValueShieldFix(value: String, enToZh: Boolean, autoSpace: Boolean): String {
        if (value.isEmpty()) return value
        // 保留旧有归类：custom: 开头的值仍按文本域处理（外层不翻，只处理 %{} 内部）
        if (blocklist.enabled && blocklist.textFieldOptimize && BlocklistCategories.isCustomTextFieldValue(value)) {
            return translateTextFieldValueShieldFix(value, enToZh)
        }
        // 逗号分隔多值：与旧规则相同，含 %{} 或引号时不切分
        if (value.contains(",") && !value.contains("%{") && !value.contains("\"") && !value.contains("'")) {
            val delimiter = if (autoSpace) ", " else ","
            return splitTopLevelCommas(value).joinToString(delimiter) {
                translateSingleValueShieldFix(it.trim(), enToZh)
            }
        }
        return translateSingleValueShieldFix(value, enToZh)
    }

    /** 新屏蔽系统：单值翻译，按最近区域屏蔽后交给原有词典/保护流程。 */
    private fun translateSingleValueShieldFix(value: String, enToZh: Boolean): String {
        if (value.isEmpty()) return value
        if (blocklist.enabled && blocklist.textFieldOptimize && BlocklistCategories.isCustomTextFieldValue(value)) {
            return translateTextFieldValueShieldFix(value, enToZh)
        }
        val enabled = blocklist.enabled
        val masked = TranslationDomainProcessor.mask(
            value = value,
            initialRegion = TranslationDomainProcessor.Region.NORMAL,
            forcePercentVariables = if (!enabled) true else blocklist.forcePercentVariables,
            textFieldOptimize = enabled && blocklist.textFieldOptimize,
            protectVariables = enabled && blocklist.blockVariables
        )
        val translated = translateMaskedValue(masked.text, enToZh)
        return TranslationDomainProcessor.restore(translated, masked.placeholders)
    }

    /**
     * 对已经按域屏蔽好的文本做原有翻译：
     * 属性错位屏蔽、布尔/特殊值、引号词保护、${}/@xxx/文件名保护、词典翻译、内嵌布尔。
     * 不再处理 %{} / str / custom / 文本域，避免与前面的域解析重复或冲突。
     */
    private fun translateMaskedValue(masked: String, enToZh: Boolean, inFullBlock: Boolean = false): String {
        if (masked.isEmpty()) return masked
        if (masked.indexOf("%{") < 0) {
            return translatePlainMaskedValue(masked, enToZh, inFullBlock)
        }
        // 把顶层 %{...} 先递归翻好并替换成占位符，再跟外层文本一起走精准保护/词典翻译：
        // 这样 %{} 内部的文字一定能翻到，外层文件名/@xxx 保护也仍能跨 %{} 识别完整 token，
        // 不会出现 \S+\.png 把裸 %{} 整段吞掉导致内部不翻译。
        val blocks = mutableListOf<String>()
        val combined = StringBuilder(masked.length)
        var i = 0
        var literalStart = 0
        while (i < masked.length) {
            if (masked[i] == '%' && i + 1 < masked.length && masked[i + 1] == '{') {
                val close = TranslationDomainProcessor.findMatchingBrace(masked, i + 1, masked.length)
                if (close >= 0) {
                    combined.append(masked, literalStart, i)
                    val inner = masked.substring(i + 2, close)
                    val translatedInner = translateMaskedValue(inner, enToZh, inFullBlock = true)
                    val idx = blocks.size
                    blocks.add("%{$translatedInner}")
                    combined.append(BLOCK_PH_OPEN).append(idx).append(BLOCK_PH_CLOSE)
                    i = close + 1
                    literalStart = i
                    continue
                }
            }
            i++
        }
        if (literalStart < masked.length) combined.append(masked, literalStart, masked.length)
        val translated = translatePlainMaskedValue(combined.toString(), enToZh, inFullBlock)
        return restoreBlockPlaceholders(translated, blocks)
    }

    private fun restoreBlockPlaceholders(text: String, blocks: List<String>): String {
        if (blocks.isEmpty() || text.indexOf(BLOCK_PH_OPEN) < 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == BLOCK_PH_OPEN) {
                var j = i + 1
                while (j < text.length && text[j] in '0'..'9') j++
                if (j > i + 1 && j < text.length && text[j] == BLOCK_PH_CLOSE) {
                    val idx = text.substring(i + 1, j).toIntOrNull()
                    if (idx != null && idx in blocks.indices) {
                        sb.append(blocks[idx])
                        i = j + 1
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    /**
     * 对已经按域屏蔽好的文本做原有翻译：
     * 属性错位屏蔽、布尔/特殊值、引号词保护、${}/@xxx/文件名保护、词典翻译、内嵌布尔。
     * 不再处理 %{} / str / custom / 文本域，避免与前面的域解析重复或冲突。
     *
     * @param inFullBlock 当前文本是 %{...} 内部（外层花括号已摘掉）：
     * 不做整值布尔/特殊值判断，内嵌布尔允许以块结尾作为右边界。
     */
    private fun translatePlainMaskedValue(masked: String, enToZh: Boolean, inFullBlock: Boolean): String {
        if (masked.isEmpty()) return masked
        val (propMaskedValue, propPlaceholders) = if (blocklist.enabled && blocklist.propertyMisplacementBlock) {
            BlocklistCategories.maskMisplacedProperties(masked, blocklist.propertyKeys)
        } else masked to emptyMap()
        fun restoreProp(s: String): String = blocklist.restoreProtected(s, propPlaceholders)

        val processed = propMaskedValue

        // 整值判断只对普通值生效；%{} 内部是表达式片段，不整段当布尔/特殊值处理
        if (!inFullBlock) {
            if (enToZh && processed.lowercase() in EN_BOOLEANS) {
                translationDict.recordEntry(processed)
                return restoreProp(translationDict.getValueTranslationBack(processed.lowercase()))
            }
            if (!enToZh && processed in ZH_BOOLEANS) {
                translationDict.recordEntry(processed)
                return restoreProp(translationDict.getValueTranslationBack(processed))
            }

            if (processed in translationDict.getSpecialValues()) {
                if (enToZh) translationDict.recordEntry(processed)
                return restoreProp(if (enToZh) translationDict.getValueTranslationBack(processed) else processed)
            }

            if (!enToZh) {
                val translated = translationDict.getValueTranslationBack(processed)
                if (translated != processed) {
                    translationDict.recordEntry(processed)
                    return restoreProp(translated)
                }
            }
        }

        val (quoteProtected, quotePlaceholders) = blocklist.protectQuotedDictWords(processed, ::isDictWord)
        val (protected, placeholders) = blocklist.protectFragments(quoteProtected)
        val translated = translationDict.translateInText(protected, enToZh)
        val zhBoolRegex = if (inFullBlock) ZH_BOOL_TOKEN_AT_BLOCK_END_REGEX else ZH_BOOL_TOKEN_REGEX
        val enBoolRegex = if (inFullBlock) EN_BOOL_TOKEN_AT_BLOCK_END_REGEX else EN_BOOL_TOKEN_REGEX
        val boolTranslated = if (!enToZh) {
            zhBoolRegex.replace(translated) { match ->
                translationDict.recordEntry(match.groupValues[1])
                translationDict.getValueTranslationBack(match.groupValues[1])
            }
        } else {
            enBoolRegex.replace(translated) { match ->
                translationDict.recordEntry(match.groupValues[1])
                translationDict.getValueTranslation(match.groupValues[1].lowercase())
            }
        }
        val restored = blocklist.restoreProtected(boolTranslated, placeholders)
        return restoreProp(blocklist.restoreProtected(restored, quotePlaceholders))
    }

    private fun translateValue(value: String, enToZh: Boolean, autoSpace: Boolean = true): String {
        if (isShieldFixEnabled()) return translateValueShieldFix(value, enToZh, autoSpace)
        if (value.isEmpty()) return value
        // custom: 或 str(...) 属于文本域：外层不翻，只按文本域规则处理 %{} 内部
        if (blocklist.enabled && blocklist.textFieldOptimize && BlocklistCategories.isTextFieldValue(value)) {
            return if (blocklist.forcePercentVariables) translatePercentVariablesForTextField(value, enToZh) else value
        }

        // 处理逗号分隔的多个值（如 "LAND, WATER, HOVER"）
        // 但如果值中包含 %{} 插值或引号，则不应按逗号切分，避免破坏表达式/字符串
        // 同时跳过括号内的逗号，避免破坏 spawnUnits 等属性的参数结构
        if (value.contains(",") && !value.contains("%{") && !value.contains("\"") && !value.contains("'")) {
            val delimiter = if (autoSpace) ", " else ","
            return splitTopLevelCommas(value).joinToString(delimiter) { translateSingleValue(it.trim(), enToZh) }
        }

        // 单值翻译
        return translateSingleValue(value, enToZh)
    }

    /**
     * 按顶层逗号切分，跳过括号内的逗号。
     * 例如 "模版(a=1, b=2), 模版(c=3, d=4)" 切分为 ["模版(a=1, b=2)", " 模版(c=3, d=4)"]
     */
    private fun splitTopLevelCommas(value: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var parenDepth = 0
        for (ch in value) {
            when (ch) {
                '(' -> { parenDepth++; current.append(ch) }
                ')' -> { if (parenDepth > 0) parenDepth--; current.append(ch) }
                ',' -> {
                    if (parenDepth == 0) {
                        result.add(current.toString())
                        current.clear()
                    } else {
                        current.append(ch)
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result
    }

    /**
     * 翻译单个value值
     * 与Python的 _translate_single_value 对齐
     */
    private fun translateSingleValue(value: String, enToZh: Boolean): String {
        // custom: 或 str(...) 属于文本域：外层不翻，只按文本域规则处理 %{} 内部
        if (blocklist.enabled && blocklist.textFieldOptimize && BlocklistCategories.isTextFieldValue(value)) {
            return if (blocklist.forcePercentVariables) translatePercentVariablesForTextField(value, enToZh) else value
        }
        // 属性错位屏蔽：值/文本里属性词后面不是冒号时，屏蔽该属性词本身（不翻）
        val (propMaskedValue, propPlaceholders) = if (blocklist.enabled && blocklist.propertyMisplacementBlock) {
            BlocklistCategories.maskMisplacedProperties(value, blocklist.propertyKeys)
        } else value to emptyMap()
        fun restoreProp(s: String): String = blocklist.restoreProtected(s, propPlaceholders)

        // 默认翻译 %{} 内部内容
        var processed = translatePercentVariableSingle(propMaskedValue, enToZh)

        // 处理布尔值（true/false 在 valueTranslations 中）
        if (enToZh && processed.lowercase() in EN_BOOLEANS) {
            translationDict.recordEntry(processed)
            return restoreProp(translationDict.getValueTranslationBack(processed.lowercase()))
        }
        if (!enToZh && processed in ZH_BOOLEANS) {
            translationDict.recordEntry(processed)
            return restoreProp(translationDict.getValueTranslationBack(processed))
        }

        // 处理特殊值（在 specialValues 中的英文值，如 LAND, WATER 等）
        // 注意必须区分方向：valueTranslations 是双向登记的（true↔真 写在同一处），
        // 中→英方向若仍去查「中文对应的英文」，会把本来就是英文目标值的 true/LAND 反查成「真」「陆地」，
        // 导致中文视图里粘贴的英文内容在保存时被写坏（true→真、LAND→陆地）。
        if (processed in translationDict.getSpecialValues()) {
            if (enToZh) translationDict.recordEntry(processed)
            return restoreProp(if (enToZh) translationDict.getValueTranslationBack(processed) else processed)
        }

        // 反向翻译时，检查 valueTranslations 中是否有对应的中文值（如 水面→WATER, 真→true）
        if (!enToZh) {
            val translated = translationDict.getValueTranslationBack(processed)
            if (translated != processed) {
                translationDict.recordEntry(processed)
                return restoreProp(translated)
            }
        }

        // 保护翻译库中已存在且被英文引号包裹的词，如 "跟随" / '跟随'
        val (quoteProtected, quotePlaceholders) = blocklist.protectQuotedDictWords(processed, ::isDictWord)

        // 保护 ${...} 变量和 @xxx token，避免被翻译
        val (protected, placeholders) = blocklist.protectFragments(quoteProtected)

        // 使用 translateInText 进行文本内翻译（和Python对齐）
        // 说明：\b 单词边界本身即可防 priceCredits 这类连写被拆译，无需在此做完全匹配。
        val translated = translationDict.translateInText(protected, enToZh)

        // 翻译内嵌的布尔值 token（如 spawnUnits 参数中的 gridAlign=真, skipIfOverlapping=真）
        // translateInText 使用 \b 单词边界，对单字 真/假 不可靠，且 true/false 在 valueTranslations 中而非 enToZh，需单独处理
        val boolTranslated = if (!enToZh) {
            ZH_BOOL_TOKEN_REGEX.replace(translated) { match ->
                translationDict.recordEntry(match.groupValues[1])
                translationDict.getValueTranslationBack(match.groupValues[1])
            }
        } else {
            EN_BOOL_TOKEN_REGEX.replace(translated) { match ->
                translationDict.recordEntry(match.groupValues[1])
                translationDict.getValueTranslation(match.groupValues[1].lowercase())
            }
        }

        val restored = blocklist.restoreProtected(boolTranslated, placeholders)
        return restoreProp(blocklist.restoreProtected(restored, quotePlaceholders))
    }

    private fun isDictWord(word: String): Boolean {
        return translationDict.getTranslation(word) != word ||
                translationDict.getTranslationBack(word) != word ||
                word in translationDict.getSpecialValues() ||
                translationDict.getValueTranslationBack(word) != word
    }

    private fun translateWordsInValue(value: String, enToZh: Boolean): String {
        // 使用 TranslationDict 的 translateInText 方法
        return translationDict.translateInText(value, enToZh)
    }

    /**
     * 获取「在屏蔽词列表中，且三表类型为 string / LocaleString」的 key 集合。
     * 返回集合包含 key 本身、中文翻译形式、英文翻译形式（只要任一形式命中即可）。
     * 用于编辑器行尾灯泡：这类 key 的 value 默认被屏蔽，但用户可手动点亮灯泡强制翻译。
     * @param typeLookup 按 name/nameEn 精确查询三表属性（由 UI 层构建）
     */
    fun getBlockableStringKeys(typeLookup: (String) -> List<CodeReferenceRepository.PropertyInfo>): Set<String> {
        val result = mutableSetOf<String>()
        val targetTypes = setOf("string", "localestring")
        for (key in blocklist.keys) {
            val forms = setOf(
                key,
                translationDict.getTranslation(key),
                translationDict.getTranslationBack(key)
            )
            for (form in forms) {
                if (form.isBlank()) continue
                val props = typeLookup(form)
                if (props.any { it.type.lowercase() in targetTypes && (it.name == form || it.name_en == form) }) {
                    result.addAll(forms)
                    break
                }
            }
        }
        return result
    }

    fun getCompletionProvider(
        customCompletions: List<com.rwmodstudio.feature.completion.CompletionProvider.CompletionItem> = emptyList(),
        nativeCompletions: List<com.rwmodstudio.feature.completion.CompletionProvider.CompletionItem> = emptyList(),
        showDetail: Boolean = true,
        showEnglishName: Boolean = false,
        valueSectionProperties: Map<String, List<CodeReferenceRepository.PropertyInfo>> = emptyMap()
    ) = com.rwmodstudio.feature.completion.CompletionProvider(
        context = appContext ?: throw IllegalStateException("TranslationEngine not loaded"),
        translationDict = translationDict,
        valueSectionProperties = valueSectionProperties,
        customCompletions = customCompletions,
        nativeCompletions = nativeCompletions,
        showDetail = showDetail,
        showEnglishName = showEnglishName,
        valueCompletionEnabled = SettingsManager.devValueCompletion,
        valueCompletionOptions = com.rwmodstudio.feature.completion.value.ValueCompletionAggregator.ValueCompletionOptions(
            boolEnabled = SettingsManager.devValueCompletionBool,
            logicBooleanEnabled = SettingsManager.devValueCompletionLogicBoolean,
            enumEnabled = SettingsManager.devValueCompletionEnum,
            imageEnabled = SettingsManager.devValueCompletionImage,
            unitSpawnEnabled = SettingsManager.devValueCompletionUnitSpawn,
            autoTriggerOnEventEnabled = SettingsManager.devValueCompletionAutoTriggerOnEvent
        ),
        nonValueCompletionLimited = SettingsManager.nonValueCompletionLimited
    )
    fun getCodeReference() = codeReference
    fun getTranslationDict() = translationDict

    /**
     * 翻译补全表
     * 将补全建议中的英文内容翻译为中文
     */
    fun translateCompletionItems(items: List<com.rwmodstudio.feature.completion.CompletionProvider.CompletionItem>): List<com.rwmodstudio.feature.completion.CompletionProvider.CompletionItem> {
        return items.map { item ->
            val translatedLabel = translationDict.getTranslation(item.label)
            val translatedDetail = translateValue(item.detail, true)
            val translatedInsertText = translateValue(item.insertText, true)
            
            item.copy(
                label = if (translatedLabel != item.label) translatedLabel else item.label,
                detail = if (translatedDetail != item.detail) translatedDetail else item.detail,
                insertText = if (translatedInsertText != item.insertText) translatedInsertText else item.insertText
            )
        }
    }
}
