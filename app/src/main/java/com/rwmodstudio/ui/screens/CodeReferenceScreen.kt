package com.rwmodstudio.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.rwmodstudio.ui.theme.AppCodeFontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.rwmodstudio.core.SettingsManager
import com.rwmodstudio.core.translation.TranslationEngine
import com.rwmodstudio.feature.completion.startsWithEnglishLetter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import com.rwmodstudio.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CodeReferenceScreen(inlineMode: Boolean = false, userCompletions: List<CustomCompletion> = emptyList()) {
    val context = LocalContext.current
    val engine = remember { TranslationEngine.getInstance() }
    var loaded by remember { mutableStateOf(false) }
    val restoredSearchQuery = remember { SettingsManager.codeRefSearchQuery }
    var searchQuery by rememberSaveable { mutableStateOf(restoredSearchQuery) }
    var searchQueryChanged by remember { mutableStateOf(false) }
    var expandedCategory by rememberSaveable {
        mutableStateOf(SettingsManager.codeRefExpandedCategory.takeIf { it.isNotEmpty() })
    }
    var detailItem by remember { mutableStateOf<CustomCompletion?>(null) }

    val localUserItems = remember { loadUserItems() }
    val userItems = if (userCompletions.isNotEmpty()) userCompletions else localUserItems
    var nativeItems by remember { mutableStateOf(listOf<CustomCompletion>()) }
    var extraItems by remember { mutableStateOf(listOf<CustomCompletion>()) }

    LaunchedEffect(Unit) {
        if (!engine.isLoaded) engine.load(context)
        nativeItems = loadNativeItems().ifEmpty {
            val generated = generateNativeItems(engine)
            saveNativeCompletions(generated)
            SettingsManager.writeVerifyCode(SettingsManager.VERIFY_NATIVE_COMPLETIONS, SettingsManager.NATIVE_COMPLETIONS_VERIFY_CODE)
            generated
        }
        extraItems = loadExtraItemsVerified(context, engine)
        loaded = true
    }

    if (!loaded) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = RustedPrimary) }; return }

    // 用户表 > 原生表 > 附件表：同名项以优先级高者为准
    val mergedItems by remember(userItems, nativeItems, extraItems) {
        derivedStateOf {
            val userByName = userItems.associateBy { it.name }
            val nativeByName = nativeItems.associateBy { it.name }
            userItems + nativeItems.filter { it.name !in userByName } + extraItems.filter { it.name !in userByName && it.name !in nativeByName }
        }
    }
    val userNames by remember(userItems) { derivedStateOf { userItems.map { it.name }.toSet() } }

    val q = searchQuery.trim().lowercase()
    // 双语匹配：搜索词首字符是英文字母 → 搜英文名字段，否则搜中文名字段（原行为不变）
    val searchInEnglish = startsWithEnglishLetter(q)
    val filteredItems = remember(mergedItems, q, searchInEnglish) {
        if (q.isEmpty()) mergedItems
        else {
            // 「完全匹配优先」排序：名称 完全相等(3) > 前缀命中(2) > 子串包含(1) > 仅其它字段命中(0)
            fun namePriority(it: CustomCompletion): Int {
                val n = (if (searchInEnglish) it.nameEn else it.name).lowercase()
                return when {
                    n == q -> 3
                    n.startsWith(q) -> 2
                    n.contains(q) -> 1
                    else -> 0
                }
            }
            mergedItems.filter {
                if (searchInEnglish) {
                    it.nameEn.lowercase().contains(q) ||
                    it.descEn.lowercase().contains(q) ||
                    it.valueEn.lowercase().contains(q) ||
                    it.detailEn.lowercase().contains(q) ||
                    it.exampleEn.lowercase().contains(q) ||
                    it.category.any { c -> c.lowercase().contains(q) }
                } else {
                    it.name.lowercase().contains(q) ||
                    it.desc.lowercase().contains(q) ||
                    it.value.lowercase().contains(q) ||
                    it.detail.lowercase().contains(q) ||
                    typeDisplayName(it.detail).lowercase().contains(q) ||
                    typeDisplayName(it.detailEn).lowercase().contains(q) ||
                    it.category.any { c -> c.lowercase().contains(q) }
                }
            }.sortedByDescending { namePriority(it) }
        }
    }

    // 按 category 分组；多分类项会同时出现在多个分类中，空 category 归入“其他”
    val grouped by remember(filteredItems) {
        derivedStateOf {
            filteredItems
                .flatMap { item ->
                    item.category.filter { it.isNotBlank() }
                        .ifEmpty { listOf("其他") }
                        .map { it to item }
                }
                .groupBy({ it.first }, { it.second })
                .mapValues { it.value.distinctBy { item -> item.name } }
                .toSortedMap()
        }
    }

    // ===== 搜索态：按分类折叠展示 =====
    // searchGroups：仅含匹配到的代码；分类顺序 = 组内最佳名次（排第一的代码所在分类排最前），组内保持 filteredItems 的搜索排序
    val searchGroups: Map<String, List<CustomCompletion>> = remember(filteredItems, q) {
        if (q.isEmpty()) emptyMap() else groupSearchResults(filteredItems)
    }
    // 搜索专用展开状态（与浏览模式的 expandedCategory 互不影响）：换搜索词时重置为默认展开「匹配度最高的代码」所在分类
    var searchExpandedCategory by remember(q) {
        mutableStateOf(
            SettingsManager.codeRefSearchExpandedCategory.takeIf { q.isNotEmpty() && it in searchGroups.keys }
                ?: searchGroups.keys.firstOrNull()
        )
    }
    LaunchedEffect(searchExpandedCategory) {
        SettingsManager.codeRefSearchExpandedCategory = searchExpandedCategory ?: ""
    }
    // 搜索列表在换搜索词时回到顶部；首次进入恢复上次保存的搜索滚动位置
    val restoredSearchQ = remember { restoredSearchQuery.trim().lowercase() }
    val searchItemCount = searchGroups.size + (searchExpandedCategory?.let { searchGroups[it]?.size } ?: 0)
    val searchListState = remember(q) {
        if (!searchQueryChanged && q == restoredSearchQ) {
            val maxIndex = (searchItemCount - 1).coerceAtLeast(0)
            LazyListState(
                firstVisibleItemIndex = SettingsManager.codeRefSearchScrollIndex.coerceIn(0, maxIndex),
                firstVisibleItemScrollOffset = SettingsManager.codeRefSearchScrollOffset
            )
        } else LazyListState()
    }

    // ===== 平板横屏：左列表 + 右详情（详情不再弹窗）=====
    // 分栏只看「平板模式」开关，跟横竖屏无关：开着就左栏+右内容，关掉就是原来的单列
    val isSplit = com.rwmodstudio.core.SettingsManager.devTabletMode

    // 浏览列表滚动位置持久化：按全量分类数据计算上限，展开分类失效或数据变化时索引自动夹紧
    val browseCategoryItemCounts = remember(mergedItems) {
        mergedItems.flatMap { item ->
            item.category.filter { it.isNotBlank() }
                .ifEmpty { listOf("其他") }
                .distinct()
                .map { it to item.name }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.distinct().size }
    }
    val browseItemCount = browseCategoryItemCounts.size + (expandedCategory?.let { browseCategoryItemCounts[it] } ?: 0)
    val browseListState = rememberLazyListState(
        initialFirstVisibleItemIndex = SettingsManager.codeRefBrowseScrollIndex.coerceIn(0, (browseItemCount - 1).coerceAtLeast(0)),
        initialFirstVisibleItemScrollOffset = SettingsManager.codeRefBrowseScrollOffset
    )
    // 持久化的分类已不存在时自动清理，避免卡在已失效的展开状态
    LaunchedEffect(browseCategoryItemCounts) {
        if (expandedCategory != null && expandedCategory !in browseCategoryItemCounts) {
            expandedCategory = null
            SettingsManager.codeRefExpandedCategory = ""
        }
    }
    val latestBrowseListState by rememberUpdatedState(browseListState)
    val latestSearchListState by rememberUpdatedState(searchListState)
    LaunchedEffect(browseListState) {
        snapshotFlow { browseListState.firstVisibleItemIndex to browseListState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collectLatest { (index, offset) ->
                delay(300)
                SettingsManager.codeRefBrowseScrollIndex = index
                SettingsManager.codeRefBrowseScrollOffset = offset
            }
    }
    LaunchedEffect(searchListState) {
        snapshotFlow { searchListState.firstVisibleItemIndex to searchListState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collectLatest { (index, offset) ->
                delay(300)
                SettingsManager.codeRefSearchScrollIndex = index
                SettingsManager.codeRefSearchScrollOffset = offset
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            SettingsManager.codeRefBrowseScrollIndex = latestBrowseListState.firstVisibleItemIndex
            SettingsManager.codeRefBrowseScrollOffset = latestBrowseListState.firstVisibleItemScrollOffset
            SettingsManager.codeRefSearchScrollIndex = latestSearchListState.firstVisibleItemIndex
            SettingsManager.codeRefSearchScrollOffset = latestSearchListState.firstVisibleItemScrollOffset
        }
    }

    fun updateExpandedCategory(category: String?) {
        expandedCategory = category
        SettingsManager.codeRefExpandedCategory = category ?: ""
    }

    @Composable
    fun ListBody() {
    Column(Modifier.fillMaxSize().background(RustedBackground)) {
        CodeRefSearchBar(
            query = searchQuery,
            onQueryChange = {
                searchQueryChanged = true
                searchQuery = it
                SettingsManager.codeRefSearchQuery = it
            },
            onClear = {
                searchQueryChanged = true
                searchQuery = ""
                SettingsManager.codeRefSearchQuery = ""
            }
        )

        when {
            q.isNotEmpty() -> {
                Box(Modifier.weight(1f)) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = searchListState,
                        contentPadding = PaddingValues(vertical = 4.dp)
                    ) {
                        if (filteredItems.isEmpty()) {
                            item { Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) { Text("无匹配", fontSize = 14.sp, color = RustedOnBackground.copy(alpha = 0.4f)) } }
                        } else {
                            // 只列有匹配项的分类，默认只展开排名第一的代码所在分类，点分类才展开其中的匹配代码
                            searchGroups.forEach { (category, items) ->
                                item(key = "search_cat_$category") {
                                    Column {
                                        CategoryDisclosureRow(
                                            category = category,
                                            count = items.size,
                                            expanded = searchExpandedCategory == category,
                                            onClick = { searchExpandedCategory = if (searchExpandedCategory == category) null else category }
                                        )
                                        HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.08f))
                                    }
                                }
                                if (searchExpandedCategory == category) {
                                    items(items, key = { "search_item_${category}_${it.name}" }) { item ->
                                        Column {
                                            CompletionItemRow(item = item, isUser = item.name in userNames, onClick = { detailItem = item })
                                            HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.08f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // 展开分类时底部悬浮「收起」胶囊（与浏览模式一致）
                    searchExpandedCategory?.let { cat ->
                        FloatingCollapsePill(
                            category = cat,
                            onCollapse = { searchExpandedCategory = null },
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)
                        )
                    }
                }
            }
            else -> {
                Box(Modifier.weight(1f)) {
                    LazyColumn(Modifier.fillMaxSize(), state = browseListState, contentPadding = PaddingValues(vertical = 4.dp)) {
                        grouped.entries.sortedBy { it.key }.forEach { (category, items) ->
                            item(key = "cat_$category") {
                                Column {
                                    CategoryDisclosureRow(
                                        category = category,
                                        count = items.size,
                                        expanded = expandedCategory == category,
                                        onClick = { updateExpandedCategory(if (expandedCategory == category) null else category) }
                                    )
                                    HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.08f))
                                }
                            }
                            if (expandedCategory == category) {
                                items(items, key = { it.name }) { item ->
                                    Column {
                                        CompletionItemRow(item = item, isUser = item.name in userNames, onClick = { detailItem = item })
                                        HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.08f))
                                    }
                                }
                            }
                        }
                    }
                    // 展开分类时底部悬浮「收起」胶囊：随时拇指可及，无需滑回顶部
                    expandedCategory?.let { cat ->
                        FloatingCollapsePill(
                            category = cat,
                            onCollapse = { updateExpandedCategory(null) },
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)
                        )
                    }
                }
            }
        }
    }
    }

    if (isSplit) {
        Row(Modifier.fillMaxSize().background(RustedBackground)) {
            Box(Modifier.weight(1f)) { ListBody() }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                val item = detailItem
                if (item == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("点左侧条目查看详情", fontSize = 13.sp, color = RustedOnBackground.copy(alpha = 0.4f))
                    }
                } else {
                    CodeRefDetailPanel(item = item, onClose = { detailItem = null }, modifier = Modifier.fillMaxSize())
                }
            }
        }
    } else {
        ListBody()
    }

    // 条目详情弹窗（仅竖屏）：横屏时详情显示在右栏
    if (!isSplit) detailItem?.let { item ->
        Dialog(onDismissRequest = { detailItem = null }) {
            CodeRefDetailPanel(
                item = item,
                onClose = { detailItem = null },
                modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(max = 560.dp)
            )
        }
    }


}

/** 代码表查看时把原始类型名转为中文显示；只影响展示和中文搜索，不改存储值 */
internal fun typeDisplayName(detail: String): String {
    val raw = detail.trim()
    if (raw.isEmpty()) return ""
    if (raw.any { it.code in 0x4E00..0x9FFF }) return raw
    val key = raw.lowercase()
    TYPE_DISPLAY_ZH[key]?.let { return it }
    val separators = listOf("/", "|")
    if (separators.any { it in key }) {
        val parts = key.split('/', '|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isNotEmpty() && parts.all { it in TYPE_DISPLAY_ZH }) {
            return parts.joinToString("/") { TYPE_DISPLAY_ZH.getValue(it) }
        }
    }
    return "其他类型"
}

private val TYPE_DISPLAY_ZH: Map<String, String> = mapOf(
    "action ids" to "动作编号",
    "action ref" to "动作引用",
    "action refs" to "动作引用",
    "actions" to "动作列表",
    "addenergy" to "添加能量",
    "animation id" to "动画编号",
    "animation ref" to "动画引用",
    "array memory name" to "数组内存名",
    "attachment ids" to "附属编号",
    "bool" to "布尔",
    "bool -?" to "布尔",
    "bool/effect" to "布尔/特效",
    "bool/int" to "布尔/整数",
    "bool/string" to "布尔/文本",
    "boolean" to "布尔",
    "color" to "颜色",
    "color hex" to "十六进制颜色",
    "colour" to "颜色",
    "customprice" to "自定义价格",
    "customresource" to "自定义资源",
    "decal refs" to "贴花引用",
    "defineunitmemory" to "单位内存定义",
    "display type" to "显示类型",
    "dynamic" to "动态值",
    "dynamic resources" to "动态资源",
    "effect" to "特效",
    "effect ref" to "特效引用",
    "effect ref list" to "特效引用列表",
    "effect(s) ref" to "特效引用",
    "effects" to "特效列表",
    "enum" to "枚举",
    "event" to "事件",
    "fields" to "字段",
    "fields values" to "字段值",
    "file (image)" to "图片文件",
    "file(s) (ini)" to "配置文件",
    "float" to "浮点数",
    "float / s" to "浮点数/秒",
    "float/time" to "浮点数/时间",
    "image" to "图片",
    "images" to "图片",
    "int" to "整数",
    "int / price" to "整数/价格",
    "int/string" to "整数/文本",
    "integer" to "整数",
    "ints" to "整数",
    "key value pairs" to "键值对",
    "key-value" to "键值对",
    "leg ref" to "腿部引用",
    "leg/arm" to "腿部/手臂",
    "list" to "列表",
    "localestring" to "本地化文本",
    "logic" to "逻辑布尔值",
    "logic boolean" to "逻辑布尔值",
    "logicboolean" to "逻辑布尔值",
    "logicnumber" to "逻辑数值",
    "marker" to "标记",
    "marker ref" to "标记引用",
    "memory" to "内存",
    "message tag" to "消息标签",
    "movementtypes" to "移动类型",
    "normal|displacement" to "普通/位移",
    "number" to "数值",
    "point" to "坐标",
    "point3d" to "三维坐标",
    "preset effects" to "预设特效",
    "price" to "价格",
    "price(s)" to "价格",
    "projectile ref" to "抛射体引用",
    "relation" to "阵营关系",
    "resource" to "资源",
    "resource ref" to "资源引用",
    "resourceref" to "资源引用",
    "resources" to "资源",
    "sound ref" to "音效引用",
    "sound(s)" to "音效引用",
    "string" to "文本",
    "string(s)" to "文本",
    "strings(s)" to "文本",
    "tag list" to "标签列表",
    "tag ref" to "标签引用",
    "tags" to "标签",
    "teamrelation" to "阵营关系",
    "time" to "时间",
    "time (seconds)" to "时间（秒）",
    "turret" to "炮塔",
    "turret ref" to "炮塔引用",
    "unit ref" to "单位引用",
    "unit ref/marker" to "单位引用/标记",
    "unit types" to "单位类型",
    "unitref" to "单位引用",
    "unitref/unittype" to "单位引用/单位类型",
    "unittypes" to "单位类型",
    "use type" to "使用类型"
)

@Composable
private fun CodeRefDetailPanel(item: CustomCompletion, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val tc = when (item.detail) { "bool" -> RustedPrimary; "float", "int" -> RustedSecondary; "string" -> RustedAccent; else -> RustedOnBackground.copy(alpha = 0.3f) }
    val typeText = typeDisplayName(item.detail)
    Surface(
        modifier,
        shape = RoundedCornerShape(16.dp),
        color = RustedSurface,
        border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.10f))
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(tc))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.displayPrimary(), fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = AppCodeFontFamily, color = RustedOnBackground)
                    val secondary = item.displaySecondary()
                    if (secondary.isNotEmpty()) Text(secondary, fontSize = 12.sp, fontFamily = AppCodeFontFamily, color = RustedOnBackground.copy(alpha = 0.5f))
                    if (typeText.isNotEmpty()) Text(typeText, fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.5f))
                }
                IconButton(onClick = onClose, Modifier.size(32.dp)) { Icon(Icons.Default.Close, null, Modifier.size(20.dp), tint = RustedOnBackground.copy(alpha = 0.5f)) }
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.08f))
            Spacer(Modifier.height(10.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (typeText.isNotEmpty() || item.category.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (typeText.isNotEmpty()) {
                            DetailChip {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(5.dp).clip(RoundedCornerShape(3.dp)).background(tc))
                                    Text(typeText, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.6f))
                                }
                            }
                        }
                        item.category.take(2).forEach { c ->
                            DetailChip { Text(c, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.6f)) }
                        }
                    }
                }
                if (item.desc.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("说明", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = RustedPrimary)
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer { Text(item.desc, fontSize = 14.sp, color = RustedOnBackground, lineHeight = 20.sp) }
                }
            }
            if (item.example.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("示例", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = RustedPrimary, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { clipboard.setPrimaryClip(ClipData.newPlainText(item.name, completionFormatInsert(item))) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) { Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp), tint = RustedSecondary); Spacer(Modifier.width(4.dp)); Text("复制代码", fontSize = 11.sp, color = RustedSecondary) }
                }
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(
                            text = item.example,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(RustedBackground).padding(10.dp),
                            fontSize = 12.sp,
                            fontFamily = AppCodeFontFamily,
                            color = RustedSecondary.copy(alpha = 0.9f),
                            lineHeight = 18.sp
                        )
                    }
                }
            }
        }
    }
}

/** 顶部搜索条：极简圆角条，聚焦时主色描边，非空显示清除按钮 */
@Composable
private fun CodeRefSearchBar(query: String, onQueryChange: (String) -> Unit, onClear: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(shape)
            .background(RustedSurface)
            .border(1.dp, if (focused) RustedPrimary.copy(alpha = 0.6f) else RustedOnBackground.copy(alpha = 0.08f), shape)
            .onFocusChanged { focused = it.hasFocus }
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Search, null, Modifier.size(16.dp), tint = RustedOnBackground.copy(alpha = 0.45f))
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = RustedOnBackground),
            cursorBrush = SolidColor(RustedPrimary)
        )
        if (query.isNotEmpty()) {
            Box(Modifier.size(28.dp).clip(shape).clickable(onClick = onClear), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Close, null, Modifier.size(14.dp), tint = RustedOnBackground.copy(alpha = 0.4f))
            }
        }
    }
}

/** 分类行（无边框）：图标 + 名称 + 数量徽章 + 旋转 chevron，点击展开/收起该分类条目 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CategoryDisclosureRow(category: String, count: Int, expanded: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val nameColor by animateColorAsState(
        targetValue = if (pressed) RustedPrimary else RustedOnBackground,
        animationSpec = tween(120), label = "catName"
    )
    val chevronAngle by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "catChevron")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Folder, null, Modifier.size(18.dp), tint = RustedPrimary)
        Spacer(Modifier.width(10.dp))
        Text(category, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = nameColor, modifier = Modifier.weight(1f))
        Box(Modifier.clip(RoundedCornerShape(999.dp)).background(RustedOnBackground.copy(alpha = 0.08f)).padding(horizontal = 7.dp, vertical = 2.dp)) {
            Text("$count", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp).rotate(chevronAngle), tint = RustedOnBackground.copy(alpha = 0.35f))
    }
}

/** 条目行（无边框）：类型色点 + 名称 + 完整描述 + 标签块，点击弹出详情 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun CompletionItemRow(item: CustomCompletion, isUser: Boolean, onClick: () -> Unit) {
    val tc = when (item.detail) { "bool" -> RustedPrimary; "float", "int" -> RustedSecondary; "string" -> RustedAccent; else -> RustedOnBackground.copy(alpha = 0.3f) }
    val typeText = typeDisplayName(item.detail)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val nameColor by animateColorAsState(
        targetValue = if (pressed) RustedPrimary else RustedOnBackground,
        animationSpec = tween(120), label = "itemName"
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(tc))
            Spacer(Modifier.width(8.dp))
            Text(item.displayPrimary(), fontSize = 13.sp, fontFamily = AppCodeFontFamily, color = nameColor, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val secondary = item.displaySecondary()
            if (secondary.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text(secondary, fontSize = 11.sp, fontFamily = AppCodeFontFamily, color = RustedOnBackground.copy(alpha = 0.4f), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (isUser) Text("自定义", fontSize = 10.sp, color = RustedSecondary.copy(alpha = 0.6f))
        }
        if (item.desc.isNotEmpty()) {
            Text(item.desc, fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.45f), lineHeight = 18.sp, modifier = Modifier.padding(start = 14.dp, top = 2.dp))
        }
        if (typeText.isNotEmpty() || item.category.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.padding(start = 14.dp, top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (typeText.isNotEmpty()) {
                    DetailChip { Text(typeText, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.6f)) }
                }
                item.category.take(2).forEach { c ->
                    DetailChip { Text(c, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.6f)) }
                }
            }
        }
    }
}

/** 小胶囊标签 */
@Composable
private fun DetailChip(content: @Composable () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(999.dp)).background(RustedOnBackground.copy(alpha = 0.06f)).padding(horizontal = 7.dp, vertical = 1.dp)) {
        content()
    }
}

/** 展开分类时底部悬浮的「收起」胶囊 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FloatingCollapsePill(category: String, onCollapse: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) RustedPrimary.copy(alpha = 0.16f) else RustedSurface,
        animationSpec = tween(120), label = "pillBg"
    )
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier
            .shadow(8.dp, shape, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))
            .clip(shape)
            .background(bg)
            .border(1.dp, RustedOnBackground.copy(alpha = 0.10f), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onCollapse)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(15.dp), tint = RustedPrimary)
        Spacer(Modifier.width(5.dp))
        Text("收起「$category」", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = RustedOnBackground)
    }
}

/**
 * 搜索结果按分类分组（仅搜索态使用，入参为已按名次排好序的 filteredItems）：
 * - 分类顺序 = 分类首次出现的先后，即「组内排名最靠前的代码」的名次 —— 匹配度最高的代码所在分类必然排在第一个；
 * - 同一分类内保持传入的搜索排序；
 * - 多分类项在命中的每个分类里各出现一次（与浏览模式分组规则一致）；空/空白分类归入「其他」。
 */
internal fun groupSearchResults(items: List<CustomCompletion>): LinkedHashMap<String, List<CustomCompletion>> {
    val buckets = LinkedHashMap<String, MutableList<CustomCompletion>>()
    for (item in items) {
        item.category.filter { it.isNotBlank() }
            .ifEmpty { listOf("其他") }
            .distinct()
            .forEach { category -> buckets.getOrPut(category) { mutableListOf() }.add(item) }
    }
    val result = LinkedHashMap<String, List<CustomCompletion>>()
    buckets.forEach { (category, list) -> result[category] = list }
    return result
}
