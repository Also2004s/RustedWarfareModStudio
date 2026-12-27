package com.rwmodstudio.core.translation

import com.rwmodstudio.core.SettingsManager
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 开发者开关「翻译屏蔽系统修复」单测：
 * 按最近区域（普通区域 / 文本域 / 全量域）判断，覆盖嵌套、原开关适配与原有精准保护回归。
 */
class TranslationShieldFixTest {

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

    private fun withShieldFix(block: () -> Unit) {
        SettingsManager.devTranslationShieldFixTestOverride = true
        try {
            block()
        } finally {
            SettingsManager.devTranslationShieldFixTestOverride = null
        }
    }

    @Test
    fun strInNormalValueOnlyProtectsItsOwnArgument() {
        withShieldFix {
            val engine = engineWithAssetDict()
            val output = engine.translateToChinese("fooBar:credits %{str(\"credits\")} credits")
            assertEquals("fooBar:资金 %{str(\"credits\")} 资金", output)
        }
    }

    @Test
    fun oldSystemStillTreatsWholeValueAsTextFieldWhenSwitchOff() {
        val engine = engineWithAssetDict()
        SettingsManager.devTranslationShieldFixTestOverride = false
        try {
            val output = engine.translateToChinese("fooBar:credits %{str(\"credits\")} credits")
            assertEquals("fooBar:credits %{str(\"credits\")} credits", output)
        } finally {
            SettingsManager.devTranslationShieldFixTestOverride = null
        }
    }

    @Test
    fun nestedPercentAndStrResolveByNearestRegion() {
        withShieldFix {
            val engine = engineWithAssetDict()
            assertEquals(
                "锁定消息:%{str(\"仅\${role}可用\")}",
                engine.translateToChinese("isLockedMessage:%{str(\"仅\${role}可用\")}")
            )
            // %{} 内是文本域 str：引号内不译；str 内再嵌 %{} 又是全量域，继续翻译
            val nested = engine.translateToChinese("fooBar:%{str(\"credits %{credits} credits\")}")
            assertEquals("fooBar:%{str(\"credits %{资金} credits\")}", nested)
            // %{} 嵌套 %{}：内层仍按全量域翻译
            val doublePercent = engine.translateToChinese("fooBar:%{credits %{credits}}")
            assertEquals("fooBar:%{资金 %{资金}}", doublePercent)
        }
    }

    @Test
    fun forcePercentSwitchOffPreservesWholePercentBlockInNormalValue() {
        withShieldFix {
            val engine = engineWithAssetDict()
            setBlocklist(engine, TranslationBlocklist(forcePercentVariables = false))
            try {
                val output = engine.translateToChinese("fooBar:credits %{credits} credits")
                assertEquals("fooBar:资金 %{credits} 资金", output)
                val textField = engine.translateToChinese("showMessageToAllPlayers:credits %{credits} credits")
                assertEquals("发送消息至所有:credits %{credits} credits", textField)
            } finally {
                setBlocklist(engine, TranslationBlocklist())
            }
        }
    }

    @Test
    fun protectVariablesSwitchControlsMaskingInsideFullRegion() {
        val protected = TranslationDomainProcessor.mask(
            "%{credits \${credits}}",
            TranslationDomainProcessor.Region.NORMAL,
            forcePercentVariables = true,
            textFieldOptimize = true,
            protectVariables = true
        )
        assertTrue(protected.text.contains("\${credits}").not(), "开启 \${} 变量保护时应屏蔽变量，实际=${protected.text}")

        val unprotected = TranslationDomainProcessor.mask(
            "%{credits \${credits}}",
            TranslationDomainProcessor.Region.NORMAL,
            forcePercentVariables = true,
            textFieldOptimize = true,
            protectVariables = false
        )
        assertEquals("%{credits \${credits}}", unprotected.text)
    }

    @Test
    fun variableNameProtectionStillAppliesInNewSystem() {
        withShieldFix {
            val engine = engineWithAssetDict()
            // 默认「变量名禁用翻译」开启：${credits} 仍由原有 NameProtector 保护
            val output = engine.translateToChinese("fooBar:%{credits \${credits}}")
            assertEquals("fooBar:%{资金 \${credits}}", output)
        }
    }

    @Test
    fun textFieldOptimizeOffDisablesStrProtection() {
        withShieldFix {
            val engine = engineWithAssetDict()
            setBlocklist(engine, TranslationBlocklist(textFieldOptimize = false))
            try {
                val output = engine.translateToChinese("fooBar:str(\"credits\")")
                assertEquals("fooBar:str(\"资金\")", output)
            } finally {
                setBlocklist(engine, TranslationBlocklist())
            }
        }
    }

    @Test
    fun customBlockedKeyOnlyTranslatesPercentInnerWhenSwitchOn() {
        withShieldFix {
            val engine = engineWithAssetDict()
            val keys = TranslationBlocklist.DEFAULT_BLOCK_KEYS + "secretKey"
            setBlocklist(engine, TranslationBlocklist(keys = keys))
            val output = engine.translateToChinese("secretKey:%{credits} credits")
            assertEquals("secretKey:%{资金} credits", output)

            setBlocklist(engine, TranslationBlocklist(keys = keys, forcePercentVariables = false))
            try {
                assertEquals("secretKey:%{credits} credits", engine.translateToChinese("secretKey:%{credits} credits"))
            } finally {
                setBlocklist(engine, TranslationBlocklist())
            }
        }
    }

    @Test
    fun inlineCommentIgnoresHashInsideQuotesAndPercent() {
        withShieldFix {
            val engine = engineWithAssetDict()
            val output = engine.translateToChinese("fooBar:credits # credits")
            assertEquals("fooBar:资金# credits", output)
            val quoted = engine.translateToChinese("fooBar:str(\"a # credits\") # credits")
            assertEquals("fooBar:str(\"a # credits\")# credits", quoted)
            val percent = engine.translateToChinese("fooBar:%{credits} # credits")
            assertEquals("fooBar:%{资金}# credits", percent)
        }
    }

    @Test
    fun booleanTokenInsideFullRegionStillTranslated() {
        withShieldFix {
            val engine = engineWithAssetDict()
            val output = engine.translateToEnglish("fooBar:%{incompleteBuildings=真}")
            assertTrue(output.contains("incompleteBuildings=true"), "实际=$output")
        }
    }

    @Test
    fun customPrefixValueStillTextDomainInNewSystem() {
        withShieldFix {
            val engine = engineWithAssetDict()
            assertEquals("爆炸效果:custom:credits,energy", engine.translateToChinese("explodeEffect:custom:credits,energy"))
            assertEquals("explodeEffect:custom:credits,energy", engine.translateToEnglish("爆炸效果:custom:credits,energy"))
            val tail = engine.translateToChinese("fooBar:custom:credits,energy")
            assertEquals("fooBar:custom:credits,energy", tail)
        }
    }

    @Test
    fun exactProtectionsStillWorkInNewSystem() {
        withShieldFix {
            val engine = engineWithAssetDict()
            val output = engine.translateToChinese("fooBar:credits @someToken credits image.png credits")
            assertTrue(output.contains("资金"), "普通文字应翻译，实际=$output")
            assertTrue(output.contains("@someToken"), "@xxx 指令应精准保护，实际=$output")
            assertTrue(output.contains("image.png"), "文件名应精准保护，实际=$output")
        }
    }

    @Test
    fun percentInnerStillTranslatedNextToFileNameAndAtToken() {
        withShieldFix {
            val engine = engineWithAssetDict()
            assertEquals("fooBar:%{资金}.png", engine.translateToChinese("fooBar:%{credits}.png"))
            // 外层 prefix 仍按文件名整 token 保护，不被翻译；%{} 内部照常翻译
            assertEquals("fooBar:credits%{资金}.png", engine.translateToChinese("fooBar:credits%{credits}.png"))
            // @cmd 后的参数仍被 @xxx 精准保护，但 %{} 内部照常翻译
            assertEquals("fooBar:@cmd %{资金}", engine.translateToChinese("fooBar:@cmd %{credits}"))
            // 文本域字段同样只翻 %{} 内部
            assertEquals(
                "发送消息至所有:text %{资金}.png",
                engine.translateToChinese("showMessageToAllPlayers:text %{credits}.png")
            )
        }
    }
}