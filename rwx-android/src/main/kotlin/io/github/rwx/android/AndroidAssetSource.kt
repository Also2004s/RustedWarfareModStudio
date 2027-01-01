package io.github.rwx.android

import android.content.Context
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream
import io.github.rwx.LegacyAssetBridge
import io.github.rwx.LegacyAssetPaths
import java.io.FileNotFoundException

/**
 * 宿主边界适配（非原版游戏逻辑，仅把 Android [android.content.res.AssetManager] 接到引擎宿主桩）。
 *
 * 实现 [LegacyAssetBridge.AssetSource]，供 `RwxEngineHost.bootstrap(...)` 在读取内置原版贴图/
 * 音效等 assets 时回调。所有解析、合并、校验规则仍由 :rwx-engine 内的原版类执行。
 */
class AndroidAssetSource(context: Context) : LegacyAssetBridge.AssetSource {

    private val assets = context.applicationContext.assets

    override fun list(prefix: String): Array<String> {
        val normalized = LegacyAssetPaths.vanilla(prefix)
        return runCatching { assets.list(normalized) }.getOrNull() ?: emptyArray()
    }

    override fun exists(path: String): Boolean {
        val normalized = LegacyAssetPaths.vanilla(path)
        return runCatching { assets.open(normalized).use { } }.getOrNull() != null
    }

    override fun length(path: String): Long {
        val normalized = LegacyAssetPaths.vanilla(path)
        return runCatching {
            assets.openFd(normalized).use { it.length }
        }.getOrElse { -1L }
    }

    override fun open(path: String): AssetInputStream? {
        val normalized = LegacyAssetPaths.vanilla(path)
        return try {
            AssetInputStream(assets.open(normalized), path, path)
        } catch (_: FileNotFoundException) {
            null
        }
    }
}
