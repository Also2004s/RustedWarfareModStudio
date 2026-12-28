package com.rwmodstudio.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.rwmodstudio.ui.screens.applyTeamColorMode
import com.rwmodstudio.ui.screens.BuiltInEngineAssetRegistry
import com.rwmodstudio.ui.screens.blendColorArgb
import com.rwmodstudio.ui.screens.blendProjectileColor
import com.rwmodstudio.ui.screens.argbAlpha
import com.rwmodstudio.ui.screens.argbBlue
import com.rwmodstudio.ui.screens.argbGreen
import com.rwmodstudio.ui.screens.argbRed
import com.rwmodstudio.ui.screens.computeFrameRect
import com.rwmodstudio.ui.screens.effectFrameIndex
import com.rwmodstudio.ui.screens.isGroundLayer
import com.rwmodstudio.ui.screens.layerRank
import com.rwmodstudio.ui.screens.normalizeAssetRef
import com.rwmodstudio.ui.screens.previewTeamArgb
import com.rwmodstudio.ui.screens.rotateEffectOffset
import com.rwmodstudio.ui.screens.silhouetteArgb
import com.rwmodstudio.ui.screens.silhouettePixels
import com.rwmodstudio.ui.screens.teamArgbByIndex
import com.rwmodstudio.ui.screens.teamColorHueAdd
import com.rwmodstudio.ui.screens.teamColorHueShift
import com.rwmodstudio.ui.screens.teamColorPureGreen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 渲染层纯函数换算单测（不依赖 Compose 绘制 / Android Context）：
 * 帧条切分、层级排序、引用前缀归一、特效帧推进、特效偏移旋转、投射物队伍染色混合。
 * 源码依据见 VISUAL_DIGEST.md §1.2 / §1.5 / §2.5 / §2.7 / §4.1。
 */
class BuiltInEngineRenderTest {

    // ---------- 帧条切分（Parser:1350-1365；BaseUnit.java:2107-2130；CustomUnit.java:2933-2935） ----------

    @Test
    fun frameRect_singleRowSplitsWidthEvenly() {
        // 48x30，3 帧 → 帧宽 16，整高 30，横向单排
        val f0 = computeFrameRect(48, 30, 0, 3, 0, 0)
        val f2 = computeFrameRect(48, 30, 2, 3, 0, 0)
        assertEquals(0, f0.srcX); assertEquals(0, f0.srcY); assertEquals(16, f0.srcW); assertEquals(30, f0.srcH)
        assertEquals(32, f2.srcX); assertEquals(0, f2.srcY); assertEquals(16, f2.srcW)
        assertEquals(1, f0.columns)
    }

    @Test
    fun frameRect_multiColumnWrapsToNextRow() {
        // 48x60，帧高 30 < 贴图高度 → 多列：列数 = 48/16 = 3
        val f2 = computeFrameRect(48, 60, 2, 6, 16, 30)
        val f3 = computeFrameRect(48, 60, 3, 6, 16, 30)
        assertEquals(3, f2.columns)
        assertEquals(32, f2.srcX); assertEquals(0, f2.srcY)   // 帧2：col2,row0（row-major）
        assertEquals(0, f3.srcX); assertEquals(30, f3.srcY)   // 帧3：col0,row1
    }

    @Test
    fun frameRect_explicitColumnsOverrideInferred() {
        val f4 = computeFrameRect(48, 60, 4, 6, 16, 30, frameColumns = 3)
        assertEquals(3, f4.columns)
        assertEquals(16, f4.srcX); assertEquals(30, f4.srcY) // 帧4：col1,row1
    }

    @Test
    fun frameRect_clampsFrameToRange() {
        val last = computeFrameRect(48, 30, 99, 3, 16, 30)
        val first = computeFrameRect(48, 30, -1, 3, 16, 30)
        assertEquals(32, last.srcX)
        assertEquals(0, first.srcX)
    }

    @Test
    fun frameRect_defaultFrameWidthIsDividedByFrameCount() {
        // 未显式 frame_width：帧宽 = 贴图宽 / 总帧数（Parser:1350-1351）
        val rect = computeFrameRect(48, 30, 1, 3, 0, 0)
        assertEquals(16, rect.srcW)
    }

    // ---------- 层级排序（GameObjectComparator.java:15-30；digest §2.7） ----------

    @Test
    fun layerRank_mapsKnownLayersAndDefaultsUnknown() {
        assertEquals(0, layerRank("wreaks"))
        assertEquals(1, layerRank("underwater"))
        assertEquals(1, layerRank("bottom"))
        assertEquals(2, layerRank("ground"))
        assertEquals(3, layerRank("ground2"))
        assertEquals(4, layerRank("experimentals"))
        assertEquals(4, layerRank("projectiles"))
        assertEquals(5, layerRank("air"))
        assertEquals(10, layerRank("top"))
        // 大小写不敏感；未知/空回落到 ground=2
        assertEquals(2, layerRank("GROUND"))
        assertEquals(2, layerRank(null))
        assertEquals(2, layerRank("some_unknown_layer"))
    }

    // ---------- 引用前缀归一 ----------

    @Test
    fun normalizeAssetRef_stripsKnownPrefixesAndQuotes() {
        assertEquals("fire", normalizeAssetRef("CUSTOM:fire"))
        assertEquals("largeExplosion", normalizeAssetRef("BUILTIN:largeExplosion"))
        assertEquals("light_50.png", normalizeAssetRef("SHARED:light_50.png"))
        assertEquals("units/tank.png", normalizeAssetRef("\"CORE:units/tank.png\""))
        assertEquals("a/b.png", normalizeAssetRef("  ROOT:a/b.png "))
        assertEquals("x", normalizeAssetRef("SHADOW:x"))
        assertNull(normalizeAssetRef(null))
        assertNull(normalizeAssetRef(""))
        assertNull(normalizeAssetRef("   "))
    }

    // ---------- 特效帧推进（AnimationConfig.java:142-164；Effect.java:379-383） ----------

    @Test
    fun effectFrame_loopingWrapsAroundSpan() {
        // 区间 0..2，speed=1，循环不乒乓
        assertEquals(0, effectFrameIndex(0, 0, 0, 0, 0, 2, 1f, false, true))
        assertEquals(1, effectFrameIndex(1, 0, 0, 0, 0, 2, 1f, false, true))
        assertEquals(2, effectFrameIndex(2, 0, 0, 0, 0, 2, 1f, false, true))
        assertEquals(0, effectFrameIndex(3, 0, 0, 0, 0, 2, 1f, false, true))
    }

    @Test
    fun effectFrame_nonLoopingClampsAtEnd() {
        assertEquals(2, effectFrameIndex(10, 0, 0, 0, 0, 2, 1f, false, false))
    }

    @Test
    fun effectFrame_pingPongReflectsAtEnd() {
        // 乒乓：0→1→2→1→0 折返
        assertEquals(0, effectFrameIndex(0, 0, 0, 0, 0, 2, 1f, true, true))
        assertEquals(1, effectFrameIndex(1, 0, 0, 0, 0, 2, 1f, true, true))
        assertEquals(2, effectFrameIndex(2, 0, 0, 0, 0, 2, 1f, true, true))
        assertEquals(1, effectFrameIndex(3, 0, 0, 0, 0, 2, 1f, true, true))
        assertEquals(0, effectFrameIndex(4, 0, 0, 0, 0, 2, 1f, true, true))
    }

    @Test
    fun effectFrame_randomFrameUsesSeedModulo() {
        assertEquals(2, effectFrameIndex(5, 4, 5, 7, 0, 0, 1f, false, false))
        assertEquals(4, effectFrameIndex(5, 4, 0, 0, 0, 0, 1f, false, false))
    }

    // ---------- 特效偏移旋转（EffectTemplate.java:265-269） ----------

    @Test
    fun rotateEffectOffset_zeroDegKeepsVector() {
        val (x, y) = rotateEffectOffset(10f, 20f, 0f)
        assertEquals(10f, x, 1e-3f)
        assertEquals(20f, y, 1e-3f)
    }

    @Test
    fun rotateEffectOffset_ninetyDegRotatesClockwise() {
        // 0°=+X，顺时针为正；90° 后 (1,0) → (0,1)
        val (x, y) = rotateEffectOffset(1f, 0f, 90f)
        assertEquals(0f, x, 1e-3f)
        assertEquals(1f, y, 1e-3f)
        val (x2, y2) = rotateEffectOffset(1f, 0f, 180f)
        assertEquals(-1f, x2, 1e-3f)
        assertEquals(0f, y2, 1e-3f)
    }

    // ---------- 投射物队伍染色混合（CPT:180 teamColorRatio） ----------

    @Test
    fun blendProjectileColor_zeroRatioKeepsBase() {
        val base = Color(0xFF112233)
        val team = Color(0xFF4C7FFF)
        assertEquals(base, blendProjectileColor(base, team, 0f))
    }

    @Test
    fun blendProjectileColor_fullRatioAddsTeamClamped() {
        val base = Color(0xFF112233)
        val team = Color(0xFF4C7FFF)
        // 投射物语义 sourceRatio=1.0（CustomUnit.java:1516）：channel = clamp(base + team*ratio)
        val out = blendProjectileColor(base, team, 1f)
        assertEquals(blendColorArgb(base.toArgb(), team.toArgb(), 1f), out.toArgb())
    }

    @Test
    fun frameRect_returnsNestedFrameRect() {
        val rect: BuiltInEngineAssetRegistry.FrameRect = computeFrameRect(48, 30, 1, 3, 16, 30)
        assertEquals(16, rect.srcW)
    }

    // ---------- 队伍色表（PlayerTeam.java:1352,1401-1409） ----------

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun teamColorTable_matchesVanillaDefaults() {
        assertEquals(0xFF00FF00.toInt(), teamArgbByIndex(0))
        assertEquals(0xFFD02013.toInt(), teamArgbByIndex(1))
        assertEquals(0xFF0463F3.toInt(), teamArgbByIndex(2))
        assertEquals(0xFF9368C4.toInt(), teamArgbByIndex(9))
        assertEquals(0xFF5A5A5A.toInt(), teamArgbByIndex(-3))
        assertEquals(-7829368, teamArgbByIndex(-99))
        // 预览两色映射（0 友方蓝 / 1 敌方红）
        assertEquals(0xFF4C7FFF.toInt(), previewTeamArgb(0))
        assertEquals(0xFFF45555.toInt(), previewTeamArgb(1))
    }

    // ---------- pureGreen 染色（TeamColoring.java:9-36；pureGreenTeamColor.frag:18-24） ----------

    @Test
    fun pureGreen_transparentPixelBecomesTransparentBlack() {
        assertEquals(0, teamColorPureGreen(argb(0, 20, 30, 40), 0xFF00FF00.toInt()))
        assertEquals(0, teamColorPureGreen(0, 0xFF00FF00.toInt()))
    }

    @Test
    fun pureGreen_redZeroScalesTeamByGreenBrightness() {
        // r=0,g=128,b=0；red==0 分支：team 通道 * g / 255（TeamColoring.java:20-24）
        val out = teamColorPureGreen(argb(255, 0, 128, 0), argb(255, 16, 32, 48))
        assertEquals(8, argbRed(out))
        assertEquals(16, argbGreen(out))
        assertEquals(24, argbBlue(out))
        assertEquals(255, argbAlpha(out))
    }

    @Test
    fun pureGreen_grayAndMismatchedBlueKeepOriginal() {
        // 灰阶 r==g==b → 原样；红 != 蓝 → 原样
        val gray = teamColorPureGreen(argb(255, 128, 128, 128), 0xFF00FF00.toInt())
        assertEquals(argb(255, 128, 128, 128), gray)
        val mismatch = teamColorPureGreen(argb(255, 16, 32, 48), 0xFF00FF00.toInt())
        assertEquals(argb(255, 16, 32, 48), mismatch)
    }

    // ---------- hueAdd 染色（TeamColoring.java:58-67；hueAddTeamColor.frag:16-18，amount=0.15） ----------

    @Test
    fun hueAdd_addsTeamChannelAt15Percent() {
        val out = teamColorHueAdd(argb(255, 16, 32, 48), argb(255, 32, 32, 32))
        assertEquals(20, argbRed(out))
        assertEquals(36, argbGreen(out))
        assertEquals(52, argbBlue(out))
    }

    @Test
    fun hueAdd_transparentKeepsOriginal() {
        assertEquals(argb(0, 16, 32, 48), teamColorHueAdd(argb(0, 16, 32, 48), 0xFF00FF00.toInt()))
    }

    // ---------- hueShift 染色（TeamColoring.java:38-56；hueShiftTeamColor.frag:15-26） ----------

    @Test
    fun hueShift_grayKeptAndColoredShiftsTowardTeam() {
        val gray = teamColorHueShift(argb(255, 128, 128, 128), 0xFF00FF00.toInt())
        assertEquals(argb(255, 128, 128, 128), gray)
        // min=32, maxDiff=96, amount=96/255；通道 = min + team*amount
        val out = teamColorHueShift(argb(255, 32, 128, 64), argb(255, 16, 32, 48))
        assertTrue(kotlin.math.abs(argbRed(out) - 38) <= 2)
        assertTrue(kotlin.math.abs(argbGreen(out) - 44) <= 2)
        assertTrue(kotlin.math.abs(argbBlue(out) - 50) <= 2)
    }

    @Test
    fun applyTeamColorMode_disabledAndUnknownStayIdentity() {
        val src = argb(255, 40, 90, 60)
        assertEquals(src, applyTeamColorMode(src, 0xFF00FF00.toInt(), "disabled"))
        assertEquals(src, applyTeamColorMode(src, 0xFF00FF00.toInt(), "unknownMode"))
        // 大小写不敏感分派
        val green = applyTeamColorMode(argb(255, 0, 128, 0), argb(255, 16, 32, 48), "HueAdd")
        assertEquals(teamColorHueAdd(argb(255, 0, 128, 0), argb(255, 16, 32, 48)), green)
    }

    // ---------- 队伍色通道混合（CustomUnit.java:1515-1522；EffectTemplate.java:297-303） ----------

    @Test
    fun blendColorArgb_channelWiseMixWithRatio() {
        val src = argb(255, 16, 32, 48)
        val team = argb(255, 128, 64, 32)
        assertEquals(src, blendColorArgb(src, team, 0f))
        // 投射物默认 sourceRatio=1.0（ProjectileTemplate.java:220）：channel = clamp(src + team*ratio)
        val full = blendColorArgb(src, team, 1f)
        assertEquals(144, argbRed(full))
        assertEquals(96, argbGreen(full))
        assertEquals(80, argbBlue(full))
        // 凸混合（特效语义 EffectTemplate.java:297，sourceRatio=1-ratio）：通道 = src*0.5 + team*0.5
        val half = blendColorArgb(src, team, 0.5f, sourceRatio = 0.5f)
        assertEquals(72, argbRed(half))
        assertEquals(48, argbGreen(half))
        assertEquals(40, argbBlue(half))
        assertEquals(255, argbAlpha(half))
    }

    // ---------- 剪影（BaseUnit.java:451-467，关键 459 行） ----------

    @Test
    fun silhouetteArgb_keepsAlphaZeroesRgb() {
        val s = silhouetteArgb(argb(128, 255, 16, 32))
        assertEquals(128, argbAlpha(s))
        assertEquals(0, argbRed(s))
        assertEquals(0, argbGreen(s))
        assertEquals(0, argbBlue(s))
        val px = silhouettePixels(intArrayOf(argb(200, 255, 200, 100), argb(60, 10, 20, 30)))
        assertEquals(argb(200, 0, 0, 0), px[0])
        assertEquals(argb(60, 0, 0, 0), px[1])
    }

    // ---------- 遮挡可得性（当前 EngineMap 无高度/遮挡图层） ----------

    @Test
    fun isGroundLayer_classifiesByLayerRank() {
        assertTrue(isGroundLayer("wreaks"))
        assertTrue(isGroundLayer("ground"))
        assertTrue(isGroundLayer(null))
        assertTrue(!isGroundLayer("air"))
        assertTrue(!isGroundLayer("top"))
    }
}
