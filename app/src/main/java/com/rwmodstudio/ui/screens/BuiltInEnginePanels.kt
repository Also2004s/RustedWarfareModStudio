package com.rwmodstudio.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rwmodstudio.feature.engine.EngineMap
import com.rwmodstudio.feature.engine.EngineUnitSpec
import com.rwmodstudio.feature.engine.IssueSeverity
import com.rwmodstudio.feature.engine.MapObjectKind
import com.rwmodstudio.feature.engine.SimSnapshot
import com.rwmodstudio.feature.engine.ValidationIssue
import com.rwmodstudio.feature.engine.ValidationReport
import com.rwmodstudio.ui.theme.RustedError
import com.rwmodstudio.ui.theme.RustedOnBackground
import com.rwmodstudio.ui.theme.RustedPrimary
import com.rwmodstudio.ui.theme.RustedSecondary
import java.io.File

// ============================================================================
// 底部面板：运行日志 / 验证 / 配置·诊断 / 状态·内存 / 地图对象
// ============================================================================

@Composable
internal fun LogPanel(snapshot: SimSnapshot?, missionStatus: String? = null) {
    if (snapshot == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无模拟数据", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }
    val primary = snapshot.units.firstOrNull { it.isPrimary }
    val announcements = snapshot.announcements
    val statusLabel = missionBadgeLabel(missionStatus)
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(
            buildString {
                append("t=${"%.2f".format(snapshot.tick / 60.0)}s  tick=${snapshot.tick}")
                primary?.let {
                    append("  帧=${it.displayFrame}")
                    append("  坐标=(${"%.1f".format(it.x)}, ${"%.1f".format(it.y)})")
                    append("  朝向=${"%.0f".format(it.headingDeg)}°")
                    append("  HP=${"%.0f".format(it.hp)}/${"%.0f".format(it.maxHp)}")
                    append(if (it.isMoving) "  移动中" else "  停止")
                    if (it.isAttacking) append("  攻击中")
                }
                append("  地图=${snapshot.mapLabel}")
                append("  状态=${statusLabel ?: "进行中"}")
            },
            fontSize = 10.sp, color = RustedPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Text(
            cameraStatusText(snapshot.cameraX, snapshot.cameraY, snapshot.cameraZoom),
            fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.62f), maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(3.dp))
        // 任务播报 / 波次消息（来源 snapshot.announcements，契约字段）
        if (announcements.isNotEmpty()) {
            Text(
                "播报 / 任务（${announcements.size}）",
                fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary,
                modifier = Modifier.padding(vertical = 2.dp)
            )
            val announceLines = announcementDisplayLines(announcements, maxCount = 20)
            LazyColumn(Modifier.fillMaxWidth().weight(0.35f), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) {
                items(announceLines) { line ->
                    Text(line, fontSize = 10.sp, color = RustedSecondary.copy(alpha = 0.9f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(3.dp))
        }
        if (snapshot.logs.isEmpty()) {
            Text("暂无日志", fontSize = 11.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) {
                items(snapshot.logs.reversed()) { entry ->
                    Text(
                        "[${"%.2f".format(entry.tick / 60.0)}s] ${entry.text}",
                        fontSize = 10.sp,
                        color = if (entry.text.startsWith("未模拟") || entry.text.startsWith("无法") || entry.text.startsWith("不能") || entry.text.startsWith("测试注入"))
                            Color(0xFFE0A040)
                        else RustedOnBackground.copy(alpha = 0.82f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

// ---------- 验证面板（validateAll：按文件分组，ERROR / WARNING / INFO / 未模拟） ----------

@Composable
internal fun ValidationPanel(
    reports: Map<String, ValidationReport>,
    onJumpToEditor: (String, Int) -> Unit,
    projectRoot: String = ""
) {
    if (reports.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("尚未验证", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }

    val context = LocalContext.current
    val errors = remember(reports) { reports.values.flatMap { it.errors }.sortedBy { it.path } }
    val warnings = remember(reports) { reports.values.flatMap { it.warnings }.sortedBy { it.path } }
    val infos = remember(reports) { reports.values.flatMap { it.infos }.sortedBy { it.path } }
    val unsupported = remember(reports) { reports.values.flatMap { it.unsupported }.sortedBy { it.path } }
    val reportText = remember(reports, projectRoot) { formatValidationReport(reports, projectRoot) }
    val copyBar: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "错误 ${errors.size} / 警告 ${warnings.size} / 提示 ${infos.size} / 未模拟 ${unsupported.size}",
                fontSize = 10.sp,
                color = RustedOnBackground.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("内置引擎验证报告", reportText))
                    Toast.makeText(context, "已复制验证报告（${reportText.length} 字符）", Toast.LENGTH_SHORT).show()
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(26.dp)
            ) {
                Text("复制报告", fontSize = 11.sp, color = RustedPrimary)
            }
        }
    }

    if (errors.isEmpty() && warnings.isEmpty() && infos.isEmpty() && unsupported.isEmpty()) {
        Column(Modifier.fillMaxSize()) {
            copyBar()
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Default.Check, null, tint = RustedSecondary, modifier = Modifier.size(26.dp))
                Spacer(Modifier.height(4.dp))
                Text("静态校验未发现错误或警告", fontSize = 12.sp, color = RustedSecondary)
                Text("模拟内核仍只执行已支持的行为；未模拟项见「配置/诊断」", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f))
            }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        copyBar()
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp)
        ) {
            if (errors.isNotEmpty()) {
                item { SeverityHeader("错误", errors.size, RustedError) }
                items(errors) { issue -> IssueRow(issue, onJumpToEditor) }
            }
            if (warnings.isNotEmpty()) {
                item { SeverityHeader("警告", warnings.size, Color(0xFFE0A040)) }
                items(warnings) { issue -> IssueRow(issue, onJumpToEditor) }
            }
            if (infos.isNotEmpty()) {
                item { SeverityHeader("提示", infos.size, RustedSecondary) }
                items(infos) { issue -> IssueRow(issue, onJumpToEditor) }
            }
            if (unsupported.isNotEmpty()) {
                item { SeverityHeader("未模拟", unsupported.size, Color(0xFF8AB4F8)) }
                items(unsupported) { issue -> IssueRow(issue, onJumpToEditor) }
            }
        }
    }
}

/**
 * 生成可复制/粘贴的完整验证报告文本（纯 JVM，可在单测中直接验证）。
 * 格式：首行汇总，随后按 错误→警告→提示→未模拟 分组，每条含规则ID、文件（相对 projectRoot）、行号、节名与消息。
 */
internal fun formatValidationReport(
    reports: Map<String, ValidationReport>,
    projectRoot: String = ""
): String {
    val all = reports.values.flatMap { it.issues + it.unsupported }
    val errors = all.filter { it.severity == IssueSeverity.ERROR }.sortedWith(compareBy({ it.path }, { it.line }))
    val warnings = all.filter { it.severity == IssueSeverity.WARNING }.sortedWith(compareBy({ it.path }, { it.line }))
    val infos = all.filter { it.severity == IssueSeverity.INFO }.sortedWith(compareBy({ it.path }, { it.line }))
    val unsupported = all.filter { it.severity == IssueSeverity.UNSUPPORTED }.sortedWith(compareBy({ it.path }, { it.line }))
    val sb = StringBuilder()
    val root = projectRoot.trimEnd('\\', '/')
    sb.appendLine("==== 内置引擎验证报告 ====")
    sb.appendLine("验证文件 ${reports.size} 个：错误 ${errors.size}，警告 ${warnings.size}，提示 ${infos.size}，未模拟 ${unsupported.size}")
    fun dump(title: String, list: List<ValidationIssue>) {
        if (list.isEmpty()) return
        sb.appendLine()
        sb.appendLine("【$title】（${list.size}）")
        list.forEachIndexed { idx, issue ->
            val rel = if (root.isNotEmpty() && issue.path.startsWith(root, ignoreCase = true)) {
                issue.path.substring(root.length).trimStart('\\', '/')
            } else issue.path
            val sec = if (issue.section.isNotBlank()) " [${issue.section}]" else ""
            sb.appendLine("${idx + 1}. [${issue.ruleId}] ${rel}:${issue.line}$sec")
            sb.appendLine("   ${issue.message}")
        }
    }
    dump("错误", errors)
    dump("警告", warnings)
    dump("提示", infos)
    dump("未模拟", unsupported)
    return sb.toString().trimEnd()
}

@Composable
private fun SeverityHeader(label: String, count: Int, color: Color) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("$label（$count）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
private fun IssueRow(issue: ValidationIssue, onJumpToEditor: (String, Int) -> Unit) {
    val color = when (issue.severity) {
        IssueSeverity.ERROR -> RustedError
        IssueSeverity.WARNING -> Color(0xFFE0A040)
        IssueSeverity.UNSUPPORTED -> Color(0xFF8AB4F8)
        IssueSeverity.INFO -> RustedSecondary
    }
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = issue.line > 1 || issue.path.isNotBlank()) {
                onJumpToEditor(issue.path, (issue.line - 1).coerceAtLeast(0))
            }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            issue.severity.label,
            fontSize = 9.sp,
            color = color,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(38.dp).padding(top = 2.dp)
        )
        Column(Modifier.weight(1f)) {
            Text(issue.message, fontSize = 11.sp, color = RustedOnBackground, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(
                "${File(issue.path).name} · 第 ${issue.line} 行${if (issue.section.isNotBlank()) " · [${issue.section}]" else ""} · ${issue.ruleId}",
                fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.48f), maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Icon(Icons.Default.ChevronRight, null, Modifier.size(15.dp), tint = RustedOnBackground.copy(alpha = 0.35f))
    }
}

// ---------- 配置 / 加载诊断 ----------

@Composable
internal fun ConfigPanel(
    spec: EngineUnitSpec?,
    registry: BuiltInEngineAssetRegistry?,
    imageSourceInfo: String,
    resolvedRoot: String,
    originSummary: List<String>
) {
    if (spec == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无引擎信息", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }
    val g = spec.graphics
    val m = spec.movement
    val lines = mutableListOf<String>()
    lines.add("单位：${spec.displayName}（${spec.title}）")
    lines.add("贴图：$imageSourceInfo；总帧数=${g.totalFrames}，单帧=" +
        "${if (g.frameWidth > 0) "${g.frameWidth}x${g.frameHeight}" else "按总帧数等分"}，imageScale=${g.imageScale}")
    lines.add("移动：type=${m.movementType}，speed=${m.moveSpeed}，加速度=${m.moveAccelerationSpeed}，减速度=${m.moveDecelerationSpeed}，" +
        "maxTurn=${m.maxTurnSpeed}，turnAccel=${m.turnAcceleration}，sliding=${m.moveSlidingMode}")
    lines.add("攻击：range=${spec.maxAttackRange}，shootDelay=${spec.shootDelayTicks}tick，turretTurnSpeed=${spec.turretTurnSpeed}，canAttack=${spec.canAttack}")
    lines.add("帧动画：默认帧=${g.defaultFrame}，移动区间=${g.animMoveStart}..${g.animMoveEnd}，空闲区间=${g.animIdleStart}..${g.animIdleEnd}")
    if (g.imageOffsetX != 0f || g.imageOffsetY != 0f) {
        lines.add("贴图偏移：(${g.imageOffsetX}, ${g.imageOffsetY})，影子偏移：(${g.shadowOffsetX}, ${g.shadowOffsetY})")
    }
    lines.add("")
    lines.add("炮塔（${spec.turrets.size} 个）：")
    spec.turrets.forEachIndexed { i, t ->
        lines.add("  #${i} x=${t.x} y=${t.y}，projectile=${t.projectileRef ?: "无"}（${t.projectileSection ?: "未匹配"}），" +
            "turnSpeed=${t.turnSpeed}，canShoot=${t.canShoot}，recoil=${t.recoilOffset}，size=${t.size}，image=${t.image ?: g.imageTurret ?: "无"}" +
            "${if (t.slave) "，从属(slave)" else ""}${if (t.invisible) "，隐形" else ""}")
    }
    lines.add("")
    lines.add("投射物（${spec.projectiles.size} 个）：")
    spec.projectiles.values.forEach { p ->
        lines.add("  ${p.sectionName}：direct=${p.directDamage}，area=${p.areaDamage}，radius=${p.areaRadius}，speed=${p.speed}，" +
            "life=${p.lifeTicks}tick，frame=${p.frame}，drawSize=${p.drawSize}，image=${p.image ?: "无"}" +
            "${if (p.instant) "，瞬发" else ""}${p.beamImage?.let { "，光束=$it" } ?: ""}${p.beamImageStart?.let { "，起点=$it" } ?: ""}" +
            "${p.beamImageEnd?.let { "，终点=$it" } ?: ""}${p.trailEffect?.let { "，拖尾=$it@${"%.1f".format(p.trailEffectRate)}" } ?: ""}" +
            "${p.lightColor?.let { "，光=#${it.toUInt().toString(16)}" } ?: ""}${if (p.lightSize > 0f) "，光大小=${"%.1f".format(p.lightSize)}" else ""}" +
            "${if (p.glowScale > 0f) "，glow=${"%.2f".format(p.glowScale)}" else ""}")
    }
    if (spec.customEffects.isNotEmpty()) {
        lines.add("")
        lines.add("自定义特效模板（${spec.customEffects.size} 个）：")
        spec.customEffects.values.forEach { e ->
            lines.add("  ${e.name}：builtin=${e.builtin ?: "自定义"}，image=${e.image ?: "无"}，frames=${e.totalFrames}，" +
                "frameSize=${e.frameWidth}x${e.frameHeight}，columns=${e.frameColumns}，scale=${"%.2f".format(e.scaleFrom)}→${"%.2f".format(e.scaleTo)}，" +
                "alpha=${"%.2f".format(e.alpha)}，anchorY=${e.imageAnchorY}，layer=${e.drawLayer}，life=${e.lifeTicks}tick" +
                "，偏移=(${e.xOffsetRelative},${e.yOffsetRelative},h=${e.hOffset})/abs(${e.xOffsetAbsolute},${e.yOffsetAbsolute})" +
                "${if (e.animateFrameEnd > e.animateFrameStart) "，动画=${e.animateFrameStart}..${e.animateFrameEnd}@${"%.2f".format(e.animateFrameSpeed)}" +
                    (if (e.animateFramePingPong) " 乒乓" else "") + (if (e.animateFrameLooping) " 循环" else "") else ""}" +
                "${if (e.fadeInTime > 0f) "，淡入=${"%.0f".format(e.fadeInTime)}" else ""}${if (e.shadow) "，带阴影" else ""}" +
                "${if (e.trailEffect != null) "，拖尾=${e.trailEffect}@${e.trailEffectRate}" else ""}")
        }
    }
    if (spec.actionSpawnLists.isNotEmpty()) {
        lines.add("")
        lines.add("动作生成列表（${spec.actionSpawnLists.size} 组）：")
        spec.actionSpawnLists.forEach { (action, entries) ->
            lines.add("  $action → " + entries.joinToString("、") { "${it.unitType}x${it.count}" +
                (if (it.offsetX != 0f || it.offsetY != 0f) " @(${"%.1f".format(it.offsetX)},${"%.1f".format(it.offsetY)})" else "") })
        }
    }
    if (spec.actionSections.isNotEmpty()) {
        lines.add("")
        lines.add("动作/触发节：")
        spec.actionSections.forEach { a ->
            lines.add("  ${a.sectionName}${if (a.hidden) "（hidden）" else ""}")
        }
    }
    if (spec.memories.isNotEmpty()) {
        lines.add("")
        lines.add("@memory 声明：" + spec.memories.entries.joinToString("、") { "${it.key}: ${it.value}" })
    }
    if (spec.unsupportedKeys.isNotEmpty()) {
        lines.add("")
        lines.add("未模拟键：${spec.unsupportedKeys.joinToString("、")}（验证器已标记，不会当作通过）")
    }
    spec.notes.forEach { lines.add("备注：$it") }

    // 加载诊断：文档来源分层 + 缺失贴图
    lines.add("")
    lines.add("加载诊断：" + originSummary.joinToString(" · "))
    val missing = registry?.missing?.values.orEmpty()
    if (missing.isNotEmpty()) {
        lines.add("缺失贴图（${missing.size}）：")
    }
    lines.add("")
    lines.add("项目根目录：$resolvedRoot")

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 5.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp)) {
        items(lines) { line ->
            if (line.isEmpty()) {
                Spacer(Modifier.height(3.dp))
            } else {
                Text(line, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.78f), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (missing.isNotEmpty()) {
            items(missing.toList()) { m ->
                Text(m, fontSize = 10.sp, color = RustedError, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ---------- 状态 / 内存 / 资源 / 次级单位 / 队列 / 载员 / 挂件 / 残骸 / 特效 ----------

@Composable
internal fun StatusPanel(snapshot: SimSnapshot?, spec: EngineUnitSpec?, missionStatus: String? = null) {
    if (snapshot == null || spec == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无状态数据", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp)) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp)) {
            // 相机 / 任务状态 / 播报（播报来自 snapshot.announcements；胜负读模拟器强类型终态）
            item {
                Text("相机 / 任务", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
            }
            item {
                Text(
                    cameraStatusText(snapshot.cameraX, snapshot.cameraY, snapshot.cameraZoom) +
                        "  · 任务状态=${missionBadgeLabel(missionStatus) ?: "进行中"}",
                    fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            val announceLines = announcementDisplayLines(snapshot.announcements, maxCount = 20)
            if (announceLines.isEmpty()) {
                item { Text("无任务播报 / 波次消息", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(announceLines) { line ->
                    Text(line, fontSize = 10.sp, color = RustedSecondary.copy(alpha = 0.9f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }

            // 触发器
            item {
                Text("触发器状态（${snapshot.triggers.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
            }
            if (snapshot.triggers.isEmpty()) {
                item { Text("无 autoTrigger / autoTriggerOnEvent 节", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(snapshot.triggers) { t ->
                    Text(
                        "[${t.sectionName}] ${t.event ?: "条件"}：${t.condition ?: "-"}（${t.status}）",
                        fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 次级生成单位
            item {
                Text("次级生成单位（${snapshot.spawnedUnits.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
            }
            if (snapshot.spawnedUnits.isEmpty()) {
                item { Text("无 spawnedUnits（由动作/生成列表派出的附属单位）", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(snapshot.spawnedUnits) { u ->
                    Text(
                        "#${u.id} team=${u.team} 坐标=(${"%.1f".format(u.x)}, ${"%.1f".format(u.y)}) 朝向=${"%.0f".format(u.headingDeg)}° " +
                            "HP=${"%.0f".format(u.hp)}/${"%.0f".format(u.maxHp)} 动作=${u.actionName} ${if (u.alive) "" else "（死亡）"}" +
                            (if (u.unresolved) " 【未解析类型】" else "") +
                            " 染色=${u.teamColoringMode}${if (u.teamColorsOnTurret) "+炮塔" else ""}${if (u.teamColorsUseHue) "+HUE" else ""}" +
                            (u.runtimeTags.takeIf { it.isNotEmpty() }?.let { " 标签=${it.joinToString(",")}" } ?: ""),
                        fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f), maxLines = 3, overflow = TextOverflow.Ellipsis
                    )
                    u.attachments.forEach { a ->
                        Text(
                            "    └ 挂件 ${a.type}: ${a.label}${a.refId?.let { " ref=$it" } ?: ""} " +
                                "挂点=(${"%.1f".format(a.worldX)}, ${"%.1f".format(a.worldY)})${a.anchorName?.let { " 锚=$it" } ?: ""} " +
                                "${if (a.rotateWithParent) "随父朝向" else "idleDir=${"%.0f".format(a.idleDir)}"}" +
                                "${if (a.inheritImage) " 继承本体图" else ""} ${if (a.alive) "" else "（已失效）"}",
                            fontSize = 9.sp, color = RustedSecondary.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 生产队列
            item { Text("生产队列（${snapshot.queueItems.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary) }
            if (snapshot.queueItems.isEmpty()) {
                item { Text("无 queueItems", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(snapshot.queueItems) { q ->
                    Text(
                        "${q.typeName} 剩余=${q.remainingTicks}/${q.totalTicks}tick",
                        fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f)
                    )
                }
            }

            // 载员 / 转换类型
            item { Text("载员（${snapshot.transport.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary) }
            if (snapshot.transport.isEmpty()) {
                item { Text("无 transport 载员", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(snapshot.transport) { v -> Text("  · $v", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f)) }
            }
            snapshot.convertedType?.let { ct ->
                item { Text("转换类型：$ct", fontSize = 10.sp, color = RustedSecondary.copy(alpha = 0.9f)) }
            }

            // 主单位挂件
            val primary = snapshot.units.firstOrNull { it.isPrimary } ?: snapshot.units.firstOrNull()
            if (primary != null && primary.attachments.isNotEmpty()) {
                item { Text("主单位挂件（${primary.attachments.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary) }
                items(primary.attachments) { a ->
                    Text(
                        "  · ${a.type}: ${a.label}${a.refId?.let { " ref=$it" } ?: ""} " +
                            "挂点=(${"%.1f".format(a.worldX)}, ${"%.1f".format(a.worldY)})${a.anchorName?.let { " 锚=$it" } ?: ""} " +
                            "${if (a.rotateWithParent) "随父朝向" else "idleDir=${"%.0f".format(a.idleDir)}"}${if (a.inheritImage) " 继承本体图" else ""} ${if (a.alive) "" else "（已失效）"}",
                        fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 残骸寿命
            item { Text("残骸（${snapshot.wrecks.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary) }
            if (snapshot.wrecks.isEmpty()) {
                item { Text("无残骸", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(snapshot.wrecks) { w ->
                    Text(
                        "  · #${w.id} 剩余=${w.remainingTicks}/${w.lifeTicks}tick alpha=${"%.2f".format(w.alpha)} " +
                            "贴图=${w.imageRef ?: "缺字段 imageRef"}${w.shadowImage?.let { " 影子=$it" } ?: ""}",
                        fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.7f), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 特效条目
            item { Text("特效条目（${snapshot.effects.size}，兼容 lights/dusts/flames）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary) }
            if (snapshot.effects.isEmpty()) {
                item { Text("无 effects（light/dust/flame 空）", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(snapshot.effects) { e ->
                    Text(
                        "  · [${e.kind}] ${e.ref ?: "内置"} 龄=${e.ageTicks}/${e.totalTicks}tick scale=${"%.2f".format(e.scale)} " +
                            "alpha=${"%.2f".format(e.alpha)} 帧=${e.frameIndex}${if (e.totalFrames > 1) "/${e.totalFrames}" else ""}" +
                            "${if (e.animateFrameEnd > e.animateFrameStart) " 动画=${e.animateFrameStart}..${e.animateFrameEnd}@${"%.2f".format(e.animateFrameSpeed)}" +
                                (if (e.animateFramePingPong) " 乒乓" else "") + (if (e.animateFrameLooping) " 循环" else "") else ""}" +
                            (e.image?.let { " 贴图=$it" } ?: ""),
                        fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.7f), maxLines = 3, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 投射物条目（光束/拖尾/光效/阴影帧）
            item { Text("投射物（${snapshot.projectiles.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary) }
            if (snapshot.projectiles.isEmpty()) {
                item { Text("无投射物", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f)) }
            } else {
                items(snapshot.projectiles) { p ->
                    Text(
                        "  · #${p.id} team=${p.team} 坐标=(${"%.1f".format(p.x)}, ${"%.1f".format(p.y)}) 角=${"%.0f".format(p.rotationDeg)}° " +
                            "scale=${"%.2f".format(p.scale)} z=${"%.1f".format(p.z)} 帧=${p.frameIndex}" +
                            "${p.beamImage?.let { " 光束=$it" } ?: ""}${p.beamImageStart?.let { " 起点=$it" } ?: ""}${p.beamImageEnd?.let { " 终点=$it" } ?: ""}" +
                            "${p.trailEffect?.let { " 拖尾=$it@${"%.1f".format(p.trailEffectRate)}" } ?: ""}" +
                            "${if (p.lightColor != null) " 光=#${p.lightColor!!.toUInt().toString(16)}" else ""}${if (p.lightSize > 0f) " 光大小=${"%.1f".format(p.lightSize)}" else ""}" +
                            "${p.shadowImage?.let { " 影子=$it f=${p.shadowFrame}" } ?: ""}",
                        fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.7f), maxLines = 3, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 内存 / 资源
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("内存（${snapshot.memory.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
                    Text("资源（${snapshot.resources.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
                }
            }
            items(snapshot.memory.entries.toList()) { (k, v) ->
                Text("内存  $k = $v", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f))
            }
            items(snapshot.resources.entries.toList()) { (k, v) ->
                Text("资源  $k = $v", fontSize = 10.sp, color = RustedSecondary.copy(alpha = 0.85f))
            }
        }
    }
}


// ---------- 地图对象面板（MAP_INFO / TEAM_INFO / UNIT / TRIGGER） ----------

@Composable
internal fun MapPanel(map: EngineMap?) {
    if (map == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("当前为平地测试场，未加载地图", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
                Text("加载地图后在此展示地图对象 / 触发器", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.4f))
            }
        }
        return
    }
    val byKind = map.objectInfos.groupBy { it.kind }
    val kindLabel = mapOf(
        MapObjectKind.MAP_INFO to "地图信息",
        MapObjectKind.TEAM_INFO to "队伍信息",
        MapObjectKind.UNIT to "单位出生点",
        MapObjectKind.TRIGGER to "触发器/标记",
        MapObjectKind.OTHER to "其他"
    )
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(
            "对象总数=${map.objectInfos.size}（${byKind.entries.joinToString("、") { (k, v) -> "${kindLabel[k] ?: k.name} ${v.size}" }}）",
            fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp)) {
            items(map.objectInfos) { obj ->
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "${kindLabel[obj.kind] ?: obj.kind.name} · ${obj.name.ifBlank { "(无名)" }}" +
                            "${obj.type?.let { " · type=$it" } ?: ""}",
                        fontSize = 10.sp, fontWeight = FontWeight.Bold, color = RustedOnBackground, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    val sizeText = if (obj.width != 0f || obj.height != 0f) {
                        " · 尺寸=" + "%.0f".format(obj.width) + "x" + "%.0f".format(obj.height)
                    } else ""
                    val propsText = if (obj.properties.isEmpty()) "" else {
                        val joined = obj.properties.entries.joinToString("、") { e -> e.key + "=" + e.value }
                        " · 属性=" + joined
                    }
                    Text(
                        "坐标=(" + "%.0f".format(obj.x) + ", " + "%.0f".format(obj.y) + ") · 图层=" + obj.layerName + sizeText + propsText,
                        fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.55f), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
