package com.rwmodstudio.feature.engine

import android.util.Log
import io.github.rwx.host.ReplayMetadataProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 回放元信息：只读取回放头里的游戏版本和内嵌 customUnits 清单（单位名、配置指纹、所属模组标题）。
 * 模组版本按原版习惯直接包含在模组标题里，所以这里不额外拆版本字段。
 */
data class RwxReplayMetadata(
    val gameVersion: String,
    val modTitles: List<String>,
    val units: List<ReplayMetadataProbe.UnitRecord>,
    val error: String? = null,
) {
    val readingFailed: Boolean get() = error != null
}

/** 回放单位与当前已加载模组的匹配结果（供指定模组播放校验）。 */
data class RwxReplayModMatch(
    val matched: Int,
    val missing: Int,
    val changed: Int,
) {
    val allMatched: Boolean get() = missing == 0 && changed == 0
}

object RwxReplayMetadataReader {
    private const val TAG = "RwxReplayMeta"

    private data class CacheEntry(
        val filePath: String,
        val size: Long,
        val modified: Long,
        val metadata: RwxReplayMetadata,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    fun cached(file: File): RwxReplayMetadata? {
        val entry = cache[file.absolutePath] ?: return null
        return entry.metadata.takeIf { entry.size == file.length() && entry.modified == file.lastModified() }
    }

    suspend fun read(file: File): RwxReplayMetadata = withContext(Dispatchers.IO) {
        val size = file.length()
        val modified = file.lastModified()
        val key = file.absolutePath
        cache[key]?.let { entry ->
            if (entry.size == size && entry.modified == modified) return@withContext entry.metadata
        }
        val metadata = try {
            val result = ReplayMetadataProbe.read(key)
            RwxReplayMetadata(
                gameVersion = result.gameVersion,
                modTitles = result.modTitles,
                units = result.units,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "read replay metadata failed: ${file.name}", t)
            RwxReplayMetadata(
                gameVersion = "",
                modTitles = emptyList(),
                units = emptyList(),
                error = t.message ?: t.javaClass.simpleName,
            )
        }
        cache[key] = CacheEntry(key, size, modified, metadata)
        metadata
    }

    fun clearCache() {
        cache.clear()
    }
}

fun matchReplayUnits(
    metadata: RwxReplayMetadata,
    loadedActiveConfigs: List<com.corrodinggames.rts.game.units.custom.CustomUnitConfig>,
): RwxReplayModMatch {
    if (metadata.units.isEmpty()) return RwxReplayModMatch(0, 0, 0)
    val byName = HashMap<String, MutableList<Int>>()
    for (config in loadedActiveConfigs) {
        if (config == null) continue
        val name = runCatching { config.name }.getOrNull() ?: continue
        val hash = runCatching { config.configHash }.getOrDefault(0)
        byName.getOrPut(name) { ArrayList() }.add(hash)
    }
    var matched = 0
    var missing = 0
    var changed = 0
    for (record in metadata.units) {
        val hashes = byName[record.name]
        if (hashes == null) {
            missing++
        } else if (hashes.contains(record.configHash)) {
            matched++
        } else {
            changed++
        }
    }
    return RwxReplayModMatch(matched, missing, changed)
}
