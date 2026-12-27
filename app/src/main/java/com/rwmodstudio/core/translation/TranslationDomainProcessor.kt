package com.rwmodstudio.core.translation

/**
 * 翻译屏蔽系统修复：文本域 / 全量域统一解析。
 *
 * 只做一件事：把「不能翻译的片段」先用占位符替换，把「可以翻译的片段」原样交给原有翻译流程；
 * 真正的词典翻译、布尔值/特殊值、精准保护都不在这里改。
 *
 * 三种区域：
 * - 普通区域：照常翻译；
 * - 文本域：普通文字不翻译，里面遇到 %{} 进入全量域；
 * - 全量域：%{} 内部，普通文字照常翻译，里面遇到 str(...) 引号进入文本域、遇到嵌套 %{} 继续全量域。
 */
internal object TranslationDomainProcessor {

    enum class Region {
        NORMAL,
        TEXT_FIELD,
        FULL
    }

    class Masked(val text: String, val placeholders: List<String>)

    private const val PH_OPEN = '\uE100'
    private const val PH_CLOSE = '\uE101'

    /**
     * 屏蔽一段值里不允许翻译的片段。
     *
     * @param initialRegion 初始区域：普通值传 NORMAL；文本域字段/自定义屏蔽词字段传 TEXT_FIELD
     * @param forcePercentVariables 是否翻译 %{} 内部；关闭时整个 %{} 原样保留
     * @param textFieldOptimize 是否启用文本域识别（关闭时 str(...) 不再单独当文本域）
     * @param protectVariables 是否保护 ${...} 变量（只保护内容，括号层级始终跳过）
     */
    fun mask(
        value: String,
        initialRegion: Region,
        forcePercentVariables: Boolean,
        textFieldOptimize: Boolean,
        protectVariables: Boolean
    ): Masked {
        if (value.isEmpty()) return Masked(value, emptyList())
        val masker = Masker(value, forcePercentVariables, textFieldOptimize, protectVariables)
        masker.parseRange(0, value.length, initialRegion)
        return Masked(masker.out.toString(), masker.placeholders)
    }

    /** 还原 [mask] 生成的占位符。 */
    fun restore(text: String, placeholders: List<String>): String {
        if (placeholders.isEmpty() || text.indexOf(PH_OPEN) < 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == PH_OPEN) {
                var j = i + 1
                while (j < text.length && text[j] in '0'..'9') j++
                if (j > i + 1 && j < text.length && text[j] == PH_CLOSE) {
                    val idx = text.substring(i + 1, j).toIntOrNull()
                    if (idx != null && idx in placeholders.indices) {
                        sb.append(placeholders[idx])
                        i = j + 1
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    /**
     * 找出值里真正的行内注释起点。
     * 引号内、str(...) 引号内、%{} / ${} 花括号内出现的 # 不算注释。
     * 找不到返回 -1。
     */
    fun findCommentStart(value: String): Int {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (isQuoteStart(value, i)) {
                val quoteEnd = findQuoteEnd(value, i, value.length)
                if (quoteEnd >= 0) {
                    i = quoteEnd + 1
                    continue
                }
            }
            if ((c == '%' || c == '$') && i + 1 < value.length && value[i + 1] == '{') {
                val close = findMatchingBrace(value, i + 1, value.length)
                if (close >= 0) {
                    i = close + 1
                    continue
                }
            }
            if (c == '#') return i
            i++
        }
        return -1
    }

    private class Masker(
        private val src: String,
        private val forcePercentVariables: Boolean,
        private val textFieldOptimize: Boolean,
        private val protectVariables: Boolean
    ) {
        val out = StringBuilder(src.length)
        val placeholders = mutableListOf<String>()

        private fun emitPlaceholder(original: String) {
            if (original.isEmpty()) return
            val idx = placeholders.size
            placeholders.add(original)
            out.append(PH_OPEN).append(idx).append(PH_CLOSE)
        }

        private fun emitLiteral(original: String, region: Region) {
            if (original.isEmpty()) return
            if (region == Region.TEXT_FIELD) emitPlaceholder(original) else out.append(original)
        }

        private fun flush(from: Int, to: Int, region: Region) {
            if (to > from) emitLiteral(src.substring(from, to), region)
        }

        fun parseRange(start: Int, end: Int, region: Region) {
            var i = start
            var literalStart = start
            while (i < end) {
                // str("..."): 引号参数进入文本域（只认 str 后面的第一个引号参数，和旧规则一致）
                if (textFieldOptimize && region != Region.TEXT_FIELD) {
                    val strMatch = matchStr(i, end)
                    if (strMatch != null) {
                        flush(literalStart, i, region)
                        // str( 及中间空白原样保护，避免被词典误翻
                        emitPlaceholder(src.substring(i, strMatch.quoteStart))
                        if (strMatch.quoteEnd < 0) {
                            // 未闭合的 str 引号：后面整段保守保留
                            emitPlaceholder(src.substring(strMatch.quoteStart, end))
                            return
                        }
                        parseRange(strMatch.quoteStart, strMatch.quoteEnd + 1, Region.TEXT_FIELD)
                        i = strMatch.quoteEnd + 1
                        literalStart = i
                        continue
                    }
                }

                val c = src[i]

                // ${...}：始终按括号层级整体吃掉，避免里面的 } 提前结束外层 %{}
                if (c == '$' && i + 1 < end && src[i + 1] == '{') {
                    val close = findMatchingBrace(src, i + 1, end)
                    if (close >= 0) {
                        flush(literalStart, i, region)
                        val token = src.substring(i, close + 1)
                        if (protectVariables) emitPlaceholder(token) else emitLiteral(token, region)
                        i = close + 1
                        literalStart = i
                        continue
                    }
                }

                // %{...}
                if (c == '%' && i + 1 < end && src[i + 1] == '{') {
                    val close = findMatchingBrace(src, i + 1, end)
                    flush(literalStart, i, region)
                    if (close < 0) {
                        // 未闭合的 %{：从这里到末尾保守保留
                        emitPlaceholder(src.substring(i, end))
                        return
                    }
                    if (!forcePercentVariables) {
                        emitPlaceholder(src.substring(i, close + 1))
                    } else {
                        out.append("%{")
                        parseRange(i + 2, close, Region.FULL)
                        out.append('}')
                    }
                    i = close + 1
                    literalStart = i
                    continue
                }

                i++
            }
            flush(literalStart, end, region)
        }

        private data class StrMatch(val quoteStart: Int, val quoteEnd: Int)

        private fun matchStr(index: Int, end: Int): StrMatch? {
            if (!src.startsWith("str", index)) return null
            if (index > 0 && isAsciiWordChar(src[index - 1])) return null
            var j = index + 3
            while (j < end && src[j].isWhitespace()) j++
            if (j >= end || src[j] != '(') return null
            j++
            while (j < end && src[j].isWhitespace()) j++
            if (j >= end || (src[j] != '"' && src[j] != '\'')) return null
            return StrMatch(j, findQuoteEnd(src, j, end))
        }
    }

    private fun isAsciiWordChar(c: Char): Boolean =
        (c.isLetterOrDigit() && c.code < 128) || c == '_'

    /** 单引号只在不是英文缩写撇号（如 don't）时当作字符串引号起点 */
    private fun isQuoteStart(src: String, index: Int): Boolean {
        val c = src[index]
        if (c == '"') return true
        if (c != '\'') return false
        return index == 0 || !isAsciiWordChar(src[index - 1])
    }

    private fun findQuoteEnd(src: String, quoteStart: Int, limit: Int): Int {
        val quote = src[quoteStart]
        var i = quoteStart + 1
        while (i < limit) {
            val c = src[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == quote) return i
            i++
        }
        return -1
    }

    /**
     * 从 src[openIndex] 的 '{' 开始找配对的 '}'。
     * 引号里有配对引号时，跳过引号内部的花括号；找不到返回 -1。
     */
    /**
     * 从 src[openIndex] 的 '{' 开始找配对的 '}'。
     * 引号里有配对引号时，跳过引号内部的花括号；找不到返回 -1。
     */
    internal fun findMatchingBrace(src: String, openIndex: Int, limit: Int): Int {
        if (openIndex >= limit || src[openIndex] != '{') return -1
        var depth = 0
        var i = openIndex
        while (i < limit) {
            val c = src[i]
            if (isQuoteStart(src, i)) {
                val quoteEnd = findQuoteEnd(src, i, limit)
                if (quoteEnd >= 0) {
                    i = quoteEnd + 1
                    continue
                }
            }
            when (c) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }
}