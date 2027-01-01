package io.github.rwx

/**
 * 宿主层资源路径归一（不含任何游戏规则/解析逻辑）。
 *
 * APK 中只保留一份原版资源：`assets/engine/vanilla/`。历史代码里有直接通过
 * Android AssetManager 读取顶层 `drawable/`、`maps/`、`music/`、`sounds/`、`font/`
 * 等目录的入口；这里把它们统一映射到 `engine/vanilla/<path>`，
 * 使内置引擎与旧页面/播放器共用同一份资源。
 */
object LegacyAssetPaths {
    const val VANILLA_ROOT: String = "engine/vanilla"

    private val VANILLA_BUCKETS: Set<String> = setOf(
        "builtin_mods",
        "builtin_mods_enabled",
        "drawable",
        "font",
        "i18n",
        "maps",
        "music",
        "shaders",
        "sounds",
        "tilesets",
        "translations",
        "units",
    )

    /**
     * 旧顶层资源路径 → canonical assets 路径。
     * 只对原版资源目录加 `engine/vanilla/` 前缀；应用自有 `data/`、`tables/`、
     * `textmate/` 等路径保持原样。
     */
    @JvmStatic
    fun resolve(path: String): String {
        var normalized = path.trim().replace('\\', '/')
        while (normalized.startsWith("/")) normalized = normalized.substring(1)
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length - 1)
        if (normalized.isEmpty()) return normalized
        if (normalized == VANILLA_ROOT || normalized.startsWith("$VANILLA_ROOT/")) return normalized
        val key = if (normalized.startsWith("assets/")) normalized.substring("assets/".length) else normalized
        val bucket = key.substringBefore('/')
        return if (bucket in VANILLA_BUCKETS) "$VANILLA_ROOT/$key" else normalized
    }

    /**
     * 引擎请求路径（相对原版资源根，如 `units/common.ini`）→ `assets/engine/vanilla/<path>`。
     * 用于仅面向原版引擎的 AssetSource 适配。
     */
    @JvmStatic
    fun vanilla(path: String): String {
        var normalized = path.trim().replace('\\', '/')
        while (normalized.startsWith("/")) normalized = normalized.substring(1)
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length - 1)
        if (normalized.isEmpty()) return VANILLA_ROOT
        if (normalized == VANILLA_ROOT || normalized.startsWith("$VANILLA_ROOT/")) return normalized
        val key = if (normalized.startsWith("assets/")) normalized.substring("assets/".length) else normalized
        return "$VANILLA_ROOT/$key"
    }
}