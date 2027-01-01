// Host boundary stub: mirrors the subset of org.koin.dsl used by CoreModules.kt.
package org.koin.dsl

import org.koin.mp.KoinPlatform

class ModuleDefinition {

    inline fun <reified T : Any> get(): T = KoinPlatform.getKoin().get(T::class.java)

    fun <T : Any> single(creator: ModuleDefinition.() -> T) {
        // Headless host does not build the Koin module graph; defaults are
        // registered directly by HeadlessDefaults. Kept for source compatibility.
    }
}

fun module(scope: ModuleDefinition.() -> Unit): ModuleDefinition {
    val module = ModuleDefinition()
    module.scope()
    return module
}
