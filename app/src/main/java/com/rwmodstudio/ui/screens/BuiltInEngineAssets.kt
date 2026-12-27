package com.rwmodstudio.ui.screens

import android.content.Context
import android.graphics.Bitmap
import com.rwmodstudio.feature.engine.EngineAssetResolver
import com.rwmodstudio.feature.engine.EngineAssetSource
import com.rwmodstudio.feature.engine.EngineUnitSpec
import com.rwmodstudio.feature.engine.ProjectIndex
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * 内置引擎贴图注册表（仅 UI 层，不改 feature/engine）。
 *
 * 解析顺序对齐原版资源查找：
 * 1) EngineAssetResolver（项目根 / 单位目录 / 项目 units / 打包原版 assets）；
 * 2) 按 index.vanillaAssetPaths（相对 assets/engine/vanilla/ 的小写集合）做全路径 / basename 兜底；
 * 3) 仍找不到时记入 [missing]，画面上明确标注“缺图：xxx”，不静默留白。
 *
 * 不解析机制：AUTO / AUTO_ANIMATED / NONE / `#颜色` / `$`、`%` 表达式不是贴图引用，不记缺失。
 */
internal class BuiltInEngineAssetRegistry(
    private val context: Context,
    private val index: ProjectIndex,
    private val spec: EngineUnitSpec
) {
    private val bitmapCache = mutableMapOf<String, Bitmap?>()
    private val imageCache = mutableMapOf<String, ImageBitmap?>()
    /** 缺失引用：ref -> 说明（含 AUTO 剪影所依赖的本体贴图缺失等）。 */
    val missing: MutableMap<String, String> = LinkedHashMap()

    /** 引用是否属于“非贴图”占位（不参与解码、不记缺失）。 */
    fun isPlaceholder(ref: String?): Boolean {
        val r = ref?.trim()?.trim('"', '\'') ?: return true
        if (r.isEmpty()) return true
        val lower = r.lowercase(Locale.ROOT)
        if (lower == "auto" || lower == "auto_animated" || lower == "none") return true
        if (r.startsWith("#")) return true
        if (r.contains("$") || r.contains("%")) return true
        return false
    }

    private fun bundledPathFor(ref: String): String? {
        var s = ref.trim().trim('"', '\'')
        if (s.startsWith("SHADOW:", true)) s = s.substring(7).trim()
        val prefix = when {
            s.startsWith("CORE:", true) -> s.substring(6)
            s.startsWith("SHARED:", true) -> s.substring(7)
            s.startsWith("ROOT:", true) -> s.substring(5)
            else -> s
        }.replace('\\', '/').trimStart('/')
        val leaf = prefix.substringAfterLast('/')
        // 按 vanillaAssetPaths 全路径 / 尾部路径 / basename 匹配
        for (p in index.vanillaAssetPaths) {
            if (p == prefix.lowercase(Locale.ROOT)) return "engine/vanilla/$prefix"
            if (p.endsWith("/$prefix".lowercase(Locale.ROOT))) return "engine/vanilla/$p"
            if (p.substringAfterLast('/') == leaf.lowercase(Locale.ROOT)) return "engine/vanilla/$p"
        }
        return null
    }

    private fun resolveSource(ref: String?): EngineAssetSource? {
        val raw = ref?.trim()?.trim('"', '\'') ?: return null
        if (raw.isEmpty()) return null
        // 先走现有 resolver（项目优先，打包原版兜底）
        EngineAssetResolver.resolve(context, index.root.absolutePath, index.currentFile, raw)?.let { return it }
        bundledPathFor(raw)?.let { return EngineAssetSource.Bundled(it) }
        return null
    }

    /** 解码原始 ref 为 ImageBitmap；缺失/失败返回 null 并记入 [missing]。 */
    fun get(ref: String?): ImageBitmap? {
        if (isPlaceholder(ref)) return null
        val key = ref!!.trim()
        imageCache[key]?.let { return it }
        val bmp = bitmapCache.getOrPut(key) {
            val source = resolveSource(ref)
            EngineAssetResolver.decode(context, source)
        }
        if (bmp == null) {
            missing[key] = "缺图：$key"
            imageCache[key] = null
            return null
        }
        val out = bmp.asImageBitmap()
        imageCache[key] = out
        return out
    }

    /** 本体贴图：body 缺失时记缺失，返回 null。 */
    fun body(): ImageBitmap? = get(spec.graphics.image)

    /** 帧条几何（对齐 Parser:1350-1365 / BaseUnit.getTextureRect:2107-2130）。 */
    data class FrameRect(
        val srcX: Int,
        val srcY: Int,
        val srcW: Int,
        val srcH: Int,
        val columns: Int
    )

    fun frameRect(
        img: ImageBitmap,
        frame: Int,
        totalFrames: Int,
        frameWidth: Int,
        frameHeight: Int
    ): FrameRect {
        val frames = totalFrames.coerceAtLeast(1)
        val fw = if (frameWidth > 0) frameWidth else img.width / frames.coerceAtLeast(1)
        val fh = if (frameHeight > 0) frameHeight else img.height
        // 仅当 frameHeight < 贴图高度 才算多列；否则横向单排（Parser:1360-1365）
        val columns = if (fh < img.height) (img.width / fw).coerceAtLeast(1) else 1
        val f = frame.coerceIn(0, frames - 1)
        val col = f % columns
        val row = f / columns
        val srcX = col * fw
        val srcY = row * fh
        val w = min(fw, img.width - srcX).coerceAtLeast(1)
        val h = min(fh, img.height - srcY).coerceAtLeast(1)
        return FrameRect(srcX, srcY, w, h, columns)
    }

    /** 解码一张打包资产（供特效/地图贴图兜底，缺失返回 null 并记缺失）。 */
    fun decodeBundled(assetPath: String): Bitmap? {
        return bitmapCache.getOrPut("bundled:$assetPath") {
            EngineAssetResolver.decodeAsset(context, assetPath)
        }
    }
}
