package com.rwmodstudio.ui.screens

import android.graphics.Bitmap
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rwmodstudio.core.ThemeState
import com.rwmodstudio.core.translation.TranslationEngine
import com.rwmodstudio.feature.engine.*
import com.rwmodstudio.ui.theme.RustedBackground
import com.rwmodstudio.ui.theme.RustedError
import com.rwmodstudio.ui.theme.RustedOnBackground
import com.rwmodstudio.ui.theme.RustedPrimary
import com.rwmodstudio.ui.theme.RustedSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 内置引擎（Compose 渲染界面）。
 *
 * 职责：
 * 1) 加载当前单位代码：传入打包原版基底（vanillaInis / vanillaAssetPaths）→ validateAll 全量静态校验 → 解析规格；
 * 2) 固定 60Hz 跑内置模拟器（EngineSimulator），支持寻路移动、索敌开火、炮塔/投射物/火焰/光效/扬尘/残骸；
 * 3) Canvas 按 VISUAL_DIGEST.md 的图层顺序（drawLayer→drawOrder→posY）与帧条/影子/炮塔/投射物规则渲染。
 *
 * 未模拟的行为只在验证页与日志中标注，绝不当作通过；缺失贴图在画面与面板明确标注“缺图”。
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
    var reports by remember { mutableStateOf<Map<String, ValidationReport>>(emptyMap()) }
    var spec by remember { mutableStateOf<EngineUnitSpec?>(null) }
    var registry by remember { mutableStateOf<BuiltInEngineAssetRegistry?>(null) }
    var unitFile by remember { mutableStateOf<File?>(null) }
    var resolvedRoot by remember { mutableStateOf("") }
    var imageSourceInfo by remember { mutableStateOf("") }
    var originSummary by remember { mutableStateOf<List<String>>(emptyList()) }

    // ===== 模拟器状态 =====
    var simulator by remember { mutableStateOf<EngineSimulator?>(null) }
    var snapshot by remember { mutableStateOf<SimSnapshot?>(null) }
    var playing by rememberSaveable { mutableStateOf(false) }
    var autoPatrol by rememberSaveable { mutableStateOf(true) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var bottomTab by rememberSaveable { mutableIntStateOf(0) }

    // ===== 视角（pan/zoom） =====
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var viewInit by remember { mutableStateOf(false) }

    // ===== 地图状态 =====
    var vanillaMaps by remember { mutableStateOf<List<EngineMapEntry>>(emptyList()) }
    var projectMaps by remember { mutableStateOf<List<EngineMapEntry>>(emptyList()) }
    // 地图选择只保存标签（平地测试场 / 四种纯地形 / 当前模组 TMX 地图）；纯地形由标签反查，避免双份状态不同步。
    var mapLabel by rememberSaveable { mutableStateOf(BuiltInTerrain.GRASS.label) }
    var map by remember { mutableStateOf<EngineMap?>(null) }
    var mapBitmaps by remember { mutableStateOf<List<ImageBitmap?>>(emptyList()) }
    var mapLoadError by remember { mutableStateOf<String?>(null) }
    var mapMenuExpanded by remember { mutableStateOf(false) }
    // 相机目标（来自 snapshot.cameraX/Y/Zoom，契约字段）；仅在出现新目标时覆盖视图，之后手势可继续覆盖。
    var lastCameraKey by remember { mutableStateOf<String?>(null) }

    // ===== 交互模式：true = 点击画布放置敌方靶标；false = 设置移动目标 =====
    var enemyMode by rememberSaveable { mutableStateOf(false) }

    // ---------- 加载单位 + 全量验证 + 解析贴图 ----------
    // 键包含 filePath / projectRoot / initialText：切换单位或模组后重新装载，避免复用上一次的规格/贴图。
    LaunchedEffect(filePath, projectRoot, initialText, loadTick) {
        loading = true
        loadError = null
        playing = false
        try {
            val loaded = withContext(Dispatchers.IO) {
                // 先确保中→英翻译引擎就绪：未就绪则中止加载，不把中文原文当英文做校验，避免全量误报未知键。
                // 翻译只作用于内存解析文本，不改写磁盘文件；逐行映射以保留行号。
                val engine = TranslationEngine.getInstance()
                val engineReady = engine.awaitReady()
                if (!engineReady) {
                    throw IllegalStateException("翻译引擎未就绪：无法将中文节名/键名/值还原为标准英文，请重启后重试")
                }
                val vanillaInis = EngineVanillaAssets.readVanillaInis(context)
                val vanillaPaths = EngineVanillaAssets.readAssetPaths(context)
                val projIndex = EngineProjectLoader.load(
                    filePath, initialText, projectRoot,
                    vanillaInis = vanillaInis,
                    extraModRoots = emptyList(),
                    vanillaAssetPaths = vanillaPaths,
                    translator = { text -> engine.translateToEnglish(text) }
                )
                val allReports = BuiltInValidator.validateAll(projIndex)
                val unitSpec = EngineUnitSpec.from(projIndex)
                val reg = BuiltInEngineAssetRegistry(context, projIndex, unitSpec)

                // 预热解码：本体 / 背部 / 影子 / 护盾 / 残骸 / 图标 + 各炮塔 / 投射物贴图
                val g = unitSpec.graphics
                reg.get(g.image); reg.get(g.imageTurret); reg.get(g.imageBack)
                reg.get(g.imageShadow); reg.get(g.imageShield); reg.get(g.imageWreak); reg.get(g.iconBuild)
                unitSpec.turrets.forEach { reg.get(it.image) }
                unitSpec.projectiles.values.forEach { reg.get(it.image); reg.get(it.shadowImage) }

                val mainRef = g.image
                val info = when {
                    mainRef == null -> "未配置 image"
                    reg.missing.containsKey(mainRef) -> "贴图未找到：$mainRef"
                    else -> "贴图：$mainRef"
                }
                val originCount = projIndex.allDocs.groupingBy { projIndex.originOf(it) }.eachCount()
                val diag = originCount.entries.map { (origin, count) -> "${origin.label}：${count} 个" }
                LoadedData(
                    root = projIndex.root.absolutePath,
 reports = allReports,
                    spec = unitSpec,
                    projIndex = projIndex,
                    registry = reg,
                    unitFile = projIndex.currentFile,
                    info = info,
                    diagnostics = diag
                )
            }

            resolvedRoot = loaded.root
            reports = loaded.reports
            spec = loaded.spec
            registry = loaded.registry
            unitFile = loaded.unitFile
            imageSourceInfo = loaded.info
            originSummary = loaded.diagnostics

            val sim = EngineSimulator(loaded.spec, loaded.unitFile, loaded.spec.title)
            sim.reset(autoPatrol)
            simulator = sim
            snapshot = sim.snapshot()

            vanillaMaps = EngineMapAssets.listVanillaMaps(context)
            projectMaps = EngineMapAssets.listProjectMaps(loaded.root)
            mapLabel = BuiltInTerrain.GRASS.label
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

    // ---------- 地图选择 / 装载（单一来源：按 mapLabel 解析 平地测试场 / 内置纯地形 / TMX 条目） ----------
    LaunchedEffect(mapLabel, simulator) {
        val sim = simulator ?: return@LaunchedEffect
        when (val choice = resolveMapChoice(mapLabel)) {
            // 1) 无地图平地测试场（渲染层画纯色网格兜底）。
            is MapChoice.FlatTestField -> {
                sim.setMap(null, "平地测试场")
                map = null
                mapBitmaps = emptyList()
                mapLoadError = null
                sim.reset(autoPatrol)
                snapshot = sim.snapshot()
            }
            // 2) 内置四种纯地形（全草地/全沙漠/全荒土/全海洋），按 label 反查，不引用已删的原版 TMX 资源。
            is MapChoice.BuiltIn -> {
                val built = EngineMapAssets.buildMap(choice.terrain)
                sim.setMap(built, choice.terrain.label)
                map = built
                mapBitmaps = emptyList()
                mapLoadError = null
                sim.reset(autoPatrol)
                snapshot = sim.snapshot()
            }
            // 3) 当前模组 TMX 地图（原版打包地图已随 assets 删除，vanillaMaps 恒为空，此分支仅承接项目地图）。
            is MapChoice.Tmx -> {
                val entry = (vanillaMaps + projectMaps).firstOrNull { it.label == choice.label }
                if (entry == null) {
                    mapLoadError = "地图条目未找到：${choice.label}"
                    return@LaunchedEffect
                }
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
        }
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

    // ---------- 任务相机事件：相机目标出现时平移/缩放视图；不触碰选择/拖拽手势，之后手势仍可覆盖 ----------
    LaunchedEffect(snapshot?.cameraX, snapshot?.cameraY, snapshot?.cameraZoom) {
        val snap = snapshot ?: return@LaunchedEffect
        val cam = cameraViewForTarget(
            worldX = snap.cameraX,
            worldY = snap.cameraY,
            targetZoom = snap.cameraZoom,
            currentZoom = zoom
        ) ?: return@LaunchedEffect
        val key = "${cam.targetZoom}|${cam.targetPanX}|${cam.targetPanY}"
        if (key != lastCameraKey) {
            lastCameraKey = key
            zoom = cam.targetZoom
            pan = Offset(cam.targetPanX, cam.targetPanY)
        }
    }

    val totalErrors = reports.values.flatMap { it.errors }
    val totalWarnings = reports.values.flatMap { it.warnings }
    val totalUnsupported = reports.values.flatMap { it.unsupported }
    val totalInfos = reports.values.flatMap { it.infos }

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
                        else "错误 ${totalErrors.size} · 警告 ${totalWarnings.size} · 未模拟 ${totalUnsupported.size} · 提示 ${totalInfos.size} · 检查 ${reports.size} 个文件",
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
                    DropdownMenu(expanded = mapMenuExpanded, onDismissRequest = { mapMenuExpanded = false }) {
                        MapEntryItem("平地测试场", selected = mapLabel == "平地测试场") {
                            mapLabel = "平地测试场"; mapMenuExpanded = false
                        }
                        HorizontalDivider()
                        EngineMapAssets.listBuiltInMaps().forEach { t ->
                            MapEntryItem(t.label, selected = mapLabel == t.label) {
                                mapLabel = t.label
                                mapMenuExpanded = false
                            }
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
                // 调试伤害注入：非真实战斗链路（仅调试验证血条/护盾吸收）
                OutlinedButton(
                    onClick = {
                        val s = sim ?: return@OutlinedButton
                        s.applyDamageToPrimary(25f)
                        snapshot = s.snapshot()
                    },
                    enabled = hasSim && !loading,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(Icons.Default.Healing, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("调试伤害", fontSize = 11.sp)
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
                val regNow = registry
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
                    if (specNow != null && snapNow != null && regNow != null) {
                        drawEngineScene(
                            spec = specNow,
                            snap = snapNow,
                            map = map,
                            mapBitmaps = mapBitmaps,
                            assets = regNow,
                            zoom = zoom,
                            pan = pan,
                            isDark = isDark
                        )
                    } else {
                        drawRect(if (isDark) Color(0xFF101418) else Color(0xFFF2F4F7))
                    }
                }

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

                // 任务播报 / 波次消息 / 胜负状态（播报来自 snapshot.announcements；胜负读模拟器强类型终态）
                val announcements = snapshot?.announcements.orEmpty()
                val hudLines = announcementDisplayLines(announcements, maxCount = 4)
                val missionStatus = simulator?.currentMissionStatus()
                val badgeLabel = missionBadgeLabel(missionStatus)
                if (hudLines.isNotEmpty() || badgeLabel != null) {
                    Column(
                        Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        badgeLabel?.let { label ->
                            Surface(
                                color = if (missionStatus == "VICTORY") Color(0xB31B7A3D) else Color(0xB3A32626),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                                )
                            }
                        }
                        hudLines.forEach { line ->
                            Surface(color = Color(0xB3000000), shape = RoundedCornerShape(6.dp)) {
                                Text(
                                    line, color = Color.White, fontSize = 9.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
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
                    Surface(color = Color(0xB3000000), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            cameraStatusText(snapshot?.cameraX, snapshot?.cameraY, snapshot?.cameraZoom),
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
                    "验证 ${if (reports.isEmpty()) "" else "${totalErrors.size}/${totalWarnings.size}/${totalUnsupported.size}"}" to 1,
                    "配置/诊断" to 2,
                    "状态/内存" to 3,
                    "地图对象" to 4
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
                1 -> ValidationPanel(reports = reports, onJumpToEditor = onJumpToEditor, projectRoot = projectRoot)
                2 -> ConfigPanel(spec = spec, registry = registry, imageSourceInfo = imageSourceInfo, resolvedRoot = resolvedRoot, originSummary = originSummary)
                3 -> StatusPanel(snapshot = snapshot, spec = spec, missionStatus = simulator?.currentMissionStatus())
                4 -> MapPanel(map = map)
                else -> LogPanel(snapshot = snapshot, missionStatus = simulator?.currentMissionStatus())
            }
        }
    }
}

// ============================================================================
// 内部数据与小组件
// ============================================================================

private data class LoadedData(
    val root: String,
    val reports: Map<String, ValidationReport>,
    val spec: EngineUnitSpec,
    val projIndex: ProjectIndex,
    val registry: BuiltInEngineAssetRegistry,
    val unitFile: File?,
    val info: String,
    val diagnostics: List<String>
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
// 纯 JVM 助手（不依赖 Compose / Android Context，可在单元测试中直接调用）
// ============================================================================

/** 地图选择分类：平地测试场 / 内置纯地形 / 外部 TMX 地图。 */
internal sealed interface MapChoice {
    data object FlatTestField : MapChoice
    data class BuiltIn(val terrain: BuiltInTerrain) : MapChoice
    data class Tmx(val label: String) : MapChoice
}

/** 纯地形选项（展示顺序 = BuiltInTerrain.entries，与原版/项目 TMX 地图并存）。 */
internal fun builtInTerrainOptions(): List<BuiltInTerrain> = BuiltInTerrain.entries.toList()

/** 按 label 反查内置纯地形；非内置地形返回 null。 */
internal fun terrainForLabel(label: String?): BuiltInTerrain? =
    BuiltInTerrain.entries.firstOrNull { it.label == label }

/** 解析地图选择标签（单一来源：平地测试场 / 内置纯地形 / TMX 条目）。 */
internal fun resolveMapChoice(label: String?): MapChoice {
    val l = label ?: return MapChoice.FlatTestField
    return when {
        l == "平地测试场" -> MapChoice.FlatTestField
        else -> terrainForLabel(l)?.let { MapChoice.BuiltIn(it) } ?: MapChoice.Tmx(l)
    }
}

/** 相机目标 → 视图变换结果（渲染层：屏幕 = 中心 + 世界坐标 × 缩放；居中目标点即 pan = -world×zoom）。 */
internal data class CameraView(
    val targetZoom: Float,
    val targetPanX: Float,
    val targetPanY: Float,
)

/**
 * 计算任务相机事件应落到的视图缩放/偏移；目标点缺失返回 null（保持跟随单位）。
 * 缩放到与现有手势一致的 [0.25f, 4f] 区间。
 */
internal fun cameraViewForTarget(
    worldX: Float?,
    worldY: Float?,
    targetZoom: Int?,
    currentZoom: Float,
): CameraView? {
    if (worldX == null || worldY == null) return null
    val zoom = targetZoom?.toFloat()?.coerceIn(0.25f, 4f)
        ?: currentZoom.coerceIn(0.25f, 4f)
    return CameraView(targetZoom = zoom, targetPanX = -worldX * zoom, targetPanY = -worldY * zoom)
}

/** 相机状态展示文本；无任务相机目标时跟随单位。 */
internal fun cameraStatusText(x: Float?, y: Float?, zoom: Int?): String = when {
    x != null && y != null -> "相机=(${"%.1f".format(x)}, ${"%.1f".format(y)})" +
        (zoom?.let { " 缩放=$it" } ?: "")
    else -> "相机=跟随单位"
}

/**
 * 播报展示行：最新在前，最多 [maxCount] 条，tick 换算秒前缀。
 * 对齐模拟器 60 tick/秒（EngineSimulator.TICKS_PER_SECOND）。
 */
internal fun announcementDisplayLines(
    announcements: List<SimAnnouncement>,
    maxCount: Int = 6,
): List<String> {
    if (maxCount <= 0) return emptyList()
    return announcements.asReversed().take(maxCount).map { a ->
        "[${"%.2f".format(a.tick / 60.0)}s] ${a.text}"
    }
}

/**
 * 模拟器强类型任务终态（RUNNING / VICTORY / DEFEAT，见 EngineSimulator.currentMissionStatus）
 * → 徽标文案；进行中/空值返回 null。不按播报文本关键词猜测。
 */
internal fun missionBadgeLabel(status: String?): String? = when (status) {
    "VICTORY" -> "胜利"
    "DEFEAT" -> "失败"
    else -> null
}
