package com.rwmodstudio.core.translation

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 文本域优化 / 属性错位屏蔽 单测。
 * 直接加载 assets 里的真实翻译库，属性词用内置初始名单。
 */
class TranslationFieldShieldTest {

    private fun engineWithAssetDict(): TranslationEngine {
        val candidates = listOf(
            File(System.getProperty("user.dir"), "app/src/main/assets/data/translation.txt"),
            File(System.getProperty("user.dir"), "src/main/assets/data/translation.txt"),
            File("app/src/main/assets/data/translation.txt"),
            File("src/main/assets/data/translation.txt")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: throw IllegalStateException("translation.txt not found")
        val engine = TranslationEngine.getInstance()
        val dict = engine.getTranslationDict()
        val method = dict::class.java.getDeclaredMethod("loadFromFile", File::class.java)
        method.isAccessible = true
        method.invoke(dict, file)
        setBlocklist(engine, TranslationBlocklist())
        return engine
    }

    private fun setBlocklist(engine: TranslationEngine, blocklist: TranslationBlocklist) {
        val field = TranslationEngine::class.java.getDeclaredField("blocklist")
        field.isAccessible = true
        field.set(engine, blocklist)
    }

    @Test
    fun textFieldProtectsStrStringZhToEn() {
        val engine = engineWithAssetDict()
        val output = engine.translateToEnglish("锁定消息:%{str(\"仅\${role}可用\")}")
        assertEquals("isLockedMessage:%{str(\"仅\${role}可用\")}", output)
    }

    @Test
    fun textFieldProtectsStrStringEnToZh() {
        val engine = engineWithAssetDict()
        val output = engine.translateToChinese("isLockedMessage:%{str(\"仅\${role}可用\")}")
        assertEquals("锁定消息:%{str(\"仅\${role}可用\")}", output)
    }

    @Test
    fun textFieldBlocksOuterTextOnlyTranslatesPercentInner() {
        val engine = engineWithAssetDict()
        val input = "showMessageToAllPlayers:%{str(\"credits\")} credits"
        val output = engine.translateToChinese(input)
        assertEquals("发送消息至所有:%{str(\"credits\")} credits", output)
    }

    @Test
    fun textFieldDoesNotProtectNonStrQuotedStrings() {
        val engine = engineWithAssetDict()
        val output = engine.translateToChinese("showMessageToAllPlayers:%{select(\"credits\")}")
        assertTrue(output.contains("资金"), "非 str 的引号字符串应保持现有规则（照常翻译），实际=$output")
    }

    @Test
    fun textFieldSwitchOffReturnsToOldBehavior() {
        val engine = engineWithAssetDict()
        val bl = TranslationBlocklist()
        setBlocklist(engine, bl.copy(textFieldOptimize = false))
        try {
            val output = engine.translateToChinese("showMessageToAllPlayers:%{str(\"credits\")} credits")
            assertTrue(output.contains("资金"), "关闭文本域优化后外层应照常翻译，实际=$output")
        } finally {
            setBlocklist(engine, TranslationBlocklist())
        }
    }

    @Test
    fun propertyWordBoundaryAndColonRules() {
        val keys = listOf("可用", "energy")
        val (masked, ph) = BlocklistCategories.maskMisplacedProperties("仅}可用", keys)
        assertEquals("仅}${ph.keys.first()}", masked)
        assertEquals(setOf("可用"), ph.values.toSet())
        // 后面紧跟冒号 → 视为键位，不屏蔽
        val colon = BlocklistCategories.maskMisplacedProperties("可用: 说明", keys)
        assertEquals("可用: 说明", colon.first)
        assertTrue(colon.second.isEmpty())
        // 嵌在更长中文词里 → 不误伤
        val embedded = BlocklistCategories.maskMisplacedProperties("可用性", keys)
        assertEquals("可用性", embedded.first)
        // 英文属性词嵌在更长标识符里 → 不误伤
        val enEmbedded = BlocklistCategories.maskMisplacedProperties("myenergy", keys)
        assertEquals("myenergy", enEmbedded.first)
    }

    @Test
    fun propertyMisplacementBlocksValueWord() {
        val engine = engineWithAssetDict()
        val withRule = engine.translateToEnglish("someKey: 可用")
        assertTrue(withRule.contains("可用"), "属性词错位应被屏蔽不翻，实际=$withRule")
        val bl = TranslationBlocklist()
        setBlocklist(engine, bl.copy(propertyMisplacementBlock = false))
        try {
            val withoutRule = engine.translateToEnglish("someKey: 可用")
            assertTrue(withoutRule.contains("isActive"), "关闭属性错位屏蔽后应照常翻译，实际=$withoutRule")
        } finally {
            setBlocklist(engine, TranslationBlocklist())
        }
    }

    @Test
    fun textFieldKeyMatcherNormalization() {
        val keys = BlocklistCategories.TEXT_FIELD_KEYS
        assertTrue(BlocklistCategories.matchesTextField("displayText", keys))
        assertTrue(BlocklistCategories.matchesTextField("displayText_es", keys))
        assertTrue(BlocklistCategories.matchesTextField("action_3_text", keys))
        assertTrue(BlocklistCategories.matchesTextField("builtFrom_2_isLockedMessage_es", keys))
        assertTrue(BlocklistCategories.matchesTextField("showMessageToAllPlayers", keys))
        assertTrue(BlocklistCategories.matchesTextField("护盾上爆炸效果", keys))
        assertTrue(BlocklistCategories.matchesTextField("explodeEffectOnShield", keys))
        assertTrue(BlocklistCategories.matchesTextField("爆炸效果", keys))
        assertTrue(BlocklistCategories.matchesTextField("创建时效果", keys))
        assertFalse(BlocklistCategories.matchesTextField("name", keys))
        assertFalse(BlocklistCategories.matchesTextField("displayNameHideWhenIconShownInHUD", keys))
    }

    @Test
    fun customTextAfterCustomPrefixIsNotTranslated() {
        val engine = engineWithAssetDict()
        val zhToEn = engine.translateToEnglish("爆炸效果:custom:闪烁,爆炸波,光粒*10")
        assertTrue(zhToEn.contains("custom:闪烁,爆炸波,光粒*10"), "custom: 后面内容应原样保留，实际=$zhToEn")
        val enToZh = engine.translateToChinese("explodeEffect:custom:credits,energy")
        assertEquals("爆炸效果:custom:credits,energy", enToZh)
        val tail = engine.translateToEnglish("尾焰:custom:尾焰")
        assertTrue(tail.contains("custom:尾焰"), "custom: 后面内容应原样保留，实际=$tail")
        // 效果引用列表即使不带 custom: 前缀，整段值也不翻译
        val shieldEffect = engine.translateToEnglish("护盾上爆炸效果:攻击, 把控特效*1")
        assertTrue(shieldEffect.contains("攻击, 把控特效*1"), "效果引用列表值应原样保留，实际=$shieldEffect")
    }
}