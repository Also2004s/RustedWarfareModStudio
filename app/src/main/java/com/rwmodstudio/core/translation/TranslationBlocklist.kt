package com.rwmodstudio.core.translation

import android.content.Context
import android.util.Log
import com.rwmodstudio.core.RwmodPaths
import com.rwmodstudio.core.SettingsManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.rwmodstudio.util.atomicWriteText

/**
 * 翻译屏蔽词配置
 *
 * 用于控制翻译引擎在哪些 key 或文本片段上跳过翻译。
 * 配置持久化在外部存储 RWmod/translation_blocklist.json。
 */
data class TranslationBlocklist(
    val enabled: Boolean = DEFAULT_ENABLED,
    val keys: List<String> = DEFAULT_BLOCK_KEYS,
    val blockVariables: Boolean = false,
    val blockAtTokens: Boolean = true,
    val blockFileNames: Boolean = true,
    val blockQuotedDictWords: Boolean = false,
    val forcePercentVariables: Boolean = true,
    val textFieldOptimize: Boolean = true,
    val propertyMisplacementBlock: Boolean = false,
    val textFieldKeys: List<String> = BlocklistCategories.TEXT_FIELD_KEYS,
    val propertyKeys: List<String> = BlocklistCategories.PROPERTY_KEYS,
    val categoryVersion: Int = BlocklistCategories.VERSION,
    val verifyCode: String = DEFAULT_VERIFY_CODE
) {
    companion object {
        private const val TAG = "TranslationBlocklist"
        private const val FILENAME = "translation_blocklist.json"
        private const val DEFAULT_ENABLED = true
        /** 从该名单版本起属性错位屏蔽默认关闭；升级旧配置时一次性重置为关闭 */
        private const val PROPERTY_MISPLACEMENT_DEFAULT_OFF_VERSION = 10
        private val DEFAULT_VERIFY_CODE = SettingsManager.BLOCKLIST_VERIFY_CODE

        /**
         * 默认屏蔽 key 列表：命中这些 key 时，对应 value 不翻译。
         */
        val DEFAULT_BLOCK_KEYS = listOf(
            // 英文 key
            "name",
            "copyFrom",
            "tags",
            "description",
            "displayText",
            "displayDescription",
            "altNames",
            "overrideAndReplace",
            "canBuild_1_name",
            "alsoTriggerAction",
            "alsoQueueAction",
            "canOnlyAttackUnitsWithTags",
            "addGlobalTeamTags",
            "removeGlobalTeamTags",
            "interceptProjectiles_withTags",
            "sendMessageWithTags",
            "canOnlyAttackUnitsWithoutTags",
            "onlyUseAsHarvester_ifBaseHasUnitTagged",
            "retargetingInFlightSearchOnlyTags",
            "canReclaimUnitsOnlyWithTags",
            "canRepairUnitsOnlyWithTags",
            "canReclaimResourcesOnlyWithTags",
            "mutator1_ifUnitWithoutTags",
            "mutator1_ifUnitWithTags",
            "deleteNumUnitsFromTransport_onlyWithTags",
            "similarResourcesHaveTag",
            "transportUnitsRequireTag",
            "text",
            "explodeEffect",
            "projectile",
            "movementEffect",
            "ifUnitWithTags",
            "warmupStartEffect",
            "playAnimation",
            "onShoot_playAnimation",
            "displayText_zh",
            "text_zh",
            // 中文 key（无英文对应项，保留；有英文对应项的去重后仅保留英文）
            "添加指定标签的随机单位",
            "添加路径点失败触发",
            "添加路径点匹配触发",
            "添加路径点检索标签",
            "提取资源标签",
            "提取资源触发行为",
            "添加路径点单位类型",
            "转换成",
            "图标",
            "产生效果",
            "临时标签删除",
            "临时标签添加",
            "仅许带此标签单位攻击"
        )

        /**
         * 默认受保护的文件扩展名：匹配到这些扩展名的文件名整体不被翻译。
         */
        val FILE_EXTENSIONS = listOf("png", "ini", "ogg", "wav", "jpg", "jpeg", "gif")

        fun getFile(context: Context): File = RwmodPaths.translationBlocklistFile

        fun getLegacyFile(): File = RwmodPaths.translationBlocklistFile

        /**
         * 加载配置，文件不存在时创建默认配置。
         * 验证码统一使用 RWmod/verify.json 中的 blocklist 字段。
         */
        fun load(context: Context): TranslationBlocklist {
            val file = resolveFile(context)
            if (!file.exists()) {
                val default = TranslationBlocklist()
                save(context, default)
                return default
            }
            // 验证码不匹配时重置为默认
            if (SettingsManager.readVerifyCode(SettingsManager.VERIFY_BLOCKLIST) != DEFAULT_VERIFY_CODE) {
                Log.d(TAG, "Verify code mismatch, reset blocklist to default")
                val default = TranslationBlocklist()
                save(context, default)
                return default
            }
            return try {
                val json = JSONObject(file.readText(Charsets.UTF_8))
                val enabled = json.optBoolean("enabled", DEFAULT_ENABLED)
                val array = json.optJSONArray("keys")
                val keys = if (array != null) {
                    readStringArray(array)
                } else {
                    DEFAULT_BLOCK_KEYS
                }
                val rawTextFieldKeys = json.optJSONArray("textFieldKeys")?.let { readStringArray(it) }
                val rawPropertyKeys = json.optJSONArray("propertyKeys")?.let { readStringArray(it) }
                var textFieldKeys = rawTextFieldKeys ?: BlocklistCategories.TEXT_FIELD_KEYS
                var propertyKeys = rawPropertyKeys ?: BlocklistCategories.PROPERTY_KEYS
                var categoryVersion = json.optInt("categoryVersion", 0)
                val oldCategoryVersion = categoryVersion
                var categoriesChanged = false
                if (categoryVersion < BlocklistCategories.VERSION) {
                    // 老配置升级：补入内置名单新增词、剔除会出现在值域代码里的词，保留用户其余增删改内容
                    textFieldKeys = mergeMissing(textFieldKeys, BlocklistCategories.TEXT_FIELD_KEYS)
                    val cleanedPropertyKeys = propertyKeys.filterNot {
                        it in BlocklistCategories.REMOVED_PROPERTY_KEYS
                    }
                    propertyKeys = mergeMissing(cleanedPropertyKeys, BlocklistCategories.PROPERTY_KEYS)
                    categoryVersion = BlocklistCategories.VERSION
                    categoriesChanged = true
                }
                val loaded = TranslationBlocklist(
                    enabled = enabled,
                    keys = deduplicateKeys(keys),
                    blockVariables = json.optBoolean("blockVariables", false),
                    blockAtTokens = json.optBoolean("blockAtTokens", true),
                    blockFileNames = json.optBoolean("blockFileNames", true),
                    blockQuotedDictWords = json.optBoolean("blockQuotedDictWords", false),
                    forcePercentVariables = json.optBoolean("forcePercentVariables", true),
                    textFieldOptimize = json.optBoolean("textFieldOptimize", true),
                    propertyMisplacementBlock = if (oldCategoryVersion < PROPERTY_MISPLACEMENT_DEFAULT_OFF_VERSION) {
                        false
                    } else {
                        json.optBoolean("propertyMisplacementBlock", false)
                    },
                    textFieldKeys = textFieldKeys,
                    propertyKeys = propertyKeys,
                    categoryVersion = categoryVersion,
                    verifyCode = DEFAULT_VERIFY_CODE
                )
                if (categoriesChanged) {
                    save(context, loaded)
                }
                loaded
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load blocklist, using default", e)
                TranslationBlocklist()
            }
        }

        private fun readStringArray(array: JSONArray): List<String> =
            (0 until array.length()).map { array.getString(it).trim() }.filter { it.isNotEmpty() }

        /** 把内置新增词补进现有名单（不覆盖用户改动、不删除用户词） */
        private fun mergeMissing(current: List<String>, builtin: List<String>): List<String> {
            val existing = current.toSet()
            val missing = builtin.filter { it !in existing }
            return if (missing.isEmpty()) current else current + missing
        }

        /**
         * 屏蔽词去重：保留英文、去掉其对应中文重复项（如 别名 与 altNames 同时存在时仅保留 altNames）。
         * 依据翻译库的中→英映射判断；翻译库未加载时 getTranslationBack 返回原值，不会误删。
         */
        private fun deduplicateKeys(keys: List<String>): List<String> {
            if (keys.size < 2) return keys
            val dict = TranslationEngine.getInstance().getTranslationDict()
            val keySet = keys.toSet()
            return keys.filter { key ->
                val en = dict.getTranslationBack(key)
                !(en != key && en in keySet)
            }
        }

        /**
         * 保存配置到外部存储。
         */
        fun save(context: Context, blocklist: TranslationBlocklist): Boolean {
            return try {
                val file = resolveFile(context)
                file.parentFile?.mkdirs()
                val json = JSONObject().apply {
                    put("enabled", blocklist.enabled)
                    put("keys", JSONArray(blocklist.keys))
                    put("blockVariables", blocklist.blockVariables)
                    put("blockAtTokens", blocklist.blockAtTokens)
                    put("blockFileNames", blocklist.blockFileNames)
                    put("blockQuotedDictWords", blocklist.blockQuotedDictWords)
                    put("forcePercentVariables", blocklist.forcePercentVariables)
                    put("textFieldOptimize", blocklist.textFieldOptimize)
                    put("propertyMisplacementBlock", blocklist.propertyMisplacementBlock)
                    put("textFieldKeys", JSONArray(blocklist.textFieldKeys))
                    put("propertyKeys", JSONArray(blocklist.propertyKeys))
                    put("categoryVersion", blocklist.categoryVersion)
                    put("verifyCode", DEFAULT_VERIFY_CODE)
                }
                file.atomicWriteText(json.toString(2), Charsets.UTF_8)
                SettingsManager.writeVerifyCode(SettingsManager.VERIFY_BLOCKLIST, DEFAULT_VERIFY_CODE)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save blocklist", e)
                false
            }
        }

        /**
         * 优先使用外置存储根目录下的 RWmod，兼容旧路径；不可用时回退到 Context.getExternalFilesDir 上级目录。
         */
        private fun resolveFile(context: Context): File {
            val legacy = getLegacyFile()
            if (legacy.exists() || legacy.parentFile?.exists() == true) {
                return legacy
            }
            return getFile(context)
        }
    }

    /**
     * 判断指定 key 是否需要屏蔽 value 翻译。
     */
    fun shouldBlockKey(key: String): Boolean {
        if (!enabled) return false
        return key.trim() in keys
    }

    /**
     * 对文本中的特殊片段进行占位保护，返回保护后的文本和占位映射。
     * 调用方在翻译完成后应使用 restoreProtected 还原。
     */
    fun protectFragments(text: String): Pair<String, Map<String, String>> {
        if (!enabled) return text to emptyMap()

        val placeholders = mutableMapOf<String, String>()
        var counter = 0
        var result = text

        // 保护 ${...} 变量
        if (blockVariables) {
            result = Regex("""\$\{[^}]*\}""").replace(result) { match ->
                val ph = generatePlaceholder(counter++)
                placeholders[ph] = match.value
                ph
            }
        }

        // 保护 %{...} 变量（除非开启强制翻译），需兼容内部的 ${...}
        if (!forcePercentVariables) {
            result = Regex("""%\{((?:[^$}]|\$\{[^}]*\})*?)\}""").replace(result) { match ->
                val ph = generatePlaceholder(counter++)
                placeholders[ph] = match.value
                ph
            }
        }

        // 保护 @xxx key:value 形式（如 @define name: 中立）
        if (blockAtTokens) {
            result = Regex("""@(\w+)\s+(\S+?)\s*:\s*(\S+)""").replace(result) { match ->
                val ph = generatePlaceholder(counter++)
                placeholders[ph] = match.value
                ph
            }

            // 保护 @xxx token（@memory 攻击目标、@global zfk 等）
            result = Regex("""@(\w+)\s+(\S+)""").replace(result) { match ->
                val ph = generatePlaceholder(counter++)
                placeholders[ph] = match.value
                ph
            }
        }

        // 保护带特定扩展名的文件名（如 跟随.png、跟随.ini）
        if (blockFileNames && FILE_EXTENSIONS.isNotEmpty()) {
            val extPattern = FILE_EXTENSIONS.joinToString("|") { Regex.escape(it) }
            result = Regex("""\S+\.(?:$extPattern)\b""", RegexOption.IGNORE_CASE).replace(result) { match ->
                val ph = generatePlaceholder(counter++)
                placeholders[ph] = match.value
                ph
            }
        }

        return result to placeholders
    }

    /**
     * 保护 value 中被英文单/双引号包裹且存在于翻译库中的词。
     * 返回保护后的文本和占位映射。
     */
    fun protectQuotedDictWords(text: String, isDictWord: (String) -> Boolean): Pair<String, Map<String, String>> {
        if (!enabled || !blockQuotedDictWords) return text to emptyMap()
        val placeholders = mutableMapOf<String, String>()
        var counter = 0
        val result = Regex(""""([^"]*)"|'([^']*)'""").replace(text) { match ->
            val inner = match.groupValues[1].ifEmpty { match.groupValues[2] }
            if (inner.isNotEmpty() && isDictWord(inner)) {
                val ph = generateQuotePlaceholder(counter++)
                placeholders[ph] = match.value
                ph
            } else {
                match.value
            }
        }
        return result to placeholders
    }

    private fun generateQuotePlaceholder(index: Int): String = "@@QUOTE_${index}_@@"

    /**
     * 还原被占位保护的片段。
     * 循环还原以处理嵌套保护（如 blockVariables 先保护 ${...}，blockFileNames 再保护包含占位符的文件名）。
     */
    fun restoreProtected(text: String, placeholders: Map<String, String>): String {
        if (placeholders.isEmpty()) return text
        val escaped = placeholders.keys.joinToString("|") { Regex.escape(it) }
        val pattern = Regex(escaped)
        var result = text
        // 最多循环占位符数量次，防止异常情况下无限循环
        repeat(placeholders.size) {
            val prev = result
            result = pattern.replace(result) { match ->
                placeholders[match.value] ?: match.value
            }
            if (result == prev) return result
        }
        return result
    }

    private fun generatePlaceholder(index: Int): String {
        return "@@BLOCK_${index}_@@"
    }
}
