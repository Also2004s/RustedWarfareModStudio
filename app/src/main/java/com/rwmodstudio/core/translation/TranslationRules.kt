package com.rwmodstudio.core.translation

import com.rwmodstudio.core.SettingsManager

/**
 * 翻译禁用规则指纹。
 *
 * 文件翻译缓存只以「翻译库内容」为版本时，开关/禁用词/白名单变化不会让旧缓存失效：
 * 清理任务一旦没跑到（2 秒防抖内杀进程、引擎未就绪直接 return 等），
 * 旧规则生成的译文会被永远判定为新鲜。把本指纹拼进缓存版本即可兜底：
 * 规则一变，旧记录自动过期重译。
 */
internal object TranslationRules {

    /** 规则语义版本：白名单从“停用名单”改为“允许名单”等语义变化时递增，强制旧翻译缓存失效 */
    private const val RULES_VERSION = 6

    fun fingerprint(): String {
        val sb = StringBuilder()
        sb.append("v$RULES_VERSION|")
        sb.append(if (SettingsManager.devTranslationShieldFix) '1' else '0')
        sb.append(if (SettingsManager.devTranslationBlockTag) '1' else '0')
        sb.append(if (SettingsManager.devTranslationBlockResource) '1' else '0')
        sb.append(if (SettingsManager.devTranslationBlockMemory) '1' else '0')
        sb.append(if (SettingsManager.devTranslationBlockVariable) '1' else '0')
        val bl = TranslationEngine.getInstance().getBlocklist()
        sb.append(if (bl.enabled) '1' else '0')
        sb.append(if (bl.textFieldOptimize) '1' else '0')
        sb.append(if (bl.forcePercentVariables) '1' else '0')
        sb.append(if (bl.blockVariables) '1' else '0')
        sb.append(if (bl.blockAtTokens) '1' else '0')
        sb.append(if (bl.blockFileNames) '1' else '0')
        sb.append(if (bl.blockQuotedDictWords) '1' else '0')
        sb.append(if (bl.propertyMisplacementBlock) '1' else '0')
        // 文本域/属性词名单有 1600+ 项，不能把整份名单直接拼进指纹：
        // 指纹会写进每条文件缓存记录的 libVersion（index.json 按文件各存一份），
        // 直接拼会让索引膨胀到几十上百 MB，预热结束时 saveIndex 内存爆掉崩溃。
        // 改为对名单整体取 SHA-256 摘要，固定 64 字符，名单任何改动仍会改变指纹。
        val keyDigest = sha256Hex(
            bl.textFieldKeys.sorted().joinToString("\u0002") +
                "\u0003" +
                bl.propertyKeys.sorted().joinToString("\u0002")
        )
        sb.append('\u0003').append(keyDigest)
        val blockKeysDigest = sha256Hex(bl.keys.sorted().joinToString("\u0002"))
        sb.append('\u0004').append(blockKeysDigest)
        sb.append('\u0001').append(DisabledWords.words().sorted().joinToString("\u0002"))
        sb.append('\u0001').append(ResourceNameWhitelist.names().sorted().joinToString("\u0002"))
        return sb.toString()
    }

    private fun sha256Hex(s: String): String {
        val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v ushr 4])
            sb.append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }
}
