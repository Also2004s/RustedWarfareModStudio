// Host boundary stub: mirrors org.koin.mp.KoinPlatform.getKoin() from koin-core.
package org.koin.mp

import org.koin.core.Koin

object KoinPlatform {
    private val koin = Koin()

    fun getKoin(): Koin = koin
}
