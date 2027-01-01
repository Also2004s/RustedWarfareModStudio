package com.rwmodstudio.feature.engine

import android.os.Environment
import com.rwmodstudio.core.SettingsManager
import java.io.File

/**
 * 扫描真实 .replay 回放目录（原版游戏目录 + 应用设置中的 .replay 目录），去重后返回。
 * 这里只列文件，不解析回放内容；播放严格交给原版 ReplayEngine。
 */
object RwxReplayLocator {

    data class ReplayEntry(
        val file: File,
        val sizeBytes: Long,
        val lastModified: Long,
    )

    fun searchDirs(): List<File> {
        val external = Environment.getExternalStorageDirectory()
        val candidates = mutableListOf(
            File(external, "rustedWarfare/replays"),
            File(external, "Android/data/com.corrodinggames.rts/files/rustedWarfare/replays"),
            File(external, "games/com.corrodinggames.rts/replays"),
        )
        val configured = SettingsManager.replayImportDir.takeIf { it.isNotBlank() }
        if (configured != null) candidates.add(File(configured))
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<File>()
        for (dir in candidates) {
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (seen.add(key)) out.add(dir)
        }
        return out
    }

    fun scan(): List<ReplayEntry> {
        val seen = HashSet<String>()
        val out = mutableListOf<ReplayEntry>()
        for (dir in searchDirs()) {
            val files = runCatching {
                dir.listFiles { file -> file.isFile && file.name.endsWith(".replay", ignoreCase = true) }
            }.getOrNull() ?: continue
            for (file in files) {
                val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                if (!seen.add(key)) continue
                out.add(ReplayEntry(file, file.length(), file.lastModified()))
            }
        }
        return out.sortedWith(
            compareByDescending<ReplayEntry> { it.lastModified }
                .thenBy { it.file.name.lowercase() }
        )
    }
}