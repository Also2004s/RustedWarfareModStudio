// Host boundary stub: mirrors org.koin.core.component.KoinComponent.
package org.koin.core.component

import org.koin.core.Koin
import org.koin.mp.KoinPlatform

interface KoinComponent {
    val koin: Koin get() = KoinPlatform.getKoin()
}

inline fun <reified T : Any> KoinComponent.inject(): Lazy<T> =
    lazy { koin.get(T::class.java) }
