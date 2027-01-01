// Host boundary stub: minimal Koin DI container used by the headless engine.
// Original RWX core wires real singletons through Koin (koin-core). This local
// replacement only registers the platform/logger/metadata defaults that the
// headless host exposes; it contains no game rules.
package org.koin.core

class Koin {
    private val instances = mutableMapOf<Class<*>, Any>()

    fun register(clazz: Class<*>, instance: Any) {
        instances[clazz] = instance
    }

    fun <T : Any> get(clazz: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return instances[clazz] as? T
            ?: throw IllegalStateException("Koin: no instance registered for ${clazz.name}")
    }

    inline fun <reified T : Any> get(): T = get(T::class.java)
}
