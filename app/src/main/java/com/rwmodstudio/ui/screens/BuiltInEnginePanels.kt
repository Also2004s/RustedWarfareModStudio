package com.rwmodstudio.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
internal fun LogPanel(snapshot: SimSnapshot?) {
    if (snapshot == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无模拟数据", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }
    val primary = snapshot.units.firstOrNull { it.isPrimary }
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
            },
            fontSize = 10.sp, color = RustedPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(3.dp))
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
    onJumpToEditor: (String, Int) -> Unit
) {
    if (reports.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("尚未验证", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }

    val errors = remember(reports) { reports.values.flatMap { it.errors }.sortedBy { it.path } }
    val warnings = remember(reports) { reports.values.flatMap { it.warnings }.sortedBy { it.path } }
    val infos = remember(reports) { reports.values.flatMap { it.infos }.sortedBy { it.path } }
    val unsupported = remember(reports) { reports.values.flatMap { it.unsupported }.sortedBy { it.path } }

    if (errors.isEmpty() && warnings.isEmpty() && infos.isEmpty() && unsupported.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.Check, null, tint = RustedSecondary, modifier = Modifier.size(26.dp))
            Spacer(Modifier.height(4.dp))
            Text("静态校验未发现错误或警告", fontSize = 12.sp, color = RustedSecondary)
            Text("模拟内核仍只执行已支持的行为；未模拟项见「配置/诊断」", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp),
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
            "${if (p.instant) "，瞬发" else ""}")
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

// ---------- 状态 / 内存 / 资源 ----------

@Composable
internal fun StatusPanel(snapshot: SimSnapshot?, spec: EngineUnitSpec?) {
    if (snapshot == null || spec == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无状态数据", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text("触发器状态（${snapshot.triggers.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
        Spacer(Modifier.height(3.dp))
        if (snapshot.triggers.isEmpty()) {
            Text("无 autoTrigger / autoTriggerOnEvent 节", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        } else {
            LazyColumn(Modifier.fillMaxSize(0.4f), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) {
                items(snapshot.triggers) { t ->
                    Text(
                        "[${t.sectionName}] ${t.event ?: "条件"}：${t.condition ?: "-"}（${t.status}）",
                        fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("内存（${snapshot.memory.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
            Text("资源（${snapshot.resources.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
        }
        Spacer(Modifier.height(3.dp))
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) {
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
