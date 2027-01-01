package com.rwmodstudio.core

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rwmodstudio.util.atomicWriteText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object SettingsManager {

    private const val TAG = "SettingsManager"

    /** 高亮预设列表的 JSON 编解码（宽松：未知字段忽略，损坏时回退空表）。 */
    private val presetsJson = Json { ignoreUnknownKeys = true }

    /** AI API Key 默认值（首次种子，来自 local.properties 注入的 BuildConfig，避免提交源码泄露） */
    private val defaultAiApiKey: String
        get() = com.rwmodstudio.BuildConfig.DEFAULT_AI_API_KEY

    val FONT_FAMILIES = setOf("system", "system_mono", "jetbrains_mono", "lxgw_wenkai_regular")

    /**
     * 快捷符号栏默认配置（取自用户手机实测配置）：
     * 条目用 `||` 分隔，显示名与输出值用 `|` 分隔，`≡` 表示插入后光标停在该位置。
     */
    const val DEFAULT_CUSTOM_SYMBOLS =
        "=|=≡||:|:≡||.|.≡||[|[≡||(|(≡)||#|#≡||@|@≡||\$|\${≡}||%|%{≡}||'|'≡||\"|\"≡\"||<|<≡||>|>≡"

    /** 解析符号栏配置串（`显示名|输出值`，条目间 `||`）；格式非法的条目丢弃 */
    fun parseCustomSymbols(raw: String): List<Pair<String, String>> =
        raw.split("||").mapNotNull { pair ->
            val parts = pair.split("|")
            if (parts.size == 2) parts[0] to parts[1] else null
        }

    /** 默认符号栏（显示名 to 输出值） */
    fun defaultCustomSymbols(): List<Pair<String, String>> = parseCustomSymbols(DEFAULT_CUSTOM_SYMBOLS)

    private lateinit var settings: FileSettings
    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context
        // 初始化 RWmod 路径结构、统一验证码、文件版设置存储
        RwmodPaths.rwmodDir
        VerifyManager.init(context)
        settings = FileSettings.create(context)
        // 文件迁移移入后台 IO：老用户升级时旧文件散落在 RWmod 根/Android/RWmod，
        // 同步递归复制/删除大量文件会阻塞启动主线程（ANR/白屏风险）。
        // 迁移只影响「按路径惰性读取」的文件，放到后台完成后行为一致。
        com.rwmodstudio.RwModApplication.getInstance().applicationScope.launch(Dispatchers.IO) {
            migrateFileStorage(context)
        }
        migrateDefaults()
        initLocalFiles()
        pruneRecentFiles()
    }

    /**
     * 一次性迁移：把旧版本散落在 RWmod 根目录、filesDir、cacheDir 的文件移到新分类目录。
     */
    private fun migrateFileStorage(context: Context) {
        try {
            val moved = mutableListOf<String>()
            fun move(src: java.io.File?, dst: java.io.File) {
                if (src == null || !src.exists()) return
                try {
                    dst.parentFile?.mkdirs()
                    if (src.isDirectory) {
                        src.copyRecursively(dst, overwrite = true)
                        src.deleteRecursively()
                    } else {
                        src.copyTo(dst, overwrite = true)
                        src.delete()
                    }
                    moved.add("${src.name} -> ${dst.parentFile?.name}/${dst.name}")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to migrate ${src.absolutePath}", e)
                }
            }

            fun mergeDir(src: java.io.File, dst: java.io.File) {
                if (!src.exists() || !src.isDirectory) return
                dst.mkdirs()
                src.listFiles()?.forEach { child ->
                    val target = java.io.File(dst, child.name)
                    try {
                        if (child.isDirectory) {
                            mergeDir(child, target)
                            child.deleteRecursively()
                        } else {
                            child.copyTo(target, overwrite = true)
                            child.delete()
                        }
                        moved.add("${child.name} -> ${dst.name}/${child.name}")
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to merge ${child.absolutePath} into ${dst.absolutePath}", e)
                    }
                }
                if (src.listFiles()?.isEmpty() == true) src.delete()
            }

            // 旧路径 Android/RWmod -> 新路径 RWmod/对应分类目录
            val legacyAndroid = RwmodPaths.legacyAndroidRwmodRoot
            if (legacyAndroid.exists()) {
                val fileDestinations = mapOf(
                    "custom_completions.json" to RwmodPaths.customCompletionsFile,
                    "native_completions.json" to RwmodPaths.nativeCompletionsFile,
                    "native_completions_en.json" to RwmodPaths.nativeCompletionsEnFile,
                    "user_completions.json" to RwmodPaths.userCompletionsFile,
                    "user_completions_en.json" to RwmodPaths.userCompletionsEnFile,
                    "extra_completions.json" to RwmodPaths.extraCompletionsFile,
                    "extra_completions_en.json" to RwmodPaths.extraCompletionsEnFile,
                    "user_translation.json" to RwmodPaths.userTranslationFile,
                    "translation.txt" to RwmodPaths.legacyTranslationFile,
                    "translation_cache.txt" to RwmodPaths.translationCacheFile,
                    "translation_cache_meta.json" to RwmodPaths.translationCacheMetaFile,
                    "translation_cache_sources.json" to RwmodPaths.translationCacheSourcesFile,
                    "section_filters.json" to RwmodPaths.sectionFiltersFile,
                    "translation_blocklist.json" to RwmodPaths.translationBlocklistFile,
                    "verified_behaviors.json" to RwmodPaths.verifiedBehaviorsFile,
                    "project_registry.txt" to RwmodPaths.projectRegistryFile,
                    "save_history.json" to RwmodPaths.saveHistoryFile,
                    "code_reference.json" to RwmodPaths.codeReferenceFile,
                    "config_export.zip" to RwmodPaths.localConfigExportFile,
                    "dedup_words.txt" to RwmodPaths.dedupWordsFile,
                    "verify.json" to RwmodPaths.verifyFile,
                    "settings.json" to RwmodPaths.settingsFile,
                    "import_config_temp.zip" to RwmodPaths.importConfigTempFile
                )
                val dirDestinations = mapOf(
                    "completions" to RwmodPaths.completionsDir,
                    "translation" to RwmodPaths.translationDir,
                    "config" to RwmodPaths.configDir,
                    "dedup" to RwmodPaths.dedupDir,
                    "查重" to RwmodPaths.dedupDir,
                    "todos" to RwmodPaths.todosDir,
                    "project_todos" to RwmodPaths.todosDir,
                    "imports" to RwmodPaths.importsDir,
                    "exports" to RwmodPaths.exportsDir,
                    "cache" to RwmodPaths.cacheDir
                )
                RwmodPaths.migratedDir.mkdirs()
                legacyAndroid.listFiles()?.forEach { src ->
                    when {
                        src.isDirectory -> {
                            val dst = dirDestinations[src.name] ?: RwmodPaths.migratedDir
                            mergeDir(src, dst)
                        }
                        else -> {
                            val dst = fileDestinations[src.name] ?: java.io.File(RwmodPaths.migratedDir, src.name)
                            move(src, dst)
                        }
                    }
                }
                if (legacyAndroid.listFiles()?.isEmpty() == true) legacyAndroid.delete()
            }

            // RWmod 根目录 -> completions/
            move(java.io.File(rwmodDir, "custom_completions.json"), RwmodPaths.customCompletionsFile)
            move(java.io.File(rwmodDir, "native_completions.json"), RwmodPaths.nativeCompletionsFile)
            move(java.io.File(rwmodDir, "native_completions_en.json"), RwmodPaths.nativeCompletionsEnFile)
            move(java.io.File(rwmodDir, "user_completions.json"), RwmodPaths.userCompletionsFile)
            move(java.io.File(rwmodDir, "user_completions_en.json"), RwmodPaths.userCompletionsEnFile)
            move(java.io.File(rwmodDir, "extra_completions.json"), RwmodPaths.extraCompletionsFile)
            move(java.io.File(rwmodDir, "extra_completions_en.json"), RwmodPaths.extraCompletionsEnFile)

            // RWmod 根目录 -> translation/
            move(java.io.File(rwmodDir, "user_translation.json"), RwmodPaths.userTranslationFile)
            move(java.io.File(rwmodDir, "translation.txt"), RwmodPaths.legacyTranslationFile)
            move(java.io.File(rwmodDir, "translation_cache.txt"), RwmodPaths.translationCacheFile)
            move(java.io.File(rwmodDir, "translation_cache_meta.json"), RwmodPaths.translationCacheMetaFile)
            move(java.io.File(rwmodDir, "translation_cache_sources.json"), RwmodPaths.translationCacheSourcesFile)

            // RWmod 根目录 -> config/
            move(java.io.File(rwmodDir, "section_filters.json"), RwmodPaths.sectionFiltersFile)
            move(java.io.File(rwmodDir, "translation_blocklist.json"), RwmodPaths.translationBlocklistFile)
            move(java.io.File(rwmodDir, "verified_behaviors.json"), RwmodPaths.verifiedBehaviorsFile)
            move(java.io.File(rwmodDir, "project_registry.txt"), RwmodPaths.projectRegistryFile)
            move(java.io.File(rwmodDir, "save_history.json"), RwmodPaths.saveHistoryFile)

            // 旧目录 -> 新目录
            move(RwmodPaths.legacyDedupDir, RwmodPaths.dedupDir)
            move(RwmodPaths.legacyTodosDir, RwmodPaths.todosDir)

            // filesDir/data/code_reference.json -> cache/
            move(java.io.File(context.filesDir, "data/code_reference.json"), RwmodPaths.codeReferenceFile)

            if (moved.isNotEmpty()) {
                Log.d(TAG, "Migrated files: $moved")
            }
        } catch (e: Exception) {
            Log.e(TAG, "migrateFileStorage failed", e)
        }
    }

    private fun migrateDefaults() {
        try {
            // 快捷符号栏：旧版内置默认（= : ; # [ ] , . "）一次性覆盖为新默认（手机实测配置）。
            // 用版本标记保证只覆盖一次，之后用户自己的修改不再被动。
            if (settings.getInt("custom_symbols_defaults_version", 1) < 4) {
                settings.edit()
                    .putString("custom_symbols_json", DEFAULT_CUSTOM_SYMBOLS)
                    .putInt("custom_symbols_defaults_version", 4)
                    .apply()
                Log.d(TAG, "Migrated custom_symbols_json to new default (one-time)")
            }
            // 节名行高亮默认色改为含透明度的 #15F05E5A：一次性把"未自定义（无记录或空串）"的老用户迁移到新默认，
            // 已被用户手动改过的彩色值保留，不覆盖。
            if (!settings.contains("section_highlight_color_migration_v1")) {
                val cur = settings.getString("section_highlight_color", "") ?: ""
                if (cur.isBlank()) {
                    settings.edit().putString("section_highlight_color", "#15F05E5A").apply()
                }
                settings.edit().putBoolean("section_highlight_color_migration_v1", true).apply()
                Log.d(TAG, "Migrated section_highlight_color default (one-time)")
            }
            // dev_value_completion 旧版默认 false；本次一次性强制迁移为 true，
            // 并记录 migration 标记避免重复覆盖用户后续手动设置。
            if (!settings.contains("dev_value_completion_migration_v1")) {
                settings.edit()
                    .putBoolean("dev_value_completion", true)
                    .putBoolean("dev_value_completion_migration_v1", true)
                    .apply()
                Log.d(TAG, "Migrated dev_value_completion to true (one-time)")
            }
            // 开发者模式旧版默认 false；本次一次性强制迁移为 true（开发者默认打开）。
            if (!settings.contains("dev_mode_migration_v1")) {
                settings.edit()
                    .putBoolean("dev_mode", true)
                    .putBoolean("dev_mode_migration_v1", true)
                    .apply()
                Log.d(TAG, "Migrated dev_mode to true (one-time)")
            }
            // 调色盘统一切换为默认 HSV 色盘：一次性强制迁移为 true（全部默认使用 HSV 色盘）。
            if (!settings.contains("dev_hsv_picker_migration_v1")) {
                settings.edit()
                    .putBoolean("dev_hsv_picker", true)
                    .putBoolean("dev_hsv_picker_migration_v1", true)
                    .apply()
                Log.d(TAG, "Migrated dev_hsv_picker to true (one-time)")
            }
            // 翻译自动空格旧版默认 true；本次一次性强制迁移为 false。
            if (!settings.contains("auto_space_migration_v1")) {
                settings.edit()
                    .putBoolean("auto_space", false)
                    .putBoolean("auto_space_migration_v1", true)
                    .apply()
                Log.d(TAG, "Migrated auto_space to false (one-time)")
            }
            // 多线程旧版默认 false；本次一次性强制迁移为 true（多线程默认打开）。
            if (!settings.contains("dev_parallel_preheat_migration_v1")) {
                settings.edit()
                    .putBoolean("dev_parallel_preheat", true)
                    .putBoolean("dev_parallel_preheat_migration_v1", true)
                    .apply()
                Log.d(TAG, "Migrated dev_parallel_preheat to true (one-time)")
            }
        } catch (e: Exception) { Log.w(TAG, "设置/迁移操作失败", e) }
    }

    /** 外部存储根目录下的 RWmod 工作目录 */
    val rwmodDir: java.io.File
        get() = RwmodPaths.rwmodDir

    /** 兼容旧代码：返回 RWmod 目录绝对路径 */
    val localModPath: String
        get() = rwmodDir.absolutePath

    private fun initLocalFiles() {
        try {
            val customFile = RwmodPaths.customCompletionsFile
            if (!customFile.exists()) customFile.atomicWriteText("{\"native\":[],\"user\":[]}")
        } catch (e: Exception) {
            Log.e(TAG, "initLocalFiles failed", e)
        }
    }

    val nativeCompletionsPath: String
        get() = RwmodPaths.nativeCompletionsFile.absolutePath

    val nativeCompletionsEnPath: String
        get() = RwmodPaths.nativeCompletionsEnFile.absolutePath

    val userCompletionsPath: String
        get() = RwmodPaths.userCompletionsFile.absolutePath

    val userCompletionsEnPath: String
        get() = RwmodPaths.userCompletionsEnFile.absolutePath

    val userTranslationPath: String
        get() = RwmodPaths.userTranslationFile.absolutePath

    val extraCompletionsPath: String
        get() = RwmodPaths.extraCompletionsFile.absolutePath

    val extraCompletionsEnPath: String
        get() = RwmodPaths.extraCompletionsEnFile.absolutePath

    // 验证码 key 与默认值常量（保留以兼容旧调用方）
    const val VERIFY_BLOCKLIST = VerifyManager.BLOCKLIST
    const val VERIFY_SECTION_FILTERS = VerifyManager.SECTION_FILTERS
    const val VERIFY_NATIVE_COMPLETIONS = VerifyManager.NATIVE_COMPLETIONS
    const val VERIFY_EXTRA_COMPLETIONS = VerifyManager.EXTRA_COMPLETIONS
    const val VERIFY_CODE_REFERENCE = VerifyManager.CODE_REFERENCE
    const val VERIFY_ONBOARDING = VerifyManager.ONBOARDING
    const val VERIFY_RESOURCE_NAME_KEYS = VerifyManager.RESOURCE_NAME_KEYS
    const val VERIFY_COMPLETION_TYPES = VerifyManager.COMPLETION_TYPES

    const val BLOCKLIST_VERIFY_CODE = VerifyManager.BLOCKLIST_CODE
    const val SECTION_FILTERS_VERIFY_CODE = VerifyManager.SECTION_FILTERS_CODE
    const val NATIVE_COMPLETIONS_VERIFY_CODE = VerifyManager.NATIVE_COMPLETIONS_CODE
    const val EXTRA_COMPLETIONS_VERIFY_CODE = VerifyManager.EXTRA_COMPLETIONS_CODE
    const val CODE_REFERENCE_VERIFY_CODE = VerifyManager.CODE_REFERENCE_CODE
    const val ONBOARDING_VERIFY_CODE = VerifyManager.ONBOARDING_CODE
    const val RESOURCE_NAME_KEYS_VERIFY_CODE = VerifyManager.RESOURCE_NAME_KEYS_CODE
    const val COMPLETION_TYPES_VERIFY_CODE = VerifyManager.COMPLETION_TYPES_CODE

    /** 读取指定功能的验证码（统一从 RWmod/config/verify.json） */
    fun readVerifyCode(key: String): String = VerifyManager.read(key)

    /** 写入指定功能的验证码 */
    fun writeVerifyCode(key: String, code: String) = VerifyManager.write(key, code)

    /** 重置所有验证码到默认值 */
    fun resetAllVerifyCodes() = VerifyManager.resetAll()

    var fontSize: Float
        get() {
            val raw = settings.getFloat("font_size", 14f)
            return when {
                raw.isNaN() || raw.isInfinite() -> 14f
                raw < 8f -> 8f
                raw > 32f -> 32f
                else -> raw
            }
        }
        set(value) {
            val clamped = when {
                value.isNaN() || value.isInfinite() -> 14f
                value < 8f -> 8f
                value > 32f -> 32f
                else -> value
            }
            settings.edit().putFloat("font_size", clamped).apply()
        }

    var autoWrap: Boolean
        get() = settings.getBoolean("auto_wrap", true)
        set(value) = settings.edit().putBoolean("auto_wrap", value).apply()

    var smartWrap: Boolean
        get() = settings.getBoolean("smart_wrap", true)
        set(value) = settings.edit().putBoolean("smart_wrap", value).apply()

    var defaultPath: String
        get() = settings.getString("default_path", "") ?: ""
        set(value) = settings.edit().putString("default_path", value).apply()

    // ===== 启动游戏包选择 =====

    /** 原版铁锈战争包名 */
    const val GAME_PKG_ORIGINAL = "com.corrodinggames.rts"

    /** 铁锈战争极速版（民间汉化重打包，包名 io.github.rwjs）*/
    const val GAME_PKG_RWJS = "io.github.rwjs"

    /** 启动游戏使用的包名；空 = 每次弹窗询问（只装一个包时直接启动那一个） */
    var launchGamePackage: String
        get() = settings.getString("launch_game_package", "") ?: ""
        set(value) = settings.edit().putString("launch_game_package", value).apply()

    /** 上次自动弹出更新提示的日期（yyyy-MM-dd），用于"一天最多提示一次" */
    var lastUpdatePromptDate: String
        get() = settings.getString("last_update_prompt_date", "") ?: ""
        set(value) = settings.edit().putString("last_update_prompt_date", value).apply()

    /** 用户已关闭（以后再说）的更新版本号，该版本不再自动提示 */
    var dismissedUpdateVersion: String
        get() = settings.getString("dismissed_update_version", "") ?: ""
        set(value) = settings.edit().putString("dismissed_update_version", value).apply()

    /**
     * 返回首页/设置页使用的默认模组目录。
     * 若用户已设置 defaultPath 则直接返回；否则优先返回 rustedWarfare/units，
     * 不存在则回退到 RWmod 工作目录（与旧行为兼容）。
     */
    fun defaultModPath(): String {
        val saved = defaultPath
        if (saved.isNotBlank()) return saved
        val es = android.os.Environment.getExternalStorageDirectory()
        return listOf(
            java.io.File(es, "rustedWarfare/units"),
            java.io.File(es, "Android/data/com.corrodinggames.rts/files/rustedWarfare/units"),
            java.io.File(es, "games/com.corrodinggames.rts/units")
        ).firstOrNull { it.exists() }?.absolutePath
            ?: java.io.File(es, "rustedWarfare/units").absolutePath
    }

    var lastPath: String
        get() = settings.getString("last_path", "") ?: ""
        set(value) = settings.edit().putString("last_path", value).apply()

    /**
     * 双栏文件浏览：长按菜单「原地址粘贴」行右端的勾选框。
     * 勾上后该项改为单栏「复制」的行为（写入内部剪贴板，可粘到任意目录/另一栏），并支持多选。
     */
    var dualPanePasteAsCopy: Boolean
        get() = settings.getBoolean("dual_pane_paste_as_copy", false)
        set(value) = settings.edit().putBoolean("dual_pane_paste_as_copy", value).apply()

    var lastSearchQuery: String
        get() = settings.getString("last_search_query", "") ?: ""
        set(value) = settings.edit().putString("last_search_query", value).apply()

    var lastReplaceText: String
        get() = settings.getString("last_replace_text", "") ?: ""
        set(value) = settings.edit().putString("last_replace_text", value).apply()

    var isDarkTheme: Boolean
        get() = settings.getBoolean("is_dark_theme", true)
        set(value) = settings.edit().putBoolean("is_dark_theme", value).apply()

    var bgColor: String
        get() = settings.getString("bg_color", "#1E1E1E") ?: "#1E1E1E"
        set(value) = settings.edit().putString("bg_color", value).apply()

    var highlightTheme: String
        get() {
            val raw = settings.getString("highlight_theme", "dark") ?: "dark"
            // 内置主题名直接通过；preset: 前缀需校验预设仍存在（覆盖重启后指向已删预设），否则回退 dark
            if (raw in setOf("dark", "light", "pure", "custom")) return raw
            if (raw.startsWith(HighlightThemeManager.PRESET_KEY_PREFIX) &&
                highlightPresets.any { HighlightThemeManager.PRESET_KEY_PREFIX + it.id == raw }
            ) {
                return raw
            }
            return "dark"
        }
        set(value) = settings.edit().putString("highlight_theme", value).apply()

    /** 节补全自定义表（JSON）；空串 = 使用内置默认表（见 [SectionCompletionConfig]） */
    var sectionCompletionEntriesJson: String
        get() = settings.getString("section_completion_entries", "") ?: ""
        set(value) = settings.edit().putString("section_completion_entries", value).apply()

    /** 用户高亮预设列表（上限见 [HighlightThemeManager.MAX_PRESETS]，写入时 take 双保险）。 */
    var highlightPresets: List<HighlightPreset>
        get() {
            val raw = settings.getString("highlight_presets", null) ?: return emptyList()
            return try {
                presetsJson.decodeFromString<List<HighlightPreset>>(raw)
            } catch (_: Exception) {
                emptyList()
            }
        }
        set(value) = settings.edit()
            .putString("highlight_presets", presetsJson.encodeToString(value.take(HighlightThemeManager.MAX_PRESETS)))
            .apply()

    var darkTokenColors: String
        get() {
            val saved = settings.getString("dark_token_colors", null)
            if (!saved.isNullOrBlank()) return saved
            // 兼容旧版单一深色高亮色设置
            val old = settings.getString("dark_highlight_color", "#569CD6") ?: "#569CD6"
            return DarkThemeColors.Default.copy(ui = old, section = old).toJson()
        }
        set(value) = settings.edit().putString("dark_token_colors", value).apply()

    /** 节名行高亮是否启用（默认开启）。 */
    var sectionHighlightEnabled: Boolean
        get() = settings.getBoolean("section_highlight_enabled", true)
        set(value) = settings.edit().putBoolean("section_highlight_enabled", value).apply()

    /**
     * 节名行高亮自定义底色（#AARRGGBB，如 #15F05E5A，高 4 位为透明度）。
     * 非空时使用该自定义色（含透明度，节行高亮与背景不再随主题明暗自适应）；
     * 空字符串表示「不自定义」，跟随编辑器背景明暗自适应默认色。
     */
    var sectionHighlightColor: String
        get() = settings.getString("section_highlight_color", "#15F05E5A") ?: "#15F05E5A"
        set(value) = settings.edit().putString("section_highlight_color", value).apply()

    /** 自定义高亮弹窗上次选中的高亮分类（remember 会在弹窗关闭时丢失，故持久化）。 */
    var lastDarkTokenCategory: String
        get() = settings.getString("last_dark_token_category", "section") ?: "section"
        set(value) = settings.edit().putString("last_dark_token_category", value).apply()

    /**
     * 自定义代码高亮规则总开关（开发者模式→规则）。
     * 关闭时完全不介入内置 grammar，编辑器走原单例注册表；规则本体见
     * [HighlightRuleManager] / `RWmod/config/highlight_rules.json`。
     */
    var highlightRulesEnabled: Boolean
        get() = settings.getBoolean("highlight_rules_enabled", true)
        set(value) = settings.edit().putBoolean("highlight_rules_enabled", value).apply()

    /**
     * 已写入的「内置复刻默认规则」版本（[HighlightRuleManager.DEFAULTS_VERSION]）。
     * 复刻机制改动后上调该版本，启动时会用新复刻替换旧的默认规则（用户手写规则保留）。
     */
    var highlightRulesDefaultsVersion: Int
        get() = settings.getInt("highlight_rules_defaults_version", 0)
        set(value) = settings.edit().putInt("highlight_rules_defaults_version", value).apply()

    /**
     * 规则页是否显示「顶层另一处写法」的分组（名字带 `(顶层)`）。
     * 默认**隐藏**：内置语法把同一批规则在键值对块内和顶层各写了一遍，顶层那份多数只是写法不同
     * （如 `比较符` 顶层多一个 `=`），并排显示两行会让人以为重复。隐藏只影响显示，规则本身照旧生效。
     */
    var highlightRulesShowTopLevel: Boolean
        get() = settings.getBoolean("highlight_rules_show_top_level", false)
        set(value) = settings.edit().putBoolean("highlight_rules_show_top_level", value).apply()

    /**
     * 编辑器字体族。
     * 可选值：system / system_mono / jetbrains_mono / lxgw_wenkai_regular
     */
    var editorFontFamily: String
        get() {
            val saved = settings.getString("editor_font_family", null)
            // 兼容旧版单键字体族
            val migrated = when {
                saved == "lxgw_wenkai" -> "lxgw_wenkai_regular"
                saved == "maple_mono" -> "system_mono"
                saved?.startsWith("jetbrains_mono_") == true -> "jetbrains_mono"
                else -> saved
            }
            if (!migrated.isNullOrBlank() && migrated in FONT_FAMILIES) return migrated
            // 兼容旧版：跟随系统字体 / JetBrains Mono 开关
            val oldSystem = settings.getBoolean("use_system_font", false)
            val oldJb = settings.getBoolean("use_jetbrains_mono", false)
            return when {
                oldSystem -> "system"
                oldJb -> "jetbrains_mono"
                else -> "lxgw_wenkai_regular"
            }
        }
        set(value) {
            if (value in FONT_FAMILIES) {
                settings.edit()
                    .putString("editor_font_family", value)
                    .remove("use_system_font")
                    .remove("use_jetbrains_mono")
                    .apply()
            }
        }

    /**
     * 旧版兼容：是否使用系统默认字体。
     */
    var useSystemFont: Boolean
        get() = editorFontFamily == "system"
        set(value) { editorFontFamily = if (value) "system" else "system_mono" }



    var recentFiles: List<String>
        get() = (settings.getString("recent_files", "") ?: "").split(";").filter { it.isNotEmpty() }
        set(value) = settings.edit().putString("recent_files", value.take(20).joinToString(";")).apply()

    /**
     * 清理最近文件列表中已失效（文件不存在）的条目。
     * 该操作会写入 SharedPreferences，因此只在初始化或添加新文件时显式调用，
     * 避免在 getter 中产生写副作用。
     */
    private fun pruneRecentFiles() {
        try {
            val list = (settings.getString("recent_files", "") ?: "").split(";").filter { it.isNotEmpty() }
            val valid = list.filter { java.io.File(it).exists() }
            if (valid.size != list.size) {
                settings.edit().putString("recent_files", valid.take(20).joinToString(";")).apply()
            }
        } catch (e: Exception) { Log.w(TAG, "设置/迁移操作失败", e) }
    }

    fun addRecentFile(path: String) {
        pruneRecentFiles()
        val current = recentFiles.toMutableList()
        current.remove(path)
        current.add(0, path)
        recentFiles = current.take(20)
    }

    var customCompletions: String
        get() = settings.getString("custom_completions", "[]") ?: "[]"
        set(value) = settings.edit().putString("custom_completions", value).apply()

    var autoSave: Boolean
        get() = settings.getBoolean("auto_save", true)
        set(value) = settings.edit().putBoolean("auto_save", value).apply()

    var completionDetailEnabled: Boolean
        get() = settings.getBoolean("completion_detail_enabled", true)
        set(value) = settings.edit().putBoolean("completion_detail_enabled", value).apply()

    /** 补全项是否显示英文名（副名）。默认关闭：说明位只显示中文说明，避免说明过长 */
    var completionShowEnglishName: Boolean
        get() = settings.getBoolean("completion_show_english_name", false)
        set(value) = settings.edit().putBoolean("completion_show_english_name", value).apply()

    /** 非值限制补全：开启后，光标所在行已有键值时隐藏普通键补全，仅保留值/values/特定值 */
    var nonValueCompletionLimited: Boolean
        get() = settings.getBoolean("non_value_completion_limited", true)
        set(value) = settings.edit().putBoolean("non_value_completion_limited", value).apply()

    var autoSpace: Boolean
        get() = settings.getBoolean("auto_space", false)
        set(value) = settings.edit().putBoolean("auto_space", value).apply()

    /** 彩虹括号：按嵌套深度循环为括号上色 */
    var rainbowBrackets: Boolean
        get() = settings.getBoolean("rainbow_brackets", true)
        set(value) = settings.edit().putBoolean("rainbow_brackets", value).apply()

    /** 括号诊断：检查文本中未匹配的括号并通过编辑器诊断系统标记 */
    var bracketDiagnostics: Boolean
        get() = settings.getBoolean("bracket_diagnostics", false)
        set(value) = settings.edit().putBoolean("bracket_diagnostics", value).apply()

    /** 软换行提示符：自动换行开启时，在折行处绘制 ↵ 提示符 */
    var wrapIndicatorEnabled: Boolean
        get() = settings.getBoolean("wrap_indicator_enabled", true)
        set(value) = settings.edit().putBoolean("wrap_indicator_enabled", value).apply()

    /**
     * 彩虹括号分层强度，范围 0~2，默认 1.0。
     * 首次读取时会把旧的 `rainbow_bracket_gradient` 迁移过来。
     */
    var rainbowBracketIntensity: Float
        get() {
            val legacy = settings.getFloat("rainbow_bracket_gradient", -1f)
            return if (legacy >= 0f) {
                val migrated = legacy.coerceIn(0f, 2f)
                settings.edit()
                    .remove("rainbow_bracket_gradient")
                    .putFloat("rainbow_bracket_intensity", migrated)
                    .apply()
                migrated
            } else {
                settings.getFloat("rainbow_bracket_intensity", 1.0f)
            }
        }
        set(value) = settings.edit().putFloat("rainbow_bracket_intensity", value.coerceIn(0f, 2f)).apply()

    /** 彩虹括号：相邻两层在色环上的间隔角度，0°~180°，默认 60° */
    var rainbowHueStep: Float
        get() = settings.getFloat("rainbow_hue_step", 60f)
        set(value) = settings.edit().putFloat("rainbow_hue_step", value.coerceIn(0f, 180f)).apply()

    /** 彩虹括号：色相旋转方向，0=朝背景反色，1=固定顺时针，2=固定逆时针 */
    var rainbowHueDirection: Int
        get() = settings.getInt("rainbow_hue_direction", 0)
        set(value) = settings.edit().putInt("rainbow_hue_direction", value.coerceIn(0, 2)).apply()

    /** 彩虹括号：每层饱和度增强，-0.3~+0.3，默认 0 */
    var rainbowSaturationBoost: Float
        get() = settings.getFloat("rainbow_saturation_boost", 0f)
        set(value) = settings.edit().putFloat("rainbow_saturation_boost", value.coerceIn(-0.3f, 0.3f)).apply()

    /** 彩虹括号：每层亮度偏移，-0.3~+0.3，默认 0 */
    var rainbowLightnessShift: Float
        get() = settings.getFloat("rainbow_lightness_shift", 0f)
        set(value) = settings.edit().putFloat("rainbow_lightness_shift", value.coerceIn(-0.3f, 0.3f)).apply()

    /** 彩虹括号：亮度偏移是否根据背景深浅自动取反方向 */
    var rainbowAutoLightnessDirection: Boolean
        get() = settings.getBoolean("rainbow_auto_lightness_direction", true)
        set(value) = settings.edit().putBoolean("rainbow_auto_lightness_direction", value).apply()

    /** 彩虹括号：是否开启可见性保护，防止颜色融进背景 */
    var rainbowVisibilityGuard: Boolean
        get() = settings.getBoolean("rainbow_visibility_guard", true)
        set(value) = settings.edit().putBoolean("rainbow_visibility_guard", value).apply()

    var completionFilterSections: String
        get() = settings.getString("completion_filter_sections", "") ?: ""
        set(value) = settings.edit().putString("completion_filter_sections", value).apply()

    /** 各节默认启用的补全分类（基于自定义补全表的 category） */
    val DEFAULT_SECTION_FILTERS = mapOf(
        "核心" to setOf("核心"),
        "图像" to setOf("图像"),
        "攻击" to setOf("攻击"),
        "资源" to setOf("资源", "全局资源"),
        "全局资源" to setOf("资源", "全局资源"),
        "AI" to setOf("AI"),
        "动画" to setOf("动画"),
        "行动" to setOf("行动"),
        "隐藏行动" to setOf("行动"),
        "可建造" to setOf("可建造"),
        "抛射体" to setOf("抛射体"),
        "放置规则" to setOf("放置规则"),
        "腿" to setOf("腿"),
        "附属" to setOf("附属"),
        "运动" to setOf("运动"),
        "炮塔" to setOf("炮塔"),
        "效果" to setOf("效果"),
        "贴花" to setOf("贴花")
    )

    private val sectionFiltersFile: java.io.File
        get() = RwmodPaths.sectionFiltersFile

    /** 补全筛选配置版本号：每次保存/重置 +1，编辑器据此重新读取筛选。 */
    var sectionFiltersRevision by mutableStateOf(0)
        private set

    fun resetSectionFilters(): Boolean {
        val ok = try {
            saveAllSectionFilters(DEFAULT_SECTION_FILTERS)
            writeVerifyCode(VERIFY_SECTION_FILTERS, SECTION_FILTERS_VERIFY_CODE)
            true
        } catch (e: Exception) {
            Log.e(TAG, "resetSectionFilters failed", e)
            false
        }
        // 清空旧 SharedPreferences 数据
        settings.edit().remove("completion_filter_sections").remove("completion_filter_verify_code").apply()
        if (ok) sectionFiltersRevision++
        return ok
    }

    fun saveAllSectionFilters(filters: Map<String, Set<String>>) {
        try {
            val json = org.json.JSONObject().apply {
                for ((section, cats) in filters) {
                    put(section, org.json.JSONArray(cats.toList()))
                }
            }
            sectionFiltersFile.atomicWriteText(json.toString(2), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save section filters", e)
        }
    }

    fun saveSectionFilter(sectionName: String, enabledCategories: Set<String>) {
        val all = loadAllSectionFilters().toMutableMap()
        if (enabledCategories.isEmpty()) all.remove(sectionName) else all[sectionName] = enabledCategories
        saveAllSectionFilters(all)
        sectionFiltersRevision++
    }

    fun loadAllSectionFilters(): Map<String, Set<String>> {
        // 验证码校验：不匹配则重置为默认
        if (readVerifyCode(VERIFY_SECTION_FILTERS) != SECTION_FILTERS_VERIFY_CODE) {
            resetSectionFilters()
            return DEFAULT_SECTION_FILTERS
        }
        return try {
            val result = mutableMapOf<String, MutableSet<String>>()
            if (!sectionFiltersFile.exists()) {
                // 一次性迁移旧 SharedPreferences 数据
                migrateLegacySectionFilters(result)
                if (result.isEmpty()) {
                    // 无旧数据时写入默认配置
                    saveAllSectionFilters(DEFAULT_SECTION_FILTERS)
                    return DEFAULT_SECTION_FILTERS
                }
                return result
            }
            val json = org.json.JSONObject(sectionFiltersFile.readText(Charsets.UTF_8))
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val array = json.optJSONArray(key)
                val cats = mutableSetOf<String>()
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val v = array.optString(i, "")
                        if (v.isNotEmpty()) cats.add(v)
                    }
                }
                if (cats.isNotEmpty()) result[key] = cats
            }
            // 文件存在但内容为空（{}）时，也恢复默认配置
            if (result.isEmpty()) {
                saveAllSectionFilters(DEFAULT_SECTION_FILTERS)
                return DEFAULT_SECTION_FILTERS
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load section filters", e)
            saveAllSectionFilters(DEFAULT_SECTION_FILTERS)
            DEFAULT_SECTION_FILTERS
        }
    }

    private fun migrateLegacySectionFilters(result: MutableMap<String, MutableSet<String>>) {
        try {
            val raw = settings.getString("completion_filter_sections", "") ?: ""
            if (raw.isEmpty()) return
            for (entry in raw.split(";")) {
                if (entry.isEmpty()) continue
                val parts = entry.split(":", limit = 2)
                if (parts.size == 2) {
                    val cats = parts[1].split(",").filter { it.isNotEmpty() }.toMutableSet()
                    if (cats.isNotEmpty()) result[parts[0]] = cats
                }
            }
            if (result.isNotEmpty()) {
                saveAllSectionFilters(result)
                settings.edit().remove("completion_filter_sections").remove("completion_filter_verify_code").apply()
            }
        } catch (e: Exception) {
            Log.e(TAG, "migrateLegacySectionFilters failed", e)
        }
    }

    // 自定义补全
    var customCompletionsJson: String
        get() = settings.getString("custom_completions_json", "[]") ?: "[]"
        set(value) = settings.edit().putString("custom_completions_json", value).apply()

    // 翻译库自定义条目
    var customTranslations: String
        get() = settings.getString("custom_translations", "") ?: ""
        set(value) = settings.edit().putString("custom_translations", value).apply()

    // 保存翻译库后自动刷新自定义补全表
    var autoRefreshCompletionsOnTranslationSave: Boolean
        get() = settings.getBoolean("auto_refresh_completions_on_translation_save", true)
        set(value) = settings.edit().putBoolean("auto_refresh_completions_on_translation_save", value).apply()

    // 记录上一次执行“从英文补全表反查翻译库刷新中文表”时的原生表验证码。
    // 验证码变化（数据重置/更新）后自动重新刷新一次。
    var completionTranslationRefreshCode: String
        get() = settings.getString("completion_translation_refresh_code", "") ?: ""
        set(value) = settings.edit().putString("completion_translation_refresh_code", value).apply()

    // 翻译屏蔽词开关（配置文件在外部 RWmod/translation_blocklist.json）
    var translationBlockEnabled: Boolean
        get() = settings.getBoolean("translation_block_enabled", true)
        set(value) = settings.edit().putBoolean("translation_block_enabled", value).apply()

    // 快捷符号栏
    var customSymbolsJson: String
        get() = settings.getString("custom_symbols_json", "") ?: ""
        set(value) = settings.edit().putString("custom_symbols_json", value).apply()

    // 自定义补全格式（key: "属性名", value: "格式模板"）
    var customCompletionFormats: String
        get() = settings.getString("custom_completion_formats", "") ?: ""
        set(value) = settings.edit().putString("custom_completion_formats", value).apply()

    // 自定义分类（key: "分类名", value: "true"）
    var customCategories: String
        get() = settings.getString("custom_categories", "") ?: ""
        set(value) = settings.edit().putString("custom_categories", value).apply()

    // 开发者模式
    var devMode: Boolean
        get() = settings.getBoolean("dev_mode", true)
        set(value) = settings.edit().putBoolean("dev_mode", value).apply()

    /** 坐标可视化（开发者实验功能） */
    var devCoordVisual: Boolean
        get() = settings.getBoolean("dev_coord_visual_v2", true)
        set(value) = settings.edit().putBoolean("dev_coord_visual_v2", value).apply()

    /** 内置游戏引擎（开发者实验功能）：开启后编辑器原「坐标可视化」入口改为「内置游戏引擎」；默认开启 */
    var devBuiltInGameEngine: Boolean
        get() = settings.getBoolean("dev_builtin_game_engine_v2", true)
        set(value) = settings.edit().putBoolean("dev_builtin_game_engine_v2", value).apply()

    /** 内置引擎单单位演示：上次选择的标靶单位稳定标识（原版 CustomUnitConfig 的 name/id），存 settings.json */
    var builtInDemoTargetUnitId: String
        get() = settings.getString("builtin_demo_target_unit_id", "") ?: ""
        set(value) = settings.edit().putString("builtin_demo_target_unit_id", value).apply()

    /** 内置引擎单单位演示：自定义标靶方案列表（JSON 编码，含 id/name/unitIds），存 settings.json */
    var builtInDemoTargetPresets: String
        get() = settings.getString("builtin_demo_target_presets", "") ?: ""
        set(value) = settings.edit().putString("builtin_demo_target_presets", value).apply()

    /** 内置引擎单单位演示：当前选中的标靶方案 id（空字符串表示默认标靶），存 settings.json */
    var builtInDemoTargetPresetId: String
        get() = settings.getString("builtin_demo_target_preset_id", "") ?: ""
        set(value) = settings.edit().putString("builtin_demo_target_preset_id", value).apply()

    /** 内置引擎单单位演示：标靶出生 0.2s 无敌窗口（默认 true 保留原行为；false 时标靶不施加出生无敌）。 */
    var builtInDemoTargetInvulnerable: Boolean
        get() = settings.getBoolean("builtin_demo_target_invulnerable", true)
        set(value) = settings.edit().putBoolean("builtin_demo_target_invulnerable", value).apply()

    /** 内置引擎单单位演示：标靶死亡后自动复活（默认 true 保留原行为；false 时标靶死亡后保持死亡）。 */
    var builtInDemoTargetRespawn: Boolean
        get() = settings.getBoolean("builtin_demo_target_respawn", true)
        set(value) = settings.edit().putBoolean("builtin_demo_target_respawn", value).apply()

    /** 内置引擎单单位演示：画面高度档位 0=紧凑 1=标准 2=大屏，存 settings.json */
    var builtInDemoScreenSnap: Int
        get() = settings.getInt("builtin_demo_screen_snap", 0).coerceIn(0, 2)
        set(value) = settings.edit().putInt("builtin_demo_screen_snap", value.coerceIn(0, 2)).apply()

    /** 内置引擎：持久化开关。开启后返回编辑器再进入保留当前对局，不自动重载。 */
    var builtInEnginePersistence: Boolean
        get() = settings.getBoolean("builtin_engine_persistence", false)
        set(value) = settings.edit().putBoolean("builtin_engine_persistence", value).apply()

    /** 内置引擎真实对局模拟：上次选择的模拟地图 key（asset:... 或 file:...），存 settings.json */
    var builtInBattleMapKey: String
        get() = settings.getString("builtin_battle_map_key", "") ?: ""
        set(value) = settings.edit().putString("builtin_battle_map_key", value).apply()

    // === 补全相关子开关 ===
    var devCompletionProvider: Boolean
        get() = settings.getBoolean("dev_completion_provider", true)
        set(value) = settings.edit().putBoolean("dev_completion_provider", value).apply()

    /** 值补全总开关（开发者模式） */
    var devValueCompletion: Boolean
        get() = settings.getBoolean("dev_value_completion", true)
        set(value) = settings.edit().putBoolean("dev_value_completion", value).apply()
    /** 布尔值补全 */
    var devValueCompletionBool: Boolean
        get() = settings.getBoolean("dev_value_completion_bool", true)
        set(value) = settings.edit().putBoolean("dev_value_completion_bool", value).apply()
    /** LogicBoolean 值补全 */
    var devValueCompletionLogicBoolean: Boolean
        get() = settings.getBoolean("dev_value_completion_logic_boolean", true)
        set(value) = settings.edit().putBoolean("dev_value_completion_logic_boolean", value).apply()
    /** 枚举值补全 */
    var devValueCompletionEnum: Boolean
        get() = settings.getBoolean("dev_value_completion_enum", true)
        set(value) = settings.edit().putBoolean("dev_value_completion_enum", value).apply()
    /** 图片路径补全（默认开启：项目图 + SHARED:/CORE: 内置共享图） */
    var devValueCompletionImage: Boolean
        get() = settings.getBoolean("dev_value_completion_image", true)
        set(value) = settings.edit().putBoolean("dev_value_completion_image", value).apply()
    /** 单位/抛射体生成补全 */
    var devValueCompletionUnitSpawn: Boolean
        get() = settings.getBoolean("dev_value_completion_unit_spawn", true)
        set(value) = settings.edit().putBoolean("dev_value_completion_unit_spawn", value).apply()
    /** autoTriggerOnEvent 事件补全 */
    var devValueCompletionAutoTriggerOnEvent: Boolean
        get() = settings.getBoolean("dev_value_completion_auto_trigger_on_event", true)
        set(value) = settings.edit().putBoolean("dev_value_completion_auto_trigger_on_event", value).apply()

    // === 解析相关子开关 ===
    var devSectionParsing: Boolean
        get() = settings.getBoolean("dev_section_parsing", true)
        set(value) = settings.edit().putBoolean("dev_section_parsing", value).apply()
    var devTranslationEngine: Boolean
        get() = if (::settings.isInitialized) settings.getBoolean("dev_translation_engine", true) else true
        set(value) = settings.edit().putBoolean("dev_translation_engine", value).apply()
    /** 完全匹配翻译（针对自定义补全表）：无符号分割的英文/中文内容视为一个整体，仅整段命中翻译库才翻译（如 priceCredits 不再拆译） */
    var devFullMatchTranslation: Boolean
        get() = if (::settings.isInitialized) settings.getBoolean("dev_full_match_translation", true) else true
        set(value) = settings.edit().putBoolean("dev_full_match_translation", value).apply()

    /**
     * 翻译屏蔽系统修复（开发者开关，默认开启）：
     * 开启后按最近区域解析文本域/全量域嵌套；关闭时保持旧屏蔽逻辑不变。
     */
    var devTranslationShieldFix: Boolean
        get() = devTranslationShieldFixTestOverride
            ?: if (::settings.isInitialized) settings.getBoolean("dev_translation_shield_fix", true) else true
        set(value) = settings.edit().putBoolean("dev_translation_shield_fix", value).apply()

    /** 仅 JVM 单测使用：覆盖新开关，避免依赖 SharedPreferences；生产代码不要设置。 */
    @Volatile
    internal var devTranslationShieldFixTestOverride: Boolean? = null
    /** 多线程：并行处理缓存预热/项目扫描/搜索/版本对比（默认开启） */
    var devParallelPreheat: Boolean
        get() = if (::settings.isInitialized) settings.getBoolean("dev_parallel_preheat", true) else true
        set(value) = settings.edit().putBoolean("dev_parallel_preheat", value).apply()
    var devDebugTaskProgress: Boolean
        get() = settings.getBoolean("dev_debug_task_progress", true)
        set(value) = settings.edit().putBoolean("dev_debug_task_progress", value).apply()

    /** 崩溃报告（开发者模式，默认开启）：开启后记录真实崩溃并在下次启动进入崩溃报告页。 */
    var devCrashReport: Boolean
        get() = if (::settings.isInitialized) settings.getBoolean("dev_crash_report", true) else true
        set(value) = settings.edit().putBoolean("dev_crash_report", value).apply()

    // === UI相关子开关 ===
    var devLineNumber: Boolean
        get() = settings.getBoolean("dev_line_number", true)
        set(value) = settings.edit().putBoolean("dev_line_number", value).apply()
    var devTabBar: Boolean
        get() = settings.getBoolean("dev_tab_bar", true)
        set(value) = settings.edit().putBoolean("dev_tab_bar", value).apply()
    /**
     * 顶部浮层隐藏（原「滚动折叠」与「按钮折叠」合并后的单一开关，默认开，仅编辑器页生效）：
     * 打开 = 菜单栏汉堡右侧灰色「〉」手动收起、右上角「〈」展开。
     * 滚动**不**驱动折叠（老板明确要求），收起/展开只由这两个按钮决定。
     */
    var devTopFold: Boolean
        get() = settings.getBoolean("dev_top_fold", true)
        set(value) = settings.edit().putBoolean("dev_top_fold", value).apply()
    /**
     * 灯泡按钮动作（默认 true）：true = 补全提示（光标处直接激活补全列表）；false = 代码提示弹窗。
     * 只影响编辑器底部工具栏的「灯泡/提示」按钮，不改行尾灯泡的点亮翻译。
     */
    var devLightbulbCompletionMode: Boolean
        get() = settings.getBoolean("dev_lightbulb_completion_mode", true)
        set(value) = settings.edit().putBoolean("dev_lightbulb_completion_mode", value).apply()

    /**
     * 灯泡附带缺失键检查（默认关）：点底部灯泡时，除原有补全/代码提示外，再检查当前文件
     * （含继承链）缺少的必备节与节内必备属性，只有发现缺失才在编辑区右侧浮层展示。只读，不插入。
     */
    var devRequiredCodeCheck: Boolean
        get() = settings.getBoolean("dev_required_code_check", false)
        set(value) = settings.edit().putBoolean("dev_required_code_check", value).apply()

    // ===== 翻译禁用管理（开发者模式→翻译禁用管理） =====
    // 打开后该类名字在补全、整行翻译、文件翻译缓存中都不翻译（白名单/声明位置见对应实现）。

    /** 设置存储是否已初始化（JVM 单测 / 极早期调用时未初始化，读取开关需回退默认值） */
    private val storageReady: Boolean get() = this::settings.isInitialized

    /** 标签禁用翻译（默认开）：tags 等属性值中的标签名保持原文 */
    var devTranslationBlockTag: Boolean
        get() = if (storageReady) settings.getBoolean("dev_translation_block_tag", true) else true
        set(value) = settings.edit().putBoolean("dev_translation_block_tag", value).apply()

    /** 资源名禁用翻译（默认开）：资源名白名单里的资源名双向停用 */
    var devTranslationBlockResource: Boolean
        get() = if (storageReady) settings.getBoolean("dev_translation_block_resource", true) else true
        set(value) = settings.edit().putBoolean("dev_translation_block_resource", value).apply()

    /** 内存名禁用翻译（默认开）：@memory / defineUnitMemory 声明的名字保持原文 */
    var devTranslationBlockMemory: Boolean
        get() = if (storageReady) settings.getBoolean("dev_translation_block_memory", true) else true
        set(value) = settings.edit().putBoolean("dev_translation_block_memory", value).apply()

    /** 变量名禁用翻译（默认开）：@global / @define 声明的变量名保持原文 */
    var devTranslationBlockVariable: Boolean
        get() = if (storageReady) settings.getBoolean("dev_translation_block_variable", true) else true
        set(value) = settings.edit().putBoolean("dev_translation_block_variable", value).apply()

    /** 翻译禁用默认值迁移版本：1 = 四类禁用默认开启（升级时清一次翻译缓存） */
    var translationBlockDefaultsVersion: Int
        get() = if (storageReady) settings.getInt("translation_block_defaults_version", 0) else 0
        set(value) {
            if (storageReady) settings.edit().putInt("translation_block_defaults_version", value).apply()
        }


    /**
     * 编辑器内联预览（默认开）：在图片路径旁显示缩略图、颜色值旁显示色块、音频旁显示试听按钮、
     * 文本文件路径旁显示跳转按钮。方块边长 = 一个字高，随字号自动对齐。
     */
    var devInlineDecor: Boolean
        get() = settings.getBoolean("dev_inline_decor", true)
        set(value) = settings.edit().putBoolean("dev_inline_decor", value).apply()
    /**
     * 平板模式：整个 App 强制横屏 + 编辑器左右两个工作区同时编辑（中间分割线可拖）。
     * 仅开发者模式可开；开启后 MainActivity 按此请求横屏，编辑器按双栏渲染。
     */
    var devTabletMode: Boolean
        get() = settings.getBoolean("dev_tablet_mode", false)
        set(value) = settings.edit().putBoolean("dev_tablet_mode", value).apply()
    /** 小菜单栏显示复制文件名/路径 */
    var devShowCopyPath: Boolean
        get() = settings.getBoolean("dev_show_copy_path", false)
        set(value) = settings.edit().putBoolean("dev_show_copy_path", value).apply()
    /** 节名显示栏（点击可跳转） */
    var devSectionBar: Boolean
        get() = settings.getBoolean("dev_section_bar", false)
        set(value) = settings.edit().putBoolean("dev_section_bar", value).apply()
    /** 节补全：光标在节内空行时自动弹出补全 */
    var devSectionCompletion: Boolean
        get() = settings.getBoolean("dev_section_completion", true)
        set(value) = settings.edit().putBoolean("dev_section_completion", value).apply()
    /** 行尾灯泡（强制翻译单行 value） */
    var devLightbulbEnabled: Boolean
        get() = settings.getBoolean("dev_lightbulb_enabled", false)
        set(value) = settings.edit().putBoolean("dev_lightbulb_enabled", value).apply()
    /** 调色盘使用 HSV 色盘（左侧取色盘 + 右侧滑杆，默认开启） */
    var devHsvPicker: Boolean
        get() = settings.getBoolean("dev_hsv_picker", true)
        set(value) = settings.edit().putBoolean("dev_hsv_picker", value).apply()
    /**
     * 括号配对优化（默认开启）：输入法一次提交成对括号时把光标放到中间，
     * 并在配对区域内显示主题色高亮；高亮内按换行改为跳到右括号后。
     * 关闭后完全走 sora 原生输入路径，不加任何额外处理。
     */
    var devPairOptimize: Boolean
        get() = settings.getBoolean("dev_pair_optimize", true)
        set(value) = settings.edit().putBoolean("dev_pair_optimize", value).apply()
    /**
     * 补全闭合符去重（默认开启）：补全插入的文本末尾是引号/右括号等收尾符，
     * 且光标后正好紧跟同一个字符时，把它一并替换掉，避免出现 `'标签2''` 这种重复收尾。
     * 关闭后与旧行为完全一致（只替换光标前的内容）。
     */
    var devCompletionCloserMerge: Boolean
        get() = settings.getBoolean("dev_completion_closer_merge", true)
        set(value) = settings.edit().putBoolean("dev_completion_closer_merge", value).apply()
    /** 继承链查看（编辑器更多菜单，默认开启）。仅控制「查看」入口；继承链缓存预热不受此开关影响，始终执行。 */
    var devInheritanceView: Boolean
        get() = settings.getBoolean("dev_inheritance_view", true)
        set(value) = settings.edit().putBoolean("dev_inheritance_view", value).apply()

    // === 保存相关子开关 ===
    var devSaveOnPause: Boolean
        get() = settings.getBoolean("dev_save_on_pause", true)
        set(value) = settings.edit().putBoolean("dev_save_on_pause", value).apply()

    // === 文件加载相关子开关 ===
    var devFileLoading: Boolean
        get() = settings.getBoolean("dev_file_loading", true)
        set(value) = settings.edit().putBoolean("dev_file_loading", value).apply()
    var devRecentFiles: Boolean
        get() = settings.getBoolean("dev_recent_files", true)
        set(value) = settings.edit().putBoolean("dev_recent_files", value).apply()
    /** 文件浏览器布局：true=双栏（默认），false=单栏。开关入口在文件浏览器「更多」菜单，不在开发者模式。 */
    var devMtBrowserLayout: Boolean
        get() = settings.getBoolean("dev_mt_browser_layout", true)
        set(value) = settings.edit().putBoolean("dev_mt_browser_layout", value).apply()

    // === AI 助手（仅用于版本对比生成更新报告） ===
    /** AI 服务地址（OpenAI 兼容，末尾不含 /chat/completions） */
    var aiBaseUrl: String
        get() = settings.getString("ai_base_url", "https://token.sensenova.cn/v1") ?: "https://token.sensenova.cn/v1"
        set(value) = settings.edit().putString("ai_base_url", value.trimEnd('/')).apply()
    /** 内置默认密钥锁定的模型（仅自定义密钥后可自由配置模型） */
    var aiModel: String
        get() {
            val stored = settings.getString("ai_model", "sensenova-6.8-flash-lite") ?: "sensenova-6.8-flash-lite"
            // 使用内置默认密钥时强制锁定默认模型，即使直接改配置文件也无效
            return if (!isAiApiKeyUserSet()) "sensenova-6.8-flash-lite" else stored
        }
        set(value) {
            // 使用内置默认密钥时忽略模型修改，防止绕过 UI 改配置
            if (!isAiApiKeyUserSet()) return
            settings.edit().putString("ai_model", value.trim()).apply()
        }

    /**
     * AI API Key（密文存储于 settings.json，运行时解密；旧版明文 ai_api_key 自动迁移）。
     * Keystore 密钥丢失/数据损坏时回退默认值并清缓存，避免崩溃。
     */
    var aiApiKey: String
        get() {
            val enc = settings.getString("ai_api_key_enc", null)
            if (!enc.isNullOrBlank()) {
                return try {
                    com.rwmodstudio.util.CryptoUtil.decrypt(enc)
                } catch (e: Exception) {
                    settings.edit().remove("ai_api_key_enc").apply()
                    defaultAiApiKey
                }
            }
            // 迁移旧版明文存储（未发布版兜底）
            val legacyPlain = settings.getString("ai_api_key", null)
            if (!legacyPlain.isNullOrBlank()) {
                val newEnc = try { com.rwmodstudio.util.CryptoUtil.encrypt(legacyPlain) } catch (e: Exception) { null }
                if (newEnc != null) {
                    settings.edit().putString("ai_api_key_enc", newEnc).remove("ai_api_key").apply()
                }
                return legacyPlain
            }
            return defaultAiApiKey
        }
        set(value) {
            val enc = com.rwmodstudio.util.CryptoUtil.encrypt(value.trim())
            settings.edit().putString("ai_api_key_enc", enc).apply()
        }

    /**
     * 用户是否已自定义 API Key。
     * false=当前使用内置默认密钥（不可查看、不在 UI 中回显）；true=用户已设置自己的 Key。
     */
    fun isAiApiKeyUserSet(): Boolean =
        !settings.getString("ai_api_key_enc", null).isNullOrBlank() ||
            !settings.getString("ai_api_key", null).isNullOrBlank()

    /** 清除用户自定义 API Key，回退使用内置默认密钥 */
    fun clearAiApiKey() {
        settings.edit().remove("ai_api_key_enc").remove("ai_api_key").apply()
    }

    /** 输出 token 上限：限制 AI 输出长度以缩短生成时间；<=0 表示不限制（由模型默认决定）。 */
    var aiMaxOutputTokens: Int
        get() = settings.getInt("ai_max_output_tokens", 512).coerceIn(0, 4096)
        set(value) = settings.edit().putInt("ai_max_output_tokens", value.coerceIn(0, 4096)).apply()

    /** AI 智能助理（项目助理）：近期弹窗内，以项目 diff 与待办为上下文对话，可维护待办 */
    var devAiAssistant: Boolean
        get() = settings.getBoolean("dev_ai_assistant", false)
        set(value) = settings.edit().putBoolean("dev_ai_assistant", value).apply()

    // === 外部文件导入目录 ===
    var replayImportDir: String
        get() = settings.getString("replay_import_dir", defaultReplayImportDir()) ?: defaultReplayImportDir()
        set(value) = settings.edit().putString("replay_import_dir", value).apply()

    var rwmodImportDir: String
        get() = settings.getString("rwmod_import_dir", defaultRwmodImportDir()) ?: defaultRwmodImportDir()
        set(value) = settings.edit().putString("rwmod_import_dir", value).apply()

    fun defaultReplayImportDir(): String {
        val es = android.os.Environment.getExternalStorageDirectory()
        return listOf(
            java.io.File(es, "rustedWarfare/replays"),
            java.io.File(es, "Android/data/com.corrodinggames.rts/files/rustedWarfare/replays"),
            java.io.File(es, "games/com.corrodinggames.rts/replays")
        ).firstOrNull { it.exists() }?.absolutePath
            ?: java.io.File(es, "rustedWarfare/replays").absolutePath
    }

    fun defaultRwmodImportDir(): String {
        val es = android.os.Environment.getExternalStorageDirectory()
        return listOf(
            java.io.File(es, "rustedWarfare/units"),
            java.io.File(es, "Android/data/com.corrodinggames.rts/files/rustedWarfare/units"),
            java.io.File(es, "games/com.corrodinggames.rts/units")
        ).firstOrNull { it.exists() }?.absolutePath
            ?: java.io.File(es, "rustedWarfare/units").absolutePath
    }

    var mapImportDir: String
        get() = settings.getString("map_import_dir", defaultMapImportDir()) ?: defaultMapImportDir()
        set(value) = settings.edit().putString("map_import_dir", value).apply()

    fun defaultMapImportDir(): String {
        val es = android.os.Environment.getExternalStorageDirectory()
        return listOf(
            java.io.File(es, "rustedWarfare/maps"),
            java.io.File(es, "rustedWarfare/rusted_warfare_maps"),
            java.io.File(es, "rusted_warfare_maps"),
            java.io.File(es, "Android/data/com.corrodinggames.rts/files/rustedWarfare/maps"),
            java.io.File(es, "games/com.corrodinggames.rts/maps")
        ).firstOrNull { it.exists() }?.absolutePath
            ?: java.io.File(es, "rustedWarfare/maps").absolutePath
    }

    // === 近期修改 ===
    var recentHistoryLimit: Int
        get() {
            val raw = settings.getInt("recent_history_limit", 100)
            return raw.coerceIn(50, 200)
        }
        set(value) = settings.edit().putInt("recent_history_limit", value.coerceIn(50, 200)).apply()

    // === 最近对话框缓存 ===
    var lastRecentDialogTab: Boolean
        get() = settings.getBoolean("last_recent_dialog_tab", false)
        set(value) = settings.edit().putBoolean("last_recent_dialog_tab", value).apply()

    // === 首页置顶项目 ===
    var pinnedHomeItems: Set<String>
        get() = (settings.getString("pinned_home_items", "") ?: "").split(";").filter { it.isNotEmpty() }.toSet()
        set(value) = settings.edit().putString("pinned_home_items", value.take(50).joinToString(";")).apply()

    fun togglePinnedHomeItem(path: String): Boolean {
        val current = pinnedHomeItems.toMutableSet()
        val added = if (path in current) {
            current.remove(path)
            false
        } else {
            current.add(path)
            true
        }
        pinnedHomeItems = current
        return added
    }

    // === 代码表页面状态 ===
    /** 代码表搜索框关键词 */
    var codeRefSearchQuery: String
        get() = settings.getString("code_ref_search_query", "") ?: ""
        set(value) = settings.edit().putString("code_ref_search_query", value).apply()

    /** 代码表浏览模式展开的分类（空表示全部收起） */
    var codeRefExpandedCategory: String
        get() = settings.getString("code_ref_expanded_category", "") ?: ""
        set(value) = settings.edit().putString("code_ref_expanded_category", value).apply()

    /** 代码表搜索模式展开的分类（空表示全部收起） */
    var codeRefSearchExpandedCategory: String
        get() = settings.getString("code_ref_search_expanded_category", "") ?: ""
        set(value) = settings.edit().putString("code_ref_search_expanded_category", value).apply()

    /** 代码表浏览列表滚动位置 */
    var codeRefBrowseScrollIndex: Int
        get() = settings.getInt("code_ref_browse_scroll_index", 0)
        set(value) = settings.edit().putInt("code_ref_browse_scroll_index", value.coerceAtLeast(0)).apply()

    var codeRefBrowseScrollOffset: Int
        get() = settings.getInt("code_ref_browse_scroll_offset", 0)
        set(value) = settings.edit().putInt("code_ref_browse_scroll_offset", value.coerceAtLeast(0)).apply()

    /** 代码表搜索列表滚动位置 */
    var codeRefSearchScrollIndex: Int
        get() = settings.getInt("code_ref_search_scroll_index", 0)
        set(value) = settings.edit().putInt("code_ref_search_scroll_index", value.coerceAtLeast(0)).apply()

    var codeRefSearchScrollOffset: Int
        get() = settings.getInt("code_ref_search_scroll_offset", 0)
        set(value) = settings.edit().putInt("code_ref_search_scroll_offset", value.coerceAtLeast(0)).apply()

    // === 首次启动引导 ===
    var onboardingVerified: Boolean
        get() = readVerifyCode(VERIFY_ONBOARDING) == ONBOARDING_VERIFY_CODE
        set(value) {
            if (value) {
                writeVerifyCode(VERIFY_ONBOARDING, ONBOARDING_VERIFY_CODE)
            } else {
                writeVerifyCode(VERIFY_ONBOARDING, "")
            }
        }

}
