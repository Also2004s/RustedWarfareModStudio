package com.rwmodstudio.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CodeReferenceSearchGroupingTest {

    private fun item(name: String, vararg category: String) =
        CustomCompletion(name = name, category = category.toList())

    private fun itemWithoutCategory(name: String) =
        CustomCompletion(name = name, category = emptyList())

    @Test
    fun categoryOrderFollowsBestRankedItem() {
        // 入参即搜索排序（名次从前到后）：排名第一的代码在「战斗」，其余分类按组内最佳名次先后出现
        val ranked = listOf(
            item("突击", "战斗"),
            item("生命值", "核心", "属性"),
            item("护甲", "核心"),
            item("速度", "移动")
        )
        val groups = groupSearchResults(ranked)
        assertEquals(listOf("战斗", "核心", "属性", "移动"), groups.keys.toList())
        assertEquals(listOf("生命值", "护甲"), groups.getValue("核心").map { it.name })
    }

    @Test
    fun firstGroupIsTopRankedItemCategoryNotAlphabetical() {
        // 首位代码的分类即使字母序靠后也必须排第一（自动展开的就是它）
        val ranked = listOf(
            item("首位", "移动", "战斗"),
            item("次位", "核心")
        )
        val groups = groupSearchResults(ranked)
        assertEquals("移动", groups.keys.first())
        assertEquals(listOf("移动", "战斗", "核心"), groups.keys.toList())
    }

    @Test
    fun itemsInsideGroupKeepRankedOrder() {
        val ranked = listOf(
            item("完全匹配", "核心"),
            item("前缀匹配", "核心"),
            item("子串匹配", "核心")
        )
        val groups = groupSearchResults(ranked)
        assertEquals(listOf("完全匹配", "前缀匹配", "子串匹配"), groups.getValue("核心").map { it.name })
    }

    @Test
    fun blankOrEmptyCategoryFallsIntoOther() {
        val ranked = listOf(
            itemWithoutCategory("无分类"),
            item("空白分类", " ", ""),
            item("正常", "核心")
        )
        val groups = groupSearchResults(ranked)
        assertTrue("其他" in groups.keys)
        assertEquals(listOf("无分类", "空白分类"), groups.getValue("其他").map { it.name })
        assertEquals(listOf("正常"), groups.getValue("核心").map { it.name })
    }

    @Test
    fun multiCategoryItemAppearsOnceInEachMatchedCategory() {
        val ranked = listOf(
            item("通用", "核心", "属性", "核心", " "),
            item("专属", "核心")
        )
        val groups = groupSearchResults(ranked)
        assertEquals(listOf("核心", "属性"), groups.keys.toList())
        assertEquals(listOf("通用", "专属"), groups.getValue("核心").map { it.name })
        assertEquals(listOf("通用"), groups.getValue("属性").map { it.name })
    }

    @Test
    fun onlyMatchedItemsAreGrouped() {
        // 分组只处理传入的匹配结果，不引入任何未匹配项
        val ranked = listOf(item("a", "甲"), item("b", "乙"), item("c", "甲"))
        val groups = groupSearchResults(ranked)
        val allNames = groups.values.flatten().map { it.name }
        assertEquals(setOf("a", "b", "c"), allNames.toSet())
        assertEquals(3, allNames.size)
        assertEquals(listOf("a", "c"), groups.getValue("甲").map { it.name })
    }

    @Test
    fun emptyInputReturnsEmptyGroups() {
        val groups = groupSearchResults(emptyList())
        assertTrue(groups.isEmpty())
        assertEquals(null, groups.keys.firstOrNull())
    }
}
