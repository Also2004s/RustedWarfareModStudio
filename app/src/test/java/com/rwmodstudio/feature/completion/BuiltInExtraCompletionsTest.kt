package com.rwmodstudio.feature.completion

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 内置附件补全表数据校验：复制节必须在行动、抛射体两个节分类下都可用。
 * JVM 单测运行在 android.jar stub 上，不能用 org.json 解析，这里直接做文本断言。
 */
class BuiltInExtraCompletionsTest {

    private fun loadExtraAssetsText(): String {
        val candidates = listOf(
            File(System.getProperty("user.dir"), "app/src/main/assets/data/extra_completions.json"),
            File(System.getProperty("user.dir"), "src/main/assets/data/extra_completions.json"),
            File("app/src/main/assets/data/extra_completions.json"),
            File("src/main/assets/data/extra_completions.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: throw IllegalStateException("extra_completions.json not found. user.dir=${System.getProperty("user.dir")}")
        return file.readText()
    }

    @Test
    fun copyFromSectionSupportsActionAndProjectileCategories() {
        val text = loadExtraAssetsText()
        val anchor = text.indexOf("\"@copyFromSection\"")
        assertTrue(anchor >= 0, "内置附件表应包含 @copyFromSection")
        // 从 @copyFromSection 往前找到条目起始，截取到下一个条目之前
        val start = text.lastIndexOf("{", anchor).coerceAtLeast(0)
        val end = text.indexOf("\"nameEn\"", anchor + 1).let { if (it > start) it else text.length }
        val itemText = text.substring(start, end)
        assertTrue(itemText.contains("\"行动\""), "复制节应包含行动分类：$itemText")
        assertTrue(itemText.contains("\"抛射体\""), "复制节应包含抛射体分类：$itemText")
    }
}