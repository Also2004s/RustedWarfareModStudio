package com.rwmodstudio.feature.completion

import com.rwmodstudio.core.SectionCompletionEntry
import com.rwmodstudio.core.translation.TranslationDict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 节名补全翻译：
 * - 中文视图：查翻译库，能翻译用译文，无翻译（或译文与英文相同）保持英文；
 * - 英文视图：不翻译成中文，始终使用英文节名；
 * - 匹配同时支持中文显示名和英文原名。
 */
class SectionCompletionTranslationTest {

    private fun dict(): TranslationDict = TranslationDict().apply {
        loadSectionsForTest(
            listOf(
                "core" to "核心",
                "hiddenAction" to "隐藏行动",
                "global_resource" to "全局资源",
                "ai" to "ai"
            )
        )
    }

    private val sections = listOf(
        SectionCompletionEntry("核心", "core"),
        SectionCompletionEntry("隐藏行动_", "hiddenAction_"),
        SectionCompletionEntry("全局资源_", "global_resource_"),
        SectionCompletionEntry("ai", "ai"),
        SectionCompletionEntry("leg_", "leg_")
    )

    @Test
    fun chineseViewUsesTranslationWhenAvailable() {
        val items = buildSectionCompletionItems("core", sections, true, dict())
        assertEquals(listOf("[核心]"), items.map { it.label })
        assertEquals(listOf("[核心]"), items.map { it.insertText })
        assertEquals(listOf("core"), items.map { it.secondaryName })
    }

    @Test
    fun chineseViewPreservesEnglishForUntranslatedSections() {
        val aiItems = buildSectionCompletionItems("ai", sections, true, dict())
        assertEquals(listOf("[ai]"), aiItems.map { it.label })
        assertEquals(listOf("[ai]"), aiItems.map { it.insertText })

        val legItems = buildSectionCompletionItems("leg", sections, true, dict())
        assertEquals(listOf("[leg_]"), legItems.map { it.label })
        assertEquals(listOf("[leg_]"), legItems.map { it.insertText })
    }

    @Test
    fun chineseViewTranslatesUnderscorePrefixAndKeepsSuffix() {
        val items = buildSectionCompletionItems("hidden", sections, true, dict())
        assertEquals(listOf("[隐藏行动_]"), items.map { it.label })
        assertEquals(listOf("[隐藏行动_]"), items.map { it.insertText })
    }

    @Test
    fun chineseViewTranslatesSectionWithInnerUnderscore() {
        val items = buildSectionCompletionItems("global", sections, true, dict())
        assertEquals(listOf("[全局资源_]"), items.map { it.label })
        assertEquals(listOf("[全局资源_]"), items.map { it.insertText })
    }

    @Test
    fun englishViewDoesNotTranslateToStringChinese() {
        val items = buildSectionCompletionItems("core", sections, false, dict())
        assertEquals(listOf("[core]"), items.map { it.label })
        assertEquals(listOf("[core]"), items.map { it.insertText })

        val hidden = buildSectionCompletionItems("hidden", sections, false, dict())
        assertEquals(listOf("[hiddenAction_]"), hidden.map { it.label })
        assertEquals(listOf("[hiddenAction_]"), hidden.map { it.insertText })
    }

    @Test
    fun chineseViewMatchesBothChineseDisplayAndEnglishName() {
        val byZh = buildSectionCompletionItems("核心", sections, true, dict())
        val byEn = buildSectionCompletionItems("core", sections, true, dict())
        assertEquals(listOf("[核心]"), byZh.map { it.label })
        assertEquals(listOf("[核心]"), byEn.map { it.label })
        assertTrue(byZh.first().insertText.startsWith("["))
    }
}