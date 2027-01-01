package com.rwmodstudio.feature.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EngineMessageLocatorTest {

    private fun modWith(files: Map<String, String>): File {
        val root = Files.createTempDirectory("rwx-locator-test").toFile()
        for ((rel, content) in files) {
            val f = File(root, rel)
            f.parentFile?.mkdirs()
            f.writeText(content, Charsets.UTF_8)
        }
        return root
    }

    private val unitRel = "作战单位/陆军单位/远程单位/大型机甲/火炮机甲.ini"

    private val unitIni = """
        [core]
        name: 火炮机甲
        display: 火炮机甲T1
        hiddenAction_1: 50
        str2: test
        displayName: 火炮机甲显示名

        [actions]
        str2: 80
        hiddenAction_2: 10

        [logic]
        str3: 5
        str2: 999
    """.trimIndent()

    @Test
    fun errorWithBracketSectionKeyLocatesKeyLineNotSectionHeader() {
        val modDir = modWith(mapOf(unitRel to unitIni))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n[core]display: 未知值：“none” （节：core，键：display）"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertTrue(loc.file.name == "火炮机甲.ini")
        assertEquals("display: 火炮机甲T1", loc.lineText.trim())
        assertEquals(3, loc.line)
        assertTrue(loc.exact)
        assertTrue(loc.columnStart == 0 && loc.columnEnd == "display".length)
    }

    @Test
    fun missingKeyInSectionLocatesKeyInRightSection() {
        val modDir = modWith(mapOf(unitRel to unitIni))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n找不到：str2在配置文件的 [logic]"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        // logic 节的 str2 在 14 行，而不是 core / actions 里的 str2
        assertEquals(14, loc.line)
        assertEquals("str2: 999", loc.lineText.trim())
        assertTrue(loc.exact)
    }

    @Test
    fun chinesePathResolutionAndSectionNotFound() {
        val modDir = modWith(mapOf(unitRel to unitIni))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n找不到节：[actions] 在配置文件中"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("[actions]", loc.lineText.trim())
        assertEquals(8, loc.line)
    }

    @Test
    fun warningQuotedLineLocatesExactLine() {
        val ini = """
            [core]
            name: 测试
            bad line here
            display: ok
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to ini))
        val msg = "警告（$unitRel（模组：人机的玩笑））：跳过该行，格式无法识别：'bad line here'"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("bad line here", loc.lineText.trim())
        assertEquals(3, loc.line)
        assertTrue(loc.exact)
    }

    @Test
    fun duplicateKeyPrefersLastOccurrence() {
        val ini = """
            [core]
            name: a
            display: x
            display: y
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to ini))
        val msg = "警告（$unitRel（模组：人机的玩笑））：重复的键：display=y"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals(4, loc.line)
        assertEquals("display: y", loc.lineText.trim())
        assertTrue(loc.exact)
    }

    @Test
    fun metadataSuffixKeyOnlyResolvesCoreKey() {
        val modDir = modWith(mapOf(unitRel to unitIni))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n逻辑变量解析失败 （节：core，键：hiddenAction_1）"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("hiddenAction_1: 50", loc.lineText.trim())
        assertEquals(4, loc.line)
        assertTrue(loc.exact)
        assertTrue(loc.columnStart == 0 && loc.columnEnd == "hiddenAction_1".length)
    }

    @Test
    fun notFoundInsideSectionQuotedSectionFormat() {
        val modDir = modWith(mapOf(unitRel to unitIni))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n在配置文件节 “actions” 中找不到 str2"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("str2: 80", loc.lineText.trim())
        assertEquals(9, loc.line)
        assertTrue(loc.exact)
    }

    @Test
    fun mergedTemplateKeyLocatesTemplateLineInsteadOfUnitSectionHeader() {
        val templateRel = "all-units.template"
        val template = """
            [core]
            templateOnlyKey: bad
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitIni, templateRel to template))
        // 原版把模版合并进单位配置后再解析：报错里只有单位文件路径，键实际在模版里。
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n[core]templateOnlyKey：未知值：“bad” （节：core，键：templateOnlyKey）"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("all-units.template", loc.file.name)
        assertEquals(2, loc.line)
        assertEquals("templateOnlyKey: bad", loc.lineText.trim())
        assertTrue(loc.exact)
    }

    @Test
    fun templateLoadFailureWithLineNumberPrefersTemplatePath() {
        val templateRel = "sub/all-units.template"
        val template = """
            [core]
            name: t
            broken line
            display: ok
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitIni, templateRel to template))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n加载“$templateRel”失败：第 3 行格式意外"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("all-units.template", loc.file.name)
        assertEquals(3, loc.line)
        assertEquals("broken line", loc.lineText.trim())
        assertTrue(loc.exact)
    }

    @Test
    fun locateAllReturnsResultForEachMessage() {
        val templateRel = "all-units.template"
        val template = """
            [core]
            templateOnlyKey: bad
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitIni, templateRel to template))
        val messages = listOf(
            "加载单位失败：$unitRel（模组：人机的玩笑）：\n[core]templateOnlyKey：未知值：“bad” （节：core，键：templateOnlyKey）",
            "加载单位失败：$unitRel（模组：人机的玩笑）：\n[core]display: 未知值：“none” （节：core，键：display）",
        )
        val locations = EngineMessageLocator.locateAll(messages, modDir)
        assertEquals(2, locations.size)
        assertEquals("all-units.template", locations[0]?.file?.name)
        assertEquals(2, locations[0]?.line)
        assertEquals("火炮机甲.ini", locations[1]?.file?.name)
        assertEquals(3, locations[1]?.line)
    }

    @Test
    fun copyFromTxtTemplateKeyLocatesTemplateLine() {
        val unitWithCopyFrom = """
            [core]
            copyFrom:ROOT:模板/单位模板.TXT
            name: 火炮机甲
            display: 火炮机甲T1
        """.trimIndent()
        val templateRel = "模板/单位模板.TXT"
        val template = """
            [core]
            fromTxtKey: bad
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitWithCopyFrom, templateRel to template))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n[core]fromTxtKey：未知值：“bad” （节：core，键：fromTxtKey）"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("单位模板.TXT", loc.file.name)
        assertEquals(2, loc.line)
        assertEquals("fromTxtKey: bad", loc.lineText.trim())
        assertTrue(loc.exact)
    }

    @Test
    fun copyFromRelativeIniTemplateKeyLocatesBaseLine() {
        val baseRel = "作战单位/陆军单位/远程单位/大型机甲/通用底版.ini"
        val unitWithCopyFrom = """
            [core]
            copyFrom:通用底版.ini
            name: 火炮机甲
            display: 火炮机甲T1
        """.trimIndent()
        val base = """
            [core]
            name: 通用底版
            baseOnlyKey: bad
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitWithCopyFrom, baseRel to base))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n[core]baseOnlyKey：未知值：“bad” （节：core，键：baseOnlyKey）"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("通用底版.ini", loc.file.name)
        assertEquals(3, loc.line)
        assertEquals("baseOnlyKey: bad", loc.lineText.trim())
        assertTrue(loc.exact)
    }

    @Test
    fun chineseKeyCopyFromBaseLineLocates() {
        val baseRel = "作战单位/陆军单位/远程单位/大型机甲/通用底版.ini"
        val unitWithCopyFrom = """
            [核心]
            复制与:通用底版.ini
            name: 火炮机甲
            display: 火炮机甲T1
        """.trimIndent()
        val base = """
            [核心]
            name: 通用底版
            baseOnlyKey: bad
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitWithCopyFrom, baseRel to base))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n[核心]baseOnlyKey：未知值：“bad” （节：核心，键：baseOnlyKey）"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("通用底版.ini", loc.file.name)
        assertEquals(3, loc.line)
        assertEquals("baseOnlyKey: bad", loc.lineText.trim())
        assertTrue(loc.exact)
    }

    @Test
    fun chineseMultilineTripleQuoteCopyFromTargetsResolve() {
        val baseA = "模板/甲.ini"
        val baseB = "模板/乙.ini"
        val unitWithCopyFrom = buildString {
            appendLine("[核心]")
            appendLine("复制与:\"\"\"")
            appendLine("ROOT:/模板/甲.ini,")
            appendLine("ROOT:/模板/乙.ini")
            appendLine("\"\"\"")
            appendLine("name: 火炮机甲")
        }
        val baseAIni = """
            [核心]
            fromAKey: bad
        """.trimIndent()
        val baseBIni = """
            [核心]
            fromBKey: ok
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitWithCopyFrom, baseA to baseAIni, baseB to baseBIni))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n[核心]fromAKey：未知值：“bad” （节：核心，键：fromAKey）"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("甲.ini", loc.file.name)
        assertEquals(2, loc.line)
        assertTrue(loc.exact)
    }

    @Test
    fun copyFromSectionMissingTargetSectionLocatesSourceSection() {
        val ini = """
            [核心]
            name: 测试
            [hiddenAction_死亡转换]
            自动触发:真
            复制节:hiddenAction_觉醒2检测
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to ini))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n[hiddenAction_死亡转换]@copyFromSection：在目标节中找不到对应键：hiddenAction_觉醒2检测"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("hiddenAction_死亡转换", loc.lineText.trim().substringAfter("[").substringBefore("]"))
    }

    @Test
    fun copyFromTemplateLoadFailureWithoutTemplateExtensionPrefersTemplatePath() {
        val templateRel = "模板/单位模板.txt"
        val template = """
            [core]
            name: 模板
            坏行
        """.trimIndent()
        val unitWithCopyFrom = """
            [core]
            copyFrom:ROOT:模板/单位模板.txt
            name: 火炮机甲
        """.trimIndent()
        val modDir = modWith(mapOf(unitRel to unitWithCopyFrom, templateRel to template))
        val msg = "加载单位失败：$unitRel（模组：人机的玩笑）：\n加载“$templateRel”失败：$templateRel：第 3 行格式意外：'坏行' 位于 ini 文件"
        val loc = assertNotNull(EngineMessageLocator.locate(msg, modDir))
        assertEquals("单位模板.txt", loc.file.name)
        assertEquals(3, loc.line)
        assertTrue(loc.exact)
    }
}