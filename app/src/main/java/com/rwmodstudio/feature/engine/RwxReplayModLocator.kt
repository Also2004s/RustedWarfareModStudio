package com.rwmodstudio.feature.engine

import java.io.File
import java.util.Locale

/** 回放“指定模组”选择器使用的本机模组条目，标题直接取 mod-info.txt 原文（版本号随标题带出）。 */
data class RwxReplayLocalMod(
    val dir: File,
    val title: String,
)

object RwxReplayModLocator {

    /** 列出本机可选模组：默认模组目录下的项目 + 当前打开项目本身（存在 mod-info.txt）。 */
    fun scan(defaultPath: String, currentProjectRoot: String): List<RwxReplayLocalMod> {
        val roots = LinkedHashSet<String>()
        if (defaultPath.isNotBlank()) roots.add(defaultPath)
        if (currentProjectRoot.isNotBlank()) roots.add(currentProjectRoot)

        val dirs = LinkedHashMap<String, File>()
        fun addCandidate(dir: File) {
            if (!dir.isDirectory || !File(dir, "mod-info.txt").isFile) return
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            dirs.putIfAbsent(key, dir)
        }
        val defaultDir = defaultPath.takeIf { it.isNotBlank() }?.let { File(it) }
        if (defaultDir != null && defaultDir.isDirectory) {
            defaultDir.listFiles()?.forEach { child -> addCandidate(child) }
        }
        if (currentProjectRoot.isNotBlank()) {
            val current = File(currentProjectRoot)
            addCandidate(current)
            // 当前项目可能嵌套在默认模组目录的下一层之外，向上找到含 mod-info.txt 的根。
            var parent = current.parentFile
            var depth = 0
            while (parent != null && depth < 3) {
                if (File(parent, "mod-info.txt").isFile) {
                    addCandidate(parent)
                    break
                }
                parent = parent.parentFile
                depth++
            }
        }
        return dirs.values
            .map { dir -> RwxReplayLocalMod(dir = dir, title = readModTitle(dir)) }
            .sortedWith(compareBy({ it.title.lowercase(Locale.ROOT) }, { it.dir.name.lowercase(Locale.ROOT) }))
    }

    /** 读取 mod-info.txt 的 [mod] title 原文，保留标题中的版本号；读取失败回退目录名。 */
    fun readModTitle(modDir: File): String {
        val info = File(modDir, "mod-info.txt")
        if (info.isFile) {
            runCatching<String> {
                var inMod = false
                info.readLines(Charsets.UTF_8).forEach { raw ->
                    val line = raw.removePrefix("\uFEFF").trim()
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return@forEach
                    if (line.startsWith("[") && line.endsWith("]")) {
                        inMod = line.substring(1, line.length - 1).trim().equals("mod", ignoreCase = true)
                        return@forEach
                    }
                    if (inMod) {
                        val eq = line.indexOf('=')
                        if (eq > 0) {
                            val key = line.substring(0, eq).trim()
                            if (key.equals("title", ignoreCase = true)) {
                                val value = line.substring(eq + 1).trim()
                                if (value.isNotEmpty()) return@runCatching value
                            }
                        }
                    }
                }
                ""
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return modDir.name
    }
}
