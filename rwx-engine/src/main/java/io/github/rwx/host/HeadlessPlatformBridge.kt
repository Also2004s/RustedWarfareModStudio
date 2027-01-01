// Host boundary: headless PlatformBridge implementation. Mirrors the role of
// the reference Android/Desktop platform bridges, but without UI, OpenAL audio
// or network surface. Audio stays on the reference NoopPlatformAudio default.
package io.github.rwx.host

import io.github.rwx.AppMetadata
import io.github.rwx.AppLogger
import io.github.rwx.CrashReporter
import io.github.rwx.FileCrashReporter
import io.github.rwx.PlatformBridge
import io.github.rwx.PlatformFilePickerHost
import io.github.rwx.PlatformStorage
import io.github.rwx.PreferenceStorage
import java.io.File
import java.net.URLClassLoader

class HeadlessPlatformBridge : PlatformBridge {
    override val storage: PlatformStorage = HeadlessPlatformStorage()
    override val preferenceStorage: PreferenceStorage = InMemoryPreferenceStorage()
    override val appMetadata: AppMetadata = AppMetadata()
    override val logger: AppLogger = HeadlessAppLogger
    override val crashReporter: CrashReporter = FileCrashReporter.get(
        crashFile = File(System.getProperty("java.io.tmpdir"), "rwx-engine/crashes.txt"),
        environment = mapOf("platform" to "Headless"),
    )
    override val isMobilePlatform: Boolean = false
    override var filePickerHost: PlatformFilePickerHost? = null

    override fun createModClassLoader(modFile: File, parent: ClassLoader): ClassLoader =
        URLClassLoader(arrayOf(modFile.toURI().toURL()), parent)
}
