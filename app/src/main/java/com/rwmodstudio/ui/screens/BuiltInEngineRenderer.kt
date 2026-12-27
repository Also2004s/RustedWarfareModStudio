package com.rwmodstudio.ui.screens

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.rwmodstudio.feature.engine.EngineMap
import com.rwmodstudio.feature.engine.EngineSimulator
import com.rwmodstudio.feature.engine.EngineUnitSpec
import com.rwmodstudio.feature.engine.SimEffectRender
import com.rwmodstudio.feature.engine.SimFlameRender
import com.rwmodstudio.feature.engine.SimProjectileRender
import com.rwmodstudio.feature.engine.SimSnapshot
import com.rwmodstudio.feature.engine.SimTurretRender
import com.rwmodstudio.feature.engine.SimUnitRender
import com.rwmodstudio.feature.engine.SimWreckRender
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

// ============================================================================
// 场景渲染（对齐 VISUAL_DIGEST.md 与 feature/engine 快照字段）
// 渲染顺序依据 GameObjectComparator：drawLayer → drawOrder → posY（digest §2.7）。
// ============================================================================

/** 图层层级排序值（digest §2.7：wreaks=0、bottom=1、ground=2、ground2=3、experimentals=4、air=5、top=10；投射物默认 layer=4）。 */
internal fun layerRank(layer: String?): Int = when (layer?.lowercase()) {
    "wreaks" -> 0
    "underwater", "bottom" -> 1
    "ground" -> 2
    "ground2" -> 3
    "experimentals", "projectiles" -> 4
    "air" -> 5
    "top" -> 10
    else -> 2
}

internal fun DrawScope.drawEngineScene(
    spec: EngineUnitSpec,
    snap: SimSnapshot,
    map: EngineMap?,
    mapBitmaps: List<ImageBitmap?>,
    assets: BuiltInEngineAssetRegistry,
    zoom: Float,
    pan: Offset,
    isDark: Boolean
) {
    val w = size.width
    val h = size.height
    val cx = w / 2f + pan.x
    val cy = h / 2f + pan.y
    fun worldToScreen(wx: Float, wy: Float) = Offset(cx + wx * zoom, cy + wy * zoom)

    val bg = if (isDark) Color(0xFF101418) else Color(0xFFF2F4F7)
    drawRect(bg)

    // 1) 地图瓦片（Ground → Items），否则平地网格
    if (map != null) drawMapTiles(map, mapBitmaps, zoom, cx, cy) else drawFlatGrid(zoom, cx, cy, isDark)

    val primary = snap.units.firstOrNull { it.isPrimary } ?: snap.units.firstOrNull()

    // 2) 调试图层：射程圈 / 半径圈 / 路径 / 目标点
    if (primary != null) {
        val pc = worldToScreen(primary.x, primary.y)
        if (spec.maxAttackRange > 0f) {
            drawCircle(
                color = Color(0xFFE0A040).copy(alpha = 0.6f),
                radius = spec.maxAttackRange * zoom, center = pc,
                style = Stroke(width = 1.3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 7f), 0f))
            )
        }
        if (spec.radius > 0f) {
            drawCircle(Color(0xFF4FC3F7).copy(alpha = 0.7f), spec.radius * zoom, pc, style = Stroke(width = 1.2f))
        }
        if (spec.displayRadius > 0f) {
            drawCircle(
                Color(0xFF4FC3F7).copy(alpha = 0.4f), spec.displayRadius * zoom, pc,
                style = Stroke(width = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f), 0f))
            )
        }
    }

    // 路径折线
    if (snap.path.size > 1) {
        val pts = snap.path.map { worldToScreen(it.x, it.y) }
        val startIdx = snap.pathIndex.coerceIn(0, pts.lastIndex)
        val dimColor = Color(0xFF4EC9B0).copy(alpha = 0.35f)
        val hiColor = Color(0xFF4EC9B0).copy(alpha = 0.85f)
        for (i in 1 until pts.size) {
            drawLine(
                color = if (i >= startIdx) hiColor else dimColor,
                start = pts[i - 1], end = pts[i], strokeWidth = 1.6f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
            )
        }
    }
    snap.targetPoint?.let { tp ->
        val t = worldToScreen(tp.x, tp.y)
        drawCircle(Color(0xFF4EC9B0), radius = 5f, center = t)
        drawLine(Color(0xFF4EC9B0), Offset(t.x - 9f, t.y), Offset(t.x + 9f, t.y), strokeWidth = 1.4f)
        drawLine(Color(0xFF4EC9B0), Offset(t.x, t.y - 9f), Offset(t.x, t.y + 9f), strokeWidth = 1.4f)
    }

    // 3) 残骸 + 单位：按 drawLayer → drawOrder → posY 排序（digest §2.7）
    val wrecks = snap.wrecks.map { WreckEntry(it, layerRank(it.drawLayer), it.drawOrder, it.y) }
    val units = snap.units.map { UnitEntry(it, layerRank(it.drawLayer), 2, it.y) }
    val sorted = (wrecks + units).sortedWith(compareBy({ it.rank }, { it.order }, { it.y }))
    for (entry in sorted) {
        when (entry) {
            is WreckEntry -> drawWreck(spec, assets, entry.wreck, ::worldToScreen, zoom)
            is UnitEntry -> {
                val u = entry.unit
                val center = worldToScreen(u.x, u.y)
                if (u.alive) drawUnitShadow(spec, assets, u, center, zoom)
                drawUnitBody(spec, assets, u, center, zoom)
                for (t in u.turrets) drawTurret(spec, assets, t, ::worldToScreen, zoom)
            }
        }
    }

    // 4) 特效第一遍：光效 / 扬尘（digest §2.7 效果 pass 1）
    for (e in snap.lights) drawEffect(e, worldToScreen(e.x, e.y), zoom, isLight = true)
    for (e in snap.dusts) drawEffect(e, worldToScreen(e.x, e.y), zoom, isLight = false)

    // 5) 投射物（layer 默认 4）
    for (p in snap.projectiles) drawProjectile(assets, p, worldToScreen(p.x, p.y), zoom)

    // 6) 特效第二遍：炮口火焰（pass 2）
    for (f in snap.flames) drawFlame(f, worldToScreen(f.x, f.y), zoom)

    // 7) 血条 / 护盾条 / 名称
    for (u in snap.units) {
        if (!u.alive) continue
        val c = worldToScreen(u.x, u.y)
        drawUnitBars(spec, u, c, zoom, snap.unitKey)
    }

    // 8) HUD 文字
    val nc = drawContext.canvas.nativeCanvas
    val textColor = if (isDark) android.graphics.Color.argb(235, 230, 235, 240) else android.graphics.Color.argb(235, 30, 35, 42)
    val dimColor = if (isDark) android.graphics.Color.argb(150, 180, 195, 210) else android.graphics.Color.argb(160, 80, 95, 110)
    val p = Paint().apply { isAntiAlias = true; typeface = Typeface.MONOSPACE; textSize = 22f }
    primary?.let {
        p.color = textColor; p.textSize = 23f
        nc.drawText("t=${"%.2f".format(snap.tick / 60.0)}s  tick=${snap.tick}  frame=${it.displayFrame}/${spec.graphics.totalFrames}", 14f, 82f, p)
        p.textSize = 21f; p.color = dimColor
        nc.drawText("x=${"%.1f".format(it.x)}  y=${"%.1f".format(it.y)}  dir=${"%.0f".format(it.headingDeg)}°  ${if (it.isMoving) "MOVING" else "IDLE"}", 14f, 108f, p)
        nc.drawText("unit=${spec.displayName}  map=${snap.mapLabel}  scale=${"%.2f".format(zoom)}", 14f, 132f, p)
    }
}

private sealed class SceneEntry(val rank: Int, val order: Int, val y: Float)
private class WreckEntry(val wreck: SimWreckRender, rank: Int, order: Int, y: Float) : SceneEntry(rank, order, y)
private class UnitEntry(val unit: SimUnitRender, rank: Int, order: Int, y: Float) : SceneEntry(rank, order, y)

// ---------- 地图瓦片 ----------

private fun DrawScope.drawMapTiles(
    map: EngineMap,
    mapBitmaps: List<ImageBitmap?>,
    zoom: Float,
    cx: Float,
    cy: Float
) {
    val leftWorld = (0f - cx) / zoom
    val rightWorld = (size.width - cx) / zoom
    val topWorld = (0f - cy) / zoom
    val bottomWorld = (size.height - cy) / zoom
    val tileW = map.tileWidth.toFloat()
    val tileH = map.tileHeight.toFloat()

    val layers = listOfNotNull(map.groundLayer, map.itemsLayer)
    for (layer in layers) {
        val colStart = floor(leftWorld / tileW).toInt().coerceIn(0, map.widthTiles - 1)
        val colEnd = floor(rightWorld / tileW).toInt().coerceIn(0, map.widthTiles - 1)
        val rowStart = floor(topWorld / tileH).toInt().coerceIn(0, map.heightTiles - 1)
        val rowEnd = floor(bottomWorld / tileH).toInt().coerceIn(0, map.heightTiles - 1)
        for (row in rowStart..rowEnd) {
            for (col in colStart..colEnd) {
                val gid = layer.tiles[row * layer.width + col]
                if (gid == 0) continue
                val (tsIdx, local) = map.resolveGid(gid) ?: continue
                val ts = map.tilesets.getOrNull(tsIdx) ?: continue
                val bmp = mapBitmaps.getOrNull(tsIdx) ?: continue
                val srcX = ts.margin + (local % ts.columns) * (ts.tileWidth + ts.spacing)
                val srcY = ts.margin + (local / ts.columns) * (ts.tileHeight + ts.spacing)
                val dstX = cx + col * tileW * zoom
                val dstY = cy + row * tileH * zoom
                val dstW = (tileW * zoom).roundToInt().coerceAtLeast(1)
                val dstH = (tileH * zoom).roundToInt().coerceAtLeast(1)
                drawImage(
                    image = bmp,
                    srcOffset = IntOffset(srcX, srcY),
                    srcSize = IntSize(ts.tileWidth, ts.tileHeight),
                    dstOffset = IntOffset(dstX.roundToInt(), dstY.roundToInt()),
                    dstSize = IntSize(dstW, dstH),
                    filterQuality = FilterQuality.Medium
                )
            }
        }
    }
}

private fun DrawScope.drawFlatGrid(zoom: Float, cx: Float, cy: Float, isDark: Boolean) {
    val cells = 20
    val cell = 20f
    val gridMinor = if (isDark) Color(0xFF25303A) else Color(0xFFDDE3EA)
    val gridMajor = if (isDark) Color(0xFF33414F) else Color(0xFFC6D0DB)
    for (i in 0..cells) {
        val wx = i * cell
        val wy = i * cell
        val sx = cx + wx * zoom
        val sy = cy + wy * zoom
        drawLine(if (i % 5 == 0) gridMajor else gridMinor, Offset(sx, cy), Offset(sx, cy + cells * cell * zoom), strokeWidth = if (i % 5 == 0) 1.4f else 1f)
        drawLine(if (i % 5 == 0) gridMajor else gridMinor, Offset(cx, sy), Offset(cx + cells * cell * zoom, sy), strokeWidth = if (i % 5 == 0) 1.4f else 1f)
    }
}

// ---------- 单位本体 ----------

private fun DrawScope.drawUnitBody(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    unit: SimUnitRender,
    center: Offset,
    zoom: Float
) {
    val g = spec.graphics
    val refs = unit.imageRefs
    val bodyRef = refs?.image ?: g.image
    val bodyImg = assets.get(bodyRef)

    if (bodyImg == null) {
        drawMissingUnit(spec, unit, center, zoom, bodyRef ?: "未配置 image")
        return
    }

    val strip = assets.frameRect(bodyImg, unit.displayFrame, g.totalFrames, g.frameWidth, g.frameHeight)
    val scaleTo = if (g.scaleImagesTo > 0f) g.scaleImagesTo / strip.srcW.coerceAtLeast(1) else 1f
    val bodyScale = g.imageScale * scaleTo
    val destW = (strip.srcW * bodyScale * zoom).roundToInt().coerceAtLeast(1)
    val destH = (strip.srcH * bodyScale * zoom).roundToInt().coerceAtLeast(1)

    // image_back：本体之后、炮塔之前绘制（digest §1.1；整图/帧条由 imageBackAlwaysFullImage 决定）
    val backRef = refs?.imageBack
    val backImg = if (assets.isPlaceholder(backRef)) null else assets.get(backRef)
    if (backImg != null) {
        val backStrip = if (g.imageBackAlwaysFullImage) {
            BuiltInEngineAssetRegistry.FrameRect(0, 0, backImg.width, backImg.height, 1)
        } else {
            assets.frameRect(backImg, unit.displayFrame, g.totalFrames, g.frameWidth, g.frameHeight)
        }
        val bw = (backStrip.srcW * bodyScale * zoom).roundToInt().coerceAtLeast(1)
        val bh = (backStrip.srcH * bodyScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x + (refs?.imageOffsetX ?: 0f) * zoom, center.y + (refs?.imageOffsetY ?: 0f) * zoom)
            rotate(if (g.rotateWithDirection) unit.headingDeg + 90f else 0f, Offset.Zero)
        }) {
            drawImage(
                image = backImg,
                srcOffset = IntOffset(backStrip.srcX, backStrip.srcY),
                srcSize = IntSize(backStrip.srcW, backStrip.srcH),
                dstOffset = IntOffset(-bw / 2, -bh / 2),
                dstSize = IntSize(bw, bh),
                filterQuality = FilterQuality.Medium
            )
        }
    }

    // 朝向：rotate_with_direction=false 时本体不随朝向旋转（digest §2.1）
    val rotation = if (g.rotateWithDirection) unit.headingDeg + 90f else 0f
    withTransform({
        translate(center.x + (refs?.imageOffsetX ?: g.imageOffsetX) * zoom, center.y + (refs?.imageOffsetY ?: g.imageOffsetY) * zoom)
        rotate(rotation, Offset.Zero)
    }) {
        drawImage(
            image = bodyImg,
            srcOffset = IntOffset(strip.srcX, strip.srcY),
            srcSize = IntSize(strip.srcW, strip.srcH),
            dstOffset = IntOffset(-destW / 2, -destH / 2),
            dstSize = IntSize(destW, destH),
            filterQuality = FilterQuality.Medium
        )

        // 护盾贴图叠加（imageShield）：与本体同帧同尺寸，半透明覆盖
        val shieldRef = refs?.imageShield ?: g.imageShield
        val shieldImg = if (assets.isPlaceholder(shieldRef)) null else assets.get(shieldRef)
        if (shieldImg != null) {
            drawImage(
                image = shieldImg,
                srcOffset = IntOffset(strip.srcX, strip.srcY),
                srcSize = IntSize(strip.srcW, strip.srcH),
                dstOffset = IntOffset(-destW / 2, -destH / 2),
                dstSize = IntSize(destW, destH),
                alpha = 0.85f,
                filterQuality = FilterQuality.Medium
            )
        }
    }
}

private fun DrawScope.drawMissingUnit(
    spec: EngineUnitSpec,
    unit: SimUnitRender,
    center: Offset,
    zoom: Float,
    label: String
) {
    val r = max(spec.radius * zoom, 10f)
    drawCircle(Color(0xFF2D4A66), radius = r, center = center)
    drawCircle(Color(0xFF8AB4F8), radius = r, center = center, style = Stroke(width = 2f))
    val rad = Math.toRadians(unit.headingDeg.toDouble())
    drawLine(
        Color.White, center,
        Offset(center.x + cos(rad).toFloat() * r, center.y + sin(rad).toFloat() * r),
        strokeWidth = 2.5f, cap = StrokeCap.Round
    )
    val nc = drawContext.canvas.nativeCanvas
    val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(230, 255, 120, 90); textSize = 20f }
    nc.drawText("缺图：$label", center.x - r, center.y - r - 6f, p)
}

// ---------- 影子 ----------

private fun DrawScope.drawUnitShadow(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    unit: SimUnitRender,
    center: Offset,
    zoom: Float
) {
    val g = spec.graphics
    val refs = unit.imageRefs
    // 影子偏移在屏幕系直接叠加，不随本体旋转换算（digest §1.4 / CustomUnit.java:2465-2469）
    val shadowCenter = Offset(
        center.x + (refs?.shadowOffsetX ?: g.shadowOffsetX) * zoom,
        center.y + (refs?.shadowOffsetY ?: g.shadowOffsetY) * zoom
    )

    if (g.shadowIsAuto || g.shadowIsAutoAnimated) {
        val bodyRef = refs?.image ?: g.image
        val bodyImg = assets.get(bodyRef)
        if (bodyImg != null) {
            // AUTO：逐帧剪影；AUTO_ANIMATED：整图剪影但仍按 shadowHasFrames 切帧（digest §1.4）
            val strip = if (g.shadowHasFrames) {
                assets.frameRect(bodyImg, unit.displayFrame, g.totalFrames, g.frameWidth, g.frameHeight)
            } else {
                BuiltInEngineAssetRegistry.FrameRect(0, 0, bodyImg.width, bodyImg.height, 1)
            }
            val scaleTo = if (g.scaleImagesTo > 0f) g.scaleImagesTo / strip.srcW.coerceAtLeast(1) else 1f
            val shadowScale = g.imageScale * scaleTo
            val dw = (strip.srcW * shadowScale * zoom).roundToInt().coerceAtLeast(1)
            val dh = (strip.srcH * shadowScale * zoom).roundToInt().coerceAtLeast(1)
            withTransform({
                translate(shadowCenter.x, shadowCenter.y)
                rotate(unit.headingDeg + 90f, Offset.Zero)
            }) {
                drawImage(
                    image = bodyImg,
                    srcOffset = IntOffset(strip.srcX, strip.srcY),
                    srcSize = IntSize(strip.srcW, strip.srcH),
                    dstOffset = IntOffset(-dw / 2, -dh / 2),
                    dstSize = IntSize(dw, dh),
                    alpha = 0.35f,
                    colorFilter = ColorFilter.tint(Color.Black, BlendMode.SrcIn),
                    filterQuality = FilterQuality.Medium
                )
            }
        } else {
            drawOval(
                Color.Black.copy(alpha = 0.20f),
                topLeft = Offset(shadowCenter.x - spec.radius * zoom, shadowCenter.y + spec.radius * zoom * 0.35f),
                size = Size(spec.radius * zoom * 2.2f, spec.radius * zoom * 1.1f)
            )
        }
    } else if (!g.imageShadow.isNullOrBlank()) {
        val shImg = assets.get(refs?.imageShadow ?: g.imageShadow)
        if (shImg != null) {
            val dw = (shImg.width * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            val dh = (shImg.height * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            withTransform({
                translate(shadowCenter.x, shadowCenter.y)
                rotate(unit.headingDeg + 90f, Offset.Zero)
            }) {
                drawImage(
                    image = shImg,
                    dstOffset = IntOffset(-dw / 2, -dh / 2),
                    dstSize = IntSize(dw, dh),
                    alpha = 0.4f,
                    filterQuality = FilterQuality.Medium
                )
            }
        }
    }
    // NONE：不画影子
}

// ---------- 残骸 ----------

private fun DrawScope.drawWreck(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    wreck: SimWreckRender,
    worldToScreen: (Float, Float) -> Offset,
    zoom: Float
) {
    val center = worldToScreen(wreck.x, wreck.y)
    val wreakImg = assets.get(wreck.imageRef)
    if (wreakImg != null) {
        val dw = (wreakImg.width * spec.graphics.imageScale * zoom).roundToInt().coerceAtLeast(1)
        val dh = (wreakImg.height * spec.graphics.imageScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x, center.y)
            rotate(wreck.headingDeg + 90f, Offset.Zero)
        }) {
            drawImage(
                image = wreakImg,
                dstOffset = IntOffset(-dw / 2, -dh / 2),
                dstSize = IntSize(dw, dh),
                alpha = 0.85f,
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        drawOval(
            Color.Black.copy(alpha = 0.45f),
            topLeft = Offset(center.x - spec.radius * zoom, center.y - spec.radius * zoom * 0.5f),
            size = Size(spec.radius * zoom * 2f, spec.radius * zoom)
        )
        if (!wreck.imageRef.isNullOrBlank()) {
            val nc = drawContext.canvas.nativeCanvas
            val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 20f }
            nc.drawText("缺图：${wreck.imageRef}", center.x - spec.radius * zoom, center.y - spec.radius * zoom - 4f, p)
        }
    }
}

// ---------- 炮塔 ----------

private fun DrawScope.drawTurret(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    t: SimTurretRender,
    worldToScreen: (Float, Float) -> Offset,
    zoom: Float
) {
    // invisible 从属炮塔不单独绘制（digest §7.3：隐形发射舱）
    if (t.invisible) return
    val g = spec.graphics
    val cfg = spec.turrets.getOrNull(t.index)
    val tRef = t.image ?: cfg?.image ?: g.imageTurret
    val tImg = assets.get(tRef)

    val center = worldToScreen(t.worldX, t.worldY)
    // 后坐位移：模拟器已按炮塔朝向给出 recoilX/recoilY（digest §2.3），直接叠加到基座位置
    val baseX = center.x + t.recoilX * zoom
    val baseY = center.y + t.recoilY * zoom
    // 贴图锚点偏移：贴图中心减去 image_drawOffsetX/Y（GameViewUtils.java:212）
    val offX = (cfg?.imageDrawOffsetX ?: 0f) * zoom
    val offY = (cfg?.imageDrawOffsetY ?: 0f) * zoom

    if (tImg != null) {
        val scaleTo = if (g.scaleTurretImagesTo > 0f) g.scaleTurretImagesTo / tImg.width.coerceAtLeast(1) else 1f
        val turretScale = g.turretImageScale * scaleTo
        val dw = (tImg.width * turretScale * zoom).roundToInt().coerceAtLeast(1)
        val dh = (tImg.height * turretScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(baseX - offX, baseY - offY)
            rotate(t.angleDeg + 90f, Offset.Zero) // 炮塔旋转 = targetX + 90°（GameViewUtils.java:211）
        }) {
            drawImage(
                image = tImg,
                dstOffset = IntOffset(-dw / 2, -dh / 2),
                dstSize = IntSize(dw, dh),
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        // 缺图回退：基座圆点 + 炮管连线到 barrelWorldX/Y（模拟器已算好的炮管端点）
        val barrel = worldToScreen(t.barrelWorldX, t.barrelWorldY)
        drawLine(Color(0xFFFFD166), Offset(baseX, baseY), barrel, strokeWidth = 2.4f, cap = StrokeCap.Round)
        drawCircle(Color(0xFFFFD166), radius = 2.5f, center = Offset(baseX, baseY))
        if (!tRef.isNullOrBlank()) {
            val nc = drawContext.canvas.nativeCanvas
            val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 18f }
            nc.drawText("缺图：$tRef", baseX - 18f, baseY - 18f, p)
        }
    }

    // limitingAngle 可选辅助弧线（调试可视化，不参与机制）
    val limit = t.limitingAngle ?: cfg?.limitingAngle
    limit?.let { limitAngle ->
        if (limitAngle > 0f) {
            val rad = Math.toRadians(t.angleDeg.toDouble())
            val r = max(spec.radius, 8f) * zoom
            val a1 = rad - Math.toRadians(limitAngle.toDouble())
            val a2 = rad + Math.toRadians(limitAngle.toDouble())
            val p1 = Offset(baseX + cos(a1).toFloat() * r, baseY + sin(a1).toFloat() * r)
            val p2 = Offset(baseX + cos(a2).toFloat() * r, baseY + sin(a2).toFloat() * r)
            drawLine(Color(0xFFE0A040).copy(alpha = 0.5f), p1, p2, strokeWidth = 1f)
        }
    }
}

// ---------- 投射物 ----------

private fun DrawScope.drawProjectile(
    assets: BuiltInEngineAssetRegistry,
    p: SimProjectileRender,
    center: Offset,
    zoom: Float
) {
    val img = assets.get(p.image)
    if (img != null) {
        // 有 image 时主贴图帧强制 0（digest §4.1 CPT:82）；帧条仅用于内置贴图条（无 image 回退）
        val drawSize = p.scale.coerceAtLeast(0.1f)
        val dw = (img.width * drawSize * zoom).roundToInt().coerceAtLeast(1)
        val dh = (img.height * drawSize * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x, center.y)
            // 绘制直接用 renderAngle（digest §4.2：是否再 +90° 未确认，此处不取 +90）
            rotate(p.rotationDeg, Offset.Zero)
        }) {
            drawImage(
                image = img,
                dstOffset = IntOffset(-dw / 2, -dh / 2),
                dstSize = IntSize(dw, dh),
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        // 无贴图：color 画圆点/光晕（digest §4.2 Projectile.java:1826-1834）
        val fallback = Color(0xFFFF6B4A)
        val dotColor = p.color?.let { Color(it) } ?: fallback
        drawCircle(dotColor.copy(alpha = 0.35f), radius = 5.5f * zoom, center = center)
        drawCircle(dotColor, radius = 3f * zoom, center = center)
        val rad = Math.toRadians(p.rotationDeg.toDouble())
        val trail = 8f * zoom
        drawLine(
            dotColor.copy(alpha = 0.65f),
            center,
            Offset(center.x - cos(rad).toFloat() * trail, center.y - sin(rad).toFloat() * trail),
            strokeWidth = 1.6f, cap = StrokeCap.Round
        )
    }
}

// ---------- 特效 ----------

private fun DrawScope.drawEffect(e: SimEffectRender, center: Offset, zoom: Float, isLight: Boolean) {
    val progress = if (e.totalTicks > 0) e.ageTicks.toFloat() / e.totalTicks else 1f
    val alpha = (1f - progress).coerceIn(0f, 1f)
    if (isLight) {
        val base = e.color?.let { Color(it) } ?: Color(0xFFFFEECC)
        val radius = max(12f, e.size * 14f) * zoom
        val brush = Brush.radialGradient(
            colors = listOf(base.copy(alpha = alpha * 0.8f), base.copy(alpha = alpha * 0.25f), Color.Transparent),
            center = center, radius = radius * 1.4f
        )
        drawOval(brush, topLeft = Offset(center.x - radius, center.y - radius), size = Size(radius * 2f, radius * 2f))
    } else {
        // 扬尘：灰褐软椭圆
        val radius = max(6f, e.size * 8f) * zoom * (1f + progress * 0.5f)
        val brush = Brush.radialGradient(
            colors = listOf(Color(0xFFB8A88F).copy(alpha = alpha * 0.5f), Color(0xFF8A7E6A).copy(alpha = alpha * 0.18f), Color.Transparent),
            center = center, radius = radius * 1.4f
        )
        drawOval(brush, topLeft = Offset(center.x - radius, center.y - radius * 0.7f), size = Size(radius * 2f, radius * 1.4f))
    }
}

/** 炮口火焰：按 shootFlame 槽位名分类尺寸/颜色（digest §2.5 内置效果名；EffectTemplate 尚未解析，参数为程序化近似）。 */
private fun DrawScope.drawFlame(f: SimFlameRender, center: Offset, zoom: Float) {
    val progress = if (f.totalTicks > 0) f.ageTicks.toFloat() / f.totalTicks else 1f
    val alpha = (1f - progress).coerceIn(0f, 1f)
    val kind = f.shootFlame?.lowercase() ?: ""
    val baseSize = when {
        "smoke" in kind -> 14f
        "shockwave" in kind -> 26f
        "large" in kind -> 22f
        "medium" in kind -> 15f
        "small" in kind -> 10f
        "explosion" in kind -> 20f
        "pool" in kind -> 12f
        "plasma" in kind || "fire" in kind -> 13f
        else -> 12f
    }
    val size = baseSize * zoom * (1f - progress * 0.5f)
    val baseColor = when {
        "smoke" in kind -> Color(0xFF8A8A8A)
        "shockwave" in kind -> Color(0xFFB8C4D0)
        else -> Color(0xFFFFB347)
    }
    val brush = Brush.radialGradient(
        colors = listOf(Color(0xFFFFF3B0).copy(alpha = alpha), baseColor.copy(alpha = alpha * 0.85f), Color.Transparent),
        center = center, radius = size * 1.4f
    )
    drawOval(brush, topLeft = Offset(center.x - size, center.y - size * 0.7f), size = Size(size * 2f, size * 1.4f))
}

// ---------- 血条 / 护盾条 / 名称 ----------

private fun DrawScope.drawUnitBars(spec: EngineUnitSpec, u: SimUnitRender, center: Offset, zoom: Float, unitKey: String) {
    val barW = max(u.radius * 2f, 14f) * zoom
    val barH = max(3f, 3f * zoom)
    val ratio = (u.hp / u.maxHp).coerceIn(0f, 1f)
    val hpColor = if (u.team == EngineSimulator.TEAM_PLAYER) Color(0xFF4CAF50) else Color(0xFFF44336)
    val topLeft = Offset(center.x - barW / 2f, center.y - max(u.radius, 8f) * zoom - 8f)
    drawRect(Color.Black.copy(alpha = 0.4f), topLeft = topLeft, size = Size(barW, barH))
    drawRect(hpColor, topLeft = topLeft, size = Size(barW * ratio, barH))

    // 护盾条
    if (u.maxShield > 0f) {
        val shieldRatio = (u.shield / u.maxShield).coerceIn(0f, 1f)
        val shieldTop = Offset(topLeft.x, topLeft.y - barH - 1.5f)
        drawRect(Color.Black.copy(alpha = 0.4f), topLeft = shieldTop, size = Size(barW, barH))
        drawRect(Color(0xFF4FC3F7), topLeft = shieldTop, size = Size(barW * shieldRatio, barH))
    }

    // 名称 / 队伍标记
    val nc = drawContext.canvas.nativeCanvas
    val p = Paint().apply { isAntiAlias = true; textSize = 18f; color = android.graphics.Color.argb(220, 230, 235, 240) }
    val name = if (u.isPrimary) unitKey.ifBlank { spec.displayName } else "敌方靶标"
    nc.drawText(name, center.x - barW / 2f, topLeft.y - 8f, p)

    // 敌方标记
    if (!u.isPrimary) {
        drawCircle(Color(0xFFF44336).copy(alpha = 0.5f), radius = max(u.radius * zoom, 10f), center, style = Stroke(width = 1.2f))
    }
}
