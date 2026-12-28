package com.rwmodstudio.feature.engine

import java.io.BufferedReader
import java.io.FileReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.math.BigInteger
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.regex.Pattern

/**
 * 逐行移植自原版逆向源码：
 * `RWX/core/src/main/java/com/corrodinggames/rts/gameFramework/utility/IniFile.java`（共 1115 行）。
 *
 * 移植原则：
 *  - 保留原方法名、控制流、判定顺序、默认值、报错文案与异常语义；每个方法/关键分支在注释中标注原文件行号。
 *  - 不依赖 RWX 其他类；GameEngine / LogicBoolean / ArgbColor / Locale / CustomUnitConfig /
 *    Resource / AnimationTag 等外部依赖，在本文件内用最小本地类型/接口/默认解析替代。
 *  - 解析与校验行为不做适配性改动；仅把对外部运行时的调用替换为本地等价物。
 *
 * 行号注释格式：`// IniFile.java:<行号>`。
 */

// ============================================================================
// 本地替代类型（对应 RWX 外部依赖，standalone 最小实现）
// ============================================================================

/** 对应原版 ConfigParseException（ConfigParseException.java:5-34）。 */
open class OriginalConfigParseException(
    message: String,
    cause: Exception? = null,
) : Exception(message, cause)

/** 对应原版 BooleanParseException（logicBooleans/BooleanParseException.java）。 */
class OriginalBooleanParseException(message: String, cause: Exception? = null) :
    OriginalConfigParseException(message, cause)

/** 对应原版 ConfigKeyValue.java:5-39（构造参数：节名, 键名）。 */
class OriginalConfigKeyValue(
    /** 节名（原版字段 key）。 */
    val section: String,
    /** 键名（原版字段 value）。 */
    val key: String,
) {
    override fun toString(): String = "[$section]$key"

    override fun equals(other: Any?): Boolean {
        if (other !is OriginalConfigKeyValue) return false
        return key == other.key && section == other.section
    }

    override fun hashCode(): Int = section.hashCode() * 31 + key.hashCode()
}

/** 对应原版 io.github.rwx.geometry.PointF。 */
class OriginalPointF {
    var x: Float = 0f
    var y: Float = 0f
}

/** 对应原版 io.github.rwx.geometry.Rect（left, top, right, bottom）。 */
class OriginalRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/** 对应原版 utility/Vector3D.java:7-24。 */
class OriginalVector3D {
    var x: Float = 0f
    var y: Float = 0f
    var z: Float = 0f
}

/** 对应原版 LanguagePart.java:6-26。 */
class OriginalLanguagePart {
    var locale: String? = null
    var text: String? = null
}

/** 对应原版 LocaleString.java:11-109。 */
class OriginalLocaleString {
    var localizedItems: Array<OriginalLanguagePart> = emptyArray()
    var text: String? = null
    var cachedText: String? = null
    var cachedReloadCount: Int = -1

    /** 对应原版 LocaleString.resolveText()（LocaleString.java:82-109）；Locale 解析退化为本地默认实现。 */
    fun resolveText(): String? {
        if (cachedReloadCount == OriginalLocale.reloadCount) return cachedText
        if (text != null) {
            cachedReloadCount = OriginalLocale.reloadCount
            cachedText = OriginalLocale.get(text!!, emptyArray())
            return cachedText
        }
        val language = OriginalLocale.getLanguage()
        for (part in localizedItems) {
            if (language == part.locale) {
                cachedReloadCount = OriginalLocale.reloadCount
                cachedText = part.text
                return cachedText
            }
        }
        for (part in localizedItems) {
            if (part.locale == null) {
                cachedReloadCount = OriginalLocale.reloadCount
                cachedText = part.text
                return cachedText
            }
        }
        cachedReloadCount = OriginalLocale.reloadCount
        cachedText = "<NO DEFAULT TEXT FOUND>"
        return cachedText
    }
}

/**
 * 对应原版 LocalizedText.java:14-219。
 * standalone 移植版不展开 `%{}` 格式段（parseParts 依赖 LogicBooleanLoader），仅保留字段与缓存壳。
 */
class OriginalLocalizedText(
    @Suppress("unused") val config: OriginalCustomUnitConfig?,
    val localeString: OriginalLocaleString,
) {
    var localizedParts: Array<OriginalLanguagePart>? = localeString.localizedItems
    var formatString: String? = localeString.text
    var cachedString: String? = null
    var errorMessage: String? = null

    init {
        // 原版构造器末尾调用 parse()（LocalizedText.java:75-87）；本地壳不做 %{} 展开。
        refreshCache()
    }

    fun refreshCache() {
        if (formatString != null) {
            cachedString = OriginalLocale.get(formatString!!, emptyArray())
            return
        }
        val language = OriginalLocale.getLanguage()
        val parts = localizedParts
        if (parts != null) {
            for (part in parts) {
                if (language == part.locale) {
                    cachedString = part.text
                    return
                }
            }
            for (part in parts) {
                if (part.locale == null) {
                    cachedString = part.text
                    return
                }
            }
        }
        cachedString = "<NO DEFAULT TEXT FOUND>"
    }
}

/** 对应原版 AnimationTag.java:13-175（仅保留 IniFile 用到的工厂与解析壳）。 */
class OriginalAnimationTag private constructor(val tagName: String) {
    override fun toString(): String = tagName

    companion object {
        private val allTags: ArrayList<OriginalAnimationTag> = ArrayList()

        /** 对应原版 AnimationTag.getOrCreate（AnimationTag.java:71-81）。 */
        @JvmStatic
        fun getOrCreate(str: String): OriginalAnimationTag {
            val lower = str.trim().lowercase(Locale.ROOT)
            for (tag in allTags) {
                if (tag.tagName == lower) return tag
            }
            val tag = OriginalAnimationTag(lower)
            allTags.add(tag)
            return tag
        }

        /** 对应原版 AnimationTag.parse(String, AnimationSet)（AnimationTag.java:38-59）。 */
        @JvmStatic
        fun parse(str: String?, def: OriginalAnimationSet?): OriginalAnimationSet? {
            if (str == null) return def
            if (str.trim().isEmpty()) return def
            val tags = ArrayList<OriginalAnimationTag>()
            for (piece in str.split(",")) {
                val trim = piece.trim()
                if (trim.isNotEmpty()) {
                    val tag = getOrCreate(trim)
                    if (!tags.contains(tag)) tags.add(tag)
                }
            }
            if (tags.isEmpty()) return def
            return OriginalAnimationSet(tags.toTypedArray())
        }
    }
}

/** 对应原版 AnimationSet.java。 */
class OriginalAnimationSet(val tags: Array<OriginalAnimationTag>)

/** 对应原版 condition/resources/Resource.java:19-...（内置资源注册表在 standalone 版为空）。 */
class OriginalResource(val name: String) {
    companion object {
        private val registry: HashMap<String, OriginalResource> = HashMap()

        /** 对应原版 Resource.getByName（Resource.java:287-...）；standalone 注册表默认空。 */
        @JvmStatic
        fun getByName(name: String): OriginalResource? = registry[name.lowercase(Locale.ROOT)]

        @JvmStatic
        fun register(resource: OriginalResource) {
            registry[resource.name.lowercase(Locale.ROOT)] = resource
        }
    }
}

/** 对应原版 CustomUnitActionHandler.java（壳类型）。 */
class OriginalUnitActionHandler

/**
 * 对应原版 CustomUnitConfig；IniFile 内部只调用其中两个方法，
 * 移植为最小接口，由后续引擎实现侧填充。
 */
interface OriginalCustomUnitConfig {
    /** 对应原版 CustomUnitConfig.addActionHandler(expression, key, raw)。 */
    fun addActionHandler(expression: String, key: String, raw: String): OriginalUnitActionHandler

    /** 对应原版 CustomUnitConfig.findCustomResourceInList(name)。 */
    fun findCustomResourceInList(name: String): OriginalResource?
}

/**
 * 对应原版 LogicBoolean.java（standalone 接口壳）。
 * ReturnType 枚举与原版 LogicBoolean.ReturnType 一一对应（LogicBoolean.java:96-106）。
 */
interface OriginalLogicBoolean {
    enum class ReturnType {
        undefined,
        voidReturn,
        bool,
        number,
        unit,
        string,
        point,
        boolArray,
        numberArray,
        unitArray,
    }

    fun getReturnType(): ReturnType
}

private class StaticLogicBoolean(private val returnType: OriginalLogicBoolean.ReturnType) :
    OriginalLogicBoolean {
    override fun getReturnType(): OriginalLogicBoolean.ReturnType = returnType
}

/** 对应原版 LogicBoolean.create / LogicBooleanLoader.parseBooleanBlock 的本地简化适配。 */
private object OriginalLogicBooleanFactory {
    private fun staticBool(): OriginalLogicBoolean =
        StaticLogicBoolean(OriginalLogicBoolean.ReturnType.bool)

    private fun staticNumber(): OriginalLogicBoolean =
        StaticLogicBoolean(OriginalLogicBoolean.ReturnType.number)

    /**
     * 对应原版 LogicBoolean.create(config, str, def)（LogicBoolean.java:317-336）。
     * standalone 简化：仅识别 true / false / 纯数字；其余表达式交给 [parseBlock] 抛出。
     */
    fun create(
        @Suppress("UNUSED_PARAMETER") config: OriginalCustomUnitConfig?,
        str: String?,
        def: OriginalLogicBoolean?,
    ): OriginalLogicBoolean? {
        if (str == null) return def
        return try {
            when (str.lowercase(Locale.ENGLISH)) {
                "true" -> staticBool()
                "false" -> staticBool()
                else -> parseBlock(config, str, false)
            }
        } catch (e: RuntimeException) {
            throw RuntimeException(
                "LogicBoolean - Error: " + (e.message ?: "null") + ", [parsing: '" + str + "']",
                e,
            )
        }
    }

    /**
     * 对应原版 LogicBooleanLoader.parseBooleanBlock(config, str, strict)。
     * standalone 简化：true/false → bool；isNumeric → number；其余抛 RuntimeException。
     */
    fun parseBlock(
        @Suppress("UNUSED_PARAMETER") config: OriginalCustomUnitConfig?,
        str: String,
        @Suppress("UNUSED_PARAMETER") strict: Boolean,
    ): OriginalLogicBoolean {
        when (str.lowercase(Locale.ENGLISH)) {
            "true" -> return staticBool()
            "false" -> return staticBool()
        }
        if (IniFileSupport.isNumeric(str)) return staticNumber()
        throw RuntimeException(
            "Cannot parse:'" + str + "' expected true, false or statement starting with 'if'",
        )
    }
}

/** 对应原版 GameEngine.logColored（仅保留日志出口，standalone 写 stderr）。 */
private object OriginalLog {
    fun logColored(message: String) {
        System.err.println(message)
    }
}

/** 对应原版 gameFramework.local.Locale（reloadCount / get / getLanguage 本地默认实现）。 */
private object OriginalLocale {
    var reloadCount: Int = 0

    fun get(text: String, args: Array<Any>): String = text

    fun getLanguage(): String? = null
}

/** 对应原版 Utility.java 中 IniFile 用到的静态工具方法。 */
private object IniFileSupport {
    /** Utility.java:1262-1264：indexOf > -1。 */
    fun containsSubstring(str: String, sub: String): Boolean = str.indexOf(sub) > -1

    /** Utility.java:1254-1259：不含子串则原样返回。 */
    fun replaceSubstring(str: String, sub: String, repl: String): String =
        if (!containsSubstring(str, sub)) str else str.replace(sub, repl)

    /** Utility.java:1314-1322：数字 / 点 / 仅首位负号。 */
    fun isNumeric(str: String): Boolean {
        for (i in str.indices) {
            val c = str[i]
            if (!Character.isDigit(c) && c != '.' && (c != '-' || i != 0)) return false
        }
        return true
    }

    /** Utility.java:654-666：超长截断并补 "..."。 */
    fun truncateWithEllipsis(str: String?, max: Int): String? {
        if (str == null) return null
        if (str.length < max) return str
        var cut = max - 3
        if (cut < 1) cut = 1
        return str.substring(0, Math.min(str.length, cut)) + "..."
    }
}

/** 对应原版 ArgbColor.kt:53-65 的字符串颜色解析（io.github.rwx.render.canvas.ArgbColor.a(String)）。 */
private object OriginalArgbColor {
    private val namedColors: Map<String, Int> = mapOf(
        "black" to -0x1000000,
        "darkgray" to -0xbbbbbc,
        "gray" to -0x777778,
        "lightgray" to -0x333334,
        "white" to -0x1,
        "red" to -0x10000,
        "green" to -0xff0100,
        "blue" to -0xffff01,
        "yellow" to -0x100,
        "cyan" to -0xff0001,
        "magenta" to -0xff01,
        "aqua" to -0xff0001,
        "fuchsia" to -0xff01,
        "darkgrey" to -0xbbbbbc,
        "grey" to -0x777778,
        "lightgrey" to -0x333334,
        "lime" to -0xff0100,
        "maroon" to -0x800000,
        "navy" to -0xffff80,
        "olive" to -0x7f8000,
        "purple" to -0x7fff80,
        "silver" to -0x3f3f40,
        "teal" to -0xff7f80,
    )

    /** ArgbColor.kt:53-65：`#RRGGBB` / `#AARRGGBB`，否则按命名色表小写查找。 */
    fun a(value: String): Int {
        if (value[0] == '#') {
            var parsed = value.substring(1).toLong(radix = 16)
            if (value.length == 7) {
                parsed = parsed or -0x1000000L
            } else if (value.length != 9) {
                throw IllegalArgumentException("Unknown color")
            }
            return parsed.toInt()
        }
        return namedColors[value.lowercase(Locale.ROOT)]
            ?: throw IllegalArgumentException("Unknown color")
    }
}

// ============================================================================
// 主类：对应原版 IniFile.java:26-1115
// ============================================================================

data class OriginalIniLineRecord(val section: String, val key: String, val value: String, val line: Int)

class OriginalIniFile {

    // ---- IniFile.java:29-35：静态正则 ----
    private val controlCharPattern: Pattern = Pattern.compile("\\p{C}") // IniFile.java:29
    private val sectionPattern: Pattern = Pattern.compile("\\s*\\[([^]]*)\\]\\s*") // IniFile.java:32
    private val keyValuePattern: Pattern = Pattern.compile("\\s*([^=:]*)(?:=|:)(.*)") // IniFile.java:35

    // ---- IniFile.java:38-59：字段 ----
    @JvmField
    var fileName: String = "ini" // IniFile.java:38
    private var strict: Boolean = false // IniFile.java:41
    @JvmField
    var path: String? = null // IniFile.java:44

    // IniFile.java:47：sections
    val sections: LinkedHashMap<String, LinkedHashMap<String, String?>> = LinkedHashMap()

    // IniFile.java:50：trackReads
    var trackReads: Boolean = true

    // IniFile.java:53：usedKeys
    val usedKeys: LinkedHashSet<String> = LinkedHashSet()

    // IniFile.java:56：duplicateKeys
    val duplicateKeys: ArrayList<OriginalConfigKeyValue> = ArrayList()

    // IniFile.java:59：errors
    val errors: ArrayList<String> = ArrayList()

    // 只读解析元数据（不改变原版 IniFile 的任何语义/读写行为）：供验证器按原版解析结果定位行号与重复键
    val sectionHeaders: ArrayList<Pair<String, Int>> = ArrayList()
    val propRecords: ArrayList<OriginalIniLineRecord> = ArrayList()
    val duplicateRecords: ArrayList<OriginalIniLineRecord> = ArrayList()
    val outsideRecords: ArrayList<OriginalIniLineRecord> = ArrayList()
    val errorRecords: ArrayList<Pair<Int, String>> = ArrayList()
    // ---- IniFile.java:132-137：构造器 IniFile(String) ----
    @Throws(IOException::class)
    constructor(fileName: String) {
        this.fileName = "ini"
        this.fileName = fileName
        this.path = fileName
        loadFile(fileName)
    }

    // ---- IniFile.java:139-143：构造器 IniFile(InputStream, String) ----
    @Throws(IOException::class)
    constructor(inputStream: InputStream, fileName: String) {
        this.fileName = "ini"
        this.fileName = fileName
        loadStream(inputStream)
    }

    // ---- IniFile.java:62-65：enableStrict ----
    fun enableStrict() {
        this.strict = true
        this.trackReads = false
    }

    // ---- IniFile.java:68-70：trackRead ----
    fun trackRead(str: String, str2: String) {
        trackReadWithSource(str, str2, "Unknown")
    }

    // ---- IniFile.java:73-77：trackReadWithSource ----
    fun trackReadWithSource(str: String, str2: String, str3: String) {
        if (this.trackReads) {
            this.usedKeys.add(str + ":" + str2)
        }
    }

    // ---- IniFile.java:80-112：checkForUnusedKeys ----
    fun checkForUnusedKeys() {
        if (!this.trackReads) {
            throw RuntimeException("Not tracking reads")
        }
        for (section in this.sections.keys) {
            if (section == null || !section.startsWith("template_")) {
                var anyRead = false
                var firstError: String? = null
                val map = this.sections[section]!!
                for (key in map.keys) {
                    if (key == null || (!key.startsWith("@define ") && !key.startsWith("@global "))) {
                        if (!this.usedKeys.contains(section + ":" + key)) {
                            if ("IGNORE" != map[key] && firstError == null) {
                                if (key != null && key.trim() == NULL_OR_MISSING) {
                                    // IniFile.java:94
                                    firstError = this.fileName + " Found line in [" + section + "] with no key name."
                                } else {
                                    // IniFile.java:96
                                    firstError = this.fileName + ": The key '[" + section + "]" + key +
                                        "' was not used. (hint: make sure it's valid and in the right section)"
                                }
                            }
                        } else {
                            anyRead = true
                        }
                    }
                }
                if (firstError != null) {
                    if (anyRead || this.sections.size == 1) {
                        throw RuntimeException(firstError)
                    }
                    // IniFile.java:108
                    throw RuntimeException(
                        this.fileName + ": No keys in section: [" + section +
                            "] were used (is this section named correctly?)",
                    )
                }
            }
        }
    }

    // ---- IniFile.java:115-130：getHash ----
    fun getHash(): Int {
        try {
            val messageDigest = MessageDigest.getInstance("MD5")
            for (section in this.sections.keys) {
                val map = this.sections[section]!!
                for (key in map.keys) {
                    messageDigest.update(
                        (section + ":" + key + ":" + map[key]).toByteArray(Charsets.UTF_8),
                    )
                }
            }
            return BigInteger(1, messageDigest.digest()).toInt()
        } catch (e: IOException) {
            throw RuntimeException(e)
        } catch (e: NoSuchAlgorithmException) {
            throw RuntimeException(e)
        }
    }

    // ---- IniFile.java:146-148：loadFile ----
    @Throws(IOException::class)
    fun loadFile(str: String) {
        parse(BufferedReader(FileReader(str)))
    }

    // ---- IniFile.java:151-153：loadStream ----
    @Throws(IOException::class)
    fun loadStream(inputStream: InputStream) {
        parse(BufferedReader(InputStreamReader(inputStream, "UTF-8")))
    }

    // ---- IniFile.java:157-276：parse（三引号多行字符串状态机）----
    @Throws(IOException::class)
    fun parse(bufferedReader: BufferedReader) {
        try {
            var lineNumber = 0
            var section: String? = null
            var inMultiline = false // var5（IniFile.java:161）
            var multilineBuffer = "" // var7（IniFile.java:163）
            var sawOpeningTripleOnLine = false // var8（IniFile.java:164）

            lineLoop@ while (true) {
                var rawLine: String = bufferedReader.readLine() ?: break
                lineNumber++
                // IniFile.java:170-172：剥离 BOM
                if (rawLine.startsWith("\uFEFF")) {
                    rawLine = rawLine.substring(1)
                }

                val trimmed = rawLine.trim()
                var wasRawValue = false // var10（IniFile.java:175）

                // IniFile.java:176：var5 || !var9.startsWith("#")
                if (!inMultiline && trimmed.startsWith("#")) {
                    // 注释行，跳过
                } else {
                    if (IniFileSupport.containsSubstring(rawLine, "\"\"\"")) {
                        var start = 0
                        // IniFile.java:179-181
                        if (!inMultiline && rawLine.trim().startsWith("\"\"\"")) {
                            sawOpeningTripleOnLine = true
                        }

                        while (true) {
                            val idx = rawLine.indexOf("\"\"\"", start)
                            if (idx == -1) {
                                multilineBuffer = multilineBuffer +
                                    rawLine.substring(start, rawLine.length)
                                if (inMultiline) {
                                    continue@lineLoop
                                }
                                if (sawOpeningTripleOnLine) {
                                    multilineBuffer = ""
                                    sawOpeningTripleOnLine = false
                                    continue@lineLoop
                                }
                                rawLine = multilineBuffer
                                multilineBuffer = ""
                                sawOpeningTripleOnLine = false
                                wasRawValue = true
                                break
                            }
                            multilineBuffer = multilineBuffer + rawLine.substring(start, idx)
                            start = idx + 3
                            inMultiline = !inMultiline
                        }
                    } else if (inMultiline) {
                        // IniFile.java:208-211
                        multilineBuffer = multilineBuffer + rawLine
                        continue@lineLoop
                    }

                    if (trimmed.isNotEmpty()) {
                        // IniFile.java:214-220：节头
                        if (IniFileSupport.containsSubstring(rawLine, "[")) {
                            val sectionMatcher = sectionPattern.matcher(rawLine)
                            if (sectionMatcher.matches()) {
                                section = sectionMatcher.group(1)!!.trim()
                                this.sectionHeaders.add(section to lineNumber)
                                continue@lineLoop
                            }
                        }

                        // IniFile.java:222：comment_ 节内不解析键值
                        if (section == null || !section.startsWith("comment_")) {
                            val kvMatcher = keyValuePattern.matcher(rawLine)
                            if (kvMatcher.matches()) {
                                if (section == null) {
                                    // IniFile.java:226-227
                                    OriginalLog.logColored(
                                        "IniFile: " + this.fileName + "  line " + lineNumber +
                                            " is not in a [section]:'" + rawLine + "'",
                                    )
                                    this.errors.add(
                                        "Line " + lineNumber + " is not in a [section]: '" + rawLine + "'",
                                    )
                                    val k0 = kvMatcher.group(1)!!.trim()
                                    var v0 = kvMatcher.group(2)!!
                                    if (!wasRawValue) v0 = v0.trim()
                                    this.outsideRecords.add(OriginalIniLineRecord("", k0, v0, lineNumber))
                                } else {
                                    val key = kvMatcher.group(1)!!.trim()
                                    var value = kvMatcher.group(2)!!
                                    if (!wasRawValue) {
                                        value = value.trim()
                                    }

                                    // IniFile.java:235-238：空键
                                    if (key == "") {
                                        val detail = this.fileName +
                                            ": Unexpected format on line " + lineNumber +
                                            ": Key cannot be empty for line '" + rawLine + "'"
                                        throw IOException(detail)
                                    }

                                    var map = this.sections[section]
                                    if (map == null) {
                                        map = LinkedHashMap()
                                        this.sections[section] = map
                                    }

                                    val rec = OriginalIniLineRecord(section, key, value, lineNumber)
                                    this.propRecords.add(rec)
                                    if (map[key] != null) {
                                        this.duplicateKeys.add(
                                            OriginalConfigKeyValue(section, key),
                                        )
                                        this.duplicateRecords.add(rec)
                                    }

                                    map[key] = value
                                }
                            } else {
                                val controlMatcher = controlCharPattern.matcher(rawLine)
                                if (controlMatcher.find()) {
                                    if (rawLine.length != 1) {
                                        // IniFile.java:255-257
                                        val replaced = rawLine.replace(Regex("\\p{C}"), "?")
                                        val detail = this.fileName +
                                            ": Unexpected format on line:" + lineNumber +
                                            ": '" + replaced + "' in ini file " +
                                            "(hint: This line might have hidden unicode)"
                                        throw IOException(detail)
                                    }
                                } else {
                                    // IniFile.java:260-261
                                    OriginalLog.logColored(
                                        this.fileName + ": Unexpected format on line:" + lineNumber +
                                            ": '" + rawLine + "' in ini file",
                                    )
                                    this.errors.add(rawLine)
                                    this.errorRecords.add(lineNumber to rawLine)
                                }
                            }
                        }
                    }
                }
            }

            // IniFile.java:269-272：文件结束时仍在多行字符串内
            if (inMultiline) {
                throw IOException(
                    this.fileName + ": End of file while in multi-line string " +
                        "(hint: You are likely missing a closing \"\"\")",
                )
            }
        } finally {
            bufferedReader.close()
        }
    }

    // ---- IniFile.java:279-285：getValueInternal（private）----
    private fun getValueInternal(
        str: String,
        str2: String,
        z: Boolean,
        str3: String,
    ): String? {
        val valueOrThrow = getValueOrThrow(str, str2, z)
        if (valueOrThrow != null) {
            trackReadWithSource(str, str2, str3)
        }
        return valueOrThrow
    }

    // ---- IniFile.java:288-294：getValue ----
    fun getValue(str: String, str2: String): String? {
        val map = this.sections[str] ?: return null
        return map[str2]
    }

    // ---- IniFile.java:297-319：getValueOrThrow（private）----
    private fun getValueOrThrow(str: String, str2: String, z: Boolean): String? {
        val map = this.sections[str]
        if (map == null) {
            if (!z) {
                throw RuntimeException("Could not find section: [" + str + "] in configuration file")
            }
            return null
        }
        val value = map[str2]
        if (value == null) {
            if (!z) {
                throw RuntimeException(
                    "Could not find: " + str2 + " in configuration file under [" + str + "]",
                )
            }
            return null
        }
        if (value == "IGNORE") {
            if (!z) {
                throw RuntimeException(
                    "Key: " + str2 + " under [" + str +
                        "], is set to IGNORE but is required and has no default",
                )
            }
            return null
        }
        return value
    }

    // ---- IniFile.java:322-329：getValueFromTwoKeys ----
    fun getValueFromTwoKeys(
        str: String,
        str2: String,
        str3: String,
        str4: String?,
    ): String? {
        val a = getString(str, str2, null)
        val b = getString(str, str3, null)
        if (a == null || b == null) {
            return a ?: b ?: str4
        }
        throw RuntimeException("[" + str + "]Cannot set " + str2 + " and " + str3 + " at the same time")
    }

    // ---- IniFile.java:332-350：getBooleanFromTwoKeys ----
    fun getBooleanFromTwoKeys(
        str: String,
        str2: String,
        str3: String,
        bool: Boolean?,
    ): Boolean? {
        val valueFromTwoKeys = getValueFromTwoKeys(str, str2, str3, null)
        if (valueFromTwoKeys == null) {
            return bool
        }
        if (valueFromTwoKeys.equals("true", ignoreCase = true)) return true
        if (valueFromTwoKeys.equals("false", ignoreCase = true)) return false
        if (valueFromTwoKeys.equals("1", ignoreCase = true)) return true
        if (valueFromTwoKeys.equals("0", ignoreCase = true)) return false
        throw RuntimeException(
            str2 + ": unexpected boolean value:'" + valueFromTwoKeys + "' in section:" + str,
        )
    }

    // ---- IniFile.java:353-371：getBoolean ----
    fun getBoolean(str: String, str2: String, bool: Boolean?): Boolean? {
        val string = getString(str, str2, null)
        if (string == null) {
            return bool
        }
        if (string.equals("true", ignoreCase = true)) return true
        if (string.equals("false", ignoreCase = true)) return false
        if (string.equals("1", ignoreCase = true)) return true
        if (string.equals("0", ignoreCase = true)) return false
        throw RuntimeException(str2 + ": unexpected boolean value:'" + string + "' in section:" + str)
    }

    // ---- IniFile.java:374-376：throwFailedToFind ----
    private fun throwFailedToFind(str: String, str2: String): Nothing {
        throw RuntimeException("Could not find " + str2 + " in configuration file in section:" + str)
    }

    // ---- IniFile.java:379-385：getBooleanStrict ----
    fun getBooleanStrict(str: String, str2: String): Boolean {
        val bool = getBoolean(str, str2, null)
        if (bool == null) {
            throwFailedToFind(str, str2)
        }
        return bool
    }

    // ---- IniFile.java:388-394：getValueStrict ----
    fun getValueStrict(str: String, str2: String): String {
        val string = getString(str, str2, null)
        if (string == null) {
            throwFailedToFind(str, str2)
        }
        return string
    }

    // ---- IniFile.java:397-406：getString ----
    fun getString(str: String, str2: String, str3: String?): String? {
        val valueInternal = getValueInternal(str, str2, true, "string")
        if (valueInternal == null) {
            return str3
        }
        if (valueInternal.contains("%{") && valueInternal.contains("}")) {
            throw RuntimeException(
                "[" + str + "]" + str2 + ": Doesn't support dynamic %{} sections",
            )
        }
        return valueInternal
    }

    // ---- IniFile.java:409-415：getStringRaw ----
    fun getStringRaw(str: String, str2: String, str3: String?): String? {
        val valueInternal = getValueInternal(str, str2, true, "string")
        if (valueInternal == null) {
            return str3
        }
        return valueInternal
    }

    // ---- IniFile.java:418-424：getStringRawStrict ----
    fun getStringRawStrict(str: String, str2: String): String {
        val stringRaw = getStringRaw(str, str2, null)
        if (stringRaw == null) {
            throwFailedToFind(str, str2)
        }
        return stringRaw
    }

    // ---- IniFile.java:435-446：getUnitReference ----
    fun getUnitReference(
        config: OriginalCustomUnitConfig,
        str: String,
        str2: String,
        str3: String?,
    ): OriginalLocalizedText? {
        val localeString = getLocaleString(str, str2, str3, true)
        if (localeString == null) {
            return null
        }
        try {
            return OriginalLocalizedText(config, localeString)
        } catch (e: RuntimeException) {
            e.printStackTrace()
            throw OriginalConfigParseException("[" + str + "]" + str2 + ": " + (e.message ?: "null"))
        }
    }

    // ---- IniFile.java:449-493：getLocaleString ----
    fun getLocaleString(
        str: String,
        str2: String,
        str3: String?,
        z: Boolean,
    ): OriginalLocaleString? {
        val string: String? = if (z) {
            getStringRaw(str, str2, null)
        } else {
            getString(str, str2, null)
        }
        val value: String? = string ?: str3
        val unescaped = unescape(value)
        val localeString = OriginalLocaleString()
        if (unescaped != null && unescaped.startsWith("i:")) {
            // IniFile.java:466-469
            localeString.text = unescaped.substring("i:".length).trim()
            localeString.text = localeString.text!!.trim()
            OriginalLocale.get(localeString.text!!, emptyArray())
            return localeString
        }
        val parts = ArrayList<OriginalLanguagePart>()
        val languagePart = OriginalLanguagePart()
        languagePart.locale = null
        languagePart.text = unescaped
        parts.add(languagePart)

        val prefix = str2 + "_"
        for (candidate in getKeysStartingWith(str, prefix)) {
            val localeTag = candidate.substring(prefix.length).lowercase(Locale.ROOT)
            val strict: String = if (z) {
                getStringRawStrict(str, candidate)
            } else {
                getValueStrict(str, candidate)
            }
            val languagePart2 = OriginalLanguagePart()
            languagePart2.locale = localeTag
            languagePart2.text = unescape(strict)
            parts.add(languagePart2)
        }
        localeString.localizedItems = parts.toTypedArray()
        localeString.resolveText()
        return localeString
    }

    // ---- IniFile.java:496-502：getLogicBoolean(config, section, key) ----
    fun getLogicBoolean(
        config: OriginalCustomUnitConfig?,
        str: String,
        str2: String,
    ): OriginalLogicBoolean? {
        return try {
            OriginalLogicBooleanFactory.create(config, getValueStrict(str, str2), null)
        } catch (e: RuntimeException) {
            throw RuntimeException("[" + str + "]" + str2 + ": " + (e.message ?: "null"), e)
        }
    }

    // ---- IniFile.java:505-511：getLogicBoolean(config, section, key, default) ----
    fun getLogicBoolean(
        config: OriginalCustomUnitConfig?,
        str: String,
        str2: String,
        logicBoolean: OriginalLogicBoolean?,
    ): OriginalLogicBoolean? {
        return try {
            OriginalLogicBooleanFactory.create(config, getString(str, str2, null), logicBoolean)
        } catch (e: RuntimeException) {
            throw RuntimeException("[" + str + "]" + str2 + ": " + (e.message ?: "null"), e)
        }
    }

    // ---- IniFile.java:514-516：getInt(config, section, key, default) ----
    fun getInt(
        config: OriginalCustomUnitConfig?,
        str: String,
        str2: String,
        logicBoolean: OriginalLogicBoolean?,
    ): OriginalLogicBoolean? {
        return getLogicBooleanWithReturnType(
            config, str, str2, logicBoolean, OriginalLogicBoolean.ReturnType.unit,
        )
    }

    // ---- IniFile.java:519-521：getLogicBooleanNumber ----
    fun getLogicBooleanNumber(
        config: OriginalCustomUnitConfig?,
        str: String,
        str2: String,
        logicBoolean: OriginalLogicBoolean?,
    ): OriginalLogicBoolean? {
        return getLogicBooleanWithReturnType(
            config, str, str2, logicBoolean, OriginalLogicBoolean.ReturnType.number,
        )
    }

    // ---- IniFile.java:524-526：getLogicBooleanWithReturnType ----
    fun getLogicBooleanWithReturnType(
        config: OriginalCustomUnitConfig?,
        str: String,
        str2: String,
        logicBoolean: OriginalLogicBoolean?,
        returnType: OriginalLogicBoolean.ReturnType,
    ): OriginalLogicBoolean? {
        return getLogicBooleanBlockWithReturnType(
            getString(str, str2, null), config, str, str2, logicBoolean, returnType,
        )
    }

    // ---- IniFile.java:560-572：getAnimationTag ----
    fun getAnimationTag(
        str: String,
        str2: String,
        animationTag: OriginalAnimationTag?,
    ): OriginalAnimationTag? {
        val string = getString(str, str2, null)
        if (string == null) {
            return animationTag
        }
        if (string.trim() == NULL_OR_MISSING) {
            return animationTag
        }
        if (string.contains(",")) {
            throw OriginalConfigParseException(
                "[" + str + "]" + str2 + ": Expected single tag, got:" + string,
            )
        }
        return OriginalAnimationTag.getOrCreate(string)
    }

    // ---- IniFile.java:575-577：getAnimationSet ----
    @Suppress("UNUSED_PARAMETER")
    fun getAnimationSet(
        config: OriginalCustomUnitConfig?,
        str: String,
        str2: String,
        animationSet: OriginalAnimationSet?,
    ): OriginalAnimationSet? {
        return OriginalAnimationTag.parse(getString(str, str2, null), animationSet)
    }

    // ---- IniFile.java:580-586：getCustomUnitAction ----
    fun getCustomUnitAction(
        config: OriginalCustomUnitConfig,
        str: String,
        str2: String,
        customUnitActionHandler: OriginalUnitActionHandler?,
    ): OriginalUnitActionHandler? {
        val string = getString(str, str2, null)
        if (string == null) {
            return customUnitActionHandler
        }
        return config.addActionHandler(string, str2, str)
    }

    // ---- IniFile.java:589-603：getAttachmentData ----
    fun getAttachmentData(
        config: OriginalCustomUnitConfig,
        str: String,
        str2: String,
        resource: OriginalResource?,
        z: Boolean,
    ): OriginalResource? {
        val string = getString(str, str2, null)
        if (string == null) {
            return resource
        }
        if (z) {
            val byName = OriginalResource.getByName(string)
            if (byName != null) {
                return byName
            }
        }
        val found = config.findCustomResourceInList(string)
        if (found == null) {
            throw OriginalBooleanParseException(
                "[" + str + "]" + str2 + ": Could not find custom resource type of:" + string,
            )
        }
        return found
    }

    // ---- IniFile.java:606-619：getColorAsInt ----
    fun getColorAsInt(str: String, str2: String, num: Int?): Int? {
        val string = getString(str, str2, null)
        if (string == null) {
            return num
        }
        if (string == NULL_OR_MISSING) {
            throw RuntimeException("[" + str + "]" + str2 + ": Unknown color: ''")
        }
        return try {
            OriginalArgbColor.a(string)
        } catch (e: IllegalArgumentException) {
            throw RuntimeException("[" + str + "]" + str2 + ": Unknown color:" + string)
        }
    }

    // ---- IniFile.java:622-629：getIntStrict ----
    fun getIntStrict(str: String, str2: String): Int {
        val valueInternal = getValueInternal(str, str2, false, "int")!!
        return try {
            valueInternal.toInt()
        } catch (e: NumberFormatException) {
            throw RuntimeException("[" + str + "]" + str2 + ": Not a static integer: " + valueInternal)
        }
    }

    // ---- IniFile.java:632-642：getShort ----
    fun getShort(str: String, str2: String, sh: Short?): Short? {
        val valueInternal = getValueInternal(str, str2, true, "short") ?: return sh
        return try {
            valueInternal.toShort()
        } catch (e: NumberFormatException) {
            throw RuntimeException("[" + str + "]" + str2 + ": Not a static integer: " + valueInternal)
        }
    }

    // ---- IniFile.java:645-655：getInt ----
    fun getInt(str: String, str2: String, num: Int?): Int? {
        val valueInternal = getValueInternal(str, str2, true, "int") ?: return num
        return try {
            valueInternal.toInt()
        } catch (e: NumberFormatException) {
            throw RuntimeException("[" + str + "]" + str2 + ": Not a static integer: " + valueInternal)
        }
    }

    // ---- IniFile.java:658-668：getFloat ----
    fun getFloat(str: String, str2: String, f: Float?): Float? {
        val valueInternal = getValueInternal(str, str2, true, "float") ?: return f
        return try {
            valueInternal.toFloat()
        } catch (e: NumberFormatException) {
            throw RuntimeException("[" + str + "]" + str2 + ": Not a static float: " + valueInternal)
        }
    }

    // ---- IniFile.java:671-691：getPointF ----
    fun getPointF(str: String, str2: String, pointF: OriginalPointF?): OriginalPointF? {
        val valueInternal = getValueInternal(str, str2, true, "point") ?: return pointF
        if (valueInternal.equals("NONE", ignoreCase = true)) {
            return null
        }
        return try {
            val parts = valueInternal.split(",")
            if (parts.size != 2) {
                throw NumberFormatException("Got:" + parts.size + " elements expected 2")
            }
            val p = OriginalPointF()
            p.x = parts[0].toFloat()
            p.y = parts[1].toFloat()
            p
        } catch (e: NumberFormatException) {
            throw RuntimeException(
                "Failed to read point:" + valueInternal + " in key:" + str2 +
                    " section:" + str + " expected format: x,y",
            )
        }
    }

    // ---- IniFile.java:694-717：getVector3D ----
    fun getVector3D(str: String, str2: String, vector3D: OriginalVector3D?): OriginalVector3D? {
        val valueInternal = getValueInternal(str, str2, true, "point3d") ?: return vector3D
        if (valueInternal.equals("NONE", ignoreCase = true)) {
            return null
        }
        return try {
            val parts = valueInternal.split(",")
            if (parts.size != 2 && parts.size != 3) {
                throw NumberFormatException("Got:" + parts.size + " elements expected 2 or 3")
            }
            val v = OriginalVector3D()
            v.x = parts[0].toFloat()
            v.y = parts[1].toFloat()
            if (parts.size > 2) {
                v.z = parts[2].toFloat()
            }
            v
        } catch (e: NumberFormatException) {
            throw RuntimeException(
                "Failed to read point:" + valueInternal + " in key:" + str2 +
                    " section:" + str + " expected format: x,y,[height]",
            )
        }
    }

    // ---- IniFile.java:720-726：getFloatStrict ----
    fun getFloatStrict(str: String, str2: String): Float {
        val time = getTime(str, str2, null)
        if (time == null) {
            throw RuntimeException("Could not find key:" + str2 + " in section:" + str)
        }
        return time
    }

    // ---- IniFile.java:729-731：getTime ----
    fun getTime(str: String, str2: String, f: Float?): Float? {
        return getFloatOrTime(str, str2, f, false)
    }

    // ---- IniFile.java:734-740：getTimeAsFrames ----
    fun getTimeAsFrames(str: String, str2: String, f: Float?): Float? {
        val floatOrTime = getFloatOrTime(str, str2, null, false)
        if (floatOrTime == null) {
            return f
        }
        return floatOrTime * 16.666666f
    }

    // ---- IniFile.java:743-753：getFloatOrTime ----
    fun getFloatOrTime(str: String, str2: String, f: Float?, z: Boolean): Float? {
        val valueInternal = getValueInternal(str, str2, true, "time") ?: return f
        return try {
            parseUnitValue(valueInternal, z, str, str2)
        } catch (e: NumberFormatException) {
            throw RuntimeException(
                "Failed to read time:" + valueInternal + " in key:" + str2 +
                    " section:" + str +
                    " expected a float with optional 's' or 'ms' postfix",
            )
        }
    }

    // ---- IniFile.java:756-758：getInvertedTime ----
    fun getInvertedTime(str: String, str2: String, f: Float?): Float? {
        return getFloatOrTime(str, str2, f, true)
    }

    // ---- IniFile.java:786-793：getFloatStrictRaw ----
    fun getFloatStrictRaw(str: String, str2: String): Float {
        val valueInternal = getValueInternal(str, str2, false, "float")!!
        return try {
            valueInternal.toFloat()
        } catch (e: NumberFormatException) {
            throw RuntimeException(
                "Failed to read float:" + valueInternal + " in key:" + str2 + " section:" + str,
            )
        }
    }

    // ---- IniFile.java:796-803：getDoubleStrictRaw ----
    fun getDoubleStrictRaw(str: String, str2: String): Double {
        val valueInternal = getValueInternal(str, str2, false, "double")!!
        return try {
            valueInternal.toDouble()
        } catch (e: NumberFormatException) {
            throw RuntimeException(
                "Failed to read float:" + valueInternal + " in key:" + str2 + " section:" + str,
            )
        }
    }

    // ---- IniFile.java:806-816：getDouble ----
    fun getDouble(str: String, str2: String, d: Double): Double {
        val valueInternal = getValueInternal(str, str2, true, "double") ?: return d
        return try {
            valueInternal.toDouble()
        } catch (e: NumberFormatException) {
            throw RuntimeException(
                "Failed to read float:" + valueInternal + " in key:" + str2 + " section:" + str,
            )
        }
    }

    // ---- IniFile.java:819-829：getLong ----
    fun getLong(str: String, str2: String, j: Long): Long {
        val valueInternal = getValueInternal(str, str2, true, "long") ?: return j
        return try {
            valueInternal.toLong()
        } catch (e: NumberFormatException) {
            throw RuntimeException(
                "[" + str + "]" + str2 + ": Failed to read long:" + valueInternal +
                    " in key:" + str2 + " section:" + str,
            )
        }
    }

    // ---- IniFile.java:832-844：setValueIfMissing ----
    fun setValueIfMissing(str: String, str2: String, str3: String?) {
        if (this.strict) {
            throw RuntimeException("locked changes")
        }
        var linkedHashMap = this.sections[str]
        if (linkedHashMap == null) {
            linkedHashMap = LinkedHashMap()
            this.sections[str] = linkedHashMap
        }
        if (linkedHashMap[str2] == null) {
            linkedHashMap[str2] = str3
        }
    }

    // ---- IniFile.java:847-857：setValue ----
    fun setValue(str: String, str2: String, str3: String?) {
        if (this.strict) {
            throw RuntimeException("locked changes")
        }
        var linkedHashMap = this.sections[str]
        if (linkedHashMap == null) {
            linkedHashMap = LinkedHashMap()
            this.sections[str] = linkedHashMap
        }
        linkedHashMap[str2] = str3
    }

    // ---- IniFile.java:860-879：merge ----
    fun merge(iniFile: OriginalIniFile) {
        if (this.strict) {
            throw RuntimeException("locked changes")
        }
        for (section in iniFile.sections.keys) {
            val otherMap = iniFile.sections[section]!!
            if (!getBoolean(section, "@copyFrom_skipThisSection", false)!!) {
                var selfMap = this.sections[section]
                if (selfMap == null) {
                    selfMap = LinkedHashMap()
                    this.sections[section] = selfMap
                }
                for (key in otherMap.keys) {
                    if (selfMap[key] == null) {
                        selfMap[key] = otherMap[key]
                    }
                }
            }
        }
    }

    // ---- IniFile.java:882-896：getRect ----
    fun getRect(str: String, str2: String, rect: OriginalRect?): OriginalRect? {
        val string = getString(str, str2, null) ?: return rect
        val parts = string.split(",")
        if (parts.size != 4) {
            throw RuntimeException(
                "[" + str + "]" + str2 + ": getRect: expected 4 ints, not:" + parts.size,
            )
        }
        return try {
            OriginalRect(
                parts[0].trim().toInt(),
                parts[1].trim().toInt(),
                parts[2].trim().toInt(),
                parts[3].trim().toInt(),
            )
        } catch (e: NumberFormatException) {
            throw RuntimeException("[" + str + "]" + str2 + ": getRect expected ints got: " + string)
        }
    }

    // ---- IniFile.java:899-905：getEnum ----
    fun <T : Enum<T>> getEnum(
        str: String,
        str2: String,
        r8: T?,
        cls: Class<T>,
    ): T? {
        return try {
            parseEnum(getString(str, str2, null), r8, cls)
        } catch (e: OriginalConfigParseException) {
            throw RuntimeException("[" + str + "]" + str2 + ": " + (e.message ?: "null"), e)
        }
    }

    // ---- IniFile.java:936-944：getSectionsWithKey ----
    fun getSectionsWithKey(str: String): ArrayList<String> {
        val fastArrayList = ArrayList<String>()
        for (section in this.sections.keys) {
            if (this.sections[section]!![str] != null) {
                fastArrayList.add(section)
            }
        }
        return fastArrayList
    }

    // ---- IniFile.java:947-965：getSectionsWithKeyStartingWith ----
    fun getSectionsWithKeyStartingWith(str: String): ArrayList<String> {
        val fastArrayList = ArrayList<String>()
        for (section in this.sections.keys) {
            val map = this.sections[section]!!
            for (key in map.keys) {
                if (key.startsWith(str) && "IGNORE" != map[key]) {
                    fastArrayList.add(section)
                    break
                }
            }
        }
        return fastArrayList
    }

    // ---- IniFile.java:968-970：getSectionsMap ----
    fun getSectionsMap(): LinkedHashMap<String, LinkedHashMap<String, String?>> = this.sections

    // ---- IniFile.java:973-984：getKeysStartingWith ----
    fun getKeysStartingWith(str: String, str2: String): ArrayList<String> {
        val fastArrayList = ArrayList<String>()
        val map = this.sections[str]
        if (map != null) {
            for (key in map.keys) {
                if (key.startsWith(str2) && "IGNORE" != map[key]) {
                    fastArrayList.add(key)
                }
            }
        }
        return fastArrayList
    }

    // ---- IniFile.java:987-998：getKeysStartingWithTwoPrefixes ----
    fun getKeysStartingWithTwoPrefixes(str: String, str2: String, str3: String): ArrayList<String> {
        val fastArrayList = ArrayList<String>()
        val map = this.sections[str]
        if (map != null) {
            for (key in map.keys) {
                if (key.startsWith(str2) || key.startsWith(str3)) {
                    fastArrayList.add(key)
                }
            }
        }
        return fastArrayList
    }

    // ---- IniFile.java:1001-1013：hasKeyStartingWith ----
    fun hasKeyStartingWith(str: String, str2: String): Boolean {
        val map = this.sections[str]
        if (map != null) {
            for (key in map.keys) {
                if (key.startsWith(str2)) {
                    return true
                }
            }
            return false
        }
        return false
    }

    // ---- IniFile.java:1016-1024：getSectionsStartingWith ----
    fun getSectionsStartingWith(str: String): ArrayList<String> {
        val fastArrayList = ArrayList<String>()
        for (section in this.sections.keys) {
            if (section.startsWith(str) && isSectionNotEmpty(section)) {
                fastArrayList.add(section)
            }
        }
        return fastArrayList
    }

    // ---- IniFile.java:1027-1037：getSectionsStartingWithOr ----
    fun getSectionsStartingWithOr(str: String, str2: String): ArrayList<String> {
        val fastArrayList = ArrayList<String>()
        for (section in this.sections.keys) {
            if (section.startsWith(str) || section.startsWith(str2)) {
                if (isSectionNotEmpty(section)) {
                    fastArrayList.add(section)
                }
            }
        }
        return fastArrayList
    }

    // ---- IniFile.java:1040-1045：hasSection ----
    fun hasSection(str: String): Boolean = this.sections[str] != null

    // ---- IniFile.java:1048-1059：isSectionNotEmpty ----
    fun isSectionNotEmpty(str: String): Boolean {
        val map = this.sections[str] ?: return false
        for (key in map.keys) {
            if (key != null && !key.startsWith("@")) {
                return true
            }
        }
        return false
    }

    // ---- IniFile.java:1062-1067：hasKey ----
    fun hasKey(str: String, str2: String): Boolean = getValueOrThrow(str, str2, true) != null

    // ==========================================================================
    // 静态方法（对应原版 public static / private static，集中在 companion object）
    // ==========================================================================

    companion object {
        /** 对应原版 VariableScope.nullOrMissingString = ""。 */
        private const val NULL_OR_MISSING: String = ""

        // ---- IniFile.java:427-432：unescape（static）----
        @JvmStatic
        fun unescape(str: String?): String? {
            if (str == null) {
                return null
            }
            return IniFileSupport.replaceSubstring(str, "\\n", "\n")
        }

        // ---- IniFile.java:529-531：getLogicBooleanBlock（static）----
        @JvmStatic
        fun getLogicBooleanBlock(
            str: String?,
            config: OriginalCustomUnitConfig?,
            str2: String,
            str3: String,
            logicBoolean: OriginalLogicBoolean?,
        ): OriginalLogicBoolean? {
            return getLogicBooleanBlockWithReturnType(
                str, config, str2, str3, logicBoolean, OriginalLogicBoolean.ReturnType.unit,
            )
        }

        // ---- IniFile.java:534-557：getLogicBooleanBlockWithReturnType（static）----
        @JvmStatic
        fun getLogicBooleanBlockWithReturnType(
            str: String?,
            config: OriginalCustomUnitConfig?,
            str2: String,
            str3: String,
            logicBoolean: OriginalLogicBoolean?,
            returnType: OriginalLogicBoolean.ReturnType,
        ): OriginalLogicBoolean? {
            if (str == null) {
                return logicBoolean
            }
            return try {
                if (returnType == OriginalLogicBoolean.ReturnType.number &&
                    IniFileSupport.isNumeric(str)
                ) {
                    return StaticLogicBoolean(OriginalLogicBoolean.ReturnType.number)
                }
                var s = str
                if (s.lowercase(Locale.ROOT).startsWith("unitref ")) {
                    s = s.substring("unitref ".length).trim()
                }
                val booleanBlock = OriginalLogicBooleanFactory.parseBlock(config, s, false)
                if (booleanBlock == null) {
                    return null
                }
                val returnType2 = booleanBlock.getReturnType()
                if (returnType2 != returnType) {
                    throw RuntimeException(
                        "[" + str2 + "]" + str3 + ": Type mismatch. Expected type:" +
                            returnType + " got:" + returnType2,
                    )
                }
                booleanBlock
            } catch (e: RuntimeException) {
                throw RuntimeException("[" + str2 + "]" + str3 + ": " + (e.message ?: "null"), e)
            }
        }

        // ---- IniFile.java:761-783：parseUnitValue（static）----
        @JvmStatic
        fun parseUnitValue(str: String, z: Boolean, str2: String, str3: String): Float {
            var s = str
            var factor = 1.0f
            var endsWithS = false
            if (s.endsWith("s")) {
                s = s.substring(0, s.length - 1)
                factor = 60.0f
                endsWithS = true
            }
            return try {
                val f2 = s.toFloat() * factor
                if (z) {
                    if (endsWithS) {
                        1.0f / f2
                    } else {
                        f2
                    }
                } else {
                    f2
                }
            } catch (e: NumberFormatException) {
                throw RuntimeException(
                    "[" + str2 + "]" + str3 + ": Failed to read time:" + s +
                        " expected a float with optional 's' postfix",
                )
            }
        }

        // ---- IniFile.java:908-920：parseEnum（static）----
        @JvmStatic
        fun <T : Enum<T>> parseEnum(str: String?, r4: T?, cls: Class<T>): T? {
            if (str == null) {
                return r4
            }
            val trim = str.trim()
            for (constant in cls.enumConstants!!) {
                if (constant.name.equals(trim, ignoreCase = true)) {
                    return constant
                }
            }
            throw createEnumParseException(trim, cls)
        }

        // ---- IniFile.java:923-933：createEnumParseException（private static）----
        private fun <T : Enum<T>> createEnumParseException(str: String, cls: Class<T>): OriginalConfigParseException {
            var names = NULL_OR_MISSING
            for (constant in cls.enumConstants!!) {
                if (names != NULL_OR_MISSING) {
                    names += ","
                }
                names += constant.name
            }
            throw OriginalConfigParseException(
                "Unknown value: " + str + " (Expected: " +
                    IniFileSupport.truncateWithEllipsis(names, 100) + ")",
            )
        }

        // ---- IniFile.java:1070-1078：parseBoolean（static）----
        @JvmStatic
        fun parseBoolean(str: String, str2: String, str3: String): Boolean {
            if (str3.equals("true", ignoreCase = true)) return true
            if (str3.equals("false", ignoreCase = true)) return false
            throw RuntimeException("[" + str + "]" + str2 + ": Unexpected boolean value:'" + str3 + "'")
        }

        // ---- IniFile.java:1081-1087：parseFloat（static）----
        @JvmStatic
        fun parseFloat(str: String, str2: String, str3: String): Float {
            return try {
                str3.toFloat()
            } catch (e: NumberFormatException) {
                throw RuntimeException("[" + str + "]" + str2 + ": Failed to read float:" + str3)
            }
        }

        // ---- IniFile.java:1090-1096：parseInt（static）----
        @JvmStatic
        fun parseInt(str: String, str2: String, str3: String): Int {
            return try {
                str3.toInt()
            } catch (e: NumberFormatException) {
                throw RuntimeException("[" + str + "]" + str2 + ": Failed to read int:" + str3)
            }
        }

        // ---- IniFile.java:1099-1114：parseAnimationTag（static）----
        @JvmStatic
        fun parseAnimationTag(str: String, str2: String, str3: String): OriginalAnimationTag {
            val trim = str3.trim()
            if (trim.contains(",")) {
                throw OriginalConfigParseException(
                    "[" + str + "]" + str2 + ": Unexpected single tag, got:'" + trim + "'",
                )
            }
            if (trim.contains("\"")) {
                throw OriginalConfigParseException(
                    "[" + str + "]" + str2 + ": tag cannot contain quote, got:'" + trim + "'",
                )
            }
            if (trim.contains("'")) {
                throw OriginalConfigParseException(
                    "[" + str + "]" + str2 + ": tag cannot contain quote, got:'" + trim + "'",
                )
            }
            if (trim.contains(" ")) {
                throw OriginalConfigParseException(
                    "[" + str + "]" + str2 + ": tag cannot contain space, got:'" + trim + "'",
                )
            }
            return OriginalAnimationTag.getOrCreate(trim)
        }
    }
}
