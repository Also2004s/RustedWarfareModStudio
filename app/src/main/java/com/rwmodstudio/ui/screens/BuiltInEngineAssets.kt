package com.rwmodstudio.ui.screens

import android.content.Context
import android.graphics.Bitmap
import com.rwmodstudio.feature.engine.EngineAssetResolver
import com.rwmodstudio.feature.engine.EngineAssetSource
import com.rwmodstudio.feature.engine.EngineUnitSpec
import com.rwmodstudio.feature.engine.ProjectIndex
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
    /** 剪影位图缓存（RGB 置黑、保留 alpha；BaseUnit.java:451-467）。 */
    private val silhouetteCache = mutableMapOf<String, ImageBitmap?>()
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

    /**
     * 队伍染色贴图缓存（CPU 逐像素对齐 TeamColoring.java:9-71；纯函数算法见文件底部）。
     * @param team 0 = 预览友方，1 = 预览敌方；队伍色由 [previewTeamArgb] 取预览色。
     * @param mode pureGreen / hueAdd / hueShift / disabled（EngineSpec.graphics.teamColoringMode）。
     */
    fun getTeamColored(ref: String?, team: Int, mode: String, useHue: Boolean): ImageBitmap? {
        if (isPlaceholder(ref)) return null
        // disabled 直接返回原图（ColorMode.disabled=8；TeamColoring 无该模式）。
        if (mode == "disabled") return get(ref)
        val raw = get(ref) ?: return null
        val teamArgb = previewTeamArgb(team)
        val key = "${stripPrefix(ref)}#$team#$mode"
        coloredCache[key]?.let { return it }
        val bmp = bitmapCache[stripPrefix(ref)] ?: return raw
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) px[i] = applyTeamColorMode(px[i], teamArgb, mode)
        val out = Bitmap.createBitmap(w, h, bmp.config ?: Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        val img = out.asImageBitmap()
        coloredCache[key] = img
        return img
    }

    /**
     * 剪影贴图：整图 RGB 置黑、保留 alpha（BaseUnit.java:451-467，关键 459 行）。
     * 帧条裁切在绘制路径按 [frameRect] 完成；AUTO / AUTO_ANIMATED 共用整图剪影缓存。
     */
    fun getSilhouette(ref: String?): ImageBitmap? {
        if (isPlaceholder(ref)) return null
        val raw = get(ref) ?: return null
        val key = "sil:${stripPrefix(ref)}"
        silhouetteCache[key]?.let { return it }
        val bmp = bitmapCache[stripPrefix(ref)] ?: return raw
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) px[i] = silhouetteArgb(px[i])
        val out = Bitmap.createBitmap(w, h, bmp.config ?: Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        val img = out.asImageBitmap()
        silhouetteCache[key] = img
        return img
    }

    /** 旧接口保留：CPU 逐像素已在 [getTeamColored] 内完成，绘制层不再叠加滤镜。 */
    fun teamColorFilter(team: Int, mode: String, useHue: Boolean): ColorFilter? = null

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

// ===========================================================================
// 队伍染色纯像素算法（ARGB Int，无 Android / Compose 依赖，可纯 JVM 单测）
// 源码依据：TeamColoring.java:9-71；对应 GPU 着色器 pureGreenTeamColor.frag:18-24、
// hueAddTeamColor.frag:16-18、hueShiftTeamColor.frag:15-26；ArgbColor.kt:12-18 字段映射
// （a=alpha, b=red, c=green, d=blue）。
// ===========================================================================

/** 原版默认队伍色表（PlayerTeam.java:1352 兜底解析，index 0..9）；ARGB 0xFFRRGGBB。 */
internal val DEFAULT_TEAM_COLORS: IntArray = intArrayOf(
    0xFF00FF00.toInt(), 0xFFD02013.toInt(), 0xFF0463F3.toInt(), 0xFFFFFF40.toInt(), 0xFF00FFFF.toInt(),
    0xFFD0F8F7.toInt(), 0xFF000000.toInt(), 0xFFFF00EA.toInt(), 0xFFFF7F18.toInt(), 0xFF9368C4.toInt()
)

/** 中立 / 观战队伍色（PlayerTeam.java:1405-1406：alpha 255，rgb 90,90,90）。 */
internal val NEUTRAL_TEAM_COLOR: Int = 0xFF5A5A5A.toInt()

/** 未知队伍兜底色（PlayerTeam.java:1408 = -7829368）。 */
internal const val UNKNOWN_TEAM_COLOR: Int = -7829368

/** 按 teamColorIndex 取队伍 ARGB：0..9 查表，-3 中立灰，其余未知兜底（PlayerTeam.java:1401-1409）。 */
internal fun teamArgbByIndex(index: Int): Int = when {
    index in 0..9 -> DEFAULT_TEAM_COLORS[index]
    index == -3 -> NEUTRAL_TEAM_COLOR
    else -> UNKNOWN_TEAM_COLOR
}

/**
 * 内置预览的两色队伍映射（0 友方 / 1 敌方）。模拟器仅产生 0/1（EngineSimulator.TEAM_PLAYER/ENEMY），
 * 这里沿用既有预览蓝 / 红；若总控要求严格按原版默认表 index0 绿、index1 红，改本函数即可。
 */
internal fun previewTeamArgb(team: Int): Int =
    if (team == 0) 0xFF4C7FFF.toInt() else 0xFFF45555.toInt()

internal fun argbAlpha(c: Int): Int = c ushr 24
internal fun argbRed(c: Int): Int = (c shr 16) and 255
internal fun argbGreen(c: Int): Int = (c shr 8) and 255
internal fun argbBlue(c: Int): Int = c and 255
private fun clampChannel(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

/**
 * pureGreen 染色（TeamColoring.java:9-36）。
 * 透明像素：原本为 0 保持 0，否则输出透明黑；绿通道 <=0 或 红 != 蓝 的像素原样返回。
 * 红 == 0：队伍色按绿分量亮度缩放；绿 != 红：按 (绿-红)/255 向队伍色偏移；其余灰阶原样。
 */
internal fun teamColorPureGreen(color: Int, teamColor: Int): Int {
    val alpha = argbAlpha(color)
    if (alpha == 0) return if (color == 0) color else 0
    val green = argbGreen(color)
    val red = argbRed(color)
    val blue = argbBlue(color)
    if (green <= 0 || red != blue) return color
    val tr = argbRed(teamColor); val tg = argbGreen(teamColor); val tb = argbBlue(teamColor)
    val nr: Int; val ng: Int; val nb: Int
    if (red == 0) {
        nr = (tr * green) ushr 8
        ng = (tg * green) ushr 8
        nb = (tb * green) ushr 8
    } else if (green != red) {
        val amount = (green - red) / 255f
        nr = clampChannel((red + tr * amount).toInt())
        ng = clampChannel((red + tg * amount).toInt())
        nb = clampChannel((red + tb * amount).toInt())
    } else {
        nr = red; ng = green; nb = blue
    }
    return (alpha shl 24) or (nr shl 16) or (ng shl 8) or nb
}

/**
 * hueAdd 染色（TeamColoring.java:58-67；hueAddTeamColor.frag:16-18，teamColorAmount=0.15）。
 * 每通道 = 原通道 + 队伍通道 * 0.15，clamp 0..255；alpha <=0 原样返回。
 */
internal fun teamColorHueAdd(color: Int, teamColor: Int): Int {
    val alpha = argbAlpha(color)
    if (alpha <= 0) return color
    val nr = clampChannel((argbRed(color) + argbRed(teamColor) * 0.15f).toInt())
    val ng = clampChannel((argbGreen(color) + argbGreen(teamColor) * 0.15f).toInt())
    val nb = clampChannel((argbBlue(color) + argbBlue(teamColor) * 0.15f).toInt())
    return (alpha shl 24) or (nr shl 16) or (ng shl 8) or nb
}

/**
 * hueShift 染色（TeamColoring.java:38-56；hueShiftTeamColor.frag:15-26）。
 * 先取通道最小值 min 与通道差最大幅度 maxDiff；maxDiff <= 15 的灰阶/近灰像素原样返回；
 * 否则每通道 = min + 队伍通道 * (maxDiff/255)，clamp。
 */
internal fun teamColorHueShift(color: Int, teamColor: Int): Int {
    val alpha = argbAlpha(color)
    if (alpha == 0) return if (color == 0) color else 0
    val r = argbRed(color); val g = argbGreen(color); val b = argbBlue(color)
    val min = minOf(r, g, b)
    val maxDiff = maxOf(kotlin.math.abs(r - g), kotlin.math.abs(g - b), kotlin.math.abs(b - r))
    if (maxDiff <= 15) return color
    val amount = maxDiff / 255f
    val nr = clampChannel((min + argbRed(teamColor) * amount).toInt())
    val ng = clampChannel((min + argbGreen(teamColor) * amount).toInt())
    val nb = clampChannel((min + argbBlue(teamColor) * amount).toInt())
    return (alpha shl 24) or (nr shl 16) or (ng shl 8) or nb
}

/**
 * 按模式名分派队伍染色；disabled / 未知 / hueNew 保持原样（ColorMode.java:5-10；
 * 解析层只产出 pureGreen/hueAdd/hueShift/disabled，CustomUnitConfigParser.java:1317-1335）。
 */
internal fun applyTeamColorMode(color: Int, teamColor: Int, mode: String): Int = when (mode.trim().lowercase()) {
    "puregreen" -> teamColorPureGreen(color, teamColor)
    "hueadd" -> teamColorHueAdd(color, teamColor)
    "hueshift" -> teamColorHueShift(color, teamColor)
    else -> color
}

/**
 * 队伍色通道混合（CustomUnit.java:1515-1522 投射物；EffectTemplate.java:297-303 特效）。
 * 通道 = 原通道 * sourceRatio + 队伍通道 * ratio，clamp；alpha 取原色。
 * - 投射物：sourceRatio = teamColorRatioSourceRatio，默认 1.0（ProjectileTemplate.java:218-220）；
 * - 特效：sourceRatio = 1 - teamColorRatio（EffectTemplate.java:297）。
 */
internal fun blendColorArgb(src: Int, team: Int, ratio: Float, sourceRatio: Float = 1f): Int {
    val r = ratio.coerceIn(0f, 1f)
    val sr = sourceRatio.coerceIn(0f, 1f)
    val a = argbAlpha(src)
    val nr = clampChannel((argbRed(src) * sr + argbRed(team) * r).toInt())
    val ng = clampChannel((argbGreen(src) * sr + argbGreen(team) * r).toInt())
    val nb = clampChannel((argbBlue(src) * sr + argbBlue(team) * r).toInt())
    return (a shl 24) or (nr shl 16) or (ng shl 8) or nb
}

/** 剪影：RGB 置黑、保留 alpha（BaseUnit.java:451-467，关键 459 行 ArgbColor.a(alpha,0,0,0)）。 */
internal fun silhouetteArgb(color: Int): Int = argbAlpha(color) shl 24

/** 整图剪影（纯函数；供注册表缓存与单测）。 */
internal fun silhouettePixels(src: IntArray): IntArray = IntArray(src.size) { silhouetteArgb(src[it]) }
