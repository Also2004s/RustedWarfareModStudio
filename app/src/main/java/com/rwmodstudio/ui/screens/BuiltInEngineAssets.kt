package com.rwmodstudio.ui.screens

import android.content.Context
import android.graphics.Bitmap
import kotlin.math.roundToInt
import com.rwmodstudio.feature.engine.EngineAssetResolver
import com.rwmodstudio.feature.engine.EngineAssetSource
import com.rwmodstudio.feature.engine.EngineUnitSpec
import com.rwmodstudio.feature.engine.ProjectIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.Locale
import kotlin.math.min

/**
 * 内置引擎贴图注册表（仅 UI 层，不改 feature/engine）。
 *
 * 解析顺序对齐原版资源查找：
 * 1) EngineAssetResolver（项目根 / 单位目录 / 项目 units / 打包原版 assets）；
 * 2) 按 index.vanillaAssetPaths（相对 assets/engine/vanilla/ 的小写集合）做全路径 / basename 兜底；
 * 3) 仍找不到时记入 [missing]，画面上明确标注“缺图：xxx”，不静默留白。
 *
 * 前缀：CUSTOM: / BUILTIN: / SHARED: / CORE: / ROOT: / SHADOW: 仅做归一化剥离；
 * CUSTOM: 对应 spec.customEffects 模板，BUILTIN: 强制内置特效名。
 */
internal class BuiltInEngineAssetRegistry(
    private val context: Context,
    private val index: ProjectIndex,
    private val spec: EngineUnitSpec
) {
    private val bitmapCache = mutableMapOf<String, Bitmap?>()
    private val imageCache = mutableMapOf<String, ImageBitmap?>()
    private val coloredCache = mutableMapOf<String, ImageBitmap?>()
    /** 缺失引用：ref -> 说明。 */
    val missing: MutableMap<String, String> = LinkedHashMap()

    /** 内置特效名 → 打包在原版 shared 目录的兜底贴图（原图无独立火焰/爆炸/烟 loose png，见回报缺口）。 */
    private val builtinSprite: Map<String, String> = mapOf(
        "small" to "SHARED:spark.png",
        "medium" to "SHARED:spark.png",
        "large" to "SHARED:spark.png",
        "shockwave" to "SHARED:shockwave_normal_128.png",
        "ripple" to "SHARED:ripple_normal_128.png",
        "light" to "SHARED:light_50.png",
        "light25" to "SHARED:light_25.png",
        "glow" to "SHARED:glow_sharp.png"
    )

    /** 引用是否属于“非贴图”占位（不参与解码、不记缺失）。 */
    fun isPlaceholder(ref: String?): Boolean {
        val r = normalizeAssetRef(ref) ?: return true
        if (r.isEmpty()) return true
        val lower = r.lowercase(Locale.ROOT)
        if (lower == "auto" || lower == "auto_animated" || lower == "none" || lower == "noneexplosion") return true
        if (r.startsWith("#")) return true
        if (r.contains("$") || r.contains("%")) return true
        return false
    }

    /** 剥离前缀，返回裸引用（null 表示空）。 */
    fun stripPrefix(ref: String?): String? = normalizeAssetRef(ref)

    /** 内置特效名对应的兜底贴图引用（无 loose 贴图的内置名返回 null，画面显式占位）。 */
    fun builtinSpriteRef(name: String?): String? {
        val key = name?.trim()?.lowercase(Locale.ROOT) ?: return null
        return builtinSprite[key]
    }

    private fun bundledPathFor(ref: String): String? {
        val s = stripPrefix(ref) ?: return null
        val leaf = s.substringAfterLast('/')
        for (p in index.vanillaAssetPaths) {
            if (p == s.lowercase(Locale.ROOT)) return "engine/vanilla/$s"
            if (p.endsWith("/${s.lowercase(Locale.ROOT)}")) return "engine/vanilla/$p"
            if (p.substringAfterLast('/') == leaf.lowercase(Locale.ROOT)) return "engine/vanilla/$p"
        }
        return null
    }

    private fun resolveSource(ref: String?): EngineAssetSource? {
        val raw = stripPrefix(ref) ?: return null
        if (raw.isEmpty()) return null
        EngineAssetResolver.resolve(context, index.root.absolutePath, index.currentFile, raw)?.let { return it }
        bundledPathFor(raw)?.let { return EngineAssetSource.Bundled(it) }
        return null
    }

    /** 解码原始 ref 为 ImageBitmap；缺失/失败返回 null 并记入 [missing]。 */
    fun get(ref: String?): ImageBitmap? {
        if (isPlaceholder(ref)) return null
        val key = stripPrefix(ref) ?: return null
        imageCache[key]?.let { return it }
        val bmp = bitmapCache.getOrPut(key) {
            EngineAssetResolver.decode(context, resolveSource(ref))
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

    /** 队伍色 RGB（0=玩家蓝，1=敌方红）。 */
    private fun teamRgb(team: Int): IntArray {
        val c = if (team == 0) Color(0xFF4C7FFF) else Color(0xFFF45555)
        return intArrayOf((c.red * 255).roundToInt(), (c.green * 255).roundToInt(), (c.blue * 255).roundToInt())
    }

    /**
     * 取队伍色变体贴图。
     * - disabled：原样返回；
     * - pureGreen：绿通道占主导的像素 RGB 置换为队伍色（保留 alpha），结果缓存；
     * - hueAdd / hueShift / useHue：源码为 HUE 变换，Android Canvas 无法做精确 HUE 旋转，
     *   这里用 ColorMatrix 把绿通道统一映射到队伍色做近似（差异见回报）。
     */
    fun getTeamColored(ref: String?, team: Int, mode: String, useHue: Boolean): ImageBitmap? {
        if (isPlaceholder(ref)) return null
        if (mode == "disabled") return get(ref)
        val raw = get(ref) ?: return null
        val key = "${stripPrefix(ref)}#$team#$mode#$useHue"
        if (mode == "pureGreen" && !useHue) {
            coloredCache[key]?.let { return it }
            val bmp = bitmapCache[stripPrefix(ref)] ?: return raw
            val (tr, tg, tb) = teamRgb(team)
            val w = bmp.width; val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            for (i in px.indices) {
                val argb = px[i]
                val a = (argb ushr 24) and 0xFF
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                // 纯绿模式：绿为最大通道且非纯黑 → 置换为队伍色（CustomUnitConfigParser.java:1317-1335 通道置换语义）
                if (g >= r && g >= b && g > 30) {
                    px[i] = (a shl 24) or (tr shl 16) or (tg shl 8) or tb
                }
            }
            val out = Bitmap.createBitmap(w, h, bmp.config ?: Bitmap.Config.ARGB_8888)
            out.setPixels(px, 0, w, 0, 0, w, h)
            val img = out.asImageBitmap()
            coloredCache[key] = img
            return img
        }
        return raw
    }

    /**
     * HUE/染色滤镜（hueAdd / hueShift / useHue 近似用）：绿通道 → 队伍色，其余通道保持。
     * 与 getTeamColored 配合：hue 模式贴图取原图，绘制时叠加本滤镜。
     */
    fun teamColorFilter(team: Int, mode: String, useHue: Boolean): ColorFilter? {
        if (mode == "disabled") return null
        val (tr, tg, tb) = teamRgb(team)
        val m = androidx.compose.ui.graphics.ColorMatrix(floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, tg / 255f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        ))
        return ColorFilter.colorMatrix(m)
    }

    /**
     * 帧条几何（Parser:1350-1365 / BaseUnit.getTextureRect:2107-2130 / EffectTemplate.java:500-505）。
     * 列数：frameColumns>0 用显式列数；否则仅当 frameHeight < 贴图高度 时按 宽/frameWidth 算多列。
     */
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
        frameHeight: Int,
        frameColumns: Int = 0
    ): FrameRect = computeFrameRect(img.width, img.height, frame, totalFrames, frameWidth, frameHeight, frameColumns)
}

/** 剥离资源前缀（CUSTOM:/BUILTIN:/SHARED:/CORE:/ROOT:/SHADOW:）与包裹引号，返回裸引用（null/空 表示无有效引用）。 */
internal fun normalizeAssetRef(ref: String?): String? {
    var r = ref?.trim()?.trim('"', '\'') ?: return null
    if (r.isEmpty()) return null
    while (true) {
        val prefix = when {
            r.startsWith("CUSTOM:", true) -> "CUSTOM:"
            r.startsWith("BUILTIN:", true) -> "BUILTIN:"
            r.startsWith("SHARED:", true) -> "SHARED:"
            r.startsWith("CORE:", true) -> "CORE:"
            r.startsWith("ROOT:", true) -> "ROOT:"
            r.startsWith("SHADOW:", true) -> "SHADOW:"
            else -> break
        }
        r = r.substring(prefix.length).trim()
    }
    return r
}

/**
 * 帧条几何纯换算（与原版 BaseUnit.getTextureRect:2107-2130 / CustomUnit.java:2933-2935 对齐）：
 * 横向单排默认 frameWidth=贴图宽/总帧数；仅当 frameHeight < 贴图高度 时按多列排布，
 * 帧号超出列数时 row += col/columns、col %= columns。
 */
internal fun computeFrameRect(
    imgW: Int,
    imgH: Int,
    frame: Int,
    totalFrames: Int,
    frameWidth: Int,
    frameHeight: Int,
    frameColumns: Int = 0
): BuiltInEngineAssetRegistry.FrameRect {
    val frames = totalFrames.coerceAtLeast(1)
    val fw = if (frameWidth > 0) frameWidth else imgW / frames.coerceAtLeast(1)
    val fh = if (frameHeight > 0) frameHeight else imgH
    val layoutCols = when {
        frameColumns > 0 -> frameColumns
        fh < imgH -> (imgW / fw).coerceAtLeast(1)
        else -> frames
    }
    val f = frame.coerceIn(0, frames - 1)
    val col = f % layoutCols
    val row = f / layoutCols
    val srcX = col * fw
    val srcY = row * fh
    val w = min(fw, imgW - srcX).coerceAtLeast(1)
    val h = min(fh, imgH - srcY).coerceAtLeast(1)
    // 单排帧条按惯例 columns=1 暴露（切分仍按 layoutCols 横向排布）
    val reportedColumns = if (frameColumns > 0) frameColumns else if (fh < imgH) layoutCols else 1
    return BuiltInEngineAssetRegistry.FrameRect(srcX, srcY, w, h, reportedColumns)
}
