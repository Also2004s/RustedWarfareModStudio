package com.rwmodstudio.feature.completion

import android.content.Context
import android.util.Log
import com.rwmodstudio.core.KeyTemplate
import com.rwmodstudio.core.KeyTemplateIndex
import com.rwmodstudio.core.ProjectTagScanner
import com.rwmodstudio.core.SectionCompletionEntry
import com.rwmodstudio.core.SettingsManager
import com.rwmodstudio.core.SortCustomizationManager
import com.rwmodstudio.core.translation.CodeReferenceRepository
import com.rwmodstudio.core.translation.CompletionShared
import com.rwmodstudio.core.translation.SectionRequiredProperties
import com.rwmodstudio.core.translation.TranslationDict
import com.rwmodstudio.feature.completion.value.ProjectSoundCache
import com.rwmodstudio.feature.completion.value.ValueCompletionAggregator
import com.rwmodstudio.feature.completion.value.booleanLogicValueItems
import com.rwmodstudio.feature.completion.value.isKnownParamFunctionContext
import com.rwmodstudio.feature.completion.value.isInsideParentheses

/**
 * 补全统一匹配级别：
 * - 2 = 前缀命中（最优先）
 * - 1 = 子串包含命中（仅当 query 长度 ≥2 时启用，避免单字符输入时列表变脏）
 * - 0 = 不匹配
 * 空前缀视为全量匹配（返回 2）。用于把「仅前缀匹配」升级为「前缀优先 + 子串包含兜底」。
 */
internal fun completionMatchLevel(query: String, candidate: String): Int {
    if (query.isEmpty()) return 2
    return when {
        candidate.startsWith(query, ignoreCase = true) -> 2
        query.length >= 2 && candidate.contains(query, ignoreCase = true) -> 1
        else -> 0
    }
}

/**
 * 输入词首个非空白字符是否为英文字母。用于「双语匹配」的语言判定：
 * - 首个是英文字母 → 按英文名（nameEn）匹配，等价于关闭翻译引擎时的匹配；
 * - 其余（中文 / 数字 / 下划线 / 符号）→ 按中文名（label / name）匹配，即原有行为。
 */
internal fun startsWithEnglishLetter(s: String): Boolean {
    val c = s.firstOrNull { !it.isWhitespace() } ?: return false
    return c in 'a'..'z' || c in 'A'..'Z'
}

/**
 * 模板键的插入文本：
 * - 插入文本里含模板原文（英文表，如 `builtFrom_{NUM}_name:`）→ 就地换成实例化后的键名；
 * - 不含模板原文（中文表，如「修正除此标签:」）→ 退回「实例化键名 + 冒号」。
 *
 * 为什么中文表也必须落英文实例化键：中文名里**没有序号位**（「修正除此标签」里没有 X 的位置），
 * 把中文名插进文件等于把带占位符的原文写进去，保存反译后仍然是 `mutatorX_ifUnitWithoutTags`
 * 这类含占位符的键——等于没生效。所以模板键一律以英文实例化形态落盘，中文只用于列表显示。
 */
internal fun templateInsertText(baseInsertText: String, templateSource: String, keyName: String): String =
    if (baseInsertText.contains(templateSource)) {
        baseInsertText.replace(templateSource, keyName)
    } else {
        "$keyName:"
    }

/**
 * 构建节名补全项：
 * - 英文视图（translateToChinese=false）直接显示/插入英文节名，不翻译成中文；
 * - 中文视图（translateToChinese=true）查翻译库，有译文用译文，无译文（或译文与原英文相同）保持英文；
 * - 匹配同时接受实际显示名和英文原名，排序沿用配置顺序 + 前缀优先。
 */
internal fun buildSectionCompletionItems(
    prefix: String,
    sections: List<SectionCompletionEntry>,
    translateToChinese: Boolean,
    translationDict: TranslationDict
): List<CompletionProvider.CompletionItem> {
    data class Candidate(val display: String, val english: String, val level: Int)

    return sections.mapNotNull { entry ->
        val english = entry.en.trim().ifBlank { entry.zh.trim() }
        if (english.isEmpty()) return@mapNotNull null
        val display = if (translateToChinese) translationDict.translateSectionName(english) else english
        val level = maxOf(completionMatchLevel(prefix, display), completionMatchLevel(prefix, english))
        if (level <= 0) null else Candidate(display, english, level)
    }.sortedWith(compareByDescending<Candidate> { it.level }).map { candidate ->
        CompletionProvider.CompletionItem(
            label = "[${candidate.display}]",
            type = CompletionProvider.CompletionType.SECTION,
            detail = "",
            secondaryName = candidate.english,
            insertText = "[${candidate.display}]",
            category = listOf("节")
        )
    }
}

/**
 * 英文节名 → 中文分类（core→核心 等）。供节名映射（mapSectionName）与跨节引用 `${core.X}` 归一化使用。
 * 节名是 INI 语法固定词汇，非运行时翻译，故此处保留中英映射。
 */
internal val sectionEnToZh = mapOf(
    "core" to "核心",
    "graphics" to "图像",
    "ai" to "AI",
    "attack" to "攻击",
    "movement" to "运动",
    "action" to "行动",
    "hiddenaction" to "隐藏行动",
    "effect" to "效果",
    "animation" to "动画",
    "attachment" to "附属",
    "canbuild" to "可建造",
    "decal" to "贴花",
    "resource" to "资源",
    "global_resource" to "全局资源",
    "turret" to "炮塔",
    "projectile" to "抛射体",
    "leg" to "腿",
    "arm" to "腿",
    "placementrule" to "放置规则"
)

/** [sectionEnToZh] 的中文值集合（去重）。 */
private val knownZhSections = sectionEnToZh.values.toSet()

/** 预计算小写中文节名集合，避免每次补全都重建 */
private val lowerZhSections = knownZhSections.map { it.lowercase() }.toSet()

/**
 * 节名映射表：英文节名 / 中文节名 到 统一中文分类。
 * 支持 core / core_1 / global_resource_xxx / 全局资源 / 全局资源_xxx 等形式。
 *
 * 提为文件级 internal：供补全之外的必备代码检查（[RequiredCodeChecker]）复用同一套归一化口径。
 */
internal fun mapSectionName(name: String): String {
    val trimmed = name.trim()
    val normalized = trimmed.lowercase()
    val normalizedNoSpace = normalized.replace(" ", "")

    // 1) 精确匹配已知中文分类（不区分大小写 / 忽略空格）
    if (normalized in lowerZhSections || normalizedNoSpace in lowerZhSections) {
        return knownZhSections.first { it.lowercase() == normalized || it.lowercase() == normalizedNoSpace }
    }

    // 2) 去掉下划线后缀后再匹配，如 global_resource_xxx -> 全局资源，核心_1 -> 核心
    val underscoreStripped = normalized.substringBefore('_')
    if (underscoreStripped in lowerZhSections) {
        return knownZhSections.first { it.lowercase() == underscoreStripped }
    }
    // 英文下划线后缀：core_1 -> 核心
    sectionEnToZh[underscoreStripped]?.let { return it }

    // 3) 包含已知中文分类，如 全局资源_xxx -> 全局资源
    for (zh in knownZhSections) {
        val low = zh.lowercase()
        if (normalized.contains(low) || normalizedNoSpace.contains(low)) return zh
    }

    // 4) 英文完整匹配或包含，如 global_resource_xxx -> 全局资源
    sectionEnToZh[normalized]?.let { return it }
    for ((en, zh) in sectionEnToZh) {
        val low = en.lowercase()
        if (normalized.contains(low) || normalizedNoSpace.contains(low)) return zh
    }
    return trimmed
}

class CompletionProvider(
    private val context: Context,
    private val translationDict: TranslationDict,
    private val valueSectionProperties: Map<String, List<CodeReferenceRepository.PropertyInfo>> = emptyMap(),
    private val customCompletions: List<CompletionItem> = emptyList(),
    private val nativeCompletions: List<CompletionItem> = emptyList(),
    private val showDetail: Boolean = true,
    /** 补全项是否在说明位显示英文名（副名）。默认关闭，说明位只显示中文说明 */
    private val showEnglishName: Boolean = false,
    private val valueCompletionEnabled: Boolean = false,
    private val valueCompletionOptions: ValueCompletionAggregator.ValueCompletionOptions = ValueCompletionAggregator.ValueCompletionOptions(),
    private val nonValueCompletionLimited: Boolean = true
) {

    companion object {
        internal val AUTO_COMPLETE_TRIGGER_CHARS = setOf('.', '(', '{', '[', '=', '+', ':', '*', '/', '-', '%', '<', '>', ',', ')', ']')
        /** 节补全去重：向前/向后扫描节边界时的最大行数上限，避免大文件全量遍历。 */
        private const val MAX_SECTION_SCAN_LINES = 512
    }

    /**
     * 文件级符号缓存（由 EditorScreen 在后台维护）。
     * 非 null 时值补全直接读取，避免每次按键全文扫描。
     */
    var fileSymbols: ProjectTagScanner.ProjectTagInfo? = null

    /** 继承链符号（仅父文件/模板，供 @copyFromSection 等只查继承链的补全使用）；由 EditorScreen 后台维护。 */
    var chainSymbols: ProjectTagScanner.ProjectTagInfo? = null

    /** 当前编辑文件绝对路径（由 EditorScreen 维护）。用于图片/音效补全的「同目录裸名、跨目录 ROOT:」判定。 */
    var currentFilePath: String = ""
    /** 当前编辑文件所属项目根（由 EditorScreen 设置，与图片/音效缓存刷新路径保持一致） */
    var currentProjectRoot: String = ""

    /**
     * 手动「代码提示」一次性请求：光标在节内空内容行点击灯泡时，
     * 只列出该节必备、且当前尚未出现的属性。由 EditorScreen 在触发补全前设置，消费即清。
     */
    data class SectionHintRequest(
        /** EditorScreen 解析出的当前节名（为空时由 [getCompletions] 现场兜底定位）。 */
        val sectionName: String?,
        /** 继承链（模板/复制与/@copyFromSection）中同名节已出现的键（已归一化小写）。 */
        val extraExistingKeys: Set<String>
    )

    @Volatile
    var pendingSectionHint: SectionHintRequest? = null

    /**
     * 供 EditorScreen 手动节内提示使用：解析光标所在节名。
     * 优先用调用方解析结果，为空时用光标前文本现场兜底定位。
     */
    fun resolveCurrentSection(textBeforeCursor: String, injected: String?): String? =
        injected?.takeIf { it.isNotBlank() } ?: fallbackSectionName(textBeforeCursor)

    /**
     * 从继承链合并行（[com.rwmodstudio.core.InheritanceResolver.resolve] 的 mergedLines 内容）中，
     * 取出与 [sectionName] 同名节里已出现的键集合（归一化小写）。
     * 节名经 [mapSectionName] 归一比对；其余逻辑见 [collectSectionKeysFromMergedLines]。
     */
    fun collectSectionKeysFromMerged(lines: List<String>, sectionName: String): Set<String> =
        collectSectionKeysFromMergedLines(lines, sectionName) { mapSectionName(it) }

    private val valueAggregator by lazy {
        ValueCompletionAggregator(context, valueSectionProperties, valueCompletionOptions, translationDict)
    }

    data class CompletionItem(
        val label: String,
        val type: CompletionType,
        val detail: String = "",
        val insertText: String = "",
        val category: List<String> = emptyList(),
        /**
         * 值补全专用：只替换 `:` 后已经输入的字符数。
         * 其他类型保持 0，由调用方使用默认 prefixLength。
         */
        val valuePrefixLength: Int = 0,
        /**
         * 是否来自用户自定义补全表。用于排序时把用户表项置顶。
         */
        val isUserCompletion: Boolean = false,
        /**
         * 原始名称（CustomCompletion.name），可能是中文或英文。
         * 用于翻译库兜底去重，不参与自动补全匹配。
         */
        val name: String = "",
        /**
         * 原始英文 key（CustomCompletion.nameEn），仅用于翻译库兜底去重，不参与自动补全匹配。
         */
        val nameEn: String = "",
        /**
         * 副名（另一语言的名称，通常为英文名）。是否拼进 [detail] 由「英文名显示」开关决定；
         * 关闭（默认）时说明位只显示 [detail]，不再显示副名。
         */
        val secondaryName: String = "",
        /**
         * 值补全专用：该条目产生的原始值类型（如 unit/float/bool/any）。
         * 供补全查看器按「补全值类型」归类展示；非值补全或未知类型保持空串。
         */
        val valueType: String = "",
        /**
         * 是否为「调用方」（补全后还能继续调用其他代码：单位标记可继续 `.成员`、
         * 带参函数参数内可嵌套表达式）。无参取值 getter（自身弹药/自身血量）为「被调用方」。
         * 供补全查看器的 DemoPanel 只展示调用方；非值补全或默认保留（true）。
         */
        val isCallable: Boolean = true,
        /**
         * 序号/参数模板键的原文（如 `builtFrom_{NUM}_name` / `arm#_[time]`）。
         * 空串 = 普通项。非空时 [insertText] 已按用户当次输入实例化（占位符填了就用填入值，
         * 没填就原地留空位），配合 [cursorOffset] 让光标停在空位上。
         */
        val keyTemplate: String = "",
        /**
         * 模板键留空位时的光标偏移（相对插入文本中键名起点）。-1 = 不定位（光标落插入末尾）。
         */
        val cursorOffset: Int = -1,
        /**
         * 自定义补全表的格式分类（属性/空值属性/values/特定值）。
         * 值上下文过滤按它区分「值形态」（values/特定值）与「键形态」（属性/空值属性），
         * 不能只看 [category]——后者是补全分类（节名），会把「产生单位」这类 values 别名
         * 混进真实节属性里（如「增加资源」既是 action 属性又是产生单位参数）。
         * 非自定义补全来源保持空串。
         */
        val formatCategory: String = ""
    )

    enum class CompletionType { SECTION, KEY, VALUE, TEMPLATE }

    private fun List<CompletionItem>.withDetail(): List<CompletionItem> {
        return map { item ->
            val detail = when {
                !showDetail -> ""
                // 英文名（副名）开关开启时拼在说明之前，与「副名 · 说明」的原有展示一致
                showEnglishName && item.secondaryName.isNotBlank() ->
                    if (item.detail.isBlank()) item.secondaryName else "${item.secondaryName} · ${item.detail}"
                else -> item.detail
            }
            item.copy(detail = detail)
        }
    }

    // 用户表覆盖原生表，且用户表优先显示。
    // 屏蔽名单（弃用/非键/非法键名）在这里统一剔除：mergedCustom 是补全候选的唯一入口，
    // 前缀匹配、节内空行补全、模板键索引都从它派生，故只需在此过滤一次。
    private val mergedCustom by lazy {
        val customLabels = customCompletions.map { it.label }.toSet()
        (customCompletions.map { it.copy(isUserCompletion = true) } +
                nativeCompletions.filter { it.label !in customLabels })
            .filterNot { CompletionBlocklist.isBlocked(it.name, it.nameEn, it.label) }
    }

    // 翻译库 key 合并去重，启动后字典不变，只算一次。
    // 同样剔除屏蔽名单：否则这些条目会被「翻译库兜底」重新补回候选列表。
    private val allDictKeys by lazy {
        (translationDict.getAllEnglishKeys() + translationDict.getAllChineseKeys())
            .filterNot { CompletionBlocklist.isBlocked(it) }
            .toSet()
    }

    /**
     * 序号/参数模板键索引（`builtFrom_{NUM}_name` / `canBuild_#_pos` / `text_{LANG}` / `arm#_[time]`）。
     * 从补全表键名里筛出模板键并预编译分段，匹配/渲染都是纯内存计算。
     */
    private val keyTemplateIndex by lazy {
        KeyTemplateIndex(mergedCustom.flatMap { listOf(it.name, it.nameEn, it.label) })
    }

    /** 模板原文 → 补全项（保留 category / detail / 格式分类算好的 insertText，供实例化时复用） */
    private val templateItemBySource by lazy {
        val map = HashMap<String, CompletionItem>()
        mergedCustom.forEach { item ->
            listOf(item.name, item.nameEn, item.label).forEach { k ->
                if (k.isNotBlank() && KeyTemplate.isTemplateKey(k)) map.putIfAbsent(k, item)
            }
        }
        map
    }

    /**
     * 把模板项按填入内容实例化：
     * 占位符有值 → 原样替换；没值 → 原地留空位（`builtFrom_{NUM}_name` → `builtFrom__name:`），
     * 并给出光标偏移（决策：光标直接停在序号空位，敲数字即成完整键）。
     *
     * @param keepTemplateLabel 用户尚未填入任何内容时，列表 label 保持模板原文（老板选的 B 方案）
     */
    private fun instantiateTemplateItem(
        base: CompletionItem,
        template: KeyTemplateIndex.Template,
        fills: List<String>,
        keepTemplateLabel: Boolean
    ): CompletionItem {
        val rendered = keyTemplateIndex.render(template, fills)
        val name = rendered.key
        if (name.isBlank()) return base
        val insert = templateInsertText(base.insertText, template.source, name)
        val label = if (keepTemplateLabel) base.label else name
        return base.copy(
            label = label,
            insertText = insert,
            keyTemplate = template.source,
            cursorOffset = rendered.caretOffset ?: -1
        )
    }

    /** 按用户输入前缀生成模板键候选（未填占位符的项留空位 + 定位光标）。 */
    private fun buildTemplateCompletions(
        wordPrefix: String,
        enabledCategories: Set<String>?
    ): List<CompletionItem> {
        if (wordPrefix.isEmpty() || keyTemplateIndex.isEmpty) return emptyList()
        val out = ArrayList<CompletionItem>()
        val seen = HashSet<String>()
        // ① 英文前缀（builtFrom_1_ / mutator1_ / arm1_ …）：能带出用户已经输入的序号
        for (hit in keyTemplateIndex.matchPrefix(wordPrefix)) {
            val src = hit.template.source
            val base = templateItemBySource[src] ?: continue
            if (enabledCategories != null && base.category.none { it in enabledCategories }) continue
            // 用户已填入内容（如 builtFrom_1_）→ 列表显示实例化后的键；未填 → 保持模板原文（B 方案）
            val anyFilled = hit.fills.any { it.isNotEmpty() }
            val item = instantiateTemplateItem(base, hit.template, hit.fills, keepTemplateLabel = !anyFilled)
            if (!seen.add(item.insertText.ifEmpty { item.label })) continue
            out.add(item)
        }
        // ② 中文显示名（中文键视图下用户敲「修正」「从此建造」…）。
        // 中文名里没有序号位，取不到用户输入的序号 → 一律给「留空位 + 光标定位」形态，
        // 插入的仍是**英文实例化键**（插中文名等于把带占位符的原文写进文件，保存反译后原样是 mutatorX_xxx）。
        for (item in mergedCustom) {
            val src = templateSourceOf(item) ?: continue
            val template = keyTemplateIndex.templateByName(src) ?: continue
            if (completionMatchLevel(wordPrefix, item.label) <= 0) continue
            if (enabledCategories != null && item.category.none { it in enabledCategories }) continue
            val shaped = instantiateTemplateItem(item, template, emptyList(), keepTemplateLabel = true)
            if (!seen.add(shaped.insertText.ifEmpty { shaped.label })) continue
            out.add(shaped)
        }
        return out
    }

    /** 取补全项对应的模板原文（name / nameEn / label 任一命中模板判定即认），非模板返回 null。 */
    private fun templateSourceOf(item: CompletionItem): String? =
        listOf(item.name, item.nameEn, item.label)
            .firstOrNull { it.isNotBlank() && KeyTemplate.isTemplateKey(it) }

    fun getCompletions(
        textBeforeCursor: String,
        textAfterCursor: String,
        cursorPosition: Int,
        currentSectionName: String?,
        sectionFilters: Map<String, Set<String>> = emptyMap(),
        sectionCompletionEnabled: Boolean = false,
        translateSectionToChinese: Boolean = true
    ): List<CompletionItem> {
        val results = mutableListOf<CompletionItem>()

        // 整行上下文禁止补全（按上下文判断，而不是针对某个触发符打补丁）：
        // 1) 注释行（# / ; 开头）：注释里没有键值，不该出任何候选；
        // 2) 已闭合的节名行（行首 [ ... ]）：] 之后不是合法 ini 内容，不提供补全。
        // 空前缀的通用兜底另有一道统一关口（见下方 wordPrefix 为空时早退），
        // 两处合起来覆盖注释、节名行、以及任意空白/符号后误弹整张补全表的问题。
        val lineSoFar = textBeforeCursor.substringAfterLast('\n').trimStart()
        if (lineSoFar.startsWith("#") || lineSoFar.startsWith(";")) return emptyList()
        if (lineSoFar.startsWith("[") && lineSoFar.contains("]")) return emptyList()

        // 手动「代码提示」：节内空内容行点击灯泡 → 只列该节必备且尚未出现的属性。
        // 一次性请求，无论是否命中都消费掉，避免污染后续补全。
        pendingSectionHint?.let { hint ->
            pendingSectionHint = null
            val lineBefore = textBeforeCursor.substringAfterLast('\n')
            val lineFull = lineBefore + textAfterCursor.takeWhile { it != '\n' }
            val inBlankSectionLine = lineBefore.trim().isEmpty() && !lineFull.trim().startsWith("[")
            if (inBlankSectionLine) {
                val section = resolveCurrentSection(textBeforeCursor, hint.sectionName)
                if (section != null) {
                    val existing = existingKeysInSection(textBeforeCursor, textAfterCursor) + hint.extraExistingKeys
                    Log.d(
                        "RW_SECTION_COMPL",
                        "sectionHint section=$section mapped=${mapSectionName(section)} existing=${existing.size} inherited=${hint.extraExistingKeys.size}"
                    )
                    return getSectionBodyCompletions(section, sectionFilters, existing, requiredOnly = true).withDetail()
                }
            }
        }

        // 提取光标前的字符，遇到换行、空格、括号或指定触发符号则停止，不限制长度
        var end = textBeforeCursor.length
        while (end > 0) {
            val ch = textBeforeCursor[end - 1]
            if (ch == '\n' || ch == ' ' || ch in AUTO_COMPLETE_TRIGGER_CHARS) break
            end--
        }
        val rawPrefix = textBeforeCursor.substring(end)

        // 指令定义行（@memory/@define/@global）：变量名/类型/值补全优先处理。
        // 必须在值补全之前拦截——否则 `@memory 遍历次数:` / `@define team:` 会被 splitKeyValueLine
        // 当成「属性:值」，因「空值未知键兜底抑制」提前 return，导致冒号后的类型/值补全永远不可达；
        // `@global `（命令后带空格）也会落入空前缀通用兜底、倾泻整张补全表。
        val directiveLine = textBeforeCursor.substringAfterLast('\n')
        val directiveMatch = directiveDefLineRegex.find(directiveLine)
        // @global/@define 冒号后的值阶段不在这里补，而是落到下面的统一值补全流程：
        // 用 forceBooleanValueLine 让逻辑 Provider 按「前面已有 if」工作，同时保留完整符号上下文
        // （标签/资源/单位名/参数值），与 需要条件:if 完全同源。
        var forceBooleanValueLine = false
        if (directiveMatch != null) {
            val directive = directiveMatch.groupValues[1].trim().lowercase()
            val after = directiveMatch.groupValues[2]
            // 分隔符只认冒号：等号写法（@define team=0）不参与变量定义判定，
            // 避免与命名参数等带等号语法混淆造成误判。
            val sepIdx = after.indexOf(':')
            val namePrefix = if (sepIdx >= 0) after.substring(0, sepIdx).trim() else after.trim()
            val valuePrefix = if (sepIdx >= 0) after.substring(sepIdx + 1).trim() else ""
            if (sepIdx >= 0 && namePrefix.isNotEmpty()) {
                // 值阶段：@memory name: → 提示类型；@define/@global 交给统一值补全流程（标记 forceBoolean）
                if (directive == "memory") {
                    memoryTypes.forEach { type ->
                        if (completionMatchLevel(valuePrefix, type) > 0) {
                            results.add(CompletionItem(label = type, type = CompletionType.KEY, detail = "内存类型", insertText = type, category = listOf("指令")))
                        }
                    }
                    return results.withDetail()
                }
                forceBooleanValueLine = true
            } else {
                // 变量名阶段：@memory → 常用内存变量名；@define → 当前节+继承链局部变量；@global → 项目全局变量
                when (directive) {
                    "memory" -> memoryVarNames.forEach { name ->
                        if (completionMatchLevel(namePrefix, name) > 0) {
                            results.add(CompletionItem(label = name, type = CompletionType.KEY, detail = "内存变量名", insertText = "$name:", category = listOf("指令")))
                        }
                    }
                    "define" -> {
                        val sectionLower = currentSectionName?.trim()?.lowercase().orEmpty()
                        val candidates = (fileSymbols?.sectionDefines?.get(sectionLower) ?: emptySet()) +
                            (chainSymbols?.sectionDefines?.get(sectionLower) ?: emptySet())
                        candidates.forEach { name ->
                            if (completionMatchLevel(namePrefix, name) > 0) {
                                results.add(CompletionItem(label = name, type = CompletionType.KEY, detail = "局部变量", insertText = "$name:", category = listOf("指令")))
                            }
                        }
                    }
                    else -> (fileSymbols?.globalVariables ?: emptySet()).forEach { name ->
                        if (completionMatchLevel(namePrefix, name) > 0) {
                            results.add(CompletionItem(label = name, type = CompletionType.KEY, detail = "全局变量", insertText = "$name:", category = listOf("指令")))
                        }
                    }
                }
                return results.withDetail()
            }
        }

        // 直接使用编辑器传入的实际节名（顶部节名显示已保证正确），不再内部解析
        val mappedSection = currentSectionName?.let { mapSectionName(it) }

        // : 后的值补全（基于当前行，避免 rawPrefix 被空格截断导致识别失败）
        val valueResults = mutableListOf<CompletionItem>()
        var suppressEntryTokens = false
        var suppressLogicSyntax = false
        var includeOperators = true
        var afterCompleteValue = false
        if (valueCompletionEnabled || forceBooleanValueLine) {
            val currentLine = textBeforeCursor.substringAfterLast('\n')
            // 逻辑值入口抑制：当前值已出现 if/真/假 后，不再提示这三个
            suppressEntryTokens = logicValueHasEntryToken(currentLine)
            // 关键字后（if/and/or/not）不再提示 真/假/if/and/or/not 与运算符
            suppressLogicSyntax = valueEndsWithLogicKeyword(currentLine)
            // 运算符是二元的：仅当光标前最后一个 token 是完整操作数时才提示运算符；
            // 完整值后也不再提示表达式起始关键字（if/真/假/not）
            includeOperators = hasCompleteValueBeforeCursor(currentLine)
            afterCompleteValue = includeOperators
            // 键/值分隔符取第一个 ':'（INI 键名不含冒号），与 SoraCodeEditor 的触发端保持一致；
            // 值内可含 ':'（如 ROOT:、CUSTOM:），取最后一个会把键名切错导致补全失效。
            // 多行值块（`key:"""` ... `"""`）的续行没有属性键，keyPart 会取到 ROOT 等伪键或为空；
            // 此时回退取整个多行块的归属属性键（如 复制与）作为 keyPart、以当前行作为值前缀，
            // 让复制与 的 ini/template 文件补全在续行也能触发。
            val multilineOwner = multilineValueOwnerKey(textBeforeCursor)
            val (keyPart, rawValuePrefixRaw) = if (multilineOwner != null) {
                multilineOwner to currentLine
            } else {
                splitKeyValueLine(currentLine)
            }
            // 单行写完的多行值块（`复制与:"""a.ini,ROOT:/b.ini"""`）：剥掉首尾三引号边界，
            // 否则引号混进"已输入前缀"，文件/路径类补全一条都匹配不到。
            val rawValuePrefix = stripTripleQuotes(rawValuePrefixRaw)
            if (keyPart.isNotEmpty()) {
                // 值补全只替换当前正在输入的"片段"，而非从 ':' 到光标的全部内容。
                // 以 ','、'(' 或空白作为分隔（只认英文符号），找到最后一个分隔符后的可替换前缀。
                // 例如 "防御建筑模版(偏移量x=10," 只需替换空串（光标紧跟在 ',' 后），
                // "防御建筑模版(偏移量x=10,偏移量y" 只需替换 "偏移量y"。
                // 例外：`定义单位内存` 的段内空格是「类型 变量名」的合法分隔，不按空格切。
                val splitOnSpace = !CompletionShared.isDefineUnitMemoryProperty(keyPart)
                val replaceablePrefix = replaceableValuePrefix(rawValuePrefix, splitOnSpace)
                val valuePrefix = replaceablePrefix.trim()
                val textAfterCursorInLine = textAfterCursor.takeWhile { it != '\n' }
                // 优先使用文件级符号缓存（EditorScreen 后台维护，含继承链 ∪ 当前文件），
                // 未就绪时回退当前文件全文扫描；中文视图下用翻译库反向归一化节名/键名，不硬编码中文
                // 继承链节名（@copyFromSection 只用继承链，不扫项目全量）
                val chainSectionNames = chainSymbols?.sectionNames ?: emptyMap()
                val fallbackSymbols = fileSymbols ?: extractFileSymbols(
                    textBeforeCursor,
                    sectionToEnglish = { translationDict.getSectionTranslationBack(it) },
                    keyToEnglish = { translationDict.getTranslationBack(it) }
                )
                val memoryNames = fallbackSymbols.memories
                val memoryTypes = fallbackSymbols.memoryTypes
                // 全局变量（@global，项目级，${} 引用）
                val globalVariables = fallbackSymbols.globalVariables
                // 局部变量（@define）：仅当前节 + 继承链同节（"继承链的当前节"），不扫全项目其他节
                val currentSectionLower = currentSectionName?.trim()?.lowercase().orEmpty()
                val localVariables = (fallbackSymbols.sectionDefines[currentSectionLower] ?: emptySet()) +
                    (chainSymbols?.sectionDefines?.get(currentSectionLower) ?: emptySet())
                val tags = fallbackSymbols.tags
                val globalTags = fallbackSymbols.globalTags
                val messageTags = fallbackSymbols.messageTags
                val resources = fallbackSymbols.resources
                val globalResources = fallbackSymbols.globalResources
                val unitNames = fallbackSymbols.unitNames
                val sectionNames = fallbackSymbols.sectionNames
                val turretNames = sectionNames["turret"] ?: emptySet()
                val projectileNames = sectionNames["projectile"] ?: emptySet()
                val effectNames = sectionNames["effect"] ?: emptySet()
                // actionNames 为纯「行动」节名；隐藏行动节名单独存 hiddenActionNames（供 复制节 按节类型过滤）
                val actionNames = sectionNames["action"] ?: emptySet()
                val hiddenActionNames = sectionNames["hiddenaction"] ?: emptySet()
                val animationNames = sectionNames["animation"] ?: emptySet()
                val decalNames = sectionNames["decal"] ?: emptySet()
                val attachmentNames = sectionNames["attachment"] ?: emptySet()
                val buildableNames = sectionNames["canbuild"] ?: emptySet()
                // 声音引用：走音频文件扫描缓存（相对路径，不带 ROOT:）。项目根与缓存刷新源一致（EditorScreen 维护）
                val soundFiles = run {
                    val projectPath = currentProjectRoot.ifBlank { SettingsManager.defaultModPath() }
                    if (projectPath.isBlank()) emptySet() else ProjectSoundCache.query(projectPath, valuePrefix).toSet()
                }
                // 当前编辑文件目录 + 项目根：供图片/音效「同目录裸名、跨目录 ROOT:」补全判定
                val currentFileDir = currentFilePath
                    .let { java.io.File(it) }
                    .takeIf { it.isAbsolute }
                    ?.parentFile?.absolutePath.orEmpty()
                val projectRoot = currentProjectRoot.ifBlank { SettingsManager.defaultModPath() }
                val valueCandidates = valueAggregator.getValueCompletions(
                    context = context,
                    propertyName = keyPart,
                    sectionName = mappedSection,
                    valuePrefix = valuePrefix,
                    rawValuePrefixLength = replaceablePrefix.length,
                    lineText = currentLine + textAfterCursorInLine,
                    textBeforeCursor = currentLine,
                    textAfterCursor = textAfterCursorInLine,
                    memoryNames = memoryNames,
                    memoryTypes = memoryTypes,
                    globalVariables = globalVariables,
                    localVariables = localVariables,
                    tags = tags,
                    globalTags = globalTags,
                    messageTags = messageTags,
                    actionTags = fallbackSymbols.actionTags,
                    resources = resources,
                    globalResources = globalResources,
                    unitNames = unitNames,
                    vanillaUnitNames = com.rwmodstudio.feature.completion.value.VanillaUnitsRepository.get(context),
                    unitData = fallbackSymbols.unitData,
                    turretNames = turretNames,
                    projectileNames = projectileNames,
                    effectNames = effectNames,
                    actionNames = actionNames,
                    hiddenActionNames = hiddenActionNames,
                    animationNames = animationNames,
                    decalNames = decalNames,
                    attachmentNames = attachmentNames,
                    buildableNames = buildableNames,
                    soundFiles = soundFiles,
                    chainSectionNames = chainSectionNames,
                    currentFileDir = currentFileDir,
                    projectRoot = projectRoot
                )
                // 同 label 去重：self.readUnitMemory() 与 readUnitMemory 翻译后同为 读取单位内存，
                // 避免同一补全重复出现两行（同 label 即同插入文本）
                valueResults.addAll(valueCandidates.distinctBy { it.label })
                // @global/@define 值阶段：只显示值补全结果，不混入通用 KEY/翻译库兜底。
                // 原有 if 域（逻辑表达式/布尔）在前；单位名（项目 + 原版）作为额外域追加在后。
                if (forceBooleanValueLine) {
                    val original = sortCompletions(valueResults)
                    val unitExtras = buildVariableUnitNameItems(
                        context = context,
                        valuePrefix = valuePrefix,
                        prefixLength = replaceablePrefix.length,
                        unitNames = unitNames,
                        unitData = fallbackSymbols.unitData
                    )
                    val seen = original.mapTo(mutableSetOf()) { it.insertText.ifEmpty { it.label } }
                    val extras = unitExtras.filter { seen.add(it.insertText.ifEmpty { it.label }) }
                    return (original + extras).withDetail()
                }
                // ${ 变量引用：值片段含 ${（不管 $ 前面是什么，如 攻击范围=${攻）只显示变量补全，
                // 不做通用 KEY/翻译库兜底，避免混入无关项；候选为空则空
                if (valuePrefix.contains("\${")) {
                    return sortCompletions(valueResults).withDetail()
                }
                // 值上下文：光标紧跟触发符（. / , / ( / = / 空格等）之后且值补全已有结果时，
                // 值补全已按 valuePrefix 给出结果，直接显示，不再运行通用 KEY/翻译库兜底
                // （避免 也可以使用单位参考触发或队列操作: 刷出整张自定义补全表、自身资源. 后刷出
                // @define、真/假/if 等无关项）。空值片段（冒号后）但有结果同样早退，只返回值补全。
                if (shouldReturnValueOnlyForValueFragment(rawPrefix.isEmpty(), valuePrefix.isNotEmpty(), valueResults.isNotEmpty(), valuePrefix.contains('.'))) {
                    return sortCompletions(valueResults).withDetail()
                }
            }

            // 括号内：已知参数函数（参数表命中）无论是否已输入前缀都只显示值结果；
            // 未知函数在空前缀时也只显示值结果（原有行为），避免通用 KEY/翻译库兜底刷全表
            val insideParens = isInsideParentheses(currentLine)
            val knownParamFn = isKnownParamFunctionContext(currentLine, context, translationDict)
            if (shouldReturnValueOnlyInParens(keyPart, insideParens, knownParamFn, rawPrefix.isEmpty())) {
                return if (valueResults.isNotEmpty()) sortCompletions(valueResults).withDetail() else emptyList()
            }
            // 空值未知键：无输入前缀且值补全无结果时不刷全表（有前缀仍走按前缀过滤的通用兜底）
            if (shouldSuppressEmptyValueFallback(keyPart, rawPrefix.isEmpty(), valueResults.isEmpty())) {
                return emptyList()
            }
        }

        // [ 节名补全：rawPrefix 之前紧跟 [ 或光标前直接就是 [
        val hasOpenBracket = textBeforeCursor.isNotEmpty() && textBeforeCursor.last() == '['
        if (rawPrefix.isEmpty() && hasOpenBracket) {
            return getSectionCompletions("", translateSectionToChinese).withDetail()
        }
        if (rawPrefix.isNotEmpty()) {
            val prefixStart = textBeforeCursor.length - rawPrefix.length
            if (prefixStart > 0 && textBeforeCursor[prefixStart - 1] == '[') {
                return getSectionCompletions(rawPrefix, translateSectionToChinese).withDetail()
            }
        }

        // 节补全：光标在节内且当前行无内容时自动弹出当前节允许的分类属性
        val currentLineBefore = textBeforeCursor.substringAfterLast('\n')
        val currentLineFull = currentLineBefore + textAfterCursor.takeWhile { it != '\n' }
        // 节名优先用 EditorScreen 解析出的 currentSectionName；若为空（个别文件节解析未就绪/失败），
        // 回退用光标前文本现场定位当前节，保证空行节补全不再依赖外部节状态。
        val sectionForBody = currentSectionName?.takeIf { it.isNotBlank() }
            ?: fallbackSectionName(textBeforeCursor)
        val isInSectionBody = sectionForBody != null &&
                currentLineBefore.trim().isEmpty() &&
                !currentLineFull.trim().startsWith("[") &&
                sectionCompletionEnabled
        if (isInSectionBody) {
            val existingKeys = existingKeysInSection(textBeforeCursor, textAfterCursor)
            val body = getSectionBodyCompletions(sectionForBody!!, sectionFilters, existingKeys)
            Log.d("RW_SECTION_COMPL", "sectionBody call section=$sectionForBody mapped=${mapSectionName(sectionForBody)} filters=${sectionFilters.keys} result=${body.size} existing=${existingKeys.size}")
            return body.withDetail()
        }

        // 空前缀：光标前是空白/触发符，且上面所有明确上下文（值补全、节内空行、[ 节名、@ 指令）
        // 都没有命中 → 不再进入通用主源。补全表对空前缀是「全部命中」，继续走下去就会弹整张表。
        val wordPrefix = rawPrefix
        if (wordPrefix.isEmpty()) return emptyList()

        // @ 补全
        if (wordPrefix.startsWith("@")) {
            listOf("@global" to "全局变量", "@define" to "局部变量", "@memory" to "内存变量").forEach { (cmd, desc) ->
                if (cmd.startsWith(wordPrefix, ignoreCase = true)) {
                    results.add(CompletionItem(label = cmd, type = CompletionType.KEY, detail = desc, insertText = "$cmd ", category = listOf("指令")))
                }
            }
            return results.withDetail()
        }

        val enabledCategories = mappedSection?.let { sectionFilters[it] }

        // 序号/参数模板键（builtFrom_{NUM}_ / canBuild_#_ / action_#_ / text_{LANG} / arm#_[time]）：
        // 按用户当次输入实例化——填了序号就出完整键，没填就把占位符留成空位并定位光标。
        val templateResults = buildTemplateCompletions(wordPrefix, enabledCategories)
        results.addAll(templateResults)

        // 自动补全主源：只从自定义补全表（native + user）查询
        // 前缀命中优先，子串包含兜底（≥2字符），保证「中间命中」也能弹出且前缀项置顶
        // 已被模板路覆盖的模板原文条目要排除，否则「builtFrom_」场景同一键会出现两遍（模板原文 + 留空位形态）
        val coveredTemplates = templateResults.mapNotNull { it.keyTemplate.takeIf { t -> t.isNotEmpty() } }.toSet()
        // 双语匹配：输入首字符是英文字母 → 用英文名（无英文名时退回 label），否则用 label（原行为不变）
        val matchInEnglish = startsWithEnglishLetter(wordPrefix)
        fun matchTarget(item: CompletionItem): String =
            if (matchInEnglish) item.nameEn.ifBlank { item.label } else item.label
        val customResults = mergedCustom
            .map { it to completionMatchLevel(wordPrefix, matchTarget(it)) }
            .filter { it.second > 0 && (enabledCategories == null || it.first.category.any { c -> c in enabledCategories }) }
            .filter {
                it.first.name !in coveredTemplates &&
                    it.first.nameEn !in coveredTemplates &&
                    it.first.label !in coveredTemplates
            }
            .sortedWith(
                compareByDescending<Pair<CompletionItem, Int>> { it.second }
                    // 同匹配级别内，按「排序自定义」表内序号优先，其次才字母序（无排序项的节结果不变）
                    .thenBy { SortCustomizationManager.rankOf(mappedSection, it.first.name, it.first.nameEn, it.first.label) }
                    .thenBy { matchTarget(it.first) }
            )
            .map { it.first }
        results.addAll(customResults)

        // 翻译库兜底：只有当补全表（含原始 name、原始 nameEn、显示 label）中确实不存在该 key 时才参与；
        // 仅在输入了前缀时按前缀兜底（情况②），空前缀不 dump 字典（避免 @define/@global/@copyFromSection 等噪音）
        // 前缀命中优先，子串包含兜底（≥2字符）
        val matched = if (wordPrefix.isNotEmpty()) {
            allDictKeys.map { it to completionMatchLevel(wordPrefix, it) }
                .filter { it.first.length > 1 && it.second > 0 }
                .sortedWith(
                    compareByDescending<Pair<String, Int>> { it.second }
                        .thenBy { it.first }
                )
                .take(20)
                .map { it.first }
        } else {
            emptyList()
        }
        // 值上下文（行内已有 键:）中翻译库兜底插裸词，键位置插 键:
        val translateInValueContext = valueCompletionEnabled && splitKeyValueLine(currentLineBefore).first.isNotEmpty()
        for (key in matched) {
            // 检查补全表中是否已存在该 key（原始 name、原始英文 nameEn、显示 label）
            if (mergedCustom.any { it.name == key || it.nameEn == key || it.label == key }) continue
            if (results.any { it.name == key || it.nameEn == key || it.label == key }) continue
            val insert = if (translateInValueContext) key else "$key:"
            results.add(CompletionItem(label = key, type = CompletionType.KEY, detail = "翻译库", insertText = insert, category = listOf("翻译库")))
        }
        // 值上下文：值补全返回的词若在翻译库且补全表没有，补一个翻译库项
        // （解决空前缀下 自身资源 这类词只有值补全、来源/排序不对的问题）
        if (translateInValueContext) {
            for (v in valueResults) {
                val key = v.label
                // 仅当该词确实存在于翻译库时才补「翻译库」项，避免自定义资源名等被误标来源
                if (!shouldBridgeToTranslationLibrary(key, allDictKeys)) continue
                if (mergedCustom.any { it.name == key || it.nameEn == key || it.label == key }) continue
                if (results.any { it.name == key || it.nameEn == key || it.label == key }) continue
                results.add(CompletionItem(label = key, type = CompletionType.KEY, detail = "翻译库", insertText = key, category = listOf("翻译库")))
            }
        }

        // 非值限制补全：光标所在行已存在键值时，移除非 VALUE 且非 values/特定值 分类的普通键补全
        val finalResults = if (nonValueCompletionLimited) {
            val (keyBeforeColon, _) = splitKeyValueLine(currentLineBefore)
            val hasKeyBeforeCursor = keyBeforeColon.isNotEmpty()
            if (hasKeyBeforeCursor) {
                valueResults + filterValueContextItems(results)
            } else {
                valueResults + results
            }
        } else {
            valueResults + results
        }
        // 同名去重：用户表/补全表（非 VALUE）优先于值补全（VALUE），同 label 时保留 KEY 丢弃 VALUE
        val deduped = dedupeValueByKeyPriority(valueResults, finalResults)
        // 排序：与值补全同名的项按值补全原始顺序置顶（恢复 真/假/if/and/or 靠前）
        val ordered = orderByValueCollision(deduped, valueResults.map { it.label })
        // 完全匹配置顶：输入词与候选名完全相等（忽略大小写）的项排到最前，可压过值补全（真/假/if/and/or）。
        // 与代码参考页 / 代码提示弹窗的「完全匹配优先」口径一致；稳定分区，不改变其余项相对顺序。
        // 去重后同 label 唯一，故不存在「同一个词既是键又是值」的并列情况。
        val exactFirst = if (wordPrefix.isEmpty()) ordered else {
            val (exact, rest) = ordered.partition { matchTarget(it).equals(wordPrefix, ignoreCase = true) }
            exact + rest
        }
        // 逻辑值入口抑制：值里已有 if/真/假 后不再提示这三个，避免 `if ... if ...` 重复入口
        val entryFiltered = filterLogicEntryTokens(exactFirst, suppressEntryTokens)
        // 关键字后不提示语法项（真/假/if/and/or/not/运算符）
        val syntaxFiltered = filterLogicSyntaxItems(entryFiltered, suppressLogicSyntax)
        // 完整值后不提示表达式起始关键字（if/真/假/not）
        val valueFiltered = filterStartersAfterValue(syntaxFiltered, afterCompleteValue)
        // 运算符需要左操作数：无完整操作数时不提示运算符
        return filterOperatorItems(valueFiltered, includeOperators).withDetail()
    }

    private fun getSectionCompletions(prefix: String, translateToChinese: Boolean): List<CompletionItem> {
        // 节补全内容与顺序来自开发者模式「节补全管理」（未自定义时用内置默认表）
        val sections = com.rwmodstudio.core.SectionCompletionConfig.entries()
        return buildSectionCompletionItems(prefix, sections, translateToChinese, translationDict)
    }

    /**
     * 节补全：返回当前节允许分类下的所有属性，供空行时直接选择。
     * 仅列出当前节尚未出现过的属性名（existingKeys 为当前文件当前节已存在的键集合）。
     *
     * @param requiredOnly 为 true 时（手动「代码提示」触发），再按
     *   [SectionRequiredProperties] 的必备表取交集；该节无必备条目时回退为全量（现有行为）。
     */
    private fun getSectionBodyCompletions(
        activeSection: String,
        sectionFilters: Map<String, Set<String>>,
        existingKeys: Set<String>,
        requiredOnly: Boolean = false
    ): List<CompletionItem> {
        val mappedSection = mapSectionName(activeSection)
        val enabledCategories = sectionFilters[mappedSection]
        val requiredKeys = if (requiredOnly) SectionRequiredProperties.requiredKeysFor(mappedSection) else null
        val results = mutableListOf<CompletionItem>()
        val seen = mutableSetOf<String>()

        // 节补全只从自定义补全表（native + user）查询
        for (item in mergedCustom) {
            // 手动「必备属性」提示不再套用用户分类筛选：必备表本身即白名单，
            // 且部分必备键所属 category 与节名不一致（如 AI 的 ai_isHighPriority 归在「行动」），
            // 套用筛选会导致该节必备项被整批滤掉、弹窗为空。
            if (!requiredOnly && enabledCategories != null && !item.category.any { c -> c in enabledCategories }) continue
            // 当前节已出现的属性名不再提示（仅检测当前文件当前节）
            if (existingKeys.isNotEmpty() && itemAppearsInSection(item, existingKeys)) continue
            // 手动提示：只保留该节必备属性（必备表为空则回退全量）
            if (requiredKeys != null && !itemMatchesRequiredKeys(item, requiredKeys)) continue
            // 序号模板键：空行时用户尚未输入，占位符留空位 + 光标定位；label 保持模板原文
            val templateSource = listOf(item.name, item.nameEn, item.label)
                .firstOrNull { KeyTemplate.isTemplateKey(it) }
            val shaped = templateSource
                ?.let { keyTemplateIndex.templateByName(it) }
                ?.let { instantiateTemplateItem(item, it, emptyList(), keepTemplateLabel = true) }
                ?: item
            if (shaped.label in seen) continue
            seen.add(shaped.label)
            results.add(shaped)
        }

        // 节内空行补全 = 排序的主要生效点：按「排序自定义」把本节高频键置顶，其余保持原顺序
        return sortCompletions(results, mappedSection)
    }

    /** 手动提示用：补全项是否命中该节必备键集合（name/nameEn/label 任一归一化后命中）。 */
    private fun itemMatchesRequiredKeys(item: CompletionItem, requiredKeys: Set<String>): Boolean {
        return (item.name.isNotBlank() && normalizeKey(item.name) in requiredKeys) ||
                (item.nameEn.isNotBlank() && normalizeKey(item.nameEn) in requiredKeys) ||
                (item.label.isNotBlank() && normalizeKey(item.label) in requiredKeys)
    }

    /**
     * 节内已出现的属性名检测：归一化比较补全项的 label/name/nameEn 与当前节已存在键。
     * 中英文视图均可命中（文件里中文键命中 label/name，英文键命中 nameEn）。
     */
    private fun itemAppearsInSection(item: CompletionItem, existingKeys: Set<String>): Boolean {
        return (item.label.isNotBlank() && normalizeKey(item.label) in existingKeys) ||
                (item.name.isNotBlank() && normalizeKey(item.name) in existingKeys) ||
                (item.nameEn.isNotBlank() && normalizeKey(item.nameEn) in existingKeys)
    }

    private fun normalizeKey(k: String): String = k.trim().lowercase()

    /**
     * 收集当前节（光标所在节）内已出现的属性键集合，供节补全去重。
     * 仅检测当前文件当前节：以光标所在行为基准，向前找最近一个 `[节]` 头（上限
     * MAX_SECTION_SCAN_LINES 行，找不到则返回空集、优雅回退），向后找下一个 `[节]` 头
     * （找不到视为文件尾）。收集范围内非注释、非节头、非多行值块内容的键（取第一个 `:`
     * 或 `=` 前的部分，剔除 `@` 指令与含空格行），归一化（trim + 小写）后返回。
     */
    private fun existingKeysInSection(textBeforeCursor: String, textAfterCursor: String): Set<String> {
        val keys = mutableSetOf<String>()
        val beforeLines = textBeforeCursor.lines()
        val afterLines = textAfterCursor.lines()
        val cursorLine = beforeLines.lastIndex // 当前行（textBeforeCursor 末行即光标所在行）

        // 找节起点：光标行及之前最近的 [节] 头
        var start = -1
        var i = cursorLine
        while (i >= 0) {
            val t = beforeLines[i].trim()
            if (t.length >= 2 && t.startsWith("[") && t.endsWith("]")) { start = i; break }
            i--
            if (cursorLine - i > MAX_SECTION_SCAN_LINES) break
        }
        if (start < 0) return keys

        // 找节终点：光标后（afterLines）下一个 [节] 头，找不到视为文件尾（有界扫描）
        val forwardLimit = afterLines.size.coerceAtMost(MAX_SECTION_SCAN_LINES + 1)
        var end = forwardLimit
        var j = 0
        while (j < afterLines.size && j <= MAX_SECTION_SCAN_LINES) {
            val t = afterLines[j].trim()
            if (t.length >= 2 && t.startsWith("[") && t.endsWith("]")) { end = j; break }
            j++
        }

        // 收集节内键（start 之后、end 之前；start 行本身是节头不算键）。
        // 多行值块（key:""" ... """）内的内容行不作为键。
        var inValueBlock = false
        fun collectFrom(lines: List<String>, from: Int, to: Int) {
            for (idx in from until to) {
                val t = lines[idx].trim()
                if (t.isEmpty()) continue
                if (inValueBlock) {
                    if (t.startsWith("\"\"\"")) inValueBlock = false
                    continue
                }
                if (t.startsWith("[") || t.startsWith(";") || t.startsWith("#") || t.startsWith("//")) continue
                val sepIdx = t.indexOfFirst { it == ':' || it == '=' }
                if (sepIdx <= 0) continue
                val key = t.substring(0, sepIdx).trim()
                if (key.isEmpty() || key.startsWith("@") || key.contains(' ')) continue
                keys.add(key.lowercase())
                // 多行值块开启行（key:"""）；同行闭合（key:"""..."""）不进入块模式
                val rest = t.substring(sepIdx + 1).trim()
                if (rest.startsWith("\"\"\"") && rest.substring(3).indexOf("\"\"\"") < 0) inValueBlock = true
            }
        }

        // 节内行 = beforeLines[start+1..光标行] + afterLines[0..end)
        collectFrom(beforeLines, start + 1, beforeLines.size)
        collectFrom(afterLines, 0, end)
        return keys
    }

    /**
     * 兜底定位当前节：从光标前文本反向找最后一个 [节] 行。
     * 用于 currentSectionName 未解析/迟滞（如节解析失败或未就绪）时仍能触发空行节补全。
     * 只扫描光标前最近若干行，避免大文件每次都全量遍历。
     */
    private fun fallbackSectionName(textBeforeCursor: String): String? {
        val beforeLines = textBeforeCursor.lines()
        val start = (beforeLines.size - 512).coerceAtLeast(0)
        for (i in beforeLines.lastIndex downTo start) {
            val t = beforeLines[i].trim()
            if (t.length >= 2 && t.startsWith("[") && t.endsWith("]")) {
                val n = t.substring(1, t.length - 1).trim()
                if (n.isNotEmpty()) return n
            }
        }
        return null
    }

    /**
     * 排序补全结果：
     * 1. 值补全（VALUE 类型）
     * 2. 自动补全非 values/特定值
     * 3. 自动补全 values/特定值
     * 组内按「排序自定义」表内序号排在前面（表外层保持原相对顺序，稳定排序）。
     */
    private fun sortCompletions(items: List<CompletionItem>, section: String? = null): List<CompletionItem> {
        fun isValueCategory(item: CompletionItem): Boolean {
            return item.category.any { it == "values" || it == "特定值" }
        }
        fun groupOf(item: CompletionItem): Int = when {
            item.type == CompletionType.VALUE -> 0
            !isValueCategory(item) -> 1
            else -> 2
        }
        return items.sortedWith(
            compareBy(
                { groupOf(it) },
                { SortCustomizationManager.rankOf(section, it.name, it.nameEn, it.label) }
            )
        )
    }

    // --- @memory 补全辅助 ---

    /** 匹配当前行指令定义后的内容（@memory/@define/@global，变量名/类型/值阶段），仅行首匹配 */
    private val directiveDefLineRegex =
        Regex("""^\s*@(memory|define|global)\s+(.*)""", RegexOption.IGNORE_CASE)

    /** 从全文提取所有 memory 变量名：
     *  1. @memory name:type 指令
     *  2. defineUnitMemory: type name, type name, ... 声明 */

    /** @memory 支持的类型 */
    private val memoryTypes = listOf(
        "int", "float", "string", "bool", "boolean", "number", "text", "logic",
        "unit", "boolean[]", "float[]", "number[]", "unit[]"
    )

    /** @memory 常用变量名建议 */
    private val memoryVarNames = listOf(
        "customHp", "maxHp", "currentHp", "damage", "unitName", "unitType",
        "playerId", "teamId", "isAlive", "isMoving", "isAttacking", "isDamaged",
        "customValue1", "customValue2", "tempVar"
    )
}

// ===== 文件级符号提取（供 CompletionProvider 与 EditorScreen 共用） =====

private fun extractMemoryNames(fullText: String): Set<String> {
    val names = linkedSetOf<String>()
    // 1. @memory name:type
    memoryDefAtRegex.findAll(fullText).forEach { match ->
        val name = match.groupValues[1].trim()
        if (name.isNotBlank()) names.add(name)
    }
    // 2. defineUnitMemory: boolean var1, float var2, unit[] var3, ...
    val defMemRegex = Regex("""(?:defineUnitMemory|定义单位内存)\s*:\s*(.+?)(?:\r?\n|$)""", RegexOption.IGNORE_CASE)
    defMemRegex.find(fullText)?.let { match ->
        val declarations = match.groupValues[1].replace("\r", "").replace("\n", " ").trim()
        names.addAll(ProjectTagScanner.parseDefineUnitMemory(declarations))
    }
    return names
}

/** 提取 内存变量名→声明类型（@memory 名:类型 / defineUnitMemory: 类型 名），供 unit 型内存变量链式补全 */
private fun extractMemoryTypes(fullText: String): Map<String, String> {
    val types = linkedMapOf<String, String>()
    // 1. @memory name:type
    memoryDefAtTypedRegex.findAll(fullText).forEach { match ->
        val name = match.groupValues[1].trim()
        val type = match.groupValues[2].trim()
        if (name.isNotBlank() && type.isNotBlank()) types[name] = type
    }
    // 2. defineUnitMemory: boolean var1, float var2, unit[] var3, ...
    val defMemRegex = Regex("""(?:defineUnitMemory|定义单位内存)\s*:\s*(.+?)(?:\r?\n|$)""", RegexOption.IGNORE_CASE)
    defMemRegex.find(fullText)?.let { match ->
        val declarations = match.groupValues[1].replace("\r", "").replace("\n", " ").trim()
        types.putAll(ProjectTagScanner.parseDefineUnitMemoryTyped(declarations))
    }
    return types
}

/** 全局匹配 @memory name:type */
private val memoryDefAtRegex = Regex("""@memory\s+(\S+)\s*:""", RegexOption.IGNORE_CASE)
/** 全局匹配 @memory name:type（捕获类型） */
private val memoryDefAtTypedRegex = Regex("""@memory\s+(\S+)\s*:\s*(\S+)""", RegexOption.IGNORE_CASE)

// --- 标签/资源/单位名 提取辅助 ---

/** 从全文匹配 tags:/temporarilyAddTags: 值（本地标签） */
private val localTagRegex = Regex("""^\s*(?:tags|temporarilyAddTags|临时标签添加)\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
/** 仅匹配 tags: 属性值（行动标签 withActionTag 只认行动节里的 tags，不含 temporarilyAddTags 等其它标签类属性） */
private val actionTagLineRegex = Regex("""^\s*tags\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
/** 从全文匹配 addGlobalTeamTags:/添加全局标签: 值（全局标签） */
private val globalTagRegex = Regex("""^\s*(?:addGlobalTeamTags|添加全局标签)\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
/** 从全文匹配 sendMessageWithTags:/带标签发送消息: 值（消息标签） */
private val messageTagRegex = Regex("""^\s*(?:sendMessageWithTags|带标签发送消息)\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
/** 从全文匹配 [resource_xxx] / [资源_xxx] 节头（本地资源） */
private val localResourceSectionRegex = Regex("""^\[(?:resource|资源)_([^\]]+)\]$""", RegexOption.IGNORE_CASE)
/** 从全文匹配 [global_resource_xxx] / [全局资源_xxx] 节头（全局资源） */
private val globalResourceSectionRegex = Regex("""^\[(?:global_resource|globalResource|全局资源)_([^\]]+)\]$""", RegexOption.IGNORE_CASE)
/** 通用节头检测 */
private val sectionHeaderRegex = Regex("""^\[([^\]]+)\]$""")
/** @define / @global 变量定义行（@global 全局变量、@define 局部变量，${} 引用）。
 *  分隔符只认冒号：等号写法不参与变量定义判定，避免混淆误判。 */
private val defineVarRegex = Regex("""^\s*@(define|global)\s+(\S+?)\s*:""", RegexOption.IGNORE_CASE)
/**
 * 从当前文件全文提取五类符号（不合并项目级缓存）。
 * [sectionToEnglish] / [keyToEnglish] 用于把中文视图下的节名/键名归一化回英文（默认恒等，保持英文行为）；
 * 生产调用方传入翻译库反向查询，避免硬编码中文节名/键名。
 */
fun extractCurrentFileSymbols(
    fullText: String,
    sectionToEnglish: (String) -> String = { it },
    keyToEnglish: (String) -> String = { it }
): ProjectTagScanner.ProjectTagInfo {
    val memoryNames = extractMemoryNames(fullText)
    val memoryTypes = extractMemoryTypes(fullText)
    val fileTags = linkedSetOf<String>()
    val fileGlobalTags = linkedSetOf<String>()
    val fileMessageTags = linkedSetOf<String>()
    val fileResources = linkedSetOf<String>()
    val fileGlobalResources = linkedSetOf<String>()
    val fileUnitNames = linkedSetOf<String>()
    val fileSectionNames = linkedMapOf<String, MutableSet<String>>()
    val fileGlobalVariables = linkedSetOf<String>()
    val fileSectionDefines = linkedMapOf<String, MutableSet<String>>()
    val fileActionTags = linkedSetOf<String>()
    val fileUnitData = linkedMapOf<String, ProjectTagScanner.UnitBuildInfo>()

    var inCoreSection = false
    var inActionSection = false
    var currentSection = ""
    // 当前 [core] 节的单位建造信息（节尾/文件尾冲刷进 fileUnitData）
    var coreUnitName: String? = null
    var corePrice = ""
    var coreBuildSpeed = ""
    fullText.split('\n').forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) return@forEach

        val sectionMatch = sectionHeaderRegex.find(line)
        if (sectionMatch != null) {
            // 离开 core 节时冲刷已收集的单位建造信息
            if (inCoreSection && coreUnitName != null) {
                fileUnitData[coreUnitName!!] = ProjectTagScanner.UnitBuildInfo(corePrice, coreBuildSpeed)
                coreUnitName = null
                corePrice = ""
                coreBuildSpeed = ""
            }
            currentSection = sectionMatch.groupValues[1].trim().lowercase()
            inCoreSection = sectionToEnglish(sectionMatch.groupValues[1].trim())
                .equals("core", ignoreCase = true)
            localResourceSectionRegex.find(line)?.let { fileResources.add(it.groupValues[1].trim()) }
            globalResourceSectionRegex.find(line)?.let { fileGlobalResources.add(it.groupValues[1].trim()) }
            // 命名节（炮塔/抛射体/效果/行动/动画/贴花/附属/可建造）节名收集，供引用名补全
            ProjectTagScanner.parseNamedSectionLine(line)?.let { (base, name) ->
                fileSectionNames.getOrPut(base) { linkedSetOf() }.add(name)
            }
            // 行动标签范围：仅 行动/隐藏行动 节内的 tags 值（withActionTag 引用，非整文件 tags）
            inActionSection = ProjectTagScanner.parseNamedSectionLine(line)?.first
                ?.let { it == "action" || it == "hiddenaction" } ?: false
            return@forEach
        }

        // @define / @global 变量：@global 全局变量（项目级）、@define 按当前节归属（仅当前节+继承链可见）
        defineVarRegex.find(line)?.let { m ->
            val name = m.groupValues[2].trim()
            if (name.isNotBlank()) {
                if (m.groupValues[1].equals("global", ignoreCase = true)) {
                    // 全局变量和内存同口径：只在 [核心] 节里声明，继承链由 mergeCompletionSymbols 叠加
                    if (inCoreSection) fileGlobalVariables.add(name)
                } else {
                    fileSectionDefines.getOrPut(currentSection) { linkedSetOf() }.add(name)
                }
            }
            return@forEach
        }

        localTagRegex.find(line)?.let { m ->
            val isPureTagAttr = actionTagLineRegex.find(line) != null
            val values = splitValues(m.groupValues[1])
            if (isPureTagAttr) {
                // 纯 tags: 属性按节归属：核心节→单位标签，行动节→行动标签
                if (inCoreSection) fileTags.addAll(values)
                if (inActionSection) fileActionTags.addAll(values)
            } else {
                // temporarilyAddTags/临时标签添加：任意节，进单位标签（未限定范围）
                fileTags.addAll(values)
            }
        }
        globalTagRegex.find(line)?.let { m ->
            splitValues(m.groupValues[1]).forEach { fileGlobalTags.add(it) }
        }
        messageTagRegex.find(line)?.let { m ->
            splitValues(m.groupValues[1]).forEach { fileMessageTags.add(it) }
        }
        if (inCoreSection) {
            // 单位核心属性：name（单位名）/ price（价格）/ buildSpeed（建造速度），
            // 键名经 keyToEnglish 归一化后比较（中文「名称/价格/建造速度」走翻译库反查），不硬编码中文
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                val key = line.substring(0, colonIdx).trim()
                val keyEn = keyToEnglish(key)
                val value = line.substring(colonIdx + 1).trim()
                when {
                    keyEn.equals("name", ignoreCase = true) -> {
                        val names = splitValues(value)
                        fileUnitNames.addAll(names)
                        coreUnitName = names.firstOrNull() ?: coreUnitName
                    }
                    keyEn.equals("price", ignoreCase = true) ->
                        corePrice = value.substringBefore('#').trim()
                    keyEn.equals("buildspeed", ignoreCase = true) ->
                        coreBuildSpeed = value.substringBefore('#').trim()
                }
            }
        }
    }

    // 文件尾冲刷最后一个 [core] 节的单位建造信息
    if (inCoreSection && coreUnitName != null) {
        fileUnitData[coreUnitName!!] = ProjectTagScanner.UnitBuildInfo(corePrice, coreBuildSpeed)
    }

    return ProjectTagScanner.ProjectTagInfo(
        tags = fileTags,
        globalTags = fileGlobalTags,
        messageTags = fileMessageTags,
        resources = fileResources,
        globalResources = fileGlobalResources,
        memories = memoryNames,
        unitNames = fileUnitNames,
        references = emptyMap(),
        sectionNames = fileSectionNames.mapValues { it.value.toSet() },
        memoryTypes = memoryTypes,
        globalVariables = fileGlobalVariables,
        sectionDefines = fileSectionDefines.mapValues { it.value.toSet() },
        actionTags = fileActionTags,
        unitData = fileUnitData
    )
}

/**
 * 合并当前文件符号与继承链符号：
 * resources/globalResources/memories/memoryTypes/sectionDefines 取并集（Set/Map 去重，current 优先），
 * globalVariables 取并集（继承链文件的 @global 也可引用），其余字段沿用 current。
 */
fun mergeCompletionSymbols(
    current: ProjectTagScanner.ProjectTagInfo,
    chain: ProjectTagScanner.ProjectTagInfo?
): ProjectTagScanner.ProjectTagInfo {
    if (chain == null) return current
    return current.copy(
        resources = current.resources + chain.resources,
        globalResources = current.globalResources + chain.globalResources,
        memories = current.memories + chain.memories,
        sectionNames = mergeSectionNames(current.sectionNames, chain.sectionNames),
        memoryTypes = current.memoryTypes + chain.memoryTypes,
        globalVariables = current.globalVariables + chain.globalVariables,
        sectionDefines = mergeSectionDefines(current.sectionDefines, chain.sectionDefines),
        actionTags = current.actionTags + chain.actionTags,
        unitData = current.unitData + chain.unitData
    )
}

/** 合并两组节级局部变量（@define）：同节取并集 */
private fun mergeSectionDefines(
    current: Map<String, Set<String>>,
    extra: Map<String, Set<String>>?
): Map<String, Set<String>> {
    if (extra.isNullOrEmpty()) return current
    val result = current.toMutableMap()
    for ((section, names) in extra) {
        result[section] = (result[section] ?: emptySet()) + names
    }
    return result
}

/** 逗号分隔值拆分（去除行内注释） */
private fun splitValues(raw: String): List<String> {
    val commentIdx = raw.indexOf('#')
    val value = if (commentIdx >= 0) raw.substring(0, commentIdx) else raw
    return value.split(',').map { it.trim() }
        .filter { it.isNotBlank() && !it.startsWith("$") && !it.startsWith("@") }
}

/**
 * 提取单个文件的符号（内存变量/标签/资源/单位名/命名节名/全局变量/局部变量），供 EditorScreen 后台缓存。
 * 标签/全局标签/消息标签/单位名/全局变量（@global）合并 ProjectTagScanner 项目级缓存（跨文件引用合法，
 * 全局变量如 fw/also 在别的文件定义被大量 ${} 引用）；
 * 资源/全局资源/内存/命名节名/局部变量（@define，按节）仅当前文件（继承链部分由 mergeCompletionSymbols 叠加），
 * 避免节名引用（炮塔/效果/行动等 ref）提示项目里无关文件定义的节。
 */
fun extractFileSymbols(
    fullText: String,
    sectionToEnglish: (String) -> String = { it },
    keyToEnglish: (String) -> String = { it }
): ProjectTagScanner.ProjectTagInfo {
    val current = extractCurrentFileSymbols(fullText, sectionToEnglish, keyToEnglish)
    val cached = ProjectTagScanner.getCachedInfo()
    return current.copy(
        tags = (cached?.tags ?: emptySet()) + current.tags,
        globalTags = (cached?.globalTags ?: emptySet()) + current.globalTags,
        messageTags = (cached?.messageTags ?: emptySet()) + current.messageTags,
        unitNames = (cached?.unitNames ?: emptySet()) + current.unitNames,
        memoryTypes = current.memoryTypes + (cached?.memoryTypes ?: emptyMap()),
        unitData = current.unitData + (cached?.unitData ?: emptyMap())
    )
}

/**
 * @global/@define 变量值的额外补全域：单位名（项目单位 + 原版单位）。
 * 只在变量行冒号后的值位置追加，并且由调用方拼接在原有 if 域之后，保证排序低于原有补全域。
 */
private fun buildVariableUnitNameItems(
    context: android.content.Context,
    valuePrefix: String,
    prefixLength: Int,
    unitNames: Set<String>,
    unitData: Map<String, ProjectTagScanner.UnitBuildInfo>
): List<CompletionProvider.CompletionItem> {
    val vanilla = com.rwmodstudio.feature.completion.value.VanillaUnitsRepository.get(context)
    val ordered = (unitNames + vanilla)
        .map { it to completionMatchLevel(valuePrefix, it) }
        .filter { it.second > 0 }
        .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        .map { it.first }
        .distinct()
    return ordered.map { name ->
        val detail = if (name in vanilla && name !in unitNames) {
            com.rwmodstudio.feature.completion.value.ValueDescriptionRepository
                .lookup(context, "data.value.vanillaunit.$name") ?: "原版单位"
        } else {
            com.rwmodstudio.feature.completion.value.unitBuildDetail(unitData[name], "单位名")
        }
        CompletionProvider.CompletionItem(
            label = name,
            type = CompletionProvider.CompletionType.VALUE,
            detail = detail,
            insertText = name,
            valuePrefixLength = prefixLength,
            valueType = "unitref"
        )
    }
}

/** 合并两组命名节名：同基名取并集 */
private fun mergeSectionNames(
    current: Map<String, Set<String>>,
    extra: Map<String, Set<String>>?
): Map<String, Set<String>> {
    if (extra.isNullOrEmpty()) return current
    val result = current.toMutableMap()
    for ((base, names) in extra) {
        result[base] = (result[base] ?: emptySet()) + names
    }
    return result
}

/**
 * 从继承链合并行里取出与 [sectionName] 同名节已出现的键集合（归一化小写）。
 * 按 `[节]` 头切分，节名经 [normalizeSection] 归一比对；键取第一个 `:`/`=` 前的部分，
 * 跳过注释、指令行与多行值块内容。抽成顶层纯函数便于 JVM 单测。
 */
internal fun collectSectionKeysFromMergedLines(
    lines: List<String>,
    sectionName: String,
    normalizeSection: (String) -> String
): Set<String> {
    val target = normalizeSection(sectionName)
    val keys = mutableSetOf<String>()
    var inTarget = false
    var inValueBlock = false
    for (raw in lines) {
        val t = raw.trim()
        if (t.startsWith("[") && t.endsWith("]")) {
            inTarget = normalizeSection(t.removeSurrounding("[", "]").trim()) == target
            inValueBlock = false
            continue
        }
        if (!inTarget || t.isEmpty()) continue
        if (inValueBlock) {
            if (t.startsWith("\"\"\"")) inValueBlock = false
            continue
        }
        if (t.startsWith(";") || t.startsWith("#") || t.startsWith("//")) continue
        val sepIdx = t.indexOfFirst { it == ':' || it == '=' }
        if (sepIdx <= 0) continue
        val key = t.substring(0, sepIdx).trim()
        if (key.isEmpty() || key.startsWith("@") || key.contains(' ')) continue
        keys.add(key.lowercase())
        val rest = t.substring(sepIdx + 1).trim()
        if (rest.startsWith("\"\"\"") && rest.substring(3).indexOf("\"\"\"") < 0) inValueBlock = true
    }
    return keys
}

/**
 * 解析「键: 值」行：取第一个 ':' 切分键名与值前缀（INI 键名不含冒号）。
 * 值内可含 ':'（如 ROOT:、CUSTOM:），因此不能取最后一个冒号。
 */
internal fun splitKeyValueLine(line: String): Pair<String, String> {
    val colonIdx = line.indexOf(':')
    return if (colonIdx >= 0) {
        line.substring(0, colonIdx).trim() to line.substring(colonIdx + 1)
    } else {
        "" to ""
    }
}

/**
 * 判断光标是否处于某属性 `key:"""` 多行值块内，若是返回该块归属的属性键名（原样，可能是中文 复制与）。
 * 例如：
 * ```
 * 复制与:"""
 * 战力模块.ini,
 * ROOT:/建造单位/.../中级建造模块.ini,
 * """            ← 光标若在这之前（块内），返回「复制与」
 * ```
 * 仅在归属块确实已开启、且光标不在开启那行本身（应允许开行 `复制与:"""` 走单行补全）时返回。
 */
internal fun multilineValueOwnerKey(textBeforeCursor: String): String? {
    val lines = textBeforeCursor.split('\n')
    var inValue = false
    var owner: String? = null
    var openIdx = -1
    for ((idx, raw) in lines.withIndex()) {
        val t = raw.trim()
        if (inValue) {
            // 块内：遇到独立 `"""` 结束行则闭合
            if (t == "\"\"\"") {
                inValue = false
                owner = null
            }
        } else {
            // 块外：`key:"""` 开启新块
            val ci = t.indexOf(':')
            if (ci > 0 && t.substring(ci + 1).trim() == "\"\"\"") {
                owner = t.substring(0, ci).trim()
                inValue = true
                openIdx = idx
            }
        }
    }
    // 光标所在行即开启行（`复制与:"""`）时交给单行补全处理，不算多行块
    return if (inValue && openIdx >= 0 && openIdx < lines.lastIndex) owner else null
}

/**
 * 计算 ':' 后当前可替换的片段：以 ,、，、空格、Tab、( 为分隔，取最后一个分隔符之后的部分。
 *
 * @param splitOnSpace 是否把空格/Tab 也当分隔符。默认 true（多数值：值与值之间用逗号分隔，
 * 空格不是合法分隔符，打了空格只是"开始下一段"的手势）。
 * 传 false 用于「段内空格是合法语法」的键 —— 目前只有 `定义单位内存`（`类型 变量名, 类型 变量名`）：
 * 那里的空格是「类型」与「变量名」之间的分隔，不能当成"换下一段"。
 */
internal fun replaceableValuePrefix(rawValuePrefix: String, splitOnSpace: Boolean = true): String {
    // 分隔符只认英文符号：中文逗号/括号不是 ini 语法的一部分，不能当成英文符号切分值片段
    val delimiters = if (splitOnSpace) charArrayOf(',', ' ', '\t', '(') else charArrayOf(',', '(')
    val lastDelimIdx = rawValuePrefix.lastIndexOfAny(delimiters)
    return if (lastDelimIdx >= 0) rawValuePrefix.substring(lastDelimIdx + 1) else rawValuePrefix
}

/**
 * 剥掉值前缀首尾的三引号边界（单行写完的多行值块 `复制与:"""a.ini,ROOT:/b.ini"""`）。
 * 不剥的话引号会混进"已输入前缀"，导致文件/路径类补全一条都匹配不到（弹窗空白）。
 * 只剥边界上的整组 `"""`，值中间的引号不动。
 */
internal fun stripTripleQuotes(rawValuePrefix: String): String {
    val start = rawValuePrefix.trimStart()
    val head = if (start.startsWith("\"\"\"")) start.removePrefix("\"\"\"") else start
    val tail = head.trimEnd()
    return if (tail.endsWith("\"\"\"")) tail.removeSuffix("\"\"\"") else head
}

/**
 * 括号内只显示值结果的早退条件：值上下文 + 光标在未闭合括号内，
 * 且（函数命中参数表，或当前无输入前缀）。命中时跳过通用 KEY/翻译库兜底，避免刷全表。
 */
internal fun shouldReturnValueOnlyInParens(
    keyPart: String,
    insideParens: Boolean,
    knownParamFunction: Boolean,
    rawPrefixEmpty: Boolean
): Boolean = keyPart.isNotEmpty() && insideParens && (knownParamFunction || rawPrefixEmpty)

/**
 * 空值未知键兜底抑制：值上下文、无输入前缀且值补全无结果时不再刷全表。
 * 有输入前缀时仍走按前缀过滤的通用 KEY/翻译库兜底。
 */
internal fun shouldSuppressEmptyValueFallback(
    keyPart: String,
    rawPrefixEmpty: Boolean,
    valueResultsEmpty: Boolean
): Boolean = keyPart.isNotEmpty() && rawPrefixEmpty && valueResultsEmpty

/**
 * 值片段早退：值上下文、值补全有结果时，只显示值补全结果，跳过通用 KEY/翻译库兜底
 * （避免刷全表/无关项）。
 * 条件（满足其一即早退，不再要求值片段非空）：
 * - 光标紧跟触发符（rawPrefix 为空）——冒号后空值但值补全已有结果（如
 *   也可以使用单位参考触发或队列操作: 补单位标记、自动触发: 补 真/假/if）→ 直接返回 valueResults；
 * - 值片段为带点引用（如 自身资源.g / 当前动作目标.g / 内存.d），即使点后已输入前缀也只显示对应值补全。
 * 有输入前缀且非带点（如 自动触发: 自）时不早退，仍走按前缀过滤的通用 KEY/翻译库兜底。
 */
internal fun shouldReturnValueOnlyForValueFragment(
    rawPrefixEmpty: Boolean,
    valuePrefixNotEmpty: Boolean,
    valueResultsNotEmpty: Boolean,
    valuePrefixDotted: Boolean = false
): Boolean = valueResultsNotEmpty && (rawPrefixEmpty || valuePrefixDotted)

/**
 * 值补全翻译库桥接校验：仅当 label 确实存在于翻译库 key 集合（且长度 > 1）时，
 * 才为该值补全项补一个「翻译库」KEY 项（解决 自身资源 这类词来源/排序问题）。
 * 不在字典的值（如自定义资源名）保持 Provider 的 VALUE 来源，避免误标「翻译库」。
 */
internal fun shouldBridgeToTranslationLibrary(label: String, dictKeys: Set<String>): Boolean =
    label.length > 1 && label in dictKeys

/**
 * 同名去重：补全表（非 VALUE：用户表/原生表/翻译库）优先于值补全（VALUE）。
 * 仅当 valueResults 非空且存在同 label 的非 VALUE 项时，丢弃该 VALUE 项；无碰撞原样返回。
 */
internal fun dedupeValueByKeyPriority(
    valueResults: List<CompletionProvider.CompletionItem>,
    all: List<CompletionProvider.CompletionItem>
): List<CompletionProvider.CompletionItem> {
    if (valueResults.isEmpty()) return all
    val keyLabels = all.filter { it.type != CompletionProvider.CompletionType.VALUE }.map { it.label }.toSet()
    if (keyLabels.isEmpty()) return all
    return all.filterNot { it.type == CompletionProvider.CompletionType.VALUE && it.label in keyLabels }
}

/**
 * 排序：与值补全（VALUE）同名的项按 valueOrder 的原始顺序置顶，恢复 `真/假/if/and/or` 等靠前。
 * 组：VALUE→0；label 命中 valueOrder→1（按 valueOrder 索引）；普通键→2；values/特定值→3；同键稳定排序。
 */
internal fun orderByValueCollision(
    items: List<CompletionProvider.CompletionItem>,
    valueOrder: List<String>
): List<CompletionProvider.CompletionItem> {
    if (valueOrder.isEmpty()) return items
    val valueIndex = valueOrder.withIndex().associate { it.value to it.index }
    fun group(item: CompletionProvider.CompletionItem): Int = when {
        item.type == CompletionProvider.CompletionType.VALUE -> 0
        item.label in valueIndex -> 1
        item.category.any { it == "values" || it == "特定值" } -> 3
        else -> 2
    }
    return items.sortedWith(
        compareBy<CompletionProvider.CompletionItem>({ group(it) }, { valueIndex[it.label] ?: 0 })
    )
}

/**
 * 值上下文（行内已有 键:）过滤：只保留值形态的补全项——VALUE、formatCategory=values/特定值、
 * 翻译库兜底。属性/空值属性一类的键形态一律剔除。
 *
 * 不能按 [CompletionItem.category] 判断：category 是补全分类（节名），会混入 values 这个
 * 「非真实节」别名——「增加资源」既是 [action] 的属性（空值属性，插 `增加资源:`），又出现在
 * 产生单位 values 分类里，按 category 判断会让它在 `用逻辑设置资源:资源` 这种值位置冒出来。
 * 产生单位括号内的 `增加资源=` 由 UnitSpawnCompletionProvider 按 spawnUnits 数据提供，
 * 与这条同名属性是两回事，不靠这里保留。
 */
internal fun filterValueContextItems(
    items: List<CompletionProvider.CompletionItem>
): List<CompletionProvider.CompletionItem> {
    return items.filter { item ->
        item.type == CompletionProvider.CompletionType.VALUE ||
                item.category.any { it == "翻译库" } ||
                item.formatCategory == "values" ||
                item.formatCategory == "特定值"
    }.map { item ->
        // 值上下文：被保留的 KEY 项此时用作「值」，插入文本不应再带「键:」冒号。
        // 例如 生命值(maxHp) 同时属于核心节（category=核心，formatCategory=空值属性→insertText=「生命值:」）
        // 与 setUnitStats 值（category=特定值），因含 特定值 被保留，但插入时应只插「生命值」（去尾冒号）。
        if (item.type == CompletionProvider.CompletionType.KEY && item.insertText.endsWith(":")) {
            item.copy(insertText = item.insertText.dropLast(1))
        } else item
    }
}

/** 逻辑入口 token：if/真/假 及英文 true/false，同一逻辑布尔值内只出现一次 */
internal val LOGIC_ENTRY_TOKENS = setOf("if", "真", "假", "true", "false")

/** 逻辑值运算符（二元，需要左右操作数） */
internal val OPERATOR_ITEMS = setOf("+", "-", "*", "/", "<", ">", "<=", ">=", "==", "!=", "%")

/** 逻辑值里的纯语法项：关键字 + 布尔常量 + 运算符 */
internal val LOGIC_SYNTAX_ITEMS = OPERATOR_ITEMS + setOf("真", "假", "true", "false", "if", "and", "or", "not")

/** 表达式起始关键字（if/真/假/not 等）：仅表达式开头合法，完整值后不再提示 */
internal val LOGIC_STARTERS = setOf("if", "真", "假", "true", "false", "not")

/** 逻辑组合关键字 */
internal val LOGIC_KEYWORDS = setOf("if", "and", "or", "not")

/** 逻辑连接符（二元中缀，如 `条件A and 条件B`）；与 LOGIC_KEYWORDS 同源但专指连接用途 */
internal val LOGIC_CONNECTORS = setOf("and", "or")

/** 布尔值字面量（真/假），非逻辑表达式；and/or 连接符在其后不再提示 */
internal val LOGIC_BOOLEAN_VALUES = setOf("true", "false", "真", "假")

/**
 * 判断当前行值部分（第一个 : 之后）去尾空白后的最后一个 token 是否为逻辑关键字
 * （if/and/or/not 或布尔字面量 真/假/true/false）。
 * 关键字后是操作数位置，不再提示 真/假/if/and/or/not 与运算符等语法项（由上游 filterLogicSyntaxItems 移除）；
 * 末尾为闭合调用/资源访问/关键字后已有内容等不算关键字，保留语法项与连接符提示。
 */
internal fun valueEndsWithLogicKeyword(lineBeforeCursor: String): Boolean {
    val colonIdx = lineBeforeCursor.indexOf(':')
    if (colonIdx < 0) return false
    val value = lineBeforeCursor.substring(colonIdx + 1).trimEnd()
    val lastToken = value.substringAfterLast(' ', "").trim()
    if (lastToken.isEmpty()) return false
    return lastToken.lowercase() in LOGIC_KEYWORDS || lastToken in LOGIC_BOOLEAN_VALUES
}

/**
 * 判断光标前的值部分最后一个 token 是否为完整操作数（决定是否提示运算符补全）。
 * 运算符是二元的，需要左操作数：表达式开头/关键字后/点后/另一个运算符后都不提示运算符。
 */
internal fun hasCompleteValueBeforeCursor(lineBeforeCursor: String): Boolean {
    val colonIdx = lineBeforeCursor.indexOf(':')
    if (colonIdx < 0) return false
    val value = lineBeforeCursor.substring(colonIdx + 1).trimEnd()
    val lastToken = value.substringAfterLast(' ', "").trim()
    if (lastToken.isEmpty()) return false
    if (lastToken.lowercase() in LOGIC_SYNTAX_ITEMS) return false
    val last = lastToken.last()
    // 中文标点不是 ini 语法的一部分：既不当成英文分隔符，也不当作"已完成的值"
    if (last == '，' || last == '：' || last == '（' || last == '）' || last == '；') return false
    if (last == '.' || last == '(' || last == ',' || last == '=' ||
        last == '+' || last == '-' || last == '*' || last == '/' || last == '<' || last == '>' || last == '%') {
        return false
    }
    return true
}

/** 值上下文最终过滤：suppress 时移除逻辑值语法项（真/假/if/and/or/not/运算符） */
internal fun filterLogicSyntaxItems(
    items: List<CompletionProvider.CompletionItem>,
    suppress: Boolean
): List<CompletionProvider.CompletionItem> {
    if (!suppress) return items
    return items.filterNot { it.label.lowercase() in LOGIC_SYNTAX_ITEMS }
}

/** 运算符过滤：includeOperators 为 false 时移除运算符项（二元运算符需要左操作数） */
internal fun filterOperatorItems(
    items: List<CompletionProvider.CompletionItem>,
    includeOperators: Boolean
): List<CompletionProvider.CompletionItem> {
    if (includeOperators) return items
    return items.filterNot { it.label.lowercase() in OPERATOR_ITEMS }
}

/** 完整值后过滤：表达式起始关键字（if/真/假/not/true/false）不再提示，只留组合/运算符/值 */
internal fun filterStartersAfterValue(
    items: List<CompletionProvider.CompletionItem>,
    afterCompleteValue: Boolean
): List<CompletionProvider.CompletionItem> {
    if (!afterCompleteValue) return items
    return items.filterNot { it.label.lowercase() in LOGIC_STARTERS }
}

/**
 * 判断当前行值部分（第一个 : 之后）是否已含逻辑入口 token（if/真/假/true/false）。
 * 一旦出现，后续不再提示入口 token，只续写条件/运算符。
 */
internal fun logicValueHasEntryToken(lineBeforeCursor: String): Boolean {
    val colonIdx = lineBeforeCursor.indexOf(':')
    if (colonIdx < 0) return false
    val value = lineBeforeCursor.substring(colonIdx + 1)
    if (Regex("""\b(if|true|false)\b""", RegexOption.IGNORE_CASE).containsMatchIn(value)) return true
    // 真/假：前后为非字母数字/汉字（或边界），避免命中中文词内嵌
    val boundary = Regex("""(^|[^0-9A-Za-z\u4e00-\u9fff])(真|假)([^0-9A-Za-z\u4e00-\u9fff]|$)""")
    return boundary.containsMatchIn(value)
}

/** 值上下文最终过滤：suppress 时移除逻辑入口 token（if/真/假/true/false），否则原样返回 */
internal fun filterLogicEntryTokens(
    items: List<CompletionProvider.CompletionItem>,
    suppressEntryTokens: Boolean
): List<CompletionProvider.CompletionItem> {
    if (!suppressEntryTokens) return items
    return items.filterNot { it.label.lowercase() in LOGIC_ENTRY_TOKENS }
}