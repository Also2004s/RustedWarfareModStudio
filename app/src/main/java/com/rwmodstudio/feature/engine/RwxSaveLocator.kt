package com.rwmodstudio.feature.engine

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * 存档扫描辅助（与 A 线读档 API 对接的约定接口）。
 *
 * 存档目录与扩展名来自原版 `GameSaver`：相对目录 `saves/`、扩展名 `.rwsave`。
 * 这里只列文件、不解析存档内容；读档严格走原版 `GameModeType.savedGame` →
 * `gameSaver.loadSaveFile`，不自造存档格式、不复制、不改写存档文件。
 *
 * 目录覆盖：
 * - 应用外部 files 目录下的 `saves/`（旧版本宿主 `/SD/` 映射落点，兼容读取）；
 * - 原版公共外部目录 `<外部存储>/rustedWarfare/saves/`（内置引擎当前写盘根，与原版一致）；
 * - Android/data 与 games 镜像目录。
 * 目录不存在、不可读或读取失败时收集到 [SaveScanResult.warnings]，不抛异常、不崩溃。
 * 重新扫描即可发现新增/删除的存档。
 */
object RwxSaveLocator {

    private const val SAVE_EXTENSION = ".rwsave"

    /** 一条存档记录：[file] 为原版存档绝对路径，选中后直接交给原版读档链路。 */
    data class SaveEntry(
        val file: File,
        val sizeBytes: Long,
        val lastModified: Long,
        /** 含扩展名的存档文件名（如 `autosave.rwsave`），默认取 [file] 名。 */
        val fileName: String = file.name,
        /** 去掉 `.rwsave` 后缀后的展示名。 */
        val displayName: String = file.name.removeSuffix(SAVE_EXTENSION),
        /** 面板去重/选中用的稳定 key。 */
        val key: String = "file:${file.absolutePath}",
    )

    data class SaveScanResult(
        val entries: List<SaveEntry>,
        val warnings: List<String>,
    )

    /** 原版及其常用镜像存档目录（按优先级排列，去重）。[context] 提供时追加应用外部 files `saves/`。 */
    fun searchDirs(context: Context? = null): List<File> {
        val external = Environment.getExternalStorageDirectory()
        val candidates = mutableListOf<File>()
        context?.getExternalFilesDir(null)?.let { candidates.add(File(it, "saves")) }
        candidates.add(File("/storage/emulated/0/rustedWarfare/saves"))
        candidates.add(File(external, "rustedWarfare/saves"))
        candidates.add(File(external, "Android/data/com.corrodinggames.rts/files/rustedWarfare/saves"))
        candidates.add(File(external, "Android/data/com.corrodinggames.rts/files/saves"))
        candidates.add(File(external, "Android/data/com.corrodinggames.rts/saves"))
        candidates.add(File(external, "games/com.corrodinggames.rts/saves"))
        candidates.add(File(external, "Documents/rustedWarfare/saves"))
        candidates.add(File(external, "Download/rustedWarfare/saves"))
        if (context != null) {
            context.getExternalFilesDirs(null).filterNotNull().forEach { appDir ->
                // <卷>/Android/data/<包名>/files -> <卷>/rustedWarfare/saves
                var p: File? = appDir
                repeat(3) { p = p?.parentFile }
                p?.let { root -> candidates.add(File(root, "rustedWarfare/saves")) }
            }
        }
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<File>()
        for (dir in candidates) {
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (seen.add(key)) out.add(dir)
        }
        return out
    }

    /**
     * 完整扫描：存档列表（修改时间倒序）+ 不可读目录提示。
     * 无存档时 [SaveScanResult.entries] 为空；权限/读取失败体现在 [SaveScanResult.warnings]。
     */
    fun scanWithWarnings(context: Context? = null): SaveScanResult {
        val warnings = LinkedHashSet<String>()
        val seen = HashSet<String>()
        val out = mutableListOf<SaveEntry>()

        for (dir in searchDirs(context)) {
            if (!dir.exists()) continue
            if (!dir.isDirectory) {
                warnings.add("存档路径不是目录：${dir.absolutePath}")
                continue
            }
            if (!dir.canRead()) {
                warnings.add("存档目录不可读（权限不足）：${dir.absolutePath}")
                continue
            }
            val files = runCatching {
                dir.listFiles { file ->
                    file.isFile && file.name.endsWith(SAVE_EXTENSION, ignoreCase = true)
                }
            }.getOrNull()
            if (files == null) {
                warnings.add("存档目录不可读（权限不足）：${dir.absolutePath}")
                continue
            }
            for (file in files) {
                addSave(out, seen, file)
            }
        }
        if (context != null) {
            for (file in queryMediaStoreSaves(context)) {
                addSave(out, seen, file)
            }
        }
        scanKnownVolumes(seen, out)

        val sorted = out.sortedWith(
            compareByDescending<SaveEntry> { it.lastModified }
                .thenBy { it.fileName.lowercase() }
        )
        return SaveScanResult(entries = sorted, warnings = warnings.toList())
    }

    /** 仅返回存档列表（不含不可读目录提示），兼容既有调用方。 */
    fun scan(context: Context? = null): List<SaveEntry> = scanWithWarnings(context).entries

    private fun addSave(out: MutableList<SaveEntry>, seen: MutableSet<String>, file: File) {
        if (!file.isFile || !file.name.endsWith(SAVE_EXTENSION, ignoreCase = true)) return
        val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (!seen.add(key)) return
        out.add(
            SaveEntry(
                file = file,
                sizeBytes = file.length(),
                lastModified = file.lastModified(),
            )
        )
    }

    /**
     * 通过系统媒体库查找全盘 `.rwsave`：
     * 原版安卓 11+ 允许玩家把外部文件夹选到任意目录（SAF），只靠固定目录会漏掉存档。
     */
    /**
     * 原版安卓 11+ 允许玩家把外部文件夹选到任意目录（SAF），目录名和层级都不固定；
     * 固定路径和媒体库都可能漏，最后在外部存储根目录做受限广度搜索兜底。
     */
    private fun scanKnownVolumes(seen: MutableSet<String>, out: MutableList<SaveEntry>) {
        val roots = LinkedHashSet<File>()
        roots.add(Environment.getExternalStorageDirectory())
        val skipNames = setOf(
            "Android", "DCIM", "Pictures", "Movies", "Music", "MIUI", "tencent",
            "Alipay", "baidu", "BaiduNetdisk", "netease", "Quark",
            "Notifications", "Recordings", "Ringtones", "Alarms", "Podcasts",
            "Audiobooks", "Books", "ColorOS", "huawei", "Huawei", "MIUIbackup",
        )
        var visited = 0
        val maxDirs = 600
        val queue = ArrayDeque<Pair<File, Int>>()
        roots.forEach { queue.add(it to 0) }
        while (queue.isNotEmpty() && visited < maxDirs) {
            val (dir, depth) = queue.removeFirst()
            visited++
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                if (child.isFile && child.name.endsWith(SAVE_EXTENSION, ignoreCase = true)) {
                    addSave(out, seen, child)
                } else if (child.isDirectory && depth < 4) {
                    val name = child.name
                    if (name.startsWith(".")) continue
                    if (depth == 0 && name in skipNames) continue
                    if (depth < 3) queue.add(child to depth + 1)
                }
            }
        }
    }

    private fun queryMediaStoreSaves(context: Context): List<File> {
        val result = mutableListOf<File>()
        runCatching {
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Files.getContentUri("external")
            }
            val projection = arrayOf(
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.RELATIVE_PATH,
            )
            context.contentResolver.query(
                collection,
                projection,
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?",
                arrayOf("%$SAVE_EXTENSION"),
                null,
            )?.use { cursor ->
                val dataIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                val nameIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val relIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    if (name.isNullOrBlank() || !name.endsWith(SAVE_EXTENSION, ignoreCase = true)) continue
                    val data = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    val direct = data?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                    if (direct != null) {
                        result.add(direct)
                        continue
                    }
                    val rel = if (relIdx >= 0) cursor.getString(relIdx) else null
                    if (!rel.isNullOrBlank()) {
                        val candidate = File(Environment.getExternalStorageDirectory(), rel.trimStart('/') + name)
                        if (candidate.isFile) result.add(candidate)
                    }
                }
            }
        }
        return result
    }
}
