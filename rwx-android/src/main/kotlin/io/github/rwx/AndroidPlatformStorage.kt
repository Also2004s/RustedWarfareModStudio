package io.github.rwx

import android.content.Context
import com.corrodinggames.rts.gameFramework.file.FileHelper
import java.io.File
import java.io.InputStream

class AndroidPlatformStorage(context: Context) : PlatformStorage {
    private val appContext: Context = context.applicationContext
    private val assets = appContext.assets
    // 内置引擎运行时数据根：与原版游戏完全一致，为 <外部存储>/rustedWarfare。
    // crashes.txt、saves/、replays/、maps/、units/、logs/desyncs/ 等相对结构保持原版不变；
    // 应用自身配置/导出仍留在 RWmod。
    private val externalRoot: File = engineDataRoot().also { runCatching { it.mkdirs() } }
    override val rootDir: StorageLocation = location("/SD/rustedWarfare/", this.externalRoot)
    override val localDir: StorageLocation = location("/LOCAL/", appContext.filesDir)
    override val cacheDir: StorageLocation = location("/LOCAL/cache/", appContext.externalCacheDir!!)
    override val unitsDir: StorageLocation = location("/SD/rustedWarfare/units/", File(this.externalRoot, "units"))
    override val modsDir: StorageLocation = this.unitsDir
    override val mapsDir: StorageLocation = location("/SD/rustedWarfare/maps/", File(this.externalRoot, "maps"))
    override val savesDir: StorageLocation = location("/SD/rustedWarfare/saves/", File(this.externalRoot, "saves"))
    override val replaysDir: StorageLocation =
        location("/SD/rustedWarfare/replays/", File(this.externalRoot, "replays"))

    override fun location(kind: StorageKind): StorageLocation {
        return when (kind) {
            StorageKind.ROOT -> this.rootDir
            StorageKind.LOCAL -> this.localDir
            StorageKind.CACHE -> this.cacheDir
            StorageKind.MODS -> this.modsDir
            StorageKind.UNITS -> this.unitsDir
            StorageKind.MAPS -> this.mapsDir
            StorageKind.SAVES -> this.savesDir
            StorageKind.REPLAYS -> this.replaysDir
        }
    }


    override fun listAssets(prefix: String): List<String> {
        val normalized = prefix.trimAssetPath()
        return runCatching {
            assets.list(LegacyAssetPaths.resolve(normalized))
                ?.map { child -> "$normalized/$child".trimAssetPath() }
                ?.sorted()
                ?: resolveVirtualPath(normalized)?.list()?.toList()?.sorted()
                ?: safList(normalized)?.map { child -> "$normalized/$child".trimAssetPath() }?.sorted()
                ?: emptyList()
        }.getOrElse { emptyList() }
    }

    override fun assetFileExists(path: String): Boolean {
        val normalized = path.trimAssetPath()
        return runCatching {
            assets.open(LegacyAssetPaths.resolve(normalized)).use { }
            true
        }.getOrElse {
            resolveVirtualPath(normalized)?.isFile == true || safExists(normalized)
        }
    }

    override fun readAssetBytes(path: String): ByteArray? {
        val normalized = path.trimAssetPath()
        return runCatching {
            assets.open(LegacyAssetPaths.resolve(normalized)).use { it.readBytes() }
        }.getOrElse {
            resolveVirtualPath(normalized)?.takeIf(File::isFile)?.readBytes()
                ?: safOpen(normalized)?.readBytes()
        }
    }

    override fun openAssetStream(path: String): InputStream? {
        val normalized = path.trimAssetPath()
        return runCatching {
            assets.open(LegacyAssetPaths.resolve(normalized))
        }.getOrElse {
            resolveVirtualPath(normalized)?.takeIf(File::isFile)?.inputStream()
                ?: safOpen(normalized)
        }
    }

    override fun createDirectories() {
        this.rootDir.file.mkdirs()
        this.localDir.file.mkdirs()
        this.cacheDir.file.mkdirs()
        this.unitsDir.file.mkdirs()
        this.mapsDir.file.mkdirs()
        this.savesDir.file.mkdirs()
        this.replaysDir.file.mkdirs()
    }

    private fun safPath(normalized: String): String? = runCatching {
        FileHelper.convertAbstractPath(normalized)
    }.getOrNull()?.takeIf { it.contains(SafPlatformBridge.SAF_LINK_SUFFIX) }

    private fun safExists(normalized: String): Boolean =
        safPath(normalized)?.let(SafPlatformBridge::exists) == true

    private fun safList(normalized: String): List<String>? =
        safPath(normalized)?.let(SafPlatformBridge::list)?.toList()

    private fun safOpen(normalized: String): InputStream? =
        safPath(normalized)?.let(SafPlatformBridge::openInput)

    companion object {
        /** 内置引擎运行时数据根：`/storage/emulated/0/rustedWarfare`（与原版游戏根目录完全一致）。 */
        @Suppress("DEPRECATION")
        fun engineDataRoot(): File =
            File(android.os.Environment.getExternalStorageDirectory(), "rustedWarfare")

        /**
         * 把引擎老式写盘链路全部指向原版根 `rustedWarfare`，原版相对目录结构不变：
         * - `LegacyAssetBridge.gameDataRoot` → `rustedWarfare`（crashes.txt、saves/rtsSave、saves/rtsSave.bak、
         *   replays/、maps/、units/、logs/desyncs/）；
         * - `LegacyAssetBridge.cacheDir` → `rustedWarfare/cache`（引擎内部缓存 .cachedata、jvm-mod-api 等）；
         * - 系统属性 `rwx.externalStorage` → `rustedWarfare/saves`（saves/rtsSave.bak，与 saves/rtsSave 同目录）。
         * 读取逻辑与模组/存档/回放/地图的既有位置不变；应用自身配置/导出仍在 RWmod。
         * 返回是否配置成功（目录不可写时保留旧行为）。
         */
        fun configureEngineDataRoot(root: File = engineDataRoot()): Boolean {
            if (root.absolutePath != engineDataRoot().absolutePath) return false
            val ok = runCatching {
                listOf(
                    root,
                    File(root, "saves"),
                    File(root, "replays"),
                    File(root, "maps"),
                    File(root, "units"),
                    File(root, "logs/desyncs"),
                    File(root, "cache"),
                ).forEach { it.mkdirs() }
                root.isDirectory && root.canWrite()
            }.getOrDefault(false)
            if (ok) {
                LegacyAssetBridge.setGameDataRoot(root)
                LegacyAssetBridge.setCacheDir(File(root, "cache"))
                LegacyAssetBridge.setExternalStorageProperty(File(root, "saves"))
            }
            return ok
        }
    }
}
