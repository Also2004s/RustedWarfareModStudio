package com.rwmodstudio.ui.screens.engine

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rwmodstudio.feature.engine.RwxDemoMapLocator
import com.rwmodstudio.ui.theme.EngineHighlight
import com.rwmodstudio.ui.theme.RustedBackground
import com.rwmodstudio.ui.theme.RustedOnBackground

/**
 * 可搜索的地图选择器（真实对局模拟）。
 *
 * 数据复用 [RwxDemoMapLocator.DemoMapOption]：本组件只做搜索过滤、来源标签/人数/扫描中/刷新/警告展示，
 * 不解析地图规则、不加载 tileset；选中后把整条 [RwxDemoMapLocator.DemoMapOption] 回传给宿主。
 *
 * @param maps 地图列表（内置原版 / 模组 / 外部 / RWmod 混合，已由 Locator 去重）。
 * @param selectedKey 当前选中地图的 [RwxDemoMapLocator.DemoMapOption.key]。
 * @param onSelect 选中回调；不可直接加载的条目（压缩包内模组地图）不可点击。
 * @param scanning 是否正在扫描目录（展示占位提示，禁用刷新按钮）。
 * @param warnings 目录无权限/读取失败提示（来自扫描结果），空列表表示无提示。
 * @param onRefresh 刷新扫描回调（宿主重新触发 Locator 扫描）。
 * @param label 触发行左侧固定标签文案。
 * @param dropdownWidth 下拉面板宽度。
 * @param placeholder 未选中时触发框占位文案。
 */
@Composable
fun EngineMapPicker(
    maps: List<RwxDemoMapLocator.DemoMapOption>,
    selectedKey: String,
    onSelect: (RwxDemoMapLocator.DemoMapOption) -> Unit,
    scanning: Boolean,
    warnings: List<String>,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "地图",
    dropdownWidth: Dp = 320.dp,
    placeholder: String = "选择地图",
) {
    var expanded by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    val selected = maps.firstOrNull { it.key == selectedKey }

    val filtered = remember(query, maps) {
        val q = query.trim().lowercase()
        if (q.isBlank()) {
            maps
        } else {
            maps.filter { option ->
                option.displayName.lowercase().contains(q) ||
                    option.source.lowercase().contains(q) ||
                    option.subtitle.lowercase().contains(q) ||
                    option.filePath?.lowercase()?.contains(q) == true ||
                    option.assetPath?.lowercase()?.contains(q) == true
            }
        }
    }

    Column(modifier) {
        Surface(
            color = RustedBackground.copy(alpha = 0.55f),
            shape = RoundedCornerShape(11.dp),
            border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.06f))
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(label, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.62f))
                Box(Modifier.weight(1f)) {
                    Surface(
                        color = Color.Transparent,
                        onClick = { expanded = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            selected?.let { optionLabel(it) }
                                ?: if (scanning) "扫描地图中…" else "$placeholder ▾",
                            fontSize = 11.sp,
                            color = EngineHighlight,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 7.dp)
                        )
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        Column(
                            Modifier
                                .heightIn(max = 360.dp)
                                .width(dropdownWidth)
                                .verticalScroll(rememberScrollState())
                        ) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                placeholder = { Text("搜索地图名 / 来源 / 路径", fontSize = 12.sp) },
                                textStyle = androidx.compose.ui.text.TextStyle(
                                    fontSize = 12.sp,
                                    color = RustedOnBackground
                                ),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = EngineHighlight,
                                    unfocusedBorderColor = RustedOnBackground.copy(alpha = 0.2f),
                                    cursorColor = EngineHighlight
                                )
                            )
                            if (filtered.isEmpty()) {
                                Text(
                                    if (scanning) "正在扫描地图目录…" else "未发现匹配地图",
                                    fontSize = 11.sp,
                                    color = RustedOnBackground.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                            filtered.forEach { map ->
                                DropdownMenuItem(
                                    enabled = map.loadable,
                                    text = {
                                        Column {
                                            Text(
                                                "${map.displayName} · " +
                                                    (if (map.playerCount > 0) "${map.playerCount}人" else "人数未知"),
                                                fontSize = 11.sp,
                                                color = RustedOnBackground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                buildSecondaryLine(map),
                                                fontSize = 9.sp,
                                                color = RustedOnBackground.copy(alpha = 0.55f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    },
                                    onClick = {
                                        onSelect(map)
                                        expanded = false
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
                Surface(
                    color = EngineHighlight.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(8.dp),
                    onClick = onRefresh,
                    enabled = !scanning
                ) {
                    Text(
                        if (scanning) "扫描…" else "刷新",
                        fontSize = 9.sp,
                        color = EngineHighlight,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }
        }
        if (warnings.isNotEmpty()) {
            Text(
                warnings.joinToString("；"),
                fontSize = 9.sp,
                color = Color(0xFFFFB74D),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 5.dp)
            )
        }
    }
}

/** 触发框展示文案：地图名 + 人数。 */
private fun optionLabel(map: RwxDemoMapLocator.DemoMapOption): String {
    val count = if (map.playerCount > 0) " · ${map.playerCount}人" else ""
    return "${map.displayName}$count ▾"
}

/** 下拉条目第二行：来源标签 + 路径/副标题；不可加载条目追加提示。 */
private fun buildSecondaryLine(map: RwxDemoMapLocator.DemoMapOption): String {
    val base = "${map.source} · ${map.subtitle}"
    return if (map.loadable) base else "$base · 压缩包内·需解压"
}
