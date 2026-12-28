package com.rwmodstudio.ui

import androidx.compose.ui.graphics.Color
import com.rwmodstudio.ui.screens.BuiltInEngineAssetRegistry
import com.rwmodstudio.ui.screens.blendProjectileColor
import com.rwmodstudio.ui.screens.computeFrameRect
import com.rwmodstudio.ui.screens.effectFrameIndex
import com.rwmodstudio.ui.screens.layerRank
import com.rwmodstudio.ui.screens.normalizeAssetRef
import com.rwmodstudio.ui.screens.rotateEffectOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
    fun blendProjectileColor_fullRatioIsTeamColor() {
        val base = Color(0xFF112233)
        val team = Color(0xFF4C7FFF)
        assertEquals(team, blendProjectileColor(base, team, 1f))
    }

    @Test
    fun frameRect_returnsNestedFrameRect() {
        val rect: BuiltInEngineAssetRegistry.FrameRect = computeFrameRect(48, 30, 1, 3, 16, 30)
        assertEquals(16, rect.srcW)
    }
}
