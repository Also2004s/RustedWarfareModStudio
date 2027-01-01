// Host boundary: tmpdir-backed PlatformStorage for the headless engine.
// Asset reads are resolved by the LegacyAssetBridge fallback roots at runtime;
// this storage only provides the writable data directories.
package io.github.rwx.host

import io.github.rwx.PlatformStorage
import io.github.rwx.StorageKind
import io.github.rwx.StorageLocation
import java.io.File

class HeadlessPlatformStorage : PlatformStorage {
    private val base: File = File(System.getProperty("java.io.tmpdir"), "rwx-engine")

    override val rootDir: StorageLocation =
        StorageLocation("/SD/rustedWarfare/", File(base, "sd"))
    override val localDir: StorageLocation =
        StorageLocation("/LOCAL/", File(base, "local"))
    override val cacheDir: StorageLocation =
        StorageLocation("/LOCAL/cache/", File(base, "local/cache"))
    override val modsDir: StorageLocation =
        StorageLocation("/SD/mods/", File(base, "sd/mods"))
    override val unitsDir: StorageLocation =
        StorageLocation("/SD/rustedWarfare/units/", File(base, "sd/mods/units"))
    override val mapsDir: StorageLocation =
        StorageLocation("/SD/rustedWarfare/maps/", File(base, "sd/mods/maps"))
    override val savesDir: StorageLocation =
        StorageLocation("/SD/rustedWarfare/saves/", File(base, "sd/saves"))
    override val replaysDir: StorageLocation =
        StorageLocation("/SD/rustedWarfare/replays/", File(base, "sd/replays"))

    override fun location(kind: StorageKind): StorageLocation = when (kind) {
        StorageKind.ROOT -> rootDir
        StorageKind.LOCAL -> localDir
        StorageKind.CACHE -> cacheDir
        StorageKind.MODS -> modsDir
        StorageKind.UNITS -> unitsDir
        StorageKind.MAPS -> mapsDir
        StorageKind.SAVES -> savesDir
        StorageKind.REPLAYS -> replaysDir
    }

    override fun listAssets(prefix: String): List<String> = emptyList()

    override fun assetFileExists(path: String): Boolean = false

    override fun createDirectories() {
        listOf(rootDir, localDir, cacheDir, modsDir, unitsDir, mapsDir, savesDir, replaysDir)
            .forEach { it.file.mkdirs() }
    }
}
