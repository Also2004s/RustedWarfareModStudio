package com.rwmodstudio.ui.screens

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.toArgb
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
import com.rwmodstudio.feature.engine.EngineEffectCfg
import com.rwmodstudio.feature.engine.EngineSimulator
import com.rwmodstudio.feature.engine.EngineUnitSpec
import com.rwmodstudio.feature.engine.SimAttachmentRender
import com.rwmodstudio.feature.engine.SimEffectRender
import com.rwmodstudio.feature.engine.SimProjectileRender
import com.rwmodstudio.feature.engine.SimSnapshot
import com.rwmodstudio.feature.engine.SimTurretRender
import com.rwmodstudio.feature.engine.SimUnitRender
import com.rwmodstudio.feature.engine.SimWreckRender
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin


// ============================================================================
// 场景渲染（对齐 VISUAL_DIGEST.md 与 feature/engine 快照字段）
// 排序依据 GameObjectComparator：drawLayer → drawOrder → posY（digest §2.7）。
// 渲染顺序：地面层 → 效果 pass1 → 实体(残骸/单位/子单位) → 投射物 → 效果 pass2 → 地面顶层遮挡层 → 血条。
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

/** 队伍配色：0=玩家蓝，1=敌方红。 */
internal fun teamColor(team: Int): Color = if (team == EngineSimulator.TEAM_PLAYER) Color(0xFF4C7FFF) else Color(0xFFF45555)

/**
 * 地面层判定（遮挡可得性辅助）：当前 EngineMap 仅提供可阻塞/地块属性，无高度/山脊/遮挡图层；
 * 地面层（wreaks/bottom/ground）实体可能被顶层（ground2/air/top）物体遮挡，实际遮挡透明度需 EngineMap 追加字段（见报告）。
 */
internal fun isGroundLayer(drawLayer: String?): Boolean = layerRank(drawLayer) <= 2

/** Int ARGB → Compose Color（保留 alpha 通道）。 */
private fun argbColor(v: Int): Color = Color(v.toLong() and 0xFFFFFFFFL)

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

    // 1) 地图瓦片（Ground → Items）；内置纯地形走底色 + 20px 网格分支；无地图则平地网格
    if (map != null) {
        if (map.terrainKind != null) drawMapTerrain(map, zoom, cx, cy, isDark)
        else drawMapTiles(map, mapBitmaps, zoom, cx, cy)
    } else drawFlatGrid(zoom, cx, cy, isDark)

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

    // 3) 效果 pass 1：光效 / 扬尘 / 投射物拖尾（digest §2.7 Effect.java:176,248；EffectManager 分两遍）
    val pass1 = snap.effects.filter { it.kind == "light" || it.kind == "dust" || it.kind == "trail" }
    val pass1Fallback = if (snap.effects.isEmpty()) snap.lights + snap.dusts else emptyList()
    for (e in pass1) drawEffect(spec, assets, e, ::worldToScreen, zoom, passTwo = false)
    for (e in pass1Fallback) drawEffect(spec, assets, e, ::worldToScreen, zoom, passTwo = false)

    // 4) 实体：残骸 + 主单位 + 敌方靶标 + 次级生成单位 + 投射物，按 GameObjectComparator
    //    （drawLayer → drawOrder → posY，GameObjectComparator.java:15-30）统一排序；
    //    投射物默认 layer=4（Projectile.java:717），不再固定排在所有地面单位之后。
    val wrecks = snap.wrecks.map { EntityEntry.Wreck(it, layerRank(it.drawLayer), it.drawOrder, it.y) }
    val units = (snap.units + snap.spawnedUnits).map { EntityEntry.Unit(it, layerRank(it.drawLayer), 2, it.y) }
    val projectiles = snap.projectiles.map { EntityEntry.Projectile(it, layerRank(it.drawLayer), 2, it.y) }
    val sorted = (wrecks + units + projectiles).sortedWith(compareBy({ it.rank }, { it.order }, { it.y }))
    for (entry in sorted) {
        when (entry) {
            is EntityEntry.Wreck -> drawWreck(spec, assets, entry.wreck, ::worldToScreen, zoom)
            is EntityEntry.Unit -> {
                val u = entry.unit
                val center = worldToScreen(u.x, u.y)
                if (u.unresolved) {
                    drawUnresolvedUnit(u, center, zoom)
                    continue
                }
                if (u.alive) drawUnitShadow(spec, assets, u, center, zoom)
                drawUnitBody(spec, assets, u, center, zoom)
                for (t in u.turrets) drawTurret(spec, assets, u, t, ::worldToScreen, zoom)
                for (a in u.attachments) drawAttachment(spec, assets, u, a, ::worldToScreen, zoom)
            }
            is EntityEntry.Projectile -> drawProjectile(spec, assets, entry.projectile, ::worldToScreen, zoom)
        }
    }

    // 6) 效果 pass 2：炮口火焰 / 爆炸（digest §2.7 GameLogic.java:1960）
    val pass2 = snap.effects.filter { it.kind == "flame" }
    val pass2Fallback = if (snap.effects.isEmpty()) snap.flames.map {
        SimEffectRender(it.id, "flame", it.x, it.y, it.rotationDeg, it.ageTicks, it.totalTicks, it.shootFlame, null, 1f)
    } else emptyList()
    for (e in pass2) drawEffect(spec, assets, e, ::worldToScreen, zoom, passTwo = true)
    for (e in pass2Fallback) drawEffect(spec, assets, e, ::worldToScreen, zoom, passTwo = true)

    // 7) 血条 / 护盾条 / 名称
    for (u in snap.units + snap.spawnedUnits) {
        if (!u.alive || u.unresolved) continue
        val c = worldToScreen(u.x, u.y)
        drawUnitBars(spec, u, c, zoom, snap.unitKey)
    }

    // 9) HUD 文字
    val nc = drawContext.canvas.nativeCanvas
    val textColor = if (isDark) android.graphics.Color.argb(235, 230, 235, 240) else android.graphics.Color.argb(235, 30, 35, 42)
    val dimColor = if (isDark) android.graphics.Color.argb(150, 180, 195, 210) else android.graphics.Color.argb(160, 80, 95, 110)
    val p = Paint().apply { isAntiAlias = true; typeface = Typeface.MONOSPACE; textSize = 22f }
    primary?.let {
        p.color = textColor; p.textSize = 23f
        nc.drawText("t=${"%.2f".format(snap.tick / 60.0)}s  tick=${snap.tick}  frame=${it.displayFrame}/${spec.graphics.totalFrames}", 14f, 82f, p)
        p.textSize = 21f; p.color = dimColor
        nc.drawText("x=${"%.1f".format(it.x)}  y=${"%.1f".format(it.y)}  dir=${"%.0f".format(it.headingDeg)}°  ${if (it.isMoving) "MOVING" else "IDLE"}", 14f, 108f, p)
        nc.drawText("unit=${spec.displayName}  map=${snap.mapLabel}  spawn=${snap.spawnedUnits.size}  q=${snap.queueItems.size}", 14f, 132f, p)
    }
}

private sealed class EntityEntry(val rank: Int, val order: Int, val y: Float) {
    class Wreck(val wreck: SimWreckRender, rank: Int, order: Int, y: Float) : EntityEntry(rank, order, y)
    class Unit(val unit: SimUnitRender, rank: Int, order: Int, y: Float) : EntityEntry(rank, order, y)
    class Projectile(val projectile: SimProjectileRender, rank: Int, order: Int, y: Float) : EntityEntry(rank, order, y)
}

// ---------- 地图瓦片（Ground → Items，依赖打包 tileset 位图） ----------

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

// ---------- 内置地形地面（纯色 + 20px 网格平铺，不依赖打包 tileset 贴图） ----------

private fun DrawScope.drawMapTerrain(map: EngineMap, zoom: Float, cx: Float, cy: Float, isDark: Boolean) {
    val tileW = map.tileWidth.toFloat()
    val tileH = map.tileHeight.toFloat()
    val mapW = map.widthTiles * tileW
    val mapH = map.heightTiles * tileH
    val base = Color(map.terrainColorArgb() ?: 0xFF8A8078)

    // 整图底色，裁剪在地图边界内。
    drawRect(
        color = base,
        topLeft = Offset(cx, cy),
        size = Size((mapW * zoom).coerceAtLeast(0f), (mapH * zoom).coerceAtLeast(0f))
    )

    // 可见格范围（与地图边界求交）。
    val leftWorld = (0f - cx) / zoom
    val rightWorld = (size.width - cx) / zoom
    val topWorld = (0f - cy) / zoom
    val bottomWorld = (size.height - cy) / zoom
    val colStart = floor(leftWorld / tileW).toInt().coerceIn(0, map.widthTiles - 1)
    val colEnd = floor(rightWorld / tileW).toInt().coerceIn(0, map.widthTiles - 1)
    val rowStart = floor(topWorld / tileH).toInt().coerceIn(0, map.heightTiles - 1)
    val rowEnd = floor(bottomWorld / tileH).toInt().coerceIn(0, map.heightTiles - 1)

    val gridMinor = if (isDark) Color(0x33FFFFFF) else Color(0x22000000)
    val gridMajor = if (isDark) Color(0x55FFFFFF) else Color(0x33000000)
    for (col in colStart..colEnd) {
        val sx = cx + col * tileW * zoom
        drawLine(if (col % 5 == 0) gridMajor else gridMinor,
            Offset(sx, cy), Offset(sx, cy + mapH * zoom),
            strokeWidth = if (col % 5 == 0) 1.4f else 1f)
    }
    for (row in rowStart..rowEnd) {
        val sy = cy + row * tileH * zoom
        drawLine(if (row % 5 == 0) gridMajor else gridMinor,
            Offset(cx, sy), Offset(cx + mapW * zoom, sy),
            strokeWidth = if (row % 5 == 0) 1.4f else 1f)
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

// ---------- 未解析次级单位 ----------

private fun DrawScope.drawUnresolvedUnit(u: SimUnitRender, center: Offset, zoom: Float) {
    val r = max(u.radius * zoom, 10f)
    drawCircle(Color(0xFF3A3A46), radius = r, center = center)
    drawCircle(Color(0xFFB39DDB), radius = r, center = center, style = Stroke(width = 1.5f))
    val d = listOf(
        Offset(center.x, center.y - r), Offset(center.x + r, center.y),
        Offset(center.x, center.y + r), Offset(center.x - r, center.y)
    )
    for (i in d.indices) drawLine(Color(0xFFB39DDB), d[i], d[(i + 1) % d.size], strokeWidth = 1.2f)
    val nc = drawContext.canvas.nativeCanvas
    val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(230, 179, 157, 219); textSize = 18f }
    nc.drawText("未解析类型 #${u.id}", center.x - r, center.y - r - 6f, p)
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
    val bodyImg = assets.getTeamColored(bodyRef, unit.team, unit.teamColoringMode, unit.teamColorsUseHue)

    if (bodyImg == null) {
        drawMissingUnit(spec, unit, center, zoom, bodyRef ?: "未配置 image")
        return
    }

    val strip = assets.frameRect(bodyImg, unit.displayFrame, g.totalFrames, g.frameWidth, g.frameHeight, g.frameColumns)
    val scaleTo = if (g.scaleImagesTo > 0f) g.scaleImagesTo / strip.srcW.coerceAtLeast(1) else 1f
    // animScale：动作动画 scaleStart→scaleEnd 关键帧插值（AnimationConfig.java:131-132；快照 SimUnitRender.animScale）。
    val bodyScale = g.imageScale * scaleTo * unit.animScale.coerceAtLeast(0.1f)
    val destW = (strip.srcW * bodyScale * zoom).roundToInt().coerceAtLeast(1)
    val destH = (strip.srcH * bodyScale * zoom).roundToInt().coerceAtLeast(1)
    val offX = (refs?.imageOffsetX ?: g.imageOffsetX) * zoom
    // 源码 getUnitBounds：平移 (image_offsetX, image_offsetY - image_offsetH)（CustomUnit.java:2942-2947），H 为竖直高度偏移
    val offY = ((refs?.imageOffsetY ?: g.imageOffsetY) - (refs?.imageOffsetH ?: g.imageOffsetH)) * zoom

    // 主炮塔角度（锁定本体/阴影旋转时使用，digest §1.3 lock_body/shadow_rotation_with_main_turret）
    val mainTurretAngle = unit.turrets.firstOrNull()?.angleDeg

    // image_back：背部贴图，整图/帧条由 imageBackAlwaysFullImage 决定（Parser:1367-1368）
    val backRef = refs?.imageBack
    val backImg = if (assets.isPlaceholder(backRef)) null else assets.get(backRef)
    if (backImg != null) {
        val backStrip = if (g.imageBackAlwaysFullImage) {
            BuiltInEngineAssetRegistry.FrameRect(0, 0, backImg.width, backImg.height, 1)
        } else {
            assets.frameRect(backImg, unit.displayFrame, g.totalFrames, g.frameWidth, g.frameHeight, g.frameColumns)
        }
        val bw = (backStrip.srcW * bodyScale * zoom).roundToInt().coerceAtLeast(1)
        val bh = (backStrip.srcH * bodyScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x + offX, center.y + offY)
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

    // 本体旋转：rotate_with_direction=false → 0；锁主炮塔 → 主炮塔角+90°（digest §2.1）
    val bodyRotation = when {
        g.lockBodyRotationWithMainTurret && mainTurretAngle != null -> mainTurretAngle + 90f
        g.rotateWithDirection -> unit.headingDeg + 90f
        else -> 0f
    }
    withTransform({
        translate(center.x + offX, center.y + offY)
        rotate(bodyRotation, Offset.Zero)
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

// ---------- 阴影 ----------

private fun DrawScope.drawUnitShadow(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    unit: SimUnitRender,
    center: Offset,
    zoom: Float
) {
    val g = spec.graphics
    val refs = unit.imageRefs
    val shadowCenter = Offset(
        center.x + (refs?.shadowOffsetX ?: g.shadowOffsetX) * zoom,
        center.y + (refs?.shadowOffsetY ?: g.shadowOffsetY) * zoom
    )

    if (g.shadowIsAuto || g.shadowIsAutoAnimated) {
        val bodyRef = refs?.image ?: g.image
        // 剪影贴图：整图 RGB 置黑、保留 alpha（BaseUnit.java:451-467），注册表按引用缓存；
        // AUTO 按帧条逐帧裁切，AUTO_ANIMATED 整图剪影。
        val silImg = assets.getSilhouette(bodyRef)
        if (silImg != null) {
            // AUTO：逐帧剪影；AUTO_ANIMATED：整图剪影但按 shadowHasFrames 切帧（digest §1.4）
            val strip = if (g.shadowHasFrames) {
                assets.frameRect(silImg, unit.displayFrame, g.totalFrames, g.frameWidth, g.frameHeight, g.frameColumns)
            } else {
                BuiltInEngineAssetRegistry.FrameRect(0, 0, silImg.width, silImg.height, 1)
            }
            val scaleTo = if (g.scaleImagesTo > 0f) g.scaleImagesTo / strip.srcW.coerceAtLeast(1) else 1f
            val shadowScale = g.imageScale * scaleTo
            val dw = (strip.srcW * shadowScale * zoom).roundToInt().coerceAtLeast(1)
            val dh = (strip.srcH * shadowScale * zoom).roundToInt().coerceAtLeast(1)
            val shadowRot = if (g.lockShadowRotationWithMainTurret) unit.turrets.firstOrNull()?.angleDeg ?: unit.headingDeg else unit.headingDeg
            withTransform({
                translate(shadowCenter.x, shadowCenter.y)
                rotate(shadowRot + 90f, Offset.Zero)
            }) {
                drawImage(
                    image = silImg,
                    srcOffset = IntOffset(strip.srcX, strip.srcY),
                    srcSize = IntSize(strip.srcW, strip.srcH),
                    dstOffset = IntOffset(-dw / 2, -dh / 2),
                    dstSize = IntSize(dw, dh),
                    alpha = 0.35f,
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
            // 独立影子贴图：hasShadowFrames=true 走帧条；否则整图，旋转 renderRotation-90°（OrderableUnit.java:4505）
            val strip = if (g.shadowHasFrames) {
                assets.frameRect(shImg, unit.displayFrame, g.totalFrames, g.frameWidth, g.frameHeight, g.frameColumns)
            } else {
                BuiltInEngineAssetRegistry.FrameRect(0, 0, shImg.width, shImg.height, 1)
            }
            val dw = (strip.srcW * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            val dh = (strip.srcH * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            val rot = if (g.shadowHasFrames) unit.headingDeg + 90f else unit.headingDeg
            withTransform({
                translate(shadowCenter.x, shadowCenter.y)
                rotate(rot, Offset.Zero)
            }) {
                drawImage(
                    image = shImg,
                    srcOffset = IntOffset(strip.srcX, strip.srcY),
                    srcSize = IntSize(strip.srcW, strip.srcH),
                    dstOffset = IntOffset(-dw / 2, -dh / 2),
                    dstSize = IntSize(dw, dh),
                    alpha = 0.4f,
                    filterQuality = FilterQuality.Medium
                )
            }
        }
    }
    // NONE：不画阴影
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
    // 透明度：直接使用模拟器快照给的 alpha，UI 不自行按寿命二次衰减（remainingTicks/lifeTicks 仅面板展示）
    val alpha = wreck.alpha.coerceIn(0f, 1f)
    val g = spec.graphics
    val strip = wreakImg?.let { assets.frameRect(it, wreck.frame, g.totalFrames, g.frameWidth, g.frameHeight, g.frameColumns) }

    // 残骸阴影：shadowImage 贴图按 shadowFrame 切帧；否则用残骸贴图剪影（digest §3：残骸仍可画阴影，CustomUnit.java:739）
    val shadowImg = if (assets.isPlaceholder(wreck.shadowImage)) null else assets.get(wreck.shadowImage)
    if (shadowImg != null) {
        val sw = shadowImg.width * g.imageScale * zoom
        val sh = shadowImg.height * g.imageScale * zoom
        drawImage(
            image = shadowImg,
            dstOffset = IntOffset(center.x.roundToInt() - sw.roundToInt() / 2, center.y.roundToInt() - sh.roundToInt() / 2 + (spec.radius * zoom * 0.35f).roundToInt()),
            dstSize = IntSize(sw.roundToInt().coerceAtLeast(1), sh.roundToInt().coerceAtLeast(1)),
            alpha = 0.3f * alpha,
            filterQuality = FilterQuality.Medium
        )
    } else if (wreakImg != null && strip != null) {
        val sw = strip.srcW * g.imageScale * zoom
        val sh = strip.srcH * g.imageScale * zoom
        drawImage(
            image = wreakImg,
            srcOffset = IntOffset(strip.srcX, strip.srcY),
            srcSize = IntSize(strip.srcW, strip.srcH),
            dstOffset = IntOffset(center.x.roundToInt() - sw.roundToInt() / 2, center.y.roundToInt() - sh.roundToInt() / 2 + (spec.radius * zoom * 0.35f).roundToInt()),
            dstSize = IntSize(sw.roundToInt().coerceAtLeast(1), sh.roundToInt().coerceAtLeast(1)),
            alpha = 0.25f * alpha,
            colorFilter = ColorFilter.tint(Color.Black, BlendMode.SrcIn),
            filterQuality = FilterQuality.Medium
        )
    } else {
        drawOval(
            Color.Black.copy(alpha = 0.35f * alpha),
            topLeft = Offset(center.x - spec.radius * zoom, center.y - spec.radius * zoom * 0.5f),
            size = Size(spec.radius * zoom * 2f, spec.radius * zoom)
        )
    }

    if (wreakImg != null && strip != null) {
        // 残骸贴图按帧条裁切（image_wreak 可为帧条；wreck.frame 取帧；spec.graphics 帧宽高/列数）。
        val dw = (strip.srcW * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
        val dh = (strip.srcH * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x, center.y)
            rotate(wreck.headingDeg + 90f, Offset.Zero)
        }) {
            drawImage(
                image = wreakImg,
                srcOffset = IntOffset(strip.srcX, strip.srcY),
                srcSize = IntSize(strip.srcW, strip.srcH),
                dstOffset = IntOffset(-dw / 2, -dh / 2),
                dstSize = IntSize(dw, dh),
                alpha = alpha,
                filterQuality = FilterQuality.Medium
            )
        }
    } else if (!wreck.imageRef.isNullOrBlank()) {
        val nc = drawContext.canvas.nativeCanvas
        val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 20f }
        nc.drawText("缺图：${wreck.imageRef}", center.x - spec.radius * zoom, center.y - spec.radius * zoom - 4f, p)
    }
}

// ---------- 炮塔 ----------

private fun DrawScope.drawTurret(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    unit: SimUnitRender,
    t: SimTurretRender,
    worldToScreen: (Float, Float) -> Offset,
    zoom: Float
) {
    // invisible 从属炮塔不单独绘制（digest §7.3：隐形发射舱；TurretConfig.java:384）
    if (t.invisible) return
    val g = spec.graphics
    val cfg = spec.turrets.getOrNull(t.index)
    val tRef = t.image ?: cfg?.image ?: g.imageTurret
    val colored = unit.teamColorsOnTurret || t.teamColorsOnTurret
    val tImg = if (colored) assets.getTeamColored(tRef, unit.team, unit.teamColoringMode, unit.teamColorsUseHue) else assets.get(tRef)

    val center = worldToScreen(t.worldX, t.worldY)
    // 后坐位移：模拟器已按炮塔朝向给出 recoilX/recoilY（digest §2.3），直接叠加到基座位置
    val baseX = center.x + t.recoilX * zoom
    val baseY = center.y + t.recoilY * zoom
    // 贴图锚点偏移：贴图中心减去 image_drawOffsetX/Y（GameViewUtils.java:212）
    val offX = (cfg?.imageDrawOffsetX ?: 0f) * zoom
    val offY = (cfg?.imageDrawOffsetY ?: 0f) * zoom
    // idleSpin 累计漂移角叠加到朝向（CustomUnit.java:4197-4203）
    val turretRotation = t.angleDeg + 90f + t.idleSpinAngle

    if (tImg != null) {
        val strip = assets.frameRect(tImg, 0, g.totalFrames, g.frameWidth, g.frameHeight, g.frameColumns)
        val scaleTo = if (g.scaleTurretImagesTo > 0f) g.scaleTurretImagesTo / strip.srcW.coerceAtLeast(1) else 1f
        val turretScale = g.turretImageScale * scaleTo
        val dw = (strip.srcW * turretScale * zoom).roundToInt().coerceAtLeast(1)
        val dh = (strip.srcH * turretScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(baseX - offX, baseY - offY)
            rotate(turretRotation, Offset.Zero) // 炮塔旋转 = targetX + 90° + idleSpinAngle（GameViewUtils.java:211）
        }) {
            drawImage(
                image = tImg,
                srcOffset = IntOffset(strip.srcX, strip.srcY),
                srcSize = IntSize(strip.srcW, strip.srcH),
                dstOffset = IntOffset(-dw / 2, -dh / 2),
                dstSize = IntSize(dw, dh),
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        val barrel = worldToScreen(t.barrelWorldX, t.barrelWorldY)
        drawLine(Color(0xFFFFD166), Offset(baseX, baseY), barrel, strokeWidth = 2.4f, cap = StrokeCap.Round)
        drawCircle(Color(0xFFFFD166), radius = 2.5f, center = Offset(baseX, baseY))
        if (!tRef.isNullOrBlank()) {
            val nc = drawContext.canvas.nativeCanvas
            val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 18f }
            nc.drawText("缺图：$tRef", baseX - 18f, baseY - 18f, p)
        }
    }

    // 充能贴图（warmup > 0 期间，chargeEffectImage；TurretConfig.java:178）
    if (t.warmupTicks > 0f) {
        val chargeRef = cfg?.chargeEffectImage
        val chargeImg = if (assets.isPlaceholder(chargeRef)) null else assets.get(chargeRef)
        if (chargeImg != null) {
            val cw = (chargeImg.width * g.turretImageScale * zoom).roundToInt().coerceAtLeast(1)
            val ch = (chargeImg.height * g.turretImageScale * zoom).roundToInt().coerceAtLeast(1)
            withTransform({
                translate(baseX, baseY)
                rotate(turretRotation, Offset.Zero)
            }) {
                drawImage(
                    image = chargeImg,
                    dstOffset = IntOffset(-cw / 2, -ch / 2),
                    dstSize = IntSize(cw, ch),
                    alpha = 0.9f,
                    filterQuality = FilterQuality.Medium
                )
            }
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

// ---------- 挂件 ----------

private fun DrawScope.drawAttachment(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    parent: SimUnitRender,
    a: SimAttachmentRender,
    worldToScreen: (Float, Float) -> Offset,
    zoom: Float
) {
    val pos = worldToScreen(a.worldX + a.offsetX, a.worldY + a.offsetY)
    // 贴图优先 imageRef；其次 inheritImage 继承单位本体贴图（AttachmentSlotDefinition.java:10-66）
    val parentBodyRef = parent.imageRefs?.image ?: spec.graphics.image
    val ref = a.imageRef ?: if (a.inheritImage) parentBodyRef else null
    val img = if (ref != null && !assets.isPlaceholder(ref)) assets.get(ref) else null

    if (img == null) {
        drawCircle(Color(0xFFB39DDB), radius = 4f * zoom.coerceAtLeast(0.6f), center = pos)
        val nc = drawContext.canvas.nativeCanvas
        val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 16f }
        nc.drawText("缺挂件贴图：${a.label}", pos.x - 10f, pos.y - 10f, p)
        return
    }

    val scale = spec.graphics.imageScale
    val dw = (img.width * scale * zoom).roundToInt().coerceAtLeast(1)
    val dh = (img.height * scale * zoom).roundToInt().coerceAtLeast(1)
    // rotateWithParent → 跟随父单位朝向+90°；否则用挂件 idleDir
    val rot = if (a.rotateWithParent) parent.headingDeg + 90f else a.idleDir
    withTransform({
        translate(pos.x, pos.y)
        rotate(rot, Offset.Zero)
    }) {
        drawImage(
            image = img,
            dstOffset = IntOffset(-dw / 2, -dh / 2),
            dstSize = IntSize(dw, dh),
            filterQuality = FilterQuality.Medium
        )
    }
}

// ---------- 投射物 ----------

private fun DrawScope.drawProjectile(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    p: SimProjectileRender,
    worldToScreen: (Float, Float) -> Offset,
    zoom: Float
) {
    // z 高度：posZ 抬升屏幕 y（Projectile.java:1827 地面阴影随 z）
    val center0 = worldToScreen(p.x, p.y)
    val centerZ = Offset(center0.x + p.drawOffsetX * zoom, center0.y - p.z * zoom + p.drawOffsetY * zoom)
    val team = teamColor(p.team)

    // 光效：lightColor/lightSize 径向光晕；glowScale>0 叠一层 1/3 亮度光晕（Projectile.java:1826-1834）
    if (p.lightColor != null || p.lightSize > 0f) {
        val base = p.lightColor?.let { argbColor(it) } ?: team
        val lr = max(10f, p.lightSize * 12f) * zoom
        val brush = Brush.radialGradient(
            colors = listOf(base.copy(alpha = 0.55f), base.copy(alpha = 0.18f), Color.Transparent),
            center = centerZ, radius = lr * 1.4f
        )
        drawOval(brush, topLeft = Offset(centerZ.x - lr, centerZ.y - lr), size = Size(lr * 2f, lr * 2f))
        if (p.glowScale > 0f) {
            val gr = lr * 0.6f * p.glowScale
            drawCircle(base.copy(alpha = 0.25f), radius = gr, center = centerZ)
        }
    }

    // 光束分支：beamImage 两段绘制（Projectile.java:1760-1797；端点贴图 rotated 时 +90°）
    if (!p.beamImage.isNullOrBlank()) {
        drawBeam(assets, p, centerZ, zoom)
        drawProjectileShadow(spec, assets, p, null, center0, zoom)
        return
    }

    val img = assets.get(p.image)
    if (img != null) {
        // 有 image：按帧条裁切（CPT:82；frameWidth/Height/Columns）；scale=drawSize 缩放
        val drawSize = p.scale.coerceAtLeast(0.1f)
        val strip = assets.frameRect(img, p.frameIndex, 1, p.frameWidth, p.frameHeight, p.frameColumns)
        val dw = (strip.srcW * drawSize * zoom).roundToInt().coerceAtLeast(1)
        val dh = (strip.srcH * drawSize * zoom).roundToInt().coerceAtLeast(1)
        val tint = if (p.teamColorRatio > 0f) team.copy(alpha = p.teamColorRatio) else null
        withTransform({
            translate(centerZ.x, centerZ.y)
            rotate(p.rotationDeg, Offset.Zero) // 绘制直接用 renderAngle（S2 查实 Projectile.java:922,1524-1528，不再 +90°）
        }) {
            drawImage(
                image = img,
                srcOffset = IntOffset(strip.srcX, strip.srcY),
                srcSize = IntSize(strip.srcW, strip.srcH),
                dstOffset = IntOffset(-dw / 2, -dh / 2),
                dstSize = IntSize(dw, dh),
                colorFilter = tint?.let { ColorFilter.tint(it, BlendMode.SrcIn) },
                filterQuality = FilterQuality.Medium
            )
        }
        // 拖尾：trailEffect 引用（快照无拖尾实体历史位置，沿速度反方向画渐隐尾迹；差异见回报）
        drawProjectileTrail(assets, p, centerZ, team, zoom)
        drawProjectileShadow(spec, assets, p, img, center0, zoom)
    } else {
        // 无贴图：内置贴图条（textureType 0/1/2，单元尺寸 20/60/20）未打包 → 显式占位；否则圆点/光晕
        val base = p.color?.let { argbColor(it) } ?: team
        val dotColor = blendProjectileColor(base, team, p.teamColorRatio)
        if (p.textureType != 0 || p.frameIndex != -1) {
            val nc = drawContext.canvas.nativeCanvas
            val q = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 16f }
            nc.drawText("内置贴图条 t=${p.textureType} frame=${p.frameIndex}", centerZ.x - 24f, centerZ.y - 10f, q)
        }
        drawCircle(dotColor.copy(alpha = 0.35f), radius = 5.5f * zoom, center = centerZ)
        drawCircle(dotColor, radius = 3f * zoom, center = centerZ)
        drawProjectileTrail(assets, p, centerZ, dotColor, zoom)
        if (p.z > 0f) {
            drawCircle(Color.Black.copy(alpha = 0.25f), radius = 4f * zoom, center = center0)
        }
    }
}

/** 光束：中段 beamImage 沿朝向拉伸；beamImageStart/End 为两端端点贴图（rotated 标志按源码 +90°）。 */
private fun DrawScope.drawBeam(
    assets: BuiltInEngineAssetRegistry,
    p: SimProjectileRender,
    center: Offset,
    zoom: Float
) {
    val rad = Math.toRadians(p.rotationDeg.toDouble())
    val dir = Offset(cos(rad).toFloat(), sin(rad).toFloat())
    // 快照未带光束起止世界坐标；长度由 drawSize/scale 估算（缺口见回报）
    val beamLen = max(50f, 40f * p.scale.coerceAtLeast(0.5f)) * zoom
    // beamImageOffsetRate：沿光束方向偏移（CPT:90-171；Projectile.java 光束贴图偏移）。
    val beamOff = p.beamImageOffsetRate.coerceIn(0f, 1f) * beamLen
    val rear = Offset(center.x - dir.x * beamLen / 2f - dir.x * beamOff, center.y - dir.y * beamLen / 2f - dir.y * beamOff)
    val front = Offset(center.x + dir.x * beamLen / 2f - dir.x * beamOff, center.y + dir.y * beamLen / 2f - dir.y * beamOff)

    val beamImg = assets.get(p.beamImage)
    if (beamImg != null) {
        withTransform({
            translate(center.x, center.y)
            rotate(p.rotationDeg, Offset.Zero)
        }) {
            drawImage(
                image = beamImg,
                dstOffset = IntOffset(-beamLen.roundToInt() / 2, -(beamImg.height * zoom).roundToInt() / 2),
                dstSize = IntSize(beamLen.roundToInt(), (beamImg.height * zoom).roundToInt().coerceAtLeast(1)),
                filterQuality = FilterQuality.Medium
            )
        }
    } else if (!p.beamImage.isNullOrBlank()) {
        val nc = drawContext.canvas.nativeCanvas
        val q = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 16f }
        nc.drawText("缺光束贴图：${p.beamImage}", center.x - 24f, center.y - 10f, q)
    }

    fun cap(ref: String?, pos: Offset, rotated: Boolean) {
        val capImg = if (assets.isPlaceholder(ref)) null else assets.get(ref)
        if (capImg == null) {
            if (!ref.isNullOrBlank()) {
                val nc = drawContext.canvas.nativeCanvas
                val q = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 14f }
                nc.drawText("缺端点贴图：$ref", pos.x - 16f, pos.y - 8f, q)
            }
            return
        }
        val cw = (capImg.width * zoom).roundToInt().coerceAtLeast(1)
        val ch = (capImg.height * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(pos.x, pos.y)
            rotate(if (rotated) p.rotationDeg + 90f else p.rotationDeg, Offset.Zero)
        }) {
            drawImage(
                image = capImg,
                dstOffset = IntOffset(-cw / 2, -ch / 2),
                dstSize = IntSize(cw, ch),
                filterQuality = FilterQuality.Medium
            )
        }
    }
    cap(p.beamImageStart, rear, p.beamImageStartRotated)
    cap(p.beamImageEnd, front, p.beamImageEndRotated)
}

/** 拖尾：trailEffect 贴图沿速度反方向盖 3 帧渐隐；无贴图则用颜色渐隐线。 */
private fun DrawScope.drawProjectileTrail(
    assets: BuiltInEngineAssetRegistry,
    p: SimProjectileRender,
    center: Offset,
    color: Color,
    zoom: Float
) {
    val trailRef = p.trailEffect
    if (trailRef.isNullOrBlank() || trailRef == "true" || trailRef == "false") {
        // 布尔写法 trailEffect:true 落到哪种内置拖尾 digest §4.3 标注未确认；画渐隐线兜底可视化
        val rad = Math.toRadians(p.rotationDeg.toDouble())
        val len = 10f * zoom
        drawLine(
            color.copy(alpha = 0.5f),
            center,
            Offset(center.x - cos(rad).toFloat() * len, center.y - sin(rad).toFloat() * len),
            strokeWidth = 1.6f, cap = StrokeCap.Round
        )
        return
    }
    val trailImg = assets.get(trailRef)
    val rad = Math.toRadians(p.rotationDeg.toDouble())
    val back = Offset(-cos(rad).toFloat(), -sin(rad).toFloat())
    if (trailImg != null) {
        for (i in 1..3) {
            val f = i / 3f
            val pos = Offset(center.x + back.x * 10f * f * zoom, center.y + back.y * 10f * f * zoom)
            val s = trailImg.width * (1f - f * 0.5f) * zoom
            drawImage(
                image = trailImg,
                dstOffset = IntOffset(pos.x.roundToInt() - s.roundToInt() / 2, pos.y.roundToInt() - s.roundToInt() / 2),
                dstSize = IntSize(s.roundToInt().coerceAtLeast(1), s.roundToInt().coerceAtLeast(1)),
                alpha = 0.6f * (1f - f),
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        val len = 12f * zoom
        drawLine(
            color.copy(alpha = 0.5f),
            center,
            Offset(center.x + back.x * len, center.y + back.y * len),
            strokeWidth = 1.6f, cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawProjectileShadow(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    p: SimProjectileRender,
    bodyImg: ImageBitmap?,
    ground: Offset,
    zoom: Float
) {
    val shadowImg = assets.get(p.shadowImage)
    if (shadowImg != null) {
        // 阴影贴图按 shadowFrame 切帧（CPT:81；shadowFrame=阴影帧索引）
        val strip = assets.frameRect(shadowImg, p.shadowFrame, 1, p.frameWidth, p.frameHeight, p.frameColumns)
        val sw = strip.srcW * p.scale.coerceAtLeast(0.1f) * zoom
        val sh = strip.srcH * p.scale.coerceAtLeast(0.1f) * zoom
        drawImage(
            image = shadowImg,
            srcOffset = IntOffset(strip.srcX, strip.srcY),
            srcSize = IntSize(strip.srcW, strip.srcH),
            dstOffset = IntOffset(ground.x.roundToInt() - sw.roundToInt() / 2, ground.y.roundToInt() - sh.roundToInt() / 2),
            dstSize = IntSize(sw.roundToInt().coerceAtLeast(1), sh.roundToInt().coerceAtLeast(1)),
            alpha = 0.35f,
            filterQuality = FilterQuality.Medium
        )
    } else if (bodyImg != null && p.frameIndex != -1) {
        val sw = bodyImg.width * p.scale.coerceAtLeast(0.1f) * zoom
        val sh = bodyImg.height * p.scale.coerceAtLeast(0.1f) * zoom
        drawImage(
            image = bodyImg,
            dstOffset = IntOffset(ground.x.roundToInt() - sw.roundToInt() / 2, ground.y.roundToInt() - sh.roundToInt() / 2),
            dstSize = IntSize(sw.roundToInt().coerceAtLeast(1), sh.roundToInt().coerceAtLeast(1)),
            alpha = 0.3f,
            colorFilter = ColorFilter.tint(Color.Black, BlendMode.SrcIn),
            filterQuality = FilterQuality.Medium
        )
    }
}

// ---------- 特效 ----------

private fun DrawScope.drawEffect(
    spec: EngineUnitSpec,
    assets: BuiltInEngineAssetRegistry,
    e: SimEffectRender,
    worldToScreen: (Float, Float) -> Offset,
    zoom: Float,
    passTwo: Boolean
) {
    val cfg = effectCfg(spec, e.ref)
    val progress = if (e.totalTicks > 0) e.ageTicks.toFloat() / e.totalTicks else 1f

    // 偏移：相对偏移按特效朝向旋转；绝对偏移直接叠加；hOffset 抬升屏幕 y（EffectTemplate.java:259-273）
    val (relX, relY) = rotateEffectOffset(e.xOffsetRelative, e.yOffsetRelative, e.rotationDeg)
    val wx = e.x + relX + e.xOffsetAbsolute
    val wy = e.y + relY + e.yOffsetAbsolute - e.hOffset
    val center = worldToScreen(wx.toFloat(), wy.toFloat())

    // 帧动画：animateFrameStart/End + Speed + PingPong + Looping；frameIndexRandom 按随机种子取帧
    val frame = effectFrame(e, cfg)

    // 淡入淡出：fadeInTime 起步渐入；fadeOut=false 尾部不淡出
    val fadeIn = if (e.fadeInTime > 0f) min(1f, e.ageTicks / e.fadeInTime) else 1f
    val tailFade = if (e.fadeOut) (1f - progress).coerceIn(0f, 1f) else 1f
    val alpha = (e.alpha * fadeIn * tailFade).coerceIn(0f, 1f)

    // 贴图：快照 image → 模板 cfg.image → 内置兜底贴图
    val textureRef = e.image ?: cfg?.image ?: assets.builtinSpriteRef(e.ref)
    val img = if (textureRef != null && !assets.isPlaceholder(textureRef)) assets.get(textureRef) else null

    // 模板阴影开关：在贴图下方画暗色椭圆（EffectTemplate.shadow）
    if (e.shadow) {
        drawOval(
            Color.Black.copy(alpha = 0.22f * alpha),
            topLeft = Offset(center.x - 8f * zoom, center.y + 2f * zoom),
            size = Size(16f * zoom, 6f * zoom)
        )
    }

    if (img != null) {
        val frames = e.totalFrames.coerceAtLeast(1).coerceAtLeast(cfg?.totalFrames ?: 1)
        val strip = assets.frameRect(
            img,
            frame.coerceIn(0, frames - 1),
            frames,
            if (e.frameWidth > 0) e.frameWidth else cfg?.frameWidth ?: -1,
            if (e.frameHeight > 0) e.frameHeight else cfg?.frameHeight ?: -1,
            if (e.frameColumns > 0) e.frameColumns else cfg?.frameColumns ?: 0
        )
        // scaleFrom→scaleTo 已由模拟器 e.scale 插值；alpha 取 e.alpha*fadeIn*tailFade
        val size = strip.srcW * e.scale * zoom
        val sizeH = strip.srcH * e.scale * zoom
        val tint = cfg?.color?.let { argbColor(it) } ?: e.color?.let { argbColor(it) }
        // imageAnchorY=0.5 中心锚定（EffectTemplate.java:127-141）
        val anchorY = cfg?.imageAnchorY ?: 0.5f
        withTransform({
            translate(center.x, center.y - (anchorY - 0.5f) * sizeH)
            rotate(e.rotationDeg, Offset.Zero)
        }) {
            drawImage(
                image = img,
                srcOffset = IntOffset(strip.srcX, strip.srcY),
                srcSize = IntSize(strip.srcW, strip.srcH),
                dstOffset = IntOffset(-size.roundToInt() / 2, -sizeH.roundToInt() / 2),
                dstSize = IntSize(size.roundToInt().coerceAtLeast(1), sizeH.roundToInt().coerceAtLeast(1)),
                alpha = alpha,
                colorFilter = tint?.let { ColorFilter.tint(it, BlendMode.SrcIn) },
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        // 无贴图：light 用内置光晕（createLightEffect 语义）；dust 用灰土椭圆；flame/爆炸/烟等无 loose 贴图时显式占位，不冒充贴图
        when (e.kind) {
            "light" -> {
                val base = e.color?.let { argbColor(it) } ?: Color(0xFFFFEECC)
                val radius = max(12f, e.size * 14f) * zoom
                val brush = Brush.radialGradient(
                    colors = listOf(base.copy(alpha = alpha * 0.8f), base.copy(alpha = alpha * 0.25f), Color.Transparent),
                    center = center, radius = radius * 1.4f
                )
                drawOval(brush, topLeft = Offset(center.x - radius, center.y - radius), size = Size(radius * 2f, radius * 2f))
            }
            "dust" -> {
                val radius = max(6f, e.size * 8f) * zoom * (1f + progress * 0.5f)
                val brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFB8A88F).copy(alpha = alpha * 0.5f), Color(0xFF8A7E6A).copy(alpha = alpha * 0.18f), Color.Transparent),
                    center = center, radius = radius * 1.4f
                )
                drawOval(brush, topLeft = Offset(center.x - radius, center.y - radius * 0.7f), size = Size(radius * 2f, radius * 1.4f))
            }
            else -> {
                // flame / explosion / smoke：无打包贴图，画占位圆 + 名称标注（缺口见回报）
                val label = assets.stripPrefix(e.ref) ?: e.kind
                val r = max(10f, e.size * 12f) * zoom
                drawCircle(Color(0xFF3A3A46), radius = r, center = center)
                drawCircle(Color(0xFF8A8A96), radius = r, center = center, style = Stroke(width = 1.5f))
                val nc = drawContext.canvas.nativeCanvas
                val p = Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb(220, 255, 120, 90); textSize = 18f }
                nc.drawText("缺特效贴图：$label", center.x - r, center.y - r - 4f, p)
            }
        }
    }
}

/** 特效帧序号：动画区间内按速度/乒乓/循环推算；区间未启用时用快照 frameIndex。 */
private fun effectFrame(e: SimEffectRender, cfg: EngineEffectCfg?): Int = effectFrameIndex(
    ageTicks = e.ageTicks,
    frameIndex = e.frameIndex,
    frameIndexRandom = e.frameIndexRandom,
    randomSeed = e.randomSeed,
    animateStart = e.animateFrameStart.coerceAtLeast(cfg?.animateFrameStart ?: 0),
    animateEnd = e.animateFrameEnd.coerceAtLeast(cfg?.animateFrameEnd ?: 0),
    speed = e.animateFrameSpeed,
    pingPong = e.animateFramePingPong,
    looping = e.animateFrameLooping
)

/**
 * 特效帧序号纯换算（AnimationConfig.java:142-164 / Effect.java:379-383）：
 * 循环模式按周期取模；非循环钳在末帧；pingPong 到末帧后三角折返；未启用区间回退 frameIndex。
 */
internal fun effectFrameIndex(
    ageTicks: Int,
    frameIndex: Int,
    frameIndexRandom: Int,
    randomSeed: Int,
    animateStart: Int,
    animateEnd: Int,
    speed: Float,
    pingPong: Boolean,
    looping: Boolean
): Int {
    val start = animateStart
    val end = animateEnd
    if (end > start) {
        val span = (end - start).toFloat()
        val t = ageTicks * speed
        val pos: Float = when {
            pingPong && looping -> {
                val period = 2f * span
                val tri = t % period
                if (tri > span) period - tri else tri
            }
            pingPong -> min(t, span)
            looping -> t % (span + 1f)
            else -> min(t, span)
        }
        return start + pos.toInt()
    }
    if (frameIndexRandom > 0) return start + (randomSeed % frameIndexRandom)
    return frameIndex
}

/** 相对偏移按特效朝向旋转（EffectTemplate.java:265-269）：返回 (屏幕系 dx, dy)。 */
internal fun rotateEffectOffset(relX: Float, relY: Float, deg: Float): Pair<Float, Float> {
    val rad = Math.toRadians(deg.toDouble())
    val c = cos(rad).toFloat()
    val s = sin(rad).toFloat()
    return relX * c - relY * s to relX * s + relY * c
}

/**
 * 投射物队伍色通道混合（CustomUnit.java:1515-1522；ProjectileTemplate.java:218-220）：
 * 通道 = 原色*teamColorRatioSourceRatio(默认1.0) + 队伍色*ratio，clamp；ratio<=0 原色。
 * 像素级纯算法见 [blendColorArgb]。
 */
internal fun blendProjectileColor(base: Color, team: Color, ratio: Float): Color {
    if (ratio <= 0f) return base
    return argbColor(blendColorArgb(base.toArgb(), team.toArgb(), ratio))
}

/** 按 ref 查自定义特效模板（CUSTOM:xxx / 裸名；BUILTIN: 走内置）。 */
private fun effectCfg(spec: EngineUnitSpec, ref: String?): EngineEffectCfg? {
    val raw = ref?.trim() ?: return null
    val name = when {
        raw.startsWith("CUSTOM:", true) -> raw.substring(7)
        raw.startsWith("BUILTIN:", true) -> raw.substring(8)
        else -> raw
    }.trim().lowercase()
    return spec.customEffects[name]
}

// ---------- 血条 / 护盾条 / 名称 ----------

private fun DrawScope.drawUnitBars(spec: EngineUnitSpec, u: SimUnitRender, center: Offset, zoom: Float, unitKey: String) {
    val barW = max(u.radius * 2f, 14f) * zoom
    val barH = max(3f, 3f * zoom)
    val ratio = (u.hp / u.maxHp).coerceIn(0f, 1f)
    val hpColor = teamColor(u.team)
    val topLeft = Offset(center.x - barW / 2f, center.y - max(u.radius, 8f) * zoom - 8f)
    drawRect(Color.Black.copy(alpha = 0.4f), topLeft = topLeft, size = Size(barW, barH))
    drawRect(hpColor, topLeft = topLeft, size = Size(barW * ratio, barH))

    if (u.maxShield > 0f) {
        val shieldRatio = (u.shield / u.maxShield).coerceIn(0f, 1f)
        val shieldTop = Offset(topLeft.x, topLeft.y - barH - 1.5f)
        drawRect(Color.Black.copy(alpha = 0.4f), topLeft = shieldTop, size = Size(barW, barH))
        drawRect(Color(0xFF4FC3F7), topLeft = shieldTop, size = Size(barW * shieldRatio, barH))
    }

    val nc = drawContext.canvas.nativeCanvas
    val p = Paint().apply { isAntiAlias = true; textSize = 18f; color = android.graphics.Color.argb(220, 230, 235, 240) }
    val name = if (u.isPrimary) unitKey.ifBlank { spec.displayName } else "敌方靶标"
    nc.drawText(name, center.x - barW / 2f, topLeft.y - 8f, p)

    if (!u.isPrimary) {
        drawCircle(Color(0xFFF44336).copy(alpha = 0.5f), radius = max(u.radius * zoom, 10f), center, style = Stroke(width = 1.2f))
    }
}
