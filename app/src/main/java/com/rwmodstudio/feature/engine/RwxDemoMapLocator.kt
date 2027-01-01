package com.rwmodstudio.feature.engine

import android.content.Context
import android.os.Environment
import com.rwmodstudio.core.RwmodPaths
import com.rwmodstudio.core.SettingsManager
import java.io.File
import java.util.zip.ZipFile

/**
 * 宿主辅助：列举真实对局模拟可选地图。
 * - 内置原版：assets/engine/vanilla/maps 下全部 .tmx（与 reference 原版资源一致，只读 asset 路径）；
 * - 当前模组：模组目录内（含子目录）全部地图；模组以压缩包形式提供时列出包内地图（不可直接加载，见 [DemoMapOption.loadable]）；
 * - 外部地图：递归扫描原版/常用地图目录与 RWmod 地图目录，直接列绝对路径，不复制、不改写。
 * 只做文件/资源名与人数标记读取，不解析地图规则、不加载 tileset。
 */
object RwxDemoMapLocator {

    const val DEFAULT_SKIRMISH_MAP_FILE: String = "[z;p10]Crossing Large (10p).tmx"
    private const val VANILLA_MAPS_ASSET_DIR = "engine/vanilla/maps"
    private val MAP_EXTENSIONS = setOf(".tmx", ".rmg", ".map")
    private val ARCHIVE_EXTENSIONS = setOf(".zip", ".rwm", ".rwmod", ".rpa")

    data class DemoMapOption(
        val key: String,
        val displayName: String,
        val playerCount: Int,
        val source: String,
        val subtitle: String,
        val assetPath: String?,
        val filePath: String?,
        /** 是否可直接交给原版对局链路加载。压缩包内模组地图为 false：需先解压到模组目录。 */
        val loadable: Boolean = true,
    )

    data class MapScanResult(
        val options: List<DemoMapOption>,
        val warnings: List<String>
    )

    /** 递归收集模组目录下全部地图文件（按相对路径排序，保证默认选择稳定）。 */
    fun findMaps(modDir: File): List<File> {
        if (!modDir.isDirectory) return emptyList()
        val result = mutableListOf<File>()
        val warnings = mutableSetOf<String>()
        val seenFiles = HashSet<String>()
        val visitedDirs = HashSet<String>()
        scanDirectory(modDir, result, seenFiles, visitedDirs, warnings)
        return result.sortedBy { it.relativeToOrNull(modDir)?.path ?: it.name }
    }

    /**
     * 原版及其常用镜像外部地图目录（按优先级排列，去重）。
     * 原版引擎实际读取：/SD/rustedWarfare/maps 与旧路径 /SD/rusted_warfare_maps
     * （Android 映射到 <外部存储>/rustedWarfare/maps 与 <外部存储>/rustedWarfare/rusted_warfare_maps）；
     * 另覆盖 Android/data 与 games 镜像、旧版根目录 rusted_warfare_maps、RWmod 工作目录 maps 及旧版 Android/RWmod。
     */
    fun externalMapRoots(context: Context): List<File> {
        val external = Environment.getExternalStorageDirectory()
        val candidates = linkedSetOf(
            File("/storage/emulated/0/rustedWarfare/maps"),
            File(external, "rustedWarfare/maps"),
            // 原版 FileLoader 把 /SD/rusted_warfare_maps 映射到游戏数据根，即这里；
            // ModManager.addExtraMapsForPath("/SD/rusted_warfare_maps") 还会额外带入 rustedWarfare/maps。
            File(external, "rustedWarfare/rusted_warfare_maps"),
            // 旧版原版直接放在内部存储根目录的 rusted_warfare_maps。
            File(external, "rusted_warfare_maps"),
            File("/storage/emulated/0/rusted_warfare_maps"),
            // 原版数据根位于应用专属目录时的镜像。
            File(external, "Android/data/com.corrodinggames.rts/files/rustedWarfare/maps"),
            File(external, "Android/data/com.corrodinggames.rts/files/rustedWarfare/rusted_warfare_maps"),
            File(external, "games/com.corrodinggames.rts/maps"),
        )
        // RWmod 工作目录下的 maps（本工具产出/导入的地图）；取不到时静默跳过。
        runCatching { RwmodPaths.rwmodDir }.getOrNull()?.let { candidates.add(File(it, "maps")) }
        candidates.add(File(external, "Android/RWmod/maps"))
        // 用户在设置中指定的地图导入目录（与回放目录同口径），空值忽略。
        runCatching { SettingsManager.mapImportDir }.getOrNull()?.takeIf { it.isNotBlank() }
            ?.let { candidates.add(File(it)) }
        return candidates.toList()
    }

    /** 完整扫描：内置原版全部地图 + 当前模组地图 + 标准外部地图目录（去重，返回不可读目录提示）。 */
    fun scanBattleMaps(context: Context, modDir: File?): MapScanResult {
        val warnings = LinkedHashSet<String>()
        return runCatching {
            val builtIn = mutableListOf<DemoMapOption>()
            val assetFiles = mutableListOf<String>()
            listAssetMapsRecursive(context, VANILLA_MAPS_ASSET_DIR, assetFiles)
            assetFiles.sorted().forEach { relFromVanilla ->
                val fileName = relFromVanilla.substringAfterLast('/')
                val subDir = relFromVanilla.substringBeforeLast('/', "")
                val assetRel = "maps/$relFromVanilla"
                val sourceLabel = when {
                    subDir == "skirmish" -> "原版·遭遇战"
                    subDir == "normal" -> "原版·战役"
                    subDir == "challenge" -> "原版·挑战"
                    subDir == "survival" -> "原版·生存"
                    subDir == "testing" -> "原版·测试"
                    subDir == "menu_background" -> "原版·菜单"
                    else -> "原版"
                }
                builtIn.add(
                    DemoMapOption(
                        key = "asset:$assetRel",
                        displayName = displayNameOf(fileName),
                        playerCount = playerCountOf(fileName),
                        source = sourceLabel,
                        subtitle = assetRel,
                        assetPath = assetRel,
                        filePath = null,
                        loadable = true
                    )
                )
            }
            val builtInSorted = builtIn.sortedWith(
                compareBy<DemoMapOption>(
                    { if (it.subtitle.startsWith("maps/skirmish/")) 0 else 1 },
                    { -it.playerCount },
                    { it.displayName },
                    { it.subtitle }
                )
            )

            val options = mutableListOf<DemoMapOption>()
            options.addAll(builtInSorted)

            val seenFiles = HashSet<String>()
            val visitedDirs = HashSet<String>()

            // 当前模组内部地图：目录形式递归整棵模组目录（含子目录）；压缩包形式列出包内条目。
            when {
                modDir != null && modDir.isDirectory -> {
                    findMaps(modDir).forEach { file ->
                        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                        if (seenFiles.add(canonical)) {
                            val rel = runCatching { file.relativeTo(modDir).path }.getOrDefault(file.name)
                            options.add(fileOption(file, "模组", rel, loadable = true))
                        }
                    }
                }
                modDir != null && modDir.isFile && isArchiveName(modDir.name) -> {
                    options.addAll(archiveOptions(modDir, warnings))
                }
            }

            // 外部标准地图目录：递归 .tmx/.rmg/.map；不复制、不写入；目录缺失静默跳过，不可读/非目录给提示。
            if (android.os.Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                warnings.add("无全部文件访问权限，外部地图目录可能读不到")
            }
            val externalRootsSeen = HashSet<String>()
            externalMapRoots(context).forEach { root ->
                if (!root.exists()) return@forEach
                val canonicalRoot = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
                if (!externalRootsSeen.add(canonicalRoot)) return@forEach
                if (!root.isDirectory) {
                    warnings.add("地图路径不是目录：${root.absolutePath}")
                    return@forEach
                }
                if (!root.canRead()) {
                    warnings.add("地图目录不可读（权限不足）：${root.absolutePath}")
                    return@forEach
                }
                val source = if (root.absolutePath.replace('\\', '/').contains("/RWmod/")) "RWmod" else "外部"
                val externalFiles = mutableListOf<File>()
                scanDirectory(root, externalFiles, seenFiles, visitedDirs, warnings)
                externalFiles.sortedBy { runCatching { it.absolutePath }.getOrDefault(it.name) }.forEach { file ->
                    options.add(fileOption(file, source, file.absolutePath, loadable = true))
                }
            }

            MapScanResult(options = options, warnings = warnings.toList())
        }.getOrElse { t ->
            warnings.add("地图扫描失败：${t.javaClass.simpleName}: ${t.message.orEmpty()}")
            MapScanResult(options = emptyList(), warnings = warnings.toList())
        }
    }

    private fun fileOption(file: File, source: String, subtitle: String, loadable: Boolean): DemoMapOption =
        DemoMapOption(
            key = "file:${file.absolutePath}",
            displayName = displayNameOf(file.name),
            playerCount = playerCountOf(file.name),
            source = source,
            subtitle = subtitle,
            assetPath = null,
            filePath = file.absolutePath,
            loadable = loadable
        )

    /** 压缩包模组内地图条目：仅列出，[DemoMapOption.loadable] 为 false（原版对局链路只接受磁盘绝对路径）。 */
    private fun archiveOptions(archive: File, warnings: MutableSet<String>): List<DemoMapOption> {
        val out = mutableListOf<DemoMapOption>()
        runCatching {
            ZipFile(archive).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !isSupportedMapFile(entry.name)) continue
                    out.add(
                        DemoMapOption(
                            key = "zip:${archive.absolutePath}!/${entry.name}",
                            displayName = displayNameOf(entry.name),
                            playerCount = playerCountOf(entry.name),
                            source = "模组·压缩包",
                            subtitle = "压缩包内：${entry.name}",
                            assetPath = null,
                            filePath = null,
                            loadable = false
                        )
                    )
                }
            }
        }.onFailure { t ->
            warnings.add("模组压缩包无法读取：${archive.absolutePath}（${t.javaClass.simpleName}）")
        }
        if (out.isNotEmpty()) {
            warnings.add("模组为压缩包，内部地图需解压到模组目录后才能在对局中加载：${archive.name}")
        }
        return out
    }

    private fun scanDirectory(
        dir: File,
        out: MutableList<File>,
        seenFiles: MutableSet<String>,
        visitedDirs: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        val canonicalDir = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        if (!visitedDirs.add(canonicalDir)) return
        if (!dir.exists() || !dir.isDirectory) return
        if (!dir.canRead()) {
            warnings.add("地图目录不可读（权限不足）：${dir.absolutePath}")
            return
        }
        val children = try {
            dir.listFiles()
        } catch (t: Throwable) {
            null
        }
        if (children == null) {
            warnings.add("地图目录不可读（权限不足）：${dir.absolutePath}")
            return
        }
        for (child in children) {
            if (child.isDirectory) {
                if (child.name.startsWith(".")) continue
                scanDirectory(child, out, seenFiles, visitedDirs, warnings)
            } else if (isSupportedMapFile(child.name)) {
                val canonical = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                if (seenFiles.add(canonical)) out.add(child)
            }
        }
    }

    /** 内置地图：从 assets/engine/vanilla/maps 递归列出，返回相对 maps 的路径（如 skirmish/xxx.tmx）。 */
    private fun listAssetMapsRecursive(context: Context, assetDir: String, out: MutableList<String>, prefix: String = "") {
        val entries = try {
            context.assets.list(assetDir)?.toList() ?: emptyList()
        } catch (t: Throwable) {
            emptyList()
        }
        for (entry in entries) {
            val rel = if (prefix.isEmpty()) entry else "$prefix/$entry"
            if (isSupportedMapFile(entry)) {
                out.add(rel)
            } else {
                // 目录：继续尝试列出；文件（如 tileset/tsx）列不出内容时静默跳过。
                val childDir = "$assetDir/$entry"
                val childEntries = try {
                    context.assets.list(childDir)?.toList() ?: emptyList()
                } catch (t: Throwable) {
                    emptyList()
                }
                if (childEntries.isNotEmpty()) {
                    listAssetMapsRecursive(context, childDir, out, rel)
                }
            }
        }
    }

    private fun isSupportedMapFile(name: String): Boolean {
        val lower = name.lowercase()
        return MAP_EXTENSIONS.any { lower.endsWith(it) }
    }

    private fun isArchiveName(name: String): Boolean {
        val lower = name.lowercase()
        return ARCHIVE_EXTENSIONS.any { lower.endsWith(it) }
    }

    fun defaultMapKey(options: List<DemoMapOption>): String {
        val defaultKey = "asset:maps/skirmish/$DEFAULT_SKIRMISH_MAP_FILE"
        return options.firstOrNull { it.key == defaultKey }?.key
            ?: options.firstOrNull { it.source.startsWith("原版") && it.subtitle.startsWith("maps/skirmish/") }?.key
            ?: options.firstOrNull { it.source.startsWith("原版") }?.key
            ?: options.firstOrNull()?.key
            ?: defaultKey
    }

    fun playerCountOf(name: String): Int {
        val tag = Regex("""(?:^|[;\[])p(\d+)""", RegexOption.IGNORE_CASE).find(name)
            ?: Regex("""\((\d+)\s*p\)""", RegexOption.IGNORE_CASE).find(name)
            ?: Regex("""(?:^|[_\-\s])(\d+)\s*p(?:$|[_\-\s.])""", RegexOption.IGNORE_CASE).find(name)
        return tag?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private fun displayNameOf(name: String): String {
        var base = name.substringBeforeLast('.') // 去扩展名
        base = base.replace(Regex("""^\s*l\d+;""", RegexOption.IGNORE_CASE), "")
        base = base.replace(Regex("""^\s*(?:\[[^\]]*]\s*)+"""), "")
        base = base.replace(Regex("""\s*\(\d+\s*p\)\s*$""", RegexOption.IGNORE_CASE), "")
        base = base.replace(Regex("""\s*\(\d+vs\d+p\)\s*$""", RegexOption.IGNORE_CASE), "")
        base = base.replace('_', ' ')
        return base.trim().ifBlank { name.substringBeforeLast('.') }
    }

    private fun File.relativeToOrNull(base: File): File? =
        runCatching { this.relativeTo(base) }.getOrNull()
}
