package com.rwmodstudio.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rwmodstudio.core.RwmodPaths
import com.rwmodstudio.core.translation.BlocklistCategories
import com.rwmodstudio.core.translation.TranslationCacheRefresher
import com.rwmodstudio.core.translation.TranslationDedupChecker
import com.rwmodstudio.core.translation.TranslationEngine
import com.rwmodstudio.ui.theme.AppCodeFontFamily
import com.rwmodstudio.ui.theme.RustedError
import com.rwmodstudio.ui.theme.RustedOnBackground
import com.rwmodstudio.ui.theme.RustedPrimary
import com.rwmodstudio.ui.theme.RustedSecondary
import com.rwmodstudio.ui.theme.RustedSurface
import com.rwmodstudio.util.atomicWriteText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DedupResultDialog(
    dups: List<TranslationDedupChecker.DuplicateInfo>,
    title: String = "查重结果",
    summary: String? = null,
    disabledWords: Set<String> = emptySet(),
    onDisable: ((word: String) -> Unit)? = null,
    onDisableAll: (() -> Unit)? = null,
    /** 点击某条查重结果跳转到对应文件的对应行（file name, absolute path, 1 基行号） */
    onJumpToLine: ((String, String, Int) -> Unit)? = null,
    onDismiss: () -> Unit,
    onModify: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var expandedGroups by remember { mutableStateOf(setOf<String>()) }
    val grouped = remember(dups) { dups.groupBy { it.key } }
    var showConfirmAll by remember { mutableStateOf(false) }
    val engine = remember { TranslationEngine.getInstance() }
    var propertyMisplacementOn by remember { mutableStateOf(engine.getBlocklist().propertyMisplacementBlock) }
    val propertyMisplacementHits = remember(grouped) {
        BlocklistCategories.findPropertyMisplacementHits(grouped.keys, engine.getBlocklist().propertyKeys)
    }
    var enablingPropertyMisplacement by remember { mutableStateOf(false) }
    // 未禁用过的查重词数量（「全部禁用」只统计这些）
    val disableAllCount = remember(grouped, disabledWords) {
        grouped.keys.count { it !in disabledWords }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.height(360.dp)) {
                summary?.let {
                    Text(it, fontSize = 13.sp, color = RustedSecondary, modifier = Modifier.padding(bottom = 8.dp))
                }
                Text("共 ${dups.size} 处，${grouped.size} 个查重词", fontSize = 11.sp, color = RustedOnBackground.copy(alpha = 0.5f))
                if (propertyMisplacementHits.isNotEmpty() && !propertyMisplacementOn) {
                    Spacer(Modifier.height(6.dp))
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = RustedError.copy(alpha = 0.12f))
                    ) {
                        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                            val shown = propertyMisplacementHits.take(6).joinToString("、") +
                                if (propertyMisplacementHits.size > 6) " 等 ${propertyMisplacementHits.size} 个" else ""
                            Text(
                                "查重词命中属性错位屏蔽名单：$shown",
                                fontSize = 11.sp,
                                color = RustedError,
                                fontFamily = AppCodeFontFamily
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "属性错位屏蔽翻译默认关闭，建议开启该开关。",
                                    fontSize = 10.sp,
                                    color = RustedOnBackground.copy(alpha = 0.65f),
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    enabled = !enablingPropertyMisplacement,
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    onClick = {
                                        if (enablingPropertyMisplacement) return@TextButton
                                        enablingPropertyMisplacement = true
                                        scope.launch {
                                            val ok = withContext(Dispatchers.IO) {
                                                engine.setPropertyMisplacementBlock(context, true)
                                            }
                                            if (ok) {
                                                propertyMisplacementOn = true
                                                TranslationCacheRefresher.onSettingsChanged(context)
                                                Toast.makeText(context, "已开启属性错位屏蔽翻译", Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(context, "开启失败", Toast.LENGTH_SHORT).show()
                                            }
                                            enablingPropertyMisplacement = false
                                        }
                                    }
                                ) { Text("开启", fontSize = 11.sp) }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                SelectionContainer(Modifier.weight(1f)) {
                    LazyColumn {
                        grouped.forEach { (word, list) ->
                            val expanded = word in expandedGroups
                            item {
                                Card(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp).clickable {
                                        expandedGroups = if (expanded) expandedGroups - word else expandedGroups + word
                                    },
                                    colors = CardDefaults.cardColors(containerColor = RustedPrimary.copy(alpha = 0.1f))
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(word, fontSize = 13.sp, fontFamily = AppCodeFontFamily, fontWeight = FontWeight.Medium, color = RustedPrimary)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (onDisable != null) {
                                                if (word in disabledWords) {
                                                    Text(
                                                        "已禁用",
                                                        fontSize = 10.sp,
                                                        color = RustedOnBackground.copy(alpha = 0.35f),
                                                        modifier = Modifier.padding(horizontal = 4.dp)
                                                    )
                                                } else {
                                                    Text(
                                                        "禁用",
                                                        fontSize = 10.sp,
                                                        color = RustedError,
                                                        modifier = Modifier
                                                            .clickable { onDisable(word) }
                                                            .padding(horizontal = 4.dp)
                                                    )
                                                }
                                            }
                                            Text("${list.size} 处", fontSize = 11.sp, color = RustedOnBackground.copy(alpha = 0.5f))
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                                null,
                                                Modifier.size(18.dp),
                                                tint = RustedOnBackground.copy(alpha = 0.5f)
                                            )
                                        }
                                    }
                                }
                            }
                            if (expanded) {
                                items(list) { d ->
                                    val fileName = File(d.source).name
                                    Card(Modifier.fillMaxWidth().padding(vertical = 1.dp), colors = CardDefaults.cardColors(containerColor = RustedSurface)) {
                                        Column(Modifier.padding(8.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("$fileName  行:${d.line}", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.4f), fontFamily = AppCodeFontFamily,
                                                    modifier = Modifier.weight(1f).clickable {
                                                        clipboard.setPrimaryClip(ClipData.newPlainText("文件名", fileName))
                                                    })
                                                if (onJumpToLine != null) {
                                                    Text(
                                                        "跳转",
                                                        fontSize = 10.sp,
                                                        color = RustedPrimary,
                                                        modifier = Modifier
                                                            .clickable { onJumpToLine(fileName, d.source, d.line) }
                                                            .padding(horizontal = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    enabled = !exporting && dups.isNotEmpty(),
                    onClick = {
                        if (exporting) return@TextButton
                        exporting = true
                        scope.launch {
                            try {
                                val outFile = withContext(Dispatchers.IO) { exportDedupRows(dups) }
                                Toast.makeText(context, "已导出 ${dups.size} 行：${outFile.absolutePath}", Toast.LENGTH_LONG).show()
                            } catch (e: Exception) {
                                Toast.makeText(context, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
                            } finally {
                                exporting = false
                            }
                        }
                    }
                ) { Text(if (exporting) "导出中" else "导出") }
                if (onDisableAll != null && disableAllCount > 0) {
                    TextButton(onClick = { showConfirmAll = true }) {
                        Text("全部禁用($disableAllCount)", color = RustedError)
                    }
                }
                TextButton(onClick = onModify) { Text("修改") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    )

    if (showConfirmAll) {
        AlertDialog(
            onDismissRequest = { showConfirmAll = false },
            title = { Text("全部禁用") },
            text = {
                Text(
                    "将禁用 $disableAllCount 个查重词，翻译时这些词保留原文（两个方向都不翻译）。" +
                        "可在 翻译库 → 已禁用 里恢复。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showConfirmAll = false
                    onDisableAll?.invoke()
                }) { Text("全部禁用", color = RustedError) }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmAll = false }) { Text("取消") }
            }
        )
    }
}

/** 把全部查重行导出到 RWmod/exports/查重结果_时间.txt（每处重复一行，带文件名、行号、完整路径和原文）。 */
private fun exportDedupRows(dups: List<TranslationDedupChecker.DuplicateInfo>): File {
    val grouped = dups.groupBy { it.key }
    val fileLinesCache = HashMap<String, List<String>?>()
    fun sourceLine(d: TranslationDedupChecker.DuplicateInfo): String {
        if (d.line <= 0 || d.source.isBlank() || d.source == "中文值重复") return ""
        val lines = fileLinesCache.getOrPut(d.source) {
            try { File(d.source).takeIf { it.isFile }?.readLines() } catch (_: Exception) { null }
        } ?: return ""
        return lines.getOrNull(d.line - 1)?.trim().orEmpty()
    }
    fun clean(s: String): String = s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')
    val sb = StringBuilder()
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
    sb.append("# 铁锈工坊 查重结果\n")
    sb.append("# 时间: $time\n")
    sb.append("# 共 ${dups.size} 处，${grouped.size} 个查重词\n")
    sb.append("# 列: 查重词\t文件名\t行号\t完整路径\t原文\n")
    for ((word, list) in grouped) {
        for (d in list) {
            val fileName = if (d.file.isNotBlank()) d.file else File(d.source).name.ifBlank { d.source }
            val lineNo = if (d.line > 0) d.line.toString() else "-"
            val path = if (d.source == "中文值重复") "-" else d.source
            sb.append(clean(word)).append('\t')
                .append(clean(fileName)).append('\t')
                .append(lineNo).append('\t')
                .append(clean(path)).append('\t')
                .append(clean(sourceLine(d))).append('\n')
        }
    }
    val exportsDir = RwmodPaths.exportsDir
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
    var out = File(exportsDir, "查重结果_$stamp.txt")
    var seq = 1
    while (out.exists()) {
        out = File(exportsDir, "查重结果_${stamp}_${seq++}.txt")
    }
    out.atomicWriteText(sb.toString(), Charsets.UTF_8)
    return out
}
