// Host boundary: registers the headless platform defaults into the local Koin
// stub. The reference Android/desktop modules wire these through their own DI
// modules; the headless host installs them lazily here.
package io.github.rwx.host

import io.github.rwx.AppLogger
import io.github.rwx.AppMetadata
import io.github.rwx.CrashReporter
import io.github.rwx.PlatformBridge
import io.github.rwx.PlatformStorage
import io.github.rwx.PreferenceStorage
import org.koin.mp.KoinPlatform

object HeadlessDefaults {
    @Volatile
    private var installed = false

    @Synchronized
    fun install() {
        if (installed) return
        val koin = KoinPlatform.getKoin()
        val bridge = HeadlessPlatformBridge()
        koin.register(PlatformBridge::class.java, bridge)
        koin.register(PreferenceStorage::class.java, bridge.preferenceStorage)
        koin.register(AppLogger::class.java, bridge.logger)
        koin.register(CrashReporter::class.java, bridge.crashReporter)
        koin.register(AppMetadata::class.java, bridge.appMetadata)
        koin.register(PlatformStorage::class.java, bridge.storage)
        installed = true
    }
}
