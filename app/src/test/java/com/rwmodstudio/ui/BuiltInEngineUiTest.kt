package com.rwmodstudio.ui

import com.rwmodstudio.feature.engine.BuiltInTerrain
import com.rwmodstudio.feature.engine.SimAnnouncement
import com.rwmodstudio.ui.screens.MapChoice
import com.rwmodstudio.ui.screens.announcementDisplayLines
import com.rwmodstudio.ui.screens.builtInTerrainOptions
import com.rwmodstudio.ui.screens.cameraStatusText
import com.rwmodstudio.ui.screens.cameraViewForTarget
import com.rwmodstudio.ui.screens.missionBadgeLabel
import com.rwmodstudio.ui.screens.resolveMapChoice
import com.rwmodstudio.ui.screens.terrainForLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 内置引擎 UI 纯 JVM 助手单测（不依赖 Compose 运行时 / Android Context）。
 * 覆盖：纯地形选项生成、地图标签分类、相机视图变换、相机状态文本、播报展示列表、强类型终态徽标。
 * 契约字段：SimAnnouncement / SimSnapshot.announcements / cameraX/Y/Zoom（EngineSimulator 侧新增）。
 */
class BuiltInEngineUiTest {

    // ---------- 纯地形选项（BuiltInTerrain.entries，四种纯地形与原版/项目 TMX 并存） ----------

    @Test
    fun builtInTerrainOptions_containsAllFourTerrainsInOrder() {
        val options = builtInTerrainOptions()
        assertEquals(4, options.size)
        assertEquals(BuiltInTerrain.GRASS, options[0])
        assertEquals(BuiltInTerrain.DESERT, options[1])
        assertEquals(BuiltInTerrain.RUINS, options[2])
        assertEquals(BuiltInTerrain.OCEAN, options[3])
    }

    @Test
    fun terrainForLabel_matchesByLabelAndNullOtherwise() {
        assertEquals(BuiltInTerrain.DESERT, terrainForLabel("全沙漠"))
        assertEquals(BuiltInTerrain.OCEAN, terrainForLabel("全海洋"))
        assertEquals(BuiltInTerrain.RUINS, terrainForLabel("全荒土"))
        assertNull(terrainForLabel("平地测试场"))
        assertNull(terrainForLabel(null))
        assertNull(terrainForLabel("some.tmx"))
    }

    // ---------- 地图标签分类：平地测试场 / 内置纯地形 / TMX 条目 ----------

    @Test
    fun resolveMapChoice_classifiesFlatBuiltInAndTmx() {
        assertTrue(resolveMapChoice("平地测试场") is MapChoice.FlatTestField)
        val built = resolveMapChoice("全荒土") as MapChoice.BuiltIn
        assertEquals(BuiltInTerrain.RUINS, built.terrain)
        val tmx = resolveMapChoice("项目/某地图") as MapChoice.Tmx
        assertEquals("项目/某地图", tmx.label)
        // 空标签按平地测试场兜底
        assertTrue(resolveMapChoice(null) is MapChoice.FlatTestField)
    }

    // ---------- 相机视图变换（渲染层：屏幕 = 中心 + 世界坐标 × 缩放；居中目标点即 pan = -world×zoom） ----------

    @Test
    fun cameraViewForTarget_centersOnTargetAndClampsZoom() {
        val view = cameraViewForTarget(100f, 50f, targetZoom = 2, currentZoom = 1f)
        requireNotNull(view)
        assertEquals(2f, view.targetZoom, 0.001f)
        assertEquals(-200f, view.targetPanX, 0.001f)
        assertEquals(-100f, view.targetPanY, 0.001f)
        // 目标缺失 → null，保持跟随单位
        assertNull(cameraViewForTarget(null, 50f, null, 1f))
        // 缩放越界夹紧到 [0.25, 4]
        val clamped = cameraViewForTarget(0f, 0f, targetZoom = 99, currentZoom = 1f)
        requireNotNull(clamped)
        assertEquals(4f, clamped.targetZoom, 0.001f)
        val minZoom = cameraViewForTarget(0f, 0f, targetZoom = 0, currentZoom = 1f)
        requireNotNull(minZoom)
        assertEquals(0.25f, minZoom.targetZoom, 0.001f)
    }

    @Test
    fun cameraStatusText_reportsTargetOrFollow() {
        assertEquals("相机=跟随单位", cameraStatusText(null, null, null))
        assertEquals("相机=(100.0, 50.0) 缩放=2", cameraStatusText(100f, 50f, 2))
        assertEquals("相机=(100.0, 50.0)", cameraStatusText(100f, 50f, null))
    }

    // ---------- 播报展示列表（最新在前，最多 N 条，tick 换算秒前缀；60 tick/秒） ----------

    @Test
    fun announcementDisplayLines_newestFirstAndCapped() {
        val anns = listOf(
            SimAnnouncement(0L, "开局"),
            SimAnnouncement(60L, "第一波"),
            SimAnnouncement(120L, "第二波"),
        )
        val lines = announcementDisplayLines(anns, maxCount = 2)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("[2.00s]"))
        assertTrue(lines[0].endsWith("第二波"))
        assertTrue(lines[1].endsWith("第一波"))
    }

    @Test
    fun announcementDisplayLines_emptyAndZeroCount() {
        assertEquals(emptyList(), announcementDisplayLines(emptyList(), maxCount = 5))
        assertEquals(emptyList(), announcementDisplayLines(listOf(SimAnnouncement(1L, "x")), maxCount = 0))
    }

    // ---------- 强类型任务终态 → 徽标文案（不按播报文本关键词猜测） ----------

    @Test
    fun missionBadgeLabel_mapsTerminalStatesOnly() {
        assertEquals("胜利", missionBadgeLabel("VICTORY"))
        assertEquals("失败", missionBadgeLabel("DEFEAT"))
        // 进行中 / 空值 / 未知终态 → null（不显示胜负徽标）
        assertNull(missionBadgeLabel("RUNNING"))
        assertNull(missionBadgeLabel(null))
        assertNull(missionBadgeLabel("WON"))
    }

    // ---------- 验证报告复制文本：分组顺序、相对路径、规则ID与行号 ----------

    @Test
    fun formatValidationReport_containsSummaryGroupsAndIssues() {
        val err = com.rwmodstudio.feature.engine.ValidationIssue(
            com.rwmodstudio.feature.engine.IssueSeverity.ERROR,
            "C:\\proj\\mod\\units\\a.ini", 12, "core", "引用的原版单位未找到: tank", "unit-ref-missing"
        )
        val warn = com.rwmodstudio.feature.engine.ValidationIssue(
            com.rwmodstudio.feature.engine.IssueSeverity.WARNING,
            "C:\\proj\\mod\\units\\a.ini", 20, "graphics", "图片不存在: x.png", "image-missing"
        )
        val info = com.rwmodstudio.feature.engine.ValidationIssue(
            com.rwmodstudio.feature.engine.IssueSeverity.INFO,
            "C:\\proj\\mod\\units\\b.ini", 3, "", "提示消息", "info-rule"
        )
        val unsup = com.rwmodstudio.feature.engine.ValidationIssue(
            com.rwmodstudio.feature.engine.IssueSeverity.UNSUPPORTED,
            "C:\\proj\\mod\\units\\b.ini", 4, "", "未模拟行为", "unsupported-key"
        )
        val reports = mapOf(
            "a" to com.rwmodstudio.feature.engine.ValidationReport(listOf(err, warn, info), listOf(unsup), 2, 5L)
        )
        val text = com.rwmodstudio.ui.screens.formatValidationReport(reports, "C:\\proj")
        assertTrue(text.contains("验证文件 1 个：错误 1，警告 1，提示 1，未模拟 1"))
        assertTrue(text.contains("【错误】（1）"))
        assertTrue(text.contains("[unit-ref-missing] mod\\units\\a.ini:12 [core]"))
        assertTrue(text.contains("引用的原版单位未找到: tank"))
        assertTrue(text.contains("【警告】（1）"))
        assertTrue(text.contains("【提示】（1）"))
        assertTrue(text.contains("【未模拟】（1）"))
        // 分组顺序：错误在警告前，警告在提示前，提示在未模拟前
        assertTrue(text.indexOf("【错误】") < text.indexOf("【警告】"))
        assertTrue(text.indexOf("【警告】") < text.indexOf("【提示】"))
        assertTrue(text.indexOf("【提示】") < text.indexOf("【未模拟】"))
    }
}
