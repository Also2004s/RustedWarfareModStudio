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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rwmodstudio.feature.engine.RwxSaveLocator
import io.github.rwx.BattleEntryMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 游戏内存档选择与真实对局入口方式选择的可复用 Composable 组件（A 线提供，宿主页面接线）。
 *
 * 边界约定：
 * - 存档数据只来自 [RwxSaveLocator]（内置引擎按原版根写盘，存档位于 `<外部存储>/rustedWarfare/saves/` 下 `.rwsave`；同时兼容旧目录扫描），
 *   选中后把存档绝对路径回传给宿主；真正读档走原版 `GameModeType.savedGame` →
 *   `gameSaver.loadSaveFile`，本组件不解析存档、不自造格式。
 * - 对局方式（普通游戏 / 沙盒模式 / 继续开始·加载存档）已在「真实对局」面板的「对局方式」中选择，
 *   点开始直接按当前选择启动，不再重复弹窗询问。
 */

/** 对局方式三选一标签（与 RwxBattleRoomSetupPanel 中文标签对齐）。 */
public fun battleEntryModeLabel(value: BattleEntryMode): String = when (value) {
    BattleEntryMode.Skirmish -> "普通游戏"
    BattleEntryMode.Sandbox -> "沙盒模式"
    BattleEntryMode.SavedGame -> "继续开始"
}

/**
 * 存档选择器：列出 [entries] 并回传选中存档的绝对路径。
 *
 * @param entries 存档列表（来自 [RwxSaveLocator.scanWithWarnings]）。
 * @param selectedPath 当前选中存档的绝对路径；null 表示未选。
 * @param onSelect 选中存档回调（参数为存档绝对路径）。
 * @param scanning 是否正在扫描目录（展示占位提示）。
 * @param warnings 不可读/权限不足目录提示（来自扫描结果），空列表表示无提示。
 */
@Composable
public fun EngineSaveSelector(
    entries: List<RwxSaveLocator.SaveEntry>,
    selectedPath: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    scanning: Boolean = false,
    warnings: List<String> = emptyList(),
    accentColor: Color = Color(0xFFBCAAA4),
    textColor: Color = Color(0xFFE6E1E5),
) {
    var expanded by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val selected = entries.firstOrNull { it.file.absolutePath == selectedPath }
    val filtered = remember(query, entries) {
        val q = query.trim().lowercase()
        if (q.isBlank()) {
            entries
        } else {
            entries.filter { entry ->
                entry.displayName.lowercase().contains(q) ||
                    entry.fileName.lowercase().contains(q)
            }
        }
    }

    Column(modifier.fillMaxWidth()) {
        when {
            scanning -> Text(
                "正在扫描存档目录…",
                fontSize = 9.sp,
                color = textColor.copy(alpha = 0.55f),
                modifier = Modifier.padding(vertical = 3.dp),
            )
            entries.isEmpty() -> Text(
                "未发现存档（.rwsave）",
                fontSize = 9.sp,
                color = Color(0xFFFFB74D),
                modifier = Modifier.padding(vertical = 3.dp),
            )
            else -> Box(Modifier.fillMaxWidth()) {
                Surface(
                    color = textColor.copy(alpha = 0.05f),
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, textColor.copy(alpha = 0.12f)),
                    onClick = { expanded = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            selected?.displayName ?: "选择存档",
                            fontSize = 11.sp,
                            color = if (selected != null) accentColor else textColor.copy(alpha = 0.6f),
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text("▾", fontSize = 11.sp, color = accentColor)
                    }
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false }
                ) {
                    Column(
                        Modifier
                            .heightIn(max = 360.dp)
                            .width(300.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            placeholder = { Text("搜索存档名称", fontSize = 12.sp) },
                            textStyle = androidx.compose.ui.text.TextStyle(
                                fontSize = 12.sp,
                                color = textColor
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = accentColor,
                                unfocusedBorderColor = textColor.copy(alpha = 0.2f),
                                cursorColor = accentColor
                            )
                        )
                        if (filtered.isEmpty()) {
                            Text(
                                "未发现匹配存档",
                                fontSize = 11.sp,
                                color = textColor.copy(alpha = 0.65f),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                        filtered.forEach { entry ->
                            val active = entry.file.absolutePath == selectedPath
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            entry.displayName,
                                            fontSize = 11.sp,
                                            color = if (active) accentColor else textColor,
                                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            formatTime(entry.lastModified),
                                            fontSize = 9.sp,
                                            color = textColor.copy(alpha = 0.55f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                onClick = {
                                    onSelect(entry.file.absolutePath)
                                    expanded = false
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
        if (warnings.isNotEmpty()) {
            Text(
                warnings.joinToString("；"),
                fontSize = 9.sp,
                color = Color(0xFFFFB74D),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (entries.isNotEmpty()) {
            Text(
                entries.firstOrNull { it.file.absolutePath == selectedPath }
                    ?.let { formatTime(it.lastModified) }
                    ?: "未选择存档",
                fontSize = 9.sp,
                color = textColor.copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

private fun formatTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
    }.getOrDefault("")
}
