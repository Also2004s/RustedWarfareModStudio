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
    fun strStringOutsidePercentIsProtectedInNormalValues() {
        val engine = engineWithAssetDict()
        val doubleQuoted = engine.translateToChinese("fooBar:str(\"only credits\")")
        assertTrue(doubleQuoted.contains("str(\"only credits\")"), "普通值中 str(...) 的参数应保持原文，实际=$doubleQuoted")
        val singleQuoted = engine.translateToChinese("fooBar:str('only credits')")
        assertTrue(singleQuoted.contains("str('only credits')"), "普通值中单引号 str(...) 的参数应保持原文，实际=$singleQuoted")
        val reverse = engine.translateToEnglish("fooBar:str(\"仅\${role}可用\")")
        assertTrue(reverse.contains("str(\"仅\${role}可用\")"), "反向翻译时普通值中 str(...) 的参数应保持原文，实际=$reverse")
    }

    @Test
    fun strStringInsidePercentIsProtectedInNormalValue() {
        val engine = engineWithAssetDict()
        val output = engine.translateToChinese("fooBar:%{str(\"only credits\")}")
        assertTrue(output.contains("%{str(\"only credits\")}"), "普通值的 %{} 内 str(...) 参数应保持原文，实际=$output")
    }

    @Test
    fun strStringKeepsPercentInnerTranslatable() {
        val engine = engineWithAssetDict()
        val normal = engine.translateToChinese("fooBar:str(\"only %{credits} credits\")")
        assertTrue(normal.contains("str(\"only %{资金} credits\")"), "str(...) 内 %{} 的非文本域应继续翻译，实际=$normal")
        val textField = engine.translateToChinese("showMessageToAllPlayers:str(\"only %{credits} credits\")")
        assertTrue(textField.contains("str(\"only %{资金} credits\")"), "文本域 str(...) 内 %{} 的非文本域应继续翻译，实际=$textField")
    }

    @Test
    fun strStringRespectsForcePercentVariablesSwitchOff() {
        val engine = engineWithAssetDict()
        val bl = TranslationBlocklist()
        setBlocklist(engine, bl.copy(forcePercentVariables = false))
        try {
            val normal = engine.translateToChinese("fooBar:str(\"only %{credits} credits\")")
            assertTrue(normal.contains("str(\"only %{credits} credits\")"), "关闭跳过%{}变量后 str(...) 内 %{} 也应保持原文，实际=$normal")
            val textField = engine.translateToChinese("showMessageToAllPlayers:str(\"only %{credits} credits\")")
            assertTrue(textField.contains("str(\"only %{credits} credits\")"), "关闭跳过%{}变量后文本域 str(...) 内 %{} 也应保持原文，实际=$textField")
        } finally {
            setBlocklist(engine, TranslationBlocklist())
        }
    }

    @Test
    fun strStringOutsidePercentIsProtectedInTextField() {
        val engine = engineWithAssetDict()
        val output = engine.translateToChinese("showMessageToAllPlayers:str(\"only credits\")")
        assertTrue(output.contains("str(\"only credits\")"), "文本域 key 的 %{} 外 str(...) 参数应保持原文，实际=$output")
    }

    @Test
    fun strStringProtectedInCustomAndMultilineValues() {
        val engine = engineWithAssetDict()
        val custom = engine.translateToChinese("fooBar:custom:str(\"only credits\")")
        assertTrue(custom.contains("custom:str(\"only credits\")"), "custom: 值中的 str(...) 参数应保持原文，实际=$custom")
        val multiline = engine.translateToChinese("fooBar:\"\"\"str(\"only credits\")\"\"\"")
        assertTrue(multiline.contains("str(\"only credits\")"), "多行值中的 str(...) 参数应保持原文，实际=$multiline")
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
    fun setUnitStatsValueFieldsAreTranslatedBothWays() {
        val engine = engineWithAssetDict()
        val zh = engine.translateToChinese("setUnitStats:shootDamageMultiplier=1, shootDelayMultiplier=2")
        assertTrue(zh.contains("开火伤害乘数=1"), "shootDamageMultiplier 应正常翻译，实际=$zh")
        assertTrue(zh.contains("开火间隔乘数=2"), "shootDelayMultiplier 应正常翻译，实际=$zh")
        val back = engine.translateToEnglish("设置单位状态:开火伤害乘数=1, 开火间隔乘数=2")
        assertTrue(back.contains("shootDamageMultiplier=1"), "中文值域字段应能翻译回英文，实际=$back")
        assertTrue(back.contains("shootDelayMultiplier=2"), "中文值域字段应能翻译回英文，实际=$back")
    }

    @Test
    fun spawnValueParametersAndDrawLayerValueAreTranslated() {
        val engine = engineWithAssetDict()
        val input = "spawnUnits: crates(addResources=gold:30|stone:10, spawnChance=0.5, " +
            "alwayStartDirAtZero=true, techLevel=2), tank(xOffsetRelative=5, yOffsetRelative=3)"
        val zh = engine.translateToChinese(input)
        assertTrue(zh.contains("增加资源="), "addResources 作为产生参数应正常翻译，实际=$zh")
        assertTrue(zh.contains("产生机会="), "spawnChance 应正常翻译，实际=$zh")
        assertTrue(zh.contains("朝向总是零度="), "alwayStartDirAtZero 应正常翻译，实际=$zh")
        assertTrue(zh.contains("科技等级="), "techLevel 应正常翻译，实际=$zh")
        assertTrue(zh.contains("X轴相对偏移="), "xOffsetRelative 应正常翻译，实际=$zh")
        assertTrue(zh.contains("Y轴相对偏移="), "yOffsetRelative 应正常翻译，实际=$zh")
        val layerZh = engine.translateToChinese("drawLayer: shadow")
        assertTrue(layerZh.contains("阴影"), "shadow 作为绘制图层取值应正常翻译，实际=$layerZh")

        val back = engine.translateToEnglish(
            "产生单位: crates(增加资源=gold:30|stone:10, 产生机会=0.5, 朝向总是零度=true, 科技等级=2), " +
                "tank(X轴相对偏移=5, Y轴相对偏移=3)"
        )
        assertTrue(back.contains("addResources="), "中文值域参数应能翻译回英文，实际=$back")
        assertTrue(back.contains("spawnChance="), "产生机会应能翻译回英文，实际=$back")
        assertTrue(back.contains("alwayStartDirAtZero="), "朝向总是零度应能翻译回英文，实际=$back")
        assertTrue(back.contains("techLevel="), "科技等级应能翻译回英文，实际=$back")
        assertTrue(back.contains("xOffsetRelative="), "X轴相对偏移应能翻译回英文，实际=$back")
        assertTrue(back.contains("yOffsetRelative="), "Y轴相对偏移应能翻译回英文，实际=$back")
        val layerBack = engine.translateToEnglish("drawLayer: 阴影")
        assertTrue(layerBack.contains("shadow"), "阴影应能翻译回英文，实际=$layerBack")
    }

    @Test
    fun takeResourcesShortcutParametersAreTranslated() {
        val engine = engineWithAssetDict()
        val zh = engine.translateToChinese(
            "takeResources: ( takeResources_maxUnits=200 takeResources_discardCollected=true takeResources_keepResourcesOnTarget=true )"
        )
        assertTrue(zh.contains("提取资源目标量=200"), "takeResources_maxUnits 快捷参数应正常翻译，实际=$zh")
        assertTrue(zh.contains("提取资源删除="), "takeResources_discardCollected 快捷参数应正常翻译，实际=$zh")
        assertTrue(zh.contains("提取资源克隆="), "takeResources_keepResourcesOnTarget 快捷参数应正常翻译，实际=$zh")

        val back = engine.translateToEnglish(
            "提取资源: ( 提取资源目标量=200 提取资源删除=true 提取资源克隆=true )"
        )
        assertTrue(back.contains("takeResources_maxUnits=200"), "提取资源目标量应能翻译回英文，实际=$back")
        assertTrue(back.contains("takeResources_discardCollected="), "提取资源删除应能翻译回英文，实际=$back")
        assertTrue(back.contains("takeResources_keepResourcesOnTarget="), "提取资源克隆应能翻译回英文，实际=$back")

        }

    @Test
    fun autoTriggerCheckRateValuesWithFrameAreTranslated() {
        val engine = engineWithAssetDict()
        val en = engine.translateToEnglish("自动触发检查率: 每4帧")
        assertTrue(en.contains("every4Frames"), "每4帧 不应被属性错位屏蔽拆坏，实际=$en")
        val en8 = engine.translateToEnglish("自动触发检查率: 每8帧")
        assertTrue(en8.contains("every8Frames"), "每8帧 不应被属性错位屏蔽拆坏，实际=$en8")
        val zh = engine.translateToChinese("autoTriggerCheckRate: every4Frames")
        assertTrue(zh.contains("每4帧"), "every4Frames 应能翻译为 每4帧，实际=$zh")
        val frameKey = engine.translateToChinese("frame: 0")
        assertTrue(frameKey.contains("帧"), "帧 作为属性键时仍应正常翻译，实际=$frameKey")
    }

    @Test
    fun propertyKeysExcludeValueCodeTokens() {
        val keys = BlocklistCategories.PROPERTY_KEYS.toSet()
        val removed = listOf(
            "height", "id", "maxHp", "maxShield", "name", "speed", "tags", "x", "y", "dirOffset",
            "price", "价格",
            "@memory", "text", "image", "pos", "start", "end", "size", "class", "spawnUnit",
            "switchToTeam", "weaponSlots", "action_#_addEnergy", "displayText_es"
        )
        for (token in removed) {
            assertFalse(token in keys, "值域代码词或翻译库无词条的属性名 $token 不应留在属性词名单里")
        }
        for (token in BlocklistCategories.REMOVED_PROPERTY_KEYS) {
            assertFalse(token in keys, "已剔除的属性词 $token 不应再出现在名单里")
        }
    }

    @Test
    fun selfTagsMethodCallStillTranslatedAfterPropertyListCleanup() {
        val engine = engineWithAssetDict()
        val input = "requireConditional:if not self.tags(includes=\"危险\") and not self.tags(includes=\"喷气机\") and not self.tags(includes=\"武直\")"
        val output = engine.translateToChinese(input)
        assertEquals(3, Regex("自身有标签").findAll(output).count(), "self.tags 方法调用应正常翻成中文，实际=$output")
        assertTrue(output.contains("有标签=\"危险\""), "参数名也应正常翻译，实际=$output")
    }

    @Test
    fun propertyMisplacementBlocksValueWord() {
        val engine = engineWithAssetDict()
        setBlocklist(engine, TranslationBlocklist(propertyMisplacementBlock = true))
        try {
            val withRule = engine.translateToEnglish("someKey: 可用")
            assertTrue(withRule.contains("可用"), "开启属性错位屏蔽后属性词错位应被屏蔽不翻，实际=$withRule")
            setBlocklist(engine, TranslationBlocklist(propertyMisplacementBlock = false))
            val withoutRule = engine.translateToEnglish("someKey: 可用")
            assertTrue(withoutRule.contains("isActive"), "关闭属性错位屏蔽后应照常翻译，实际=$withoutRule")
        } finally {
            setBlocklist(engine, TranslationBlocklist())
        }
    }

    @Test
    fun propertyMisplacementDefaultOffAndDedupHits() {
        assertFalse(TranslationBlocklist().propertyMisplacementBlock, "属性错位屏蔽应默认关闭")
        val hits = BlocklistCategories.findPropertyMisplacementHits(
            listOf("可用", "energy", "其他"),
            listOf("可用", "Energy", "frame")
        )
        assertEquals(listOf("可用", "energy"), hits, "查重词命中属性错位屏蔽名单时应返回，英文不区分大小写")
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