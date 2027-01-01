// Host boundary: the reference ResourceBrowserRepository is a ktor-backed
// resource browser. The headless engine does not run that network surface; this
// stub keeps the type so CoreModules.kt compiles. No game rule logic.
package io.github.rwx.net

import io.github.rwx.PlatformStorage

class ResourceBrowserRepository(
    @Suppress("unused") private val storage: PlatformStorage,
)
