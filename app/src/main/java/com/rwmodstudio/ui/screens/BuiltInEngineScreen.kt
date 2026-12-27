package com.rwmodstudio.ui.screens

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rwmodstudio.core.ThemeState
import com.rwmodstudio.feature.engine.*
import com.rwmodstudio.ui.theme.RustedBackground
import com.rwmodstudio.ui.theme.RustedError
import com.rwmodstudio.ui.theme.RustedOnBackground
import com.rwmodstudio.ui.theme.RustedPrimary
import com.rwmodstudio.ui.theme.RustedSecondary
import com.rwmodstudio.ui.theme.RustedSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 内置引擎（Compose 渲染界面）。
 *
 * 职责：
 * 1) 加载当前单位代码 → 静态验证 + 解析规格（EngineProjectLoader / BuiltInValidator / EngineUnitSpec）；
 * 2) 固定 60Hz 跑内置模拟器（EngineSimulator），支持寻路移动、索敌开火、炮塔/投射物/火焰/残骸；
 * 3) 在 Compose Canvas 上按原版 GameViewUtils / CustomUnit 的语义渲染地图瓦片、本体帧条、影子、
 *    残骸、炮塔、炮口火焰、投射物，以及射程/半径/路径/血条等调试图层。
 *
 * 未模拟的行为只在验证页与日志中标注，绝不当作通过。
 */
@Composable
fun BuiltInEngineScreen(
    initialText: String,
    filePath: String,
    projectRoot: String,
    onBack: () -> Unit = {},
    onJumpToEditor: (String, Int) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val isDark = ThemeState.isDark

    // ===== 加载 / 验证状态 =====
    var loadTick by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<ValidationReport?>(null) }
    var spec by remember { mutableStateOf<EngineUnitSpec?>(null) }
    /** 已解码贴图：键为原始 ref 字符串，值为 ImageBitmap。 */
    var images by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    var unitFile by remember { mutableStateOf<File?>(null) }
    var resolvedRoot by remember { mutableStateOf("") }
    var imageSourceInfo by remember { mutableStateOf("") }

    // ===== 模拟器状态 =====
    var simulator by remember { mutableStateOf<EngineSimulator?>(null) }
    var snapshot by remember { mutableStateOf<SimSnapshot?>(null) }
    var playing by remember { mutableStateOf(false) }
    var autoPatrol by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }
    var bottomTab by remember { mutableIntStateOf(0) }

    // ===== 视角（pan/zoom） =====
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var viewInit by remember { mutableStateOf(false) }

    // ===== 地图状态 =====
    var vanillaMaps by remember { mutableStateOf<List<EngineMapEntry>>(emptyList()) }
    var projectMaps by remember { mutableStateOf<List<EngineMapEntry>>(emptyList()) }
    var mapLabel by remember { mutableStateOf("平地测试场") }
    var map by remember { mutableStateOf<EngineMap?>(null) }
    /** 每个 tileset 对应一张已解码贴图（下标与 map.tilesets 对齐）。 */
    var mapBitmaps by remember { mutableStateOf<List<ImageBitmap?>>(emptyList()) }
    var mapLoadError by remember { mutableStateOf<String?>(null) }
    var mapMenuExpanded by remember { mutableStateOf(false) }

    // ===== 交互模式：true = 点击画布放置敌方靶标；false = 设置移动目标 =====
    var enemyMode by remember { mutableStateOf(false) }

    // ---------- 加载单位 + 验证 + 解析贴图 ----------
    LaunchedEffect(loadTick) {
        loading = true
        loadError = null
        playing = false
        try {
            val loaded = withContext(Dispatchers.IO) {
                val index = EngineProjectLoader.load(filePath, initialText, projectRoot)
                val reportResult = BuiltInValidator.validate(index)
                val unitSpec = EngineUnitSpec.from(index)
                val root = index.root.absolutePath

                fun resolve(raw: String?) = EngineAssetResolver.resolve(context, root, index.currentFile, raw)

                val imgMap = LinkedHashMap<String, ImageBitmap>()
                fun putBitmap(raw: String?, bmp: Bitmap?) {
                    if (raw != null && bmp != null) imgMap[raw] = bmp.asImageBitmap()
                }

                val g = unitSpec.graphics
                putBitmap(g.image, EngineAssetResolver.decode(context, resolve(g.image)))
                putBitmap(g.imageTurret, EngineAssetResolver.decode(context, resolve(g.imageTurret)))
                putBitmap(g.imageShadow, EngineAssetResolver.decode(context, resolve(g.imageShadow)))
                putBitmap(g.imageWreak, EngineAssetResolver.decode(context, resolve(g.imageWreak)))
                for (t in unitSpec.turrets) {
                    putBitmap(t.image, EngineAssetResolver.decode(context, resolve(t.image)))
                }
                for (p in unitSpec.projectiles.values) {
                    putBitmap(p.image, EngineAssetResolver.decode(context, resolve(p.image)))
                }

                val mainRef = g.image
                val info = when {
                    mainRef == null -> "未配置 image"
                    imgMap.containsKey(mainRef) -> "贴图：$mainRef"
                    else -> "贴图未找到：$mainRef"
                }
                LoadedData(root, reportResult, unitSpec, imgMap, index.currentFile, info)
            }

            resolvedRoot = loaded.root
            report = loaded.report
            spec = loaded.spec
            images = loaded.images
            unitFile = loaded.unitFile
            imageSourceInfo = loaded.info

            val sim = EngineSimulator(loaded.spec, loaded.unitFile, loaded.spec.title)
            sim.reset(autoPatrol)
            simulator = sim
            snapshot = sim.snapshot()

            vanillaMaps = EngineMapAssets.listVanillaMaps(context)
            projectMaps = EngineMapAssets.listProjectMaps(loaded.root)
            mapLabel = "平地测试场"
            map = null
            mapBitmaps = emptyList()
            mapLoadError = null
            viewInit = false
            playing = false
            loading = false
        } catch (t: Throwable) {
            loadError = t.message ?: t.javaClass.simpleName
            loading = false
        }
    }

    // ---------- 地图选择 / 装载 ----------
    LaunchedEffect(mapLabel, simulator) {
        val sim = simulator ?: return@LaunchedEffect
        if (mapLabel == "平地测试场") {
            sim.setMap(null, "平地测试场")
            map = null
            mapBitmaps = emptyList()
            mapLoadError = null
            sim.reset(autoPatrol)
            snapshot = sim.snapshot()
            return@LaunchedEffect
        }
        val entry = (vanillaMaps + projectMaps).firstOrNull { it.label == mapLabel } ?: return@LaunchedEffect
        val result = withContext(Dispatchers.IO) {
            EngineMapAssets.load(context, resolvedRoot, entry)
        }
        if (result == null) {
            mapLoadError = "地图加载失败：${entry.label}"
            return@LaunchedEffect
        }
        sim.setMap(result.map, entry.label)
        map = result.map
        val cache = mutableMapOf<String, Bitmap?>()
        mapBitmaps = result.map.tilesets.map { ts ->
            val bmp = EngineMapAssets.decodeTilesetBitmap(context, ts.imageSource, cache)
            bmp?.asImageBitmap()
        }
        mapLoadError = result.warnings.joinToString("；").ifBlank { null }
        sim.reset(autoPatrol)
        snapshot = sim.snapshot()
    }

    // ---------- 固定 60Hz 步进 + 倍速 ----------
    LaunchedEffect(playing, speed, simulator) {
        val sim = simulator ?: return@LaunchedEffect
        if (!playing) return@LaunchedEffect
        var lastNanos = withFrameNanos { it }
        var accumulator = 0.0
        while (isActive) {
            val now = withFrameNanos { it }
            val dt = ((now - lastNanos) / 1_000_000_000.0).coerceIn(0.0, 0.1)
            lastNanos = now
            accumulator += dt * speed
            var steps = 0
            while (accumulator >= 1.0 / 60.0 && steps < 12) {
                accumulator -= 1.0 / 60.0
                snapshot = sim.step()
                steps++
            }
            if (steps >= 12) accumulator = 0.0
        }
    }

    // ---------- 首次拿到快照后把主单位摆到画面中心附近 ----------
    LaunchedEffect(snapshot) {
        val snap = snapshot ?: return@LaunchedEffect
        if (!viewInit && snap.units.isNotEmpty()) {
            val p = snap.units.firstOrNull { it.isPrimary } ?: snap.units[0]
            zoom = 1f
            pan = Offset(-p.x * zoom, -p.y * zoom)
            viewInit = true
        }
    }

    Column(Modifier.fillMaxSize().background(RustedBackground)) {
        // ===== 顶部控制条 =====
        Column(
            Modifier.fillMaxWidth().background(RustedSurface).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onBack, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.ArrowBack, null, tint = RustedPrimary, modifier = Modifier.size(18.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        spec?.let { it.displayName.ifBlank { it.title } } ?: "内置游戏引擎",
                        fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RustedOnBackground,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (loading) "正在加载并验证..."
                        else {
                            val r = report
                            "错误 ${r?.errors?.size ?: 0} · 警告 ${r?.warnings?.size ?: 0} · 未模拟 ${r?.unsupported?.size ?: 0} · 检查 ${r?.checkedFiles ?: 0} 个文件"
                        },
                        fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.62f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(onClick = { loadTick++ }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(15.dp), tint = RustedPrimary)
                    Spacer(Modifier.width(3.dp))
                    Text("重新验证", fontSize = 11.sp, color = RustedPrimary)
                }
            }

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val sim = simulator
                val hasSim = sim != null && !loading

                // 地图选择
                Box {
                    TextButton(
                        onClick = { mapMenuExpanded = true },
                        enabled = hasSim,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(Icons.Default.Map, null, Modifier.size(15.dp), tint = RustedPrimary)
                        Spacer(Modifier.width(3.dp))
                        Text(mapLabel, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp))
                    }
                    DropdownMenu(
                        expanded = mapMenuExpanded,
                        onDismissRequest = { mapMenuExpanded = false }
                    ) {
                        MapEntryItem("平地测试场", selected = mapLabel == "平地测试场") {
                            mapLabel = "平地测试场"; mapMenuExpanded = false
                        }
                        if (vanillaMaps.isNotEmpty()) {
                            HorizontalDivider()
                            vanillaMaps.forEach { e ->
                                MapEntryItem(e.label, selected = mapLabel == e.label) {
                                    mapLabel = e.label; mapMenuExpanded = false
                                }
                            }
                        }
                        if (projectMaps.isNotEmpty()) {
                            HorizontalDivider()
                            projectMaps.forEach { e ->
                                MapEntryItem(e.label, selected = mapLabel == e.label) {
                                    mapLabel = e.label; mapMenuExpanded = false
                                }
                            }
                        }
                    }
                }

                FilledTonalButton(
                    onClick = {
                        if (sim != null) {
                            if (!playing && snapshot?.tick == 0L) snapshot = sim.snapshot()
                            playing = !playing
                        }
                    },
                    enabled = hasSim,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(if (playing) "暂停" else "播放", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = {
                        val s = sim ?: return@OutlinedButton
                        playing = false
                        snapshot = s.step()
                    },
                    enabled = hasSim,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(Icons.Default.SkipNext, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("单步", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = {
                        val s = sim ?: return@OutlinedButton
                        playing = false
                        s.reset(autoPatrol)
                        snapshot = s.snapshot()
                    },
                    enabled = hasSim,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(Icons.Default.RestartAlt, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("重置", fontSize = 11.sp)
                }
                listOf(0.5f, 1f, 2f, 4f).forEach { value ->
                    FilterChip(
                        selected = speed == value,
                        onClick = { speed = value },
                        label = { Text(if (value == 0.5f) "0.5x" else "${value.toInt()}x", fontSize = 10.sp) },
                        modifier = Modifier.height(32.dp)
                    )
                }
                OutlinedButton(
                    onClick = {
                        val s = sim ?: return@OutlinedButton
                        s.fire()
                        snapshot = s.snapshot()
                    },
                    enabled = hasSim && !loading,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(Icons.Default.MyLocation, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("开火", fontSize = 11.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("自动巡逻", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.7f))
                    Spacer(Modifier.width(4.dp))
                    Switch(
                        checked = autoPatrol,
                        onCheckedChange = { on ->
                            autoPatrol = on
                            simulator?.setAutoPatrol(on)
                            snapshot = simulator?.snapshot()
                        },
                        modifier = Modifier.height(28.dp)
                    )
                }
                // 靶标模式切换（与画布长按等效）
                FilterChip(
                    selected = enemyMode,
                    onClick = { enemyMode = !enemyMode },
                    label = { Text("放靶标", fontSize = 10.sp) },
                    leadingIcon = { Icon(if (enemyMode) Icons.Default.GpsFixed else Icons.Default.GpsNotFixed, null, Modifier.size(14.dp)) },
                    modifier = Modifier.height(32.dp)
                )
                TextButton(onClick = { zoom = 1f; pan = Offset.Zero }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)) {
                    Text("复位视角", fontSize = 10.sp)
                }
            }
        }

        // ===== 模拟画布 =====
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (loading) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(color = RustedPrimary, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("正在解析项目并加载贴图...", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.65f))
                }
            } else if (loadError != null) {
                Column(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Default.ErrorOutline, null, Modifier.size(36.dp), tint = RustedError)
                    Spacer(Modifier.height(8.dp))
                    Text("加载失败：$loadError", fontSize = 13.sp, color = RustedError)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { loadTick++ }) { Text("重试") }
                }
            } else {
                val specNow = spec
                val snapNow = snapshot
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (isDark) Color(0xFF101418) else Color(0xFFF2F4F7))
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { tap ->
                                    val s = simulator ?: return@detectTapGestures
                                    val wx = (tap.x - (size.width / 2f + pan.x)) / zoom
                                    val wy = (tap.y - (size.height / 2f + pan.y)) / zoom
                                    if (enemyMode) s.setEnemyAt(wx, wy) else s.setTarget(wx, wy)
                                    snapshot = s.snapshot()
                                },
                                onLongPress = { enemyMode = !enemyMode }
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, panChange, zoomChange, _ ->
                                zoom = (zoom * zoomChange).coerceIn(0.25f, 4f)
                                pan += panChange
                            }
                        }
                ) {
                    if (specNow != null && snapNow != null) {
                        drawEngineScene(
                            spec = specNow,
                            snap = snapNow,
                            map = map,
                            mapBitmaps = mapBitmaps,
                            images = images,
                            zoom = zoom,
                            pan = pan,
                            isDark = isDark
                        )
                    } else {
                        drawRect(if (isDark) Color(0xFF101418) else Color(0xFFF2F4F7))
                    }
                }

                // 左上角悬浮提示
                Row(
                    Modifier.align(Alignment.TopStart).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(color = Color(0xB3000000), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            if (enemyMode) "点击：放置敌方靶标 · 长按：切换回移动指令"
                            else "点击：设置移动目标 · 长按：切换到放靶标 · 双指缩放平移",
                            color = Color.White, fontSize = 9.sp,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
                if (mapLoadError != null) {
                    Surface(
                        color = Color(0xB3000000), shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)
                    ) {
                        Text(
                            mapLoadError ?: "", color = Color(0xFFFFB347), fontSize = 9.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                // 右下角缩放按钮
                Column(
                    Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(color = Color(0xB3000000), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            "x=${"%.2f".format(zoom)}",
                            color = Color.White, fontSize = 9.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SmallRoundButton("+") { zoom = (zoom * 1.25f).coerceIn(0.25f, 4f) }
                        SmallRoundButton("-") { zoom = (zoom / 1.25f).coerceIn(0.25f, 4f) }
                    }
                }
            }
        }

        // ===== 底部信息面板 =====
        Column(Modifier.fillMaxWidth().height(180.dp).background(RustedSurface)) {
            TabRow(
                selectedTabIndex = bottomTab,
                containerColor = RustedSurface,
                contentColor = RustedPrimary
            ) {
                val tabs = listOf(
                    "运行日志" to 0,
                    "验证 ${report?.let { "${it.errors.size}/${it.warnings.size}/${it.unsupported.size}" } ?: ""}" to 1,
                    "配置摘要" to 2,
                    "状态/内存" to 3
                )
                tabs.forEach { (title, index) ->
                    Tab(
                        selected = bottomTab == index,
                        onClick = { bottomTab = index },
                        modifier = Modifier.height(34.dp),
                        text = { Text(title, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
            when (bottomTab) {
                1 -> ValidationPanel(report = report, filePath = filePath, onJumpToEditor = onJumpToEditor)
                2 -> ConfigPanel(spec = spec, imageSourceInfo = imageSourceInfo, resolvedRoot = resolvedRoot)
                3 -> StatusPanel(snapshot = snapshot, spec = spec)
                else -> LogPanel(snapshot = snapshot)
            }
        }
    }
}

// ============================================================================
// 内部数据与小组件
// ============================================================================

private data class LoadedData(
    val root: String,
    val report: ValidationReport,
    val spec: EngineUnitSpec,
    val images: Map<String, ImageBitmap>,
    val unitFile: File?,
    val info: String
)

@Composable
private fun MapEntryItem(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Text(
                label,
                fontSize = 11.sp,
                color = if (selected) RustedPrimary else RustedOnBackground,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        },
        onClick = onClick
    )
}

@Composable
private fun SmallRoundButton(text: String, onClick: () -> Unit) {
    Surface(
        color = Color(0xB3000000),
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.size(28.dp).clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

// ============================================================================
// 底部面板
// ============================================================================

@Composable
private fun LogPanel(snapshot: SimSnapshot?) {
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
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(snapshot.logs.reversed()) { entry ->
                    Text(
                        "[${"%.2f".format(entry.tick / 60.0)}s] ${entry.text}",
                        fontSize = 10.sp,
                        color = if (entry.text.startsWith("未模拟") || entry.text.startsWith("无法") || entry.text.startsWith("不能"))
                            Color(0xFFE0A040)
                        else RustedOnBackground.copy(alpha = 0.82f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ValidationPanel(
    report: ValidationReport?,
    filePath: String,
    onJumpToEditor: (String, Int) -> Unit
) {
    if (report == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("尚未验证", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }
    val all = remember(report) { report.issues + report.unsupported }
    if (all.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.CheckCircle, null, tint = RustedSecondary, modifier = Modifier.size(26.dp))
            Spacer(Modifier.height(4.dp))
            Text("未发现静态错误或警告", fontSize = 12.sp, color = RustedSecondary)
            Text("模拟内核仍只执行已支持的行为；未模拟项见「配置摘要」", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        return
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        items(all) { issue ->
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
    }
}

@Composable
private fun ConfigPanel(
    spec: EngineUnitSpec?,
    imageSourceInfo: String,
    resolvedRoot: String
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
            "turnSpeed=${t.turnSpeed}，canShoot=${t.canShoot}，recoil=${t.recoilOffset}，size=${t.size}，image=${t.image ?: g.imageTurret ?: "无"}")
    }
    lines.add("")
    lines.add("投射物（${spec.projectiles.size} 个）：")
    spec.projectiles.values.forEach { p ->
        lines.add("  ${p.sectionName}：direct=${p.directDamage}，area=${p.areaDamage}，radius=${p.areaRadius}，speed=${p.speed}，" +
            "life=${p.lifeTicks}tick，frame=${p.frame}，drawSize=${p.drawSize}，image=${p.image ?: "无"}")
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
    lines.add("")
    lines.add("项目根目录：$resolvedRoot")

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items(lines) { line ->
            if (line.isEmpty()) {
                Spacer(Modifier.height(3.dp))
            } else {
                Text(line, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.78f), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun StatusPanel(snapshot: SimSnapshot?, spec: EngineUnitSpec?) {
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
            LazyColumn(Modifier.fillMaxSize(0.45f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(snapshot.triggers) { t ->
                    Text(
                        "[${t.sectionName}] ${t.event ?: "条件"}：${t.condition ?: "-"}（${t.status}）",
                        fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("内存（${snapshot.memory.size}）", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RustedPrimary)
        Spacer(Modifier.height(3.dp))
        if (snapshot.memory.isEmpty()) {
            Text("内存为空", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(snapshot.memory.entries.toList()) { (k, v) ->
                    Text("$k = $v", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.82f))
                }
            }
        }
    }
}

// ============================================================================
// Canvas 场景绘制
// ============================================================================

private fun DrawScope.drawEngineScene(
    spec: EngineUnitSpec,
    snap: SimSnapshot,
    map: EngineMap?,
    mapBitmaps: List<ImageBitmap?>,
    images: Map<String, ImageBitmap>,
    zoom: Float,
    pan: Offset,
    isDark: Boolean
) {
    val w = size.width
    val h = size.height
    val cx = w / 2f + pan.x
    val cy = h / 2f + pan.y

    fun worldToScreen(wx: Float, wy: Float) = Offset(cx + wx * zoom, cy + wy * zoom)

    val bg = if (isDark) Color(0xFF101418) else Color(0xFFF2F4F7)
    drawRect(bg)

    // 1) 地图瓦片（Ground → Items），否则平地 20×20 网格
    if (map != null) {
        drawMapTiles(map, mapBitmaps, zoom, cx, cy)
    } else {
        drawFlatGrid(zoom, cx, cy, isDark)
    }

    val primary = snap.units.firstOrNull { it.isPrimary } ?: snap.units.firstOrNull()

    // 2) 调试图层：射程圈 / 半径圈 / 路径 / 目标点
    if (primary != null) {
        val pc = worldToScreen(primary.x, primary.y)
        if (spec.maxAttackRange > 0f) {
            drawCircle(
                color = Color(0xFFE0A040).copy(alpha = 0.6f),
                radius = spec.maxAttackRange * zoom,
                center = pc,
                style = Stroke(width = 1.3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 7f), 0f))
            )
        }
        if (spec.radius > 0f) {
            drawCircle(
                color = Color(0xFF4FC3F7).copy(alpha = 0.7f),
                radius = spec.radius * zoom,
                center = pc,
                style = Stroke(width = 1.2f)
            )
        }
        if (spec.displayRadius > 0f) {
            drawCircle(
                color = Color(0xFF4FC3F7).copy(alpha = 0.4f),
                radius = spec.displayRadius * zoom,
                center = pc,
                style = Stroke(width = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f), 0f))
            )
        }
    }

    // 路径折线（从 pathIndex 起高亮）
    if (snap.path.size > 1) {
        val pts = snap.path.map { worldToScreen(it.x, it.y) }
        val startIdx = snap.pathIndex.coerceIn(0, pts.lastIndex)
        val dimColor = Color(0xFF4EC9B0).copy(alpha = 0.35f)
        val hiColor = Color(0xFF4EC9B0).copy(alpha = 0.85f)
        for (i in 1 until pts.size) {
            drawLine(
                color = if (i >= startIdx) hiColor else dimColor,
                start = pts[i - 1], end = pts[i], strokeWidth = 1.6f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
            )
        }
    }
    snap.targetPoint?.let { tp ->
        val t = worldToScreen(tp.x, tp.y)
        drawCircle(Color(0xFF4EC9B0), radius = 5f, center = t)
        drawLine(Color(0xFF4EC9B0), Offset(t.x - 9f, t.y), Offset(t.x + 9f, t.y), strokeWidth = 1.4f)
        drawLine(Color(0xFF4EC9B0), Offset(t.x, t.y - 9f), Offset(t.x, t.y + 9f), strokeWidth = 1.4f)
    }

    // 3) 残骸（压在瓦片之上、单位之下）
    for (wreck in snap.wrecks) {
        drawWreck(spec, images, wreck, ::worldToScreen, zoom)
    }

    // 4) 影子（残骸单位不画影子）
    for (u in snap.units) {
        if (u.alive) drawUnitShadow(spec, images, u, worldToScreen(u.x, u.y), zoom)
    }

    // 5) 单位本体 + 炮塔
    for (u in snap.units) {
        val center = worldToScreen(u.x, u.y)
        drawUnitBody(spec, images, u, center, zoom)
        for (t in u.turrets) {
            drawTurret(spec, images, t, worldToScreen(t.worldX, t.worldY), zoom)
        }
    }

    // 6) 炮口火焰
    for (f in snap.flames) {
        drawFlame(f, worldToScreen(f.x, f.y), zoom)
    }

    // 7) 投射物
    for (p in snap.projectiles) {
        drawProjectile(spec, images, p, worldToScreen(p.x, p.y), zoom)
    }

    // 8) 血条
    for (u in snap.units) {
        if (!u.alive) continue
        val c = worldToScreen(u.x, u.y)
        val barW = max(u.radius * 2f, 14f) * zoom
        val barH = max(3f, 3f * zoom)
        val ratio = (u.hp / u.maxHp).coerceIn(0f, 1f)
        val color = if (u.team == EngineSimulator.TEAM_PLAYER) Color(0xFF4CAF50) else Color(0xFFF44336)
        val topLeft = Offset(c.x - barW / 2f, c.y - max(u.radius, 8f) * zoom - 8f)
        drawRect(Color.Black.copy(alpha = 0.4f), topLeft = topLeft, size = Size(barW, barH))
        drawRect(color, topLeft = topLeft, size = Size(barW * ratio, barH))
    }

    // 9) HUD 文字
    val nc = drawContext.canvas.nativeCanvas
    val textColor = if (isDark) android.graphics.Color.argb(235, 230, 235, 240) else android.graphics.Color.argb(235, 30, 35, 42)
    val dimColor = if (isDark) android.graphics.Color.argb(150, 180, 195, 210) else android.graphics.Color.argb(160, 80, 95, 110)
    val p = Paint().apply {
        isAntiAlias = true
        typeface = Typeface.MONOSPACE
        textSize = 22f
    }
    primary?.let {
        p.color = textColor; p.textSize = 23f
        nc.drawText("t=${"%.2f".format(snap.tick / 60.0)}s  tick=${snap.tick}  frame=${it.displayFrame}/${spec.graphics.totalFrames}", 14f, 82f, p)
        p.textSize = 21f; p.color = dimColor
        nc.drawText("x=${"%.1f".format(it.x)}  y=${"%.1f".format(it.y)}  dir=${"%.0f".format(it.headingDeg)}°  ${if (it.isMoving) "MOVING" else "IDLE"}", 14f, 108f, p)
        nc.drawText("unit=${spec.displayName}  map=${snap.mapLabel}  scale=${"%.2f".format(zoom)}", 14f, 132f, p)
    }
}

// ---------- 地图瓦片 ----------

private fun DrawScope.drawMapTiles(
    map: EngineMap,
    mapBitmaps: List<ImageBitmap?>,
    zoom: Float,
    cx: Float,
    cy: Float
) {
    // 可见世界范围，避免遍历整张地图
    val leftWorld = (0f - cx) / zoom
    val rightWorld = (size.width - cx) / zoom
    val topWorld = (0f - cy) / zoom
    val bottomWorld = (size.height - cy) / zoom
    val tileW = map.tileWidth.toFloat()
    val tileH = map.tileHeight.toFloat()

    val layers = listOfNotNull(map.groundLayer, map.itemsLayer)
    for (layer in layers) {
        val colStart = floor(leftWorld / tileW).toInt().coerceIn(0, map.widthTiles - 1)
        val colEnd = floor(rightWorld / tileW).toInt().coerceIn(0, map.widthTiles - 1)
        val rowStart = floor(topWorld / tileH).toInt().coerceIn(0, map.heightTiles - 1)
        val rowEnd = floor(bottomWorld / tileH).toInt().coerceIn(0, map.heightTiles - 1)
        for (row in rowStart..rowEnd) {
            for (col in colStart..colEnd) {
                val gid = layer.tiles[row * layer.width + col]
                if (gid == 0) continue
                val (tsIdx, local) = map.resolveGid(gid) ?: continue
                val ts = map.tilesets.getOrNull(tsIdx) ?: continue
                val bmp = mapBitmaps.getOrNull(tsIdx) ?: continue
                val srcX = ts.margin + (local % ts.columns) * (ts.tileWidth + ts.spacing)
                val srcY = ts.margin + (local / ts.columns) * (ts.tileHeight + ts.spacing)
                val dstX = cx + col * tileW * zoom
                val dstY = cy + row * tileH * zoom
                val dstW = (tileW * zoom).roundToInt().coerceAtLeast(1)
                val dstH = (tileH * zoom).roundToInt().coerceAtLeast(1)
                drawImage(
                    image = bmp,
                    srcOffset = IntOffset(srcX, srcY),
                    srcSize = IntSize(ts.tileWidth, ts.tileHeight),
                    dstOffset = IntOffset(dstX.roundToInt(), dstY.roundToInt()),
                    dstSize = IntSize(dstW, dstH),
                    filterQuality = FilterQuality.Medium
                )
            }
        }
    }
}

/** 平地测试场：20×20 网格，每格 20px 世界坐标。 */
private fun DrawScope.drawFlatGrid(zoom: Float, cx: Float, cy: Float, isDark: Boolean) {
    val cells = 20
    val cell = 20f
    val gridMinor = if (isDark) Color(0xFF25303A) else Color(0xFFDDE3EA)
    val gridMajor = if (isDark) Color(0xFF33414F) else Color(0xFFC6D0DB)
    for (i in 0..cells) {
        val wx = i * cell
        val wy = i * cell
        val sx = cx + wx * zoom
        val sy = cy + wy * zoom
        drawLine(if (i % 5 == 0) gridMajor else gridMinor, Offset(sx, cy), Offset(sx, cy + cells * cell * zoom), strokeWidth = if (i % 5 == 0) 1.4f else 1f)
        drawLine(if (i % 5 == 0) gridMajor else gridMinor, Offset(cx, sy), Offset(cx + cells * cell * zoom, sy), strokeWidth = if (i % 5 == 0) 1.4f else 1f)
    }
}

// ---------- 单位本体 ----------

/** 本体帧条几何：帧宽 = frameWidth（>0 时）否则 图片宽/总帧数；帧高 = 图片高（或 frameHeight>0）。 */
private fun frameStrip(image: ImageBitmap, totalFrames: Int, frameWidth: Int, frameHeight: Int): FrameStrip {
    val frames = totalFrames.coerceAtLeast(1)
    val fw = if (frameWidth > 0) frameWidth else image.width / frames.coerceAtLeast(1)
    val fh = if (frameHeight > 0) frameHeight else image.height
    return FrameStrip(fw.coerceAtLeast(1), fh.coerceAtLeast(1))
}

private data class FrameStrip(val fw: Int, val fh: Int)

private fun DrawScope.drawUnitBody(
    spec: EngineUnitSpec,
    images: Map<String, ImageBitmap>,
    unit: SimUnitRender,
    center: Offset,
    zoom: Float
) {
    val g = spec.graphics
    val bodyImg = g.image?.let { images[it] }
    if (bodyImg != null) {
        val strip = frameStrip(bodyImg, g.totalFrames, g.frameWidth, g.frameHeight)
        val frame = unit.displayFrame.coerceIn(0, g.totalFrames - 1)
        val srcX = (frame * strip.fw).coerceAtMost((bodyImg.width - strip.fw).coerceAtLeast(0))
        val destW = (strip.fw * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
        val destH = (strip.fh * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x, center.y)
            rotate(unit.headingDeg + 90f, Offset.Zero)
        }) {
            drawImage(
                image = bodyImg,
                srcOffset = IntOffset(srcX, 0),
                srcSize = IntSize(strip.fw.coerceAtMost(bodyImg.width - srcX), strip.fh.coerceAtMost(bodyImg.height)),
                dstOffset = IntOffset(-destW / 2, -destH / 2),
                dstSize = IntSize(destW, destH),
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        // 无贴图占位：圆 + 朝向箭头
        val r = max(spec.radius * zoom, 10f)
        drawCircle(Color(0xFF2D4A66), radius = r, center = center)
        drawCircle(Color(0xFF8AB4F8), radius = r, center = center, style = Stroke(width = 2f))
        val rad = Math.toRadians(unit.headingDeg.toDouble())
        drawLine(
            Color.White, center,
            Offset(center.x + cos(rad).toFloat() * r, center.y + sin(rad).toFloat() * r),
            strokeWidth = 2.5f, cap = StrokeCap.Round
        )
    }
}

// ---------- 影子 ----------

private fun DrawScope.drawUnitShadow(
    spec: EngineUnitSpec,
    images: Map<String, ImageBitmap>,
    unit: SimUnitRender,
    center: Offset,
    zoom: Float
) {
    val g = spec.graphics
    // 影子偏移为世界坐标偏移，不随车体旋转方向
    val shadowCenter = Offset(center.x + g.shadowOffsetX * zoom, center.y + g.shadowOffsetY * zoom)

    if (g.shadowIsAuto || g.shadowIsAutoAnimated) {
        // 自动影子：用本体当前帧贴图做黑色剪影
        val bodyImg = g.image?.let { images[it] }
        if (bodyImg != null) {
            val strip = frameStrip(bodyImg, g.totalFrames, g.frameWidth, g.frameHeight)
            val frame = unit.displayFrame.coerceIn(0, g.totalFrames - 1)
            val srcX = (frame * strip.fw).coerceAtMost((bodyImg.width - strip.fw).coerceAtLeast(0))
            val destW = (strip.fw * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            val destH = (strip.fh * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            withTransform({
                translate(shadowCenter.x, shadowCenter.y)
                rotate(unit.headingDeg + 90f, Offset.Zero)
            }) {
                drawImage(
                    image = bodyImg,
                    srcOffset = IntOffset(srcX, 0),
                    srcSize = IntSize(strip.fw.coerceAtMost(bodyImg.width - srcX), strip.fh.coerceAtMost(bodyImg.height)),
                    dstOffset = IntOffset(-destW / 2, -destH / 2),
                    dstSize = IntSize(destW, destH),
                    alpha = 0.35f,
                    colorFilter = ColorFilter.tint(Color.Black, BlendMode.SrcIn),
                    filterQuality = FilterQuality.Medium
                )
            }
        } else {
            drawOval(
                Color.Black.copy(alpha = 0.20f),
                topLeft = Offset(shadowCenter.x - spec.radius * zoom, shadowCenter.y + spec.radius * zoom * 0.35f),
                size = Size(spec.radius * zoom * 2.2f, spec.radius * zoom * 1.1f)
            )
        }
    } else if (g.imageShadow != null) {
        val shImg = images[g.imageShadow]
        if (shImg != null) {
            val destW = (shImg.width * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            val destH = (shImg.height * g.imageScale * zoom).roundToInt().coerceAtLeast(1)
            withTransform({
                translate(shadowCenter.x, shadowCenter.y)
                rotate(unit.headingDeg + 90f, Offset.Zero)
            }) {
                drawImage(
                    image = shImg,
                    dstOffset = IntOffset(-destW / 2, -destH / 2),
                    dstSize = IntSize(destW, destH),
                    alpha = 0.4f,
                    filterQuality = FilterQuality.Medium
                )
            }
        }
    }
}

// ---------- 残骸 ----------

private fun DrawScope.drawWreck(
    spec: EngineUnitSpec,
    images: Map<String, ImageBitmap>,
    wreck: SimWreckRender,
    worldToScreen: (Float, Float) -> Offset,
    zoom: Float
) {
    val center = worldToScreen(wreck.x, wreck.y)
    val wreakImg = spec.graphics.imageWreak?.let { images[it] }
    if (wreakImg != null) {
        val destW = (wreakImg.width * spec.graphics.imageScale * zoom).roundToInt().coerceAtLeast(1)
        val destH = (wreakImg.height * spec.graphics.imageScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x, center.y)
            rotate(wreck.headingDeg + 90f, Offset.Zero)
        }) {
            drawImage(
                image = wreakImg,
                dstOffset = IntOffset(-destW / 2, -destH / 2),
                dstSize = IntSize(destW, destH),
                alpha = 0.85f,
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        // 无残骸贴图：画一个暗椭圆
        drawOval(
            Color.Black.copy(alpha = 0.45f),
            topLeft = Offset(center.x - spec.radius * zoom, center.y - spec.radius * zoom * 0.5f),
            size = Size(spec.radius * zoom * 2f, spec.radius * zoom)
        )
    }
}

// ---------- 炮塔 ----------

private fun DrawScope.drawTurret(
    spec: EngineUnitSpec,
    images: Map<String, ImageBitmap>,
    t: SimTurretRender,
    center: Offset,
    zoom: Float
) {
    val g = spec.graphics
    val tRef = t.image ?: g.imageTurret
    val tImg = tRef?.let { images[it] }
    // 后坐力：沿炮塔反方向平移 recoilOffset * recoil（反方向 = 炮管朝向的反侧）
    val cfg = spec.turrets.getOrNull(t.index)
    val recoilOffset = cfg?.recoilOffset ?: 0f
    val rad = Math.toRadians(t.angleDeg.toDouble())
    val recoilShift = -recoilOffset * t.recoil * zoom
    val bx = center.x + cos(rad).toFloat() * recoilShift
    val by = center.y + sin(rad).toFloat() * recoilShift

    if (tImg != null) {
        val destW = (tImg.width * g.turretImageScale * zoom).roundToInt().coerceAtLeast(1)
        val destH = (tImg.height * g.turretImageScale * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(bx, by)
            rotate(t.angleDeg + 90f, Offset.Zero)
        }) {
            drawImage(
                image = tImg,
                dstOffset = IntOffset(-destW / 2, -destH / 2),
                dstSize = IntSize(destW, destH),
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        // 无炮塔贴图：炮管线 + 炮口点
        val barrelLen = max(spec.turretSize, 1f) * 18f * zoom
        val end = Offset(bx + cos(rad).toFloat() * barrelLen, by + sin(rad).toFloat() * barrelLen)
        drawLine(Color(0xFFFFD166), center, end, strokeWidth = 2.4f, cap = StrokeCap.Round)
        drawCircle(Color(0xFFFFD166), radius = 2.5f, center = Offset(bx, by))
    }
}

// ---------- 炮口火焰 ----------

private fun DrawScope.drawFlame(
    f: SimFlameRender,
    center: Offset,
    zoom: Float
) {
    val progress = if (f.totalTicks > 0) f.ageTicks.toFloat() / f.totalTicks else 1f
    val alpha = (1f - progress).coerceIn(0f, 1f)
    val kind = f.shootFlame?.lowercase() ?: ""
    val baseSize = when {
        "smoke" in kind -> 14f
        "large" in kind -> 22f
        "small" in kind -> 10f
        else -> 12f
    }
    val size = baseSize * zoom * (1f - progress * 0.5f)
    val baseColor = when {
        "smoke" in kind -> Color(0xFF8A8A8A)
        else -> Color(0xFFFFB347)
    }
    val brush = Brush.radialGradient(
        colors = listOf(Color(0xFFFFF3B0).copy(alpha = alpha), baseColor.copy(alpha = alpha * 0.85f), Color.Transparent),
        center = center,
        radius = size * 1.4f
    )
    drawOval(
        brush = brush,
        topLeft = Offset(center.x - size, center.y - size * 0.7f),
        size = Size(size * 2f, size * 1.4f)
    )
}

// ---------- 投射物 ----------

private fun DrawScope.drawProjectile(
    spec: EngineUnitSpec,
    images: Map<String, ImageBitmap>,
    p: SimProjectileRender,
    center: Offset,
    zoom: Float
) {
    val ref = p.image
    val img = ref?.let { images[it] }
    if (img != null) {
        val cfg = spec.projectiles.values.firstOrNull { it.image == ref }
        // 帧数不确定：整图按 drawSize 缩放并旋转 rotationDeg+90
        val rot = p.rotationDeg + 90f
        val drawSize = (cfg?.drawSize ?: p.drawSize).coerceAtLeast(0.1f)
        val size = (img.width * drawSize * zoom).roundToInt().coerceAtLeast(1)
        withTransform({
            translate(center.x, center.y)
            rotate(rot, Offset.Zero)
        }) {
            drawImage(
                image = img,
                dstOffset = IntOffset(-size / 2, -size / 2),
                dstSize = IntSize(size, size),
                filterQuality = FilterQuality.Medium
            )
        }
    } else {
        // 无贴图：亮黄圆点 + 沿运动方向的短拖尾
        drawCircle(Color(0xFFFF6B4A).copy(alpha = 0.35f), radius = 5.5f * zoom, center = center)
        drawCircle(Color(0xFFFFD166), radius = 3f * zoom, center = center)
        val rad = Math.toRadians(p.rotationDeg.toDouble())
        val trail = 8f * zoom
        drawLine(
            Color(0xFFFFD166).copy(alpha = 0.65f),
            center,
            Offset(center.x - cos(rad).toFloat() * trail, center.y - sin(rad).toFloat() * trail),
            strokeWidth = 1.6f, cap = StrokeCap.Round
        )
    }
}
