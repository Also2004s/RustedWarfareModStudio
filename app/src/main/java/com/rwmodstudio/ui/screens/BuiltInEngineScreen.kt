package com.rwmodstudio.ui.screens

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig
import com.rwmodstudio.core.SettingsManager
import com.rwmodstudio.core.ThemeState
import com.rwmodstudio.feature.engine.EngineMessageLocation
import com.rwmodstudio.feature.engine.EngineMessageLocator
import com.rwmodstudio.feature.engine.RwxDemoMapLocator
import com.rwmodstudio.feature.engine.RwxModLoadResult
import com.rwmodstudio.feature.engine.RwxReplayLocalMod
import com.rwmodstudio.feature.engine.RwxReplayLocator
import com.rwmodstudio.feature.engine.RwxReplayMetadata
import com.rwmodstudio.feature.engine.RwxReplayMetadataReader
import com.rwmodstudio.feature.engine.RwxReplayModLocator
import com.rwmodstudio.feature.engine.RwxSaveLocator
import com.rwmodstudio.feature.engine.RwxSingleModValidator
import com.rwmodstudio.feature.engine.RwxUnitFields
import com.rwmodstudio.feature.engine.matchReplayUnits
import io.github.rwx.host.RwxEngineHost
import com.rwmodstudio.ui.components.AppDialog
import com.rwmodstudio.ui.components.DialogActionButton
import com.rwmodstudio.ui.screens.engine.EngineMapPicker
import com.rwmodstudio.ui.screens.engine.EngineNameInputDialog
import com.rwmodstudio.ui.screens.engine.EngineSaveSelector
import com.rwmodstudio.ui.screens.engine.EngineSettingsDialog
import com.rwmodstudio.ui.screens.engine.EngineTargetPreset
import com.rwmodstudio.ui.screens.engine.EngineTargetPresetPicker
import com.rwmodstudio.ui.screens.engine.EngineTargetPresetStore
import com.rwmodstudio.ui.screens.engine.battleEntryModeLabel
import com.rwmodstudio.util.FileImportHelper
import com.rwmodstudio.ui.theme.RustedBackground
import com.rwmodstudio.ui.theme.RustedAccent
import com.rwmodstudio.ui.theme.RustedError
import com.rwmodstudio.ui.theme.RustedOnBackground
import com.rwmodstudio.ui.theme.EngineHighlight
import com.rwmodstudio.ui.theme.RustedSecondary
import com.rwmodstudio.ui.theme.RustedSurface
import io.github.rwx.BattleEntryMode
import io.github.rwx.RwxBattleRoomOptions
import io.github.rwx.RwxRenderBackend
import io.github.rwx.RwxSessionController
import io.github.rwx.i18n.I18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * 内置游戏引擎（单模组原版加载结果页）。
 *
 * 数据全部来自 rwx-engine 内的原版 RWX 加载链路（[RwxSingleModValidator] → RwxEngineHost）：
 * 加载统计、错误、警告、单位列表与单位字段均直读原版 [CustomUnitConfig] / ModInfo，
 * 本页不写任何校验规则、解析规则或字段映射。
 *
 * 原版图形/渲染类已随 rwx-android 模块（AndroidGraphicsEngine / CanvasGameView / GameViewOpenGL）
 * 编译接入；原版会话帧循环（AndroidGameSession / AndroidFrameScheduler）尚未搬运，本页只展示单模组原版加载结果，
 * 不含任何自写 Canvas 模拟或校验规则。
 * 调用方签名保持兼容：initialText / filePath / projectRoot / onBack / onJumpToEditor。
 */
@Composable
fun BuiltInEngineScreen(
    initialText: String,
    filePath: String,
    projectRoot: String,
    onBack: () -> Unit = {},
    onJumpToEditor: (EngineMessageLocation) -> Unit = {},
    onFullscreenChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val localView = LocalView.current

    var loadTick by remember { mutableIntStateOf(0) }
    var lastReloadRevisionSeen by remember { mutableStateOf(RwxEngineHost.getReloadRevision()) }
    val restoredSession = remember {
        BuiltInEngineSessionKeeper.takeIf { it.matches(filePath, projectRoot) }
    }
    var skipRestoredLoad by remember { mutableStateOf(restoredSession != null) }
    var loading by remember { mutableStateOf(restoredSession == null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf(restoredSession?.result) }
    var selectedIndex by remember { mutableStateOf(0) }
    var persistenceEnabled by remember { mutableStateOf(SettingsManager.builtInEnginePersistence) }
    var bottomTab by rememberSaveable { mutableIntStateOf(0) }
    var panelSnap by rememberSaveable { mutableIntStateOf(restoredSession?.preWindowPanelSnap ?: 0) }
    var preDemoSnap by rememberSaveable { mutableIntStateOf(0) }
    // 游戏画面小窗：仅把游戏画面缩成页内浮窗，不把整个程序窗口化；放大后恢复此前演示布局。
    var windowedDemo by remember { mutableStateOf(false) }
    var preWindowPanelSnap by remember { mutableIntStateOf(restoredSession?.preWindowPanelSnap ?: 0) }
    // 演示画面高度档位：0=紧凑（默认）1=标准 2=大屏；rememberSaveable + settings.json 双持久化。
    var demoSnap by rememberSaveable { mutableIntStateOf(SettingsManager.builtInDemoScreenSnap) }
    val persistDemoSnap: (Int) -> Unit = { value ->
        val clamped = value.coerceIn(0, 2)
        demoSnap = clamped
        SettingsManager.builtInDemoScreenSnap = clamped
    }
    var fullscreen by rememberSaveable { mutableStateOf(false) }

    // 真实对局模拟地图：原版全部地图 + 当前模组 + 外部标准地图目录（动态扫描）；默认原版真实遭遇战地图，记忆上次选择。
    var battleMaps by remember { mutableStateOf<List<RwxDemoMapLocator.DemoMapOption>>(emptyList()) }
    var battleMapWarnings by remember { mutableStateOf<List<String>>(emptyList()) }
    var battleMapScanning by remember { mutableStateOf(true) }
    var battleMapScanTick by remember { mutableIntStateOf(0) }
    // 原版开房间配置（默认困难、标准开局、默认资金、1x 收入、9 AI、原版默认 5v5 分边）
    var battleRoomOptions by remember { mutableStateOf(restoredSession?.battleRoomOptions ?: RwxBattleRoomOptions()) }
    LaunchedEffect(context, result?.modDir?.absolutePath, battleMapScanTick) {
        battleMapScanning = true
        val scan = withContext(Dispatchers.IO) {
            RwxDemoMapLocator.scanBattleMaps(context, result?.modDir)
        }
        battleMaps = scan.options
        battleMapWarnings = scan.warnings
        battleMapScanning = false
    }
    var selectedBattleMapKey by rememberSaveable {
        mutableStateOf(restoredSession?.selectedBattleMapKey?.takeIf { it.isNotBlank() } ?: SettingsManager.builtInBattleMapKey)
    }
    LaunchedEffect(battleMaps, selectedBattleMapKey) {
        if (battleMaps.isNotEmpty() && battleMaps.none { it.key == selectedBattleMapKey }) {
            val fallback = RwxDemoMapLocator.defaultMapKey(battleMaps)
            selectedBattleMapKey = fallback
            SettingsManager.builtInBattleMapKey = fallback
        }
    }
    val selectedBattleMap = battleMaps.firstOrNull { it.key == selectedBattleMapKey }
        ?: battleMaps.firstOrNull { it.key == RwxDemoMapLocator.defaultMapKey(battleMaps) }

    // 存档选择器数据：仅在真实对局入口选择「继续开始（加载存档）」时扫描存档目录；切回其它方式不扫描。
    var saveEntries by remember { mutableStateOf<List<RwxSaveLocator.SaveEntry>>(emptyList()) }
    var saveWarnings by remember { mutableStateOf<List<String>>(emptyList()) }
    var saveScanning by remember { mutableStateOf(false) }
    var saveScanTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, saveScanTick, battleRoomOptions.entryMode) {
        if (battleRoomOptions.entryMode == BattleEntryMode.SavedGame) {
            saveScanning = true
            val scan = withContext(Dispatchers.IO) { RwxSaveLocator.scanWithWarnings(context) }
            saveEntries = scan.entries
            saveWarnings = scan.warnings
            saveScanning = false
        }
    }
    // 标靶生命周期开关（默认保留原行为）：可禁用标靶前 0.2s 无敌与死亡后复活，仅作用于标靶。
    var targetInvulnerable by remember { mutableStateOf(SettingsManager.builtInDemoTargetInvulnerable) }
    var targetRespawn by remember { mutableStateOf(SettingsManager.builtInDemoTargetRespawn) }

    // ===== 原版局内演示（宿主控制器，内部会话/帧循环/渲染全部来自原版 rwx-android） =====
    val controller = remember { restoredSession?.controller ?: RwxSessionController() }
    var demoStarted by remember { mutableStateOf(restoredSession?.demoStarted ?: false) }
    // 持久化恢复：会话仍挂在控制器上并保持暂停，界面按离开前最后停留的页面恢复。
    var hasSuspendedSession by remember { mutableStateOf(restoredSession != null) }
    var fullDemo by remember { mutableStateOf(restoredSession?.fullDemo ?: false) }
    var demoUnitName by remember { mutableStateOf(restoredSession?.demoUnitName) }
    var waterDemo by remember { mutableStateOf(restoredSession?.waterDemo ?: false) }
    var demoSpeed by remember { mutableStateOf(restoredSession?.demoSpeed ?: 1f) }
    var demoPaused by remember { mutableStateOf(restoredSession?.demoPaused ?: false) }
    var targetPresets by remember { mutableStateOf(EngineTargetPresetStore.load()) }
    var selectedTargetPresetId by remember { mutableStateOf(SettingsManager.builtInDemoTargetPresetId) }
    val selectedTargetPreset = EngineTargetPresetStore.resolveSelected(targetPresets, selectedTargetPresetId)
    var demoStatus by remember { mutableStateOf(restoredSession?.demoStatus) }
    var showEngineSettings by remember { mutableStateOf(false) }
    var pendingNameAction by remember { mutableStateOf<EngineNameAction?>(null) }
    var nameInput by remember { mutableStateOf("") }

    // ===== 全屏演示/回放：同一个原版会话与渲染视图，仅切换布局/方向/系统栏 =====
    var savedOrientation by remember { mutableIntStateOf(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) }
    var orientationCaptured by remember { mutableStateOf(false) }
    val setFullscreen: (Boolean) -> Unit = { next ->
        if (next != fullscreen) {
            val activity = context.findActivity()
            if (next) {
                if (!orientationCaptured) {
                    savedOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    orientationCaptured = true
                }
                fullscreen = true
                onFullscreenChange(true)
                // 全屏只隐藏宿主界面与系统栏，绝不能隐藏原版游戏自身的 HUD/按钮；
                // 真实对局与回放都保留原版游戏界面并铺满横屏。
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                fullscreen = false
                onFullscreenChange(false)
                if (activity != null) {
                    activity.requestedOrientation = if (orientationCaptured) {
                        savedOrientation
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }
                orientationCaptured = false
            }
        }
    }
    BackHandler(enabled = fullscreen) { setFullscreen(false) }
    val configuration = LocalConfiguration.current
    DisposableEffect(fullscreen, configuration.orientation) {
        val activity = context.findActivity()
        val window = activity?.window
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, !fullscreen)
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            if (fullscreen) {
                // 真·沉浸式：隐藏状态栏/导航栏，旋转后再次应用，避免系统栏回弹；
                // decorFitsSystemWindows=false 让原版画面真正铺到屏幕四边。
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
                window.decorView.postDelayed({
                    if (fullscreen) {
                        WindowCompat.setDecorFitsSystemWindows(window, false)
                        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                        insetsController.hide(WindowInsetsCompat.Type.systemBars())
                    }
                }, 180L)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }
    DisposableEffect(Unit) {
        onDispose {
            val activity = context.findActivity()
            runCatching {
                activity?.window?.let { w ->
                    WindowCompat.setDecorFitsSystemWindows(w, true)
                    w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    WindowCompat.getInsetsController(w, w.decorView).show(WindowInsetsCompat.Type.systemBars())
                }
            }
            runCatching {
                if (activity != null && orientationCaptured) {
                    activity.requestedOrientation = savedOrientation
                }
            }
            runCatching { onFullscreenChange(false) }
        }
    }

    // ===== 原版回放播放（ReplayEngine） =====
    val scope = rememberCoroutineScope()
    var replayFiles by remember { mutableStateOf<List<RwxReplayLocator.ReplayEntry>>(emptyList()) }
    var replayDirs by remember { mutableStateOf<List<File>>(emptyList()) }
    var replayScanning by remember { mutableStateOf(false) }
    var replayImporting by remember { mutableStateOf(false) }
    var replayReloadTick by remember { mutableIntStateOf(0) }
    var replayStarted by remember { mutableStateOf(false) }
    var replayPath by remember { mutableStateOf<String?>(null) }
    var replayLoading by remember { mutableStateOf(false) }
    var replayErrorText by remember { mutableStateOf<String?>(null) }
    var replayEnded by remember { mutableStateOf(false) }
    var replaySeeking by remember { mutableStateOf(false) }
    var replayDebugInfo by remember { mutableStateOf<RwxSessionController.ReplayUnitDebugInfo?>(null) }
    var replayTeamKey by remember { mutableStateOf<Int?>(null) }
    var replayMetadataByPath by remember { mutableStateOf<Map<String, RwxReplayMetadata>>(emptyMap()) }
    var replayLocalMods by remember { mutableStateOf<List<RwxReplayLocalMod>>(emptyList()) }
    var replayActiveModFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var replayActiveModTitles by remember { mutableStateOf<List<String>>(emptyList()) }
    var replayPreparing by remember { mutableStateOf(false) }
    var reduceReplayDebugInfo by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(reduceReplayDebugInfo) {
        controller.setReduceReplayDebugInfo(reduceReplayDebugInfo)
    }

    LaunchedEffect(replayReloadTick) {
        replayScanning = true
        withContext(Dispatchers.IO) {
            replayDirs = RwxReplayLocator.searchDirs()
            replayFiles = RwxReplayLocator.scan()
            replayLocalMods = RwxReplayModLocator.scan(
                defaultPath = SettingsManager.defaultModPath(),
                currentProjectRoot = projectRoot,
            )
        }
        replayScanning = false
    }

    // 回放列表元信息：按文件读取游戏版本与内嵌单位所属模组，后台顺序读并逐条刷新列表行。
    LaunchedEffect(replayFiles) {
        for (entry in replayFiles) {
            val path = entry.file.absolutePath
            val cached = RwxReplayMetadataReader.cached(entry.file)
            val metadata = cached ?: withContext(Dispatchers.IO) { RwxReplayMetadataReader.read(entry.file) }
            if (replayMetadataByPath[path] != metadata) {
                replayMetadataByPath = replayMetadataByPath + (path to metadata)
            }
        }
    }

    LaunchedEffect(demoStarted, replayStarted) {
        if (!demoStarted && !replayStarted && fullscreen) setFullscreen(false)
    }
    LaunchedEffect(demoStarted, replayStarted, windowedDemo, fullscreen, hasSuspendedSession) {
        com.rwmodstudio.CrashReporter.setStage(
            "BuiltInEngine demo=$demoStarted replay=$replayStarted windowed=$windowedDemo fullscreen=$fullscreen suspended=$hasSuspendedSession mod=${result?.modDir?.name ?: "null"}"
        )
    }

    // 有进行中的演示 / 真实对局 / 回放时，返回需二次确认，避免误触丢失当前游戏进度。
    var showExitConfirm by remember { mutableStateOf(false) }
    val hasActiveGameSession = demoStarted || replayStarted
    BackHandler(enabled = !fullscreen && hasActiveGameSession) {
        if (persistenceEnabled && demoStarted && !replayStarted) {
            onBack()
        } else {
            showExitConfirm = true
        }
    }

    val replayImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                replayImporting = true
                withContext(Dispatchers.IO) {
                    runCatching {
                        FileImportHelper.importFromUri(context, uri, File(SettingsManager.replayImportDir))
                    }
                }
                replayImporting = false
                replayReloadTick++
            }
        }
    }

    // 当前打开文件对应的原版 CustomUnitConfig（按 configPath 归一化后与 modDir 相对路径比对）。
    val openedUnitConfig = remember(result, filePath) {
        val r = result
        if (r == null) null else findCurrentFileUnitConfig(r, filePath)
    }
    val stopDemoAction: () -> Unit = {
        com.rwmodstudio.CrashReporter.setStage("BuiltInEngine stopDemoAction")
        demoStarted = false
        demoPaused = false
        hasSuspendedSession = false
        windowedDemo = false
        panelSnap = preWindowPanelSnap
        // 不在点击回调里同步拆原生画面：等界面把这帧卸载完，再统一停止并释放会话。
    }
    LaunchedEffect(demoStarted, replayStarted, hasSuspendedSession) {
        if (!demoStarted && !replayStarted && !hasSuspendedSession && controller.isAttached) {
            delay(32)
            if (!demoStarted && !replayStarted && !hasSuspendedSession && controller.isAttached) {
                com.rwmodstudio.CrashReporter.setStage("BuiltInEngine deferredDetachStart")
                runCatching { controller.detach() }
                com.rwmodstudio.CrashReporter.setStage("BuiltInEngine deferredDetachDone")
            }
        }
    }
    val onEngineReloaded: () -> Unit = {
        // 重载结果统一回读到底部「沙盒/错误/警告」三栏，不再在游戏画面上方重复显示旧状态文字。
        if (demoStatus?.contains("重载") == true) demoStatus = null
        val current = result
        if (current != null) {
            val updated = RwxSingleModValidator.refreshCurrentResult(current)
            result = updated
            if (updated.errors.isNotEmpty()) {
                bottomTab = 1
            } else if (updated.warnings.isNotEmpty()) {
                bottomTab = 2
            }
        }
    }
    // 游戏内沙盒面板的 Reload units / Quick reload 走原版 ModManager.applyMods；
    // 完成后由宿主 revision 同步刷新界面底部三栏，并给出与程序内按钮一致的提示。
    LaunchedEffect(Unit) {
        while (true) {
            delay(300)
            val revision = RwxEngineHost.getReloadRevision()
            if (revision != lastReloadRevisionSeen) {
                lastReloadRevisionSeen = revision
                onEngineReloaded()
                val report = RwxEngineHost.getLastReloadReport()
                if (report.isNotBlank()) {
                    Toast.makeText(context, report, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    // 指定模组回放结束后，下一次进入普通演示/回放前恢复当前编辑器模组，避免把回放指定模组带到普通模式。
    val restoreBaseModAfterReplayOverride: suspend () -> Unit = {
        if (RwxEngineHost.isReplayModsMode() || RwxEngineHost.isReplayModOverrideActive() || replayActiveModFiles.isNotEmpty()) {
            val restored = withContext(Dispatchers.IO) {
                RwxEngineHost.setReplayModOverride(false)
                RwxSingleModValidator.loadSingleMod(context, filePath, projectRoot)
            }
            result = restored
            replayActiveModFiles = emptyList()
            replayActiveModTitles = emptyList()
        }
    }
    val startSingleDemoNow: () -> Unit = {
        com.rwmodstudio.CrashReporter.setStage("BuiltInEngine startSingleDemoAction")
        windowedDemo = false
        if (hasSuspendedSession && controller.isAttached) {
            demoStarted = true
        } else {
            fullDemo = false; waterDemo = false; controller.detach(); demoPaused = false; demoStarted = true
            demoUnitName = openedUnitConfig?.let { RwxUnitFields.displayName(it) } ?: "未知单位"
            hasSuspendedSession = false
        }
    }
    val startSingleDemoAction: () -> Unit = {
        if (replayStarted) {
            controller.stopReplay(); controller.detach()
            replayStarted = false; replayPath = null; replayLoading = false; replayErrorText = null; replayEnded = false
        }
        if (RwxEngineHost.isReplayModsMode() || replayActiveModFiles.isNotEmpty()) {
            scope.launch {
                restoreBaseModAfterReplayOverride()
                startSingleDemoNow()
            }
        } else {
            startSingleDemoNow()
        }
    }
    val startFullDemoNow: () -> Unit = {
        windowedDemo = false
        if (hasSuspendedSession && controller.isAttached) {
            demoStarted = true
        } else {
            fullDemo = true; waterDemo = false; controller.detach(); demoPaused = false; demoStarted = true
            demoUnitName = null
            hasSuspendedSession = false
        }
    }
    val startFullDemoAction: () -> Unit = {
        if (replayStarted) {
            controller.stopReplay(); controller.detach()
            replayStarted = false; replayPath = null; replayLoading = false; replayErrorText = null; replayEnded = false
        }
        if (RwxEngineHost.isReplayModsMode() || replayActiveModFiles.isNotEmpty()) {
            scope.launch {
                restoreBaseModAfterReplayOverride()
                startFullDemoNow()
            }
        } else {
            startFullDemoNow()
        }
    }
    val latestPersistence = remember { mutableStateOf<EnginePersistenceSnapshot?>(null) }
    latestPersistence.value = EnginePersistenceSnapshot(
        persistenceEnabled = persistenceEnabled,
        demoStarted = demoStarted,
        hasSuspendedSession = hasSuspendedSession,
        replayStarted = replayStarted,
        result = result,
        fullDemo = fullDemo,
        demoUnitName = demoUnitName,
        waterDemo = waterDemo,
        demoSpeed = demoSpeed,
        demoPaused = demoPaused,
        demoStatus = demoStatus,
        selectedBattleMapKey = selectedBattleMapKey,
        battleRoomOptions = battleRoomOptions,
        windowedDemo = windowedDemo,
        preWindowPanelSnap = preWindowPanelSnap,
    )
    LaunchedEffect(persistenceEnabled) {
        controller.setHostLiveReloadDisabled(persistenceEnabled)
    }
    DisposableEffect(Unit) {
        onDispose {
            val snap = latestPersistence.value
            val keepWindow = snap != null && snap.windowedDemo && snap.demoStarted && !snap.replayStarted
            val keepPersistent = snap != null && snap.persistenceEnabled &&
                (snap.demoStarted || snap.hasSuspendedSession) && !snap.replayStarted
            com.rwmodstudio.CrashReporter.setStage(
                "BuiltInEngine onDispose keepWindow=$keepWindow keepPersistent=$keepPersistent demo=${snap?.demoStarted} replay=${snap?.replayStarted}"
            )
            if (snap != null && (keepWindow || keepPersistent)) {
                BuiltInEngineSessionKeeper.save(
                    controller = controller,
                    filePath = filePath,
                    projectRoot = projectRoot,
                    result = snap.result,
                    demoStarted = snap.demoStarted,
                    fullDemo = snap.fullDemo,
                    demoUnitName = snap.demoUnitName,
                    waterDemo = snap.waterDemo,
                    demoSpeed = snap.demoSpeed,
                    demoPaused = snap.demoPaused,
                    demoStatus = snap.demoStatus,
                    selectedBattleMapKey = snap.selectedBattleMapKey,
                    battleRoomOptions = snap.battleRoomOptions,
                    preWindowPanelSnap = snap.preWindowPanelSnap,
                )
                runCatching { controller.suspendHost() }
                BuiltInEngineSessionKeeper.floatingWindow = keepWindow
                // 点击「小窗」默认进入顶部分屏，之后可在分屏里再切到悬浮小窗。
                if (keepWindow) BuiltInEngineSessionKeeper.floatingDocked = true
            } else {
                BuiltInEngineSessionKeeper.clear()
                // 页面销毁时原生画面视图也在同步拆除，延迟到下一帧再停会话，避免与视图销毁竞争闪退。
                Handler(Looper.getMainLooper()).post { runCatching { controller.detach() } }
            }
        }
    }

    LaunchedEffect(filePath, projectRoot, loadTick) {
        if (skipRestoredLoad) {
            skipRestoredLoad = false
            return@LaunchedEffect
        }
        BuiltInEngineSessionKeeper.clear()
        loading = true
        loadError = null
        result = null
        selectedIndex = 0
        hasSuspendedSession = false
        demoUnitName = null
        controller.stopReplay()
        controller.detach()
        demoStarted = false
        demoStatus = null
        replayStarted = false
        replayPath = null
        replayLoading = false
        replayErrorText = null
        replayEnded = false
        try {
            val loaded = withContext(Dispatchers.IO) {
                RwxSingleModValidator.loadSingleMod(context, filePath, projectRoot)
            }
            result = loaded
            // 进入页面默认停留在「沙盒」页，不因存在错误/警告而自动切到「错误」。
            bottomTab = 0
            // 单单位演示使用自建原版小地图，不依赖模组地图列表。
            if (replayStarted) {
                controller.stopReplay()
                controller.detach()
            }
            replayStarted = false
            replayPath = null
            replayLoading = false
            replayErrorText = null
            replayEnded = false

            // 进入页面加载完成后默认直接开始当前打开文件单位的单单位原版演示；
            // 当前文件不含单位配置（如 all-units.template）时不自动演示、由界面明确提示。
            demoPaused = false
            val current = findCurrentFileUnitConfig(loaded, filePath)
            if (current != null) {
                fullDemo = false
                waterDemo = false
                controller.detach()
                demoStarted = true
                demoStatus = null
            } else {
                demoStarted = false
                demoStatus = null
            }
        } catch (t: Throwable) {
            loadError = t.message ?: t.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    LaunchedEffect(replayStarted, replayPath, reduceReplayDebugInfo) {
        replayTeamKey = null
        if (!replayStarted || replayPath == null) {
            replayLoading = false
            replayErrorText = null
            replayEnded = false
            replaySeeking = false
            replayDebugInfo = null
            return@LaunchedEffect
        }
        bottomTab = 0
        while (replayStarted) {
            if (!controller.isAttached) {
                replayLoading = true
                replaySeeking = false
                replayDebugInfo = null
                delay(100)
                continue
            }
            val status = controller.replayStatus(replayPath)
            replayLoading = status.loading
            replayEnded = status.ended
            replaySeeking = status.seeking
            if (status.error != null) {
                replayErrorText = friendlyReplayError(status.error)
                replayDebugInfo = null
                break
            }
            if (reduceReplayDebugInfo) {
                replayDebugInfo = null
            } else {
                replayDebugInfo = runCatching { controller.replayUnitDebugInfo() }.getOrNull()
            }
            delay(200)
        }
    }

    val onSelectDemoTarget: (EngineTargetPreset) -> Unit = { preset ->
        selectedTargetPresetId = preset.id
        SettingsManager.builtInDemoTargetPresetId = preset.id
        // 选择标靶方案后进入“待放置”：不立即生成，之后点击游戏画面按方案放下一组标靶。
        if (controller.isAttached) controller.requestPlaceDemoTargets(preset.unitIds)
        if (demoStatus?.contains("回退") == true) demoStatus = null
    }

    val onCreateTargetPreset: (String, List<String>) -> Unit = { name, ids ->
        val created = EngineTargetPreset(EngineTargetPresetStore.newId(), name, ids)
        val updated = targetPresets + created
        targetPresets = updated
        EngineTargetPresetStore.saveCustom(updated.filter { !it.builtIn })
        onSelectDemoTarget(created)
    }

    val onDeleteTargetPreset: (EngineTargetPreset) -> Unit = { preset ->
        val updated = targetPresets.filterNot { it.id == preset.id }
        targetPresets = updated
        EngineTargetPresetStore.saveCustom(updated.filter { !it.builtIn })
        if (selectedTargetPresetId == preset.id) {
            selectedTargetPresetId = EngineTargetPresetStore.DEFAULT_ID
            SettingsManager.builtInDemoTargetPresetId = EngineTargetPresetStore.DEFAULT_ID
            if (controller.isAttached) controller.requestPlaceDemoTargets(emptyList())
        }
    }

    val onToggleDemoPause: (Boolean) -> Unit = { paused ->
        demoPaused = paused
        controller.setDemoPaused(paused)
    }

    val unitNameResolver: (String) -> String = { id ->
        result?.activeConfigs?.firstOrNull { targetKeyOf(it) == id || it.name == id || RwxUnitFields.id(it) == id }
            ?.let { RwxUnitFields.displayName(it) } ?: id
    }

    val onClearDemoTargets: () -> Unit = {
        controller.clearDemoTargets()
    }

    // 标靶生命周期开关：切换后立即写入持久化并下发控制器（演示中/未演示都可用）。
    val onTargetInvulnerableChange: (Boolean) -> Unit = { enabled ->
        targetInvulnerable = enabled
        SettingsManager.builtInDemoTargetInvulnerable = enabled
        controller.setTargetLifecycleOptions(enabled, targetRespawn)
    }
    val onTargetRespawnChange: (Boolean) -> Unit = { enabled ->
        targetRespawn = enabled
        SettingsManager.builtInDemoTargetRespawn = enabled
        controller.setTargetLifecycleOptions(targetInvulnerable, enabled)
    }

    // 原版游戏内菜单回调：设置打开原版设置项面板，保存/导出使用原版 I18n 表单文案并调用原版会话。
    controller.onOpenInGameSettings = { showEngineSettings = true }
    controller.onInGameSaveRequested = {
        nameInput = "save_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        pendingNameAction = EngineNameAction.Save
    }
    controller.onInGameExportMapRequested = {
        nameInput = "map_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        pendingNameAction = EngineNameAction.Export
    }
    controller.onPasswordDialogRequested = { request ->
        BuiltInEngineSessionKeeper.pendingPasswordDialog = request
    }

    // 回放列表删除：正在播放的条目拒绝删除（需先退出回放）；其余真实删盘并刷新列表，失败给提示。
    val deleteReplayFile: (File) -> Unit = { file ->
        val isPlayingThis = replayStarted && replayPath != null &&
            runCatching { File(replayPath!!).canonicalPath == file.canonicalPath }.getOrDefault(false)
        if (isPlayingThis) {
            Toast.makeText(context, "该回放正在播放，请先退出回放再删除", Toast.LENGTH_SHORT).show()
        } else {
            scope.launch {
                val deleted = withContext(Dispatchers.IO) {
                    runCatching {
                        if (!file.exists()) true else file.delete() || !file.exists()
                    }.getOrDefault(false)
                }
                if (deleted) {
                    replayReloadTick++
                } else {
                    Toast.makeText(context, "删除失败：${file.name}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(RustedBackground)) {
        // ===== 顶部加载统计（固定，不被底部面板遮挡） =====
        // 演示/回放进行中隐藏统计卡片，把高度全部让给原版游戏画面；退出后恢复显示。
        if (!(demoStarted || replayStarted)) {
            StatsCard(
                result = result,
                loading = loading,
                loadError = loadError,
                openedUnitConfig = openedUnitConfig,
                onStartDemo = startSingleDemoAction,
                persistenceEnabled = persistenceEnabled,
                onPersistenceChange = { enabled ->
                    persistenceEnabled = enabled
                    SettingsManager.builtInEnginePersistence = enabled
                    controller.setHostLiveReloadDisabled(enabled)
                },
                onRefresh = { loadTick++ }
            )
        }

        // ===== 统计下方：上方演示区 + 可拖动底部面板（占位式布局，不覆盖顶部统计/控制区） =====
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val density = LocalDensity.current
            // 无可见 grabber：底部收起态只保留紧凑 tab 栏本身作为不可见拖动手势区。
            val collapsedHeight = 36.dp
            val halfHeight = maxHeight * 0.45f
            val expandedHeight = maxHeight * 0.84f // 非演示态底部面板大展开（占下方可用区域约 84%）
            val sessionPlaying = demoStarted || replayStarted
            val demoActive = demoStarted && !replayStarted
            val layoutDemoActive = demoActive && !windowedDemo
            val windowWidth = (maxWidth * 0.72f).coerceAtMost(320.dp)
            val windowHeight = (windowWidth * 9f / 16f + 38.dp).coerceAtMost(maxHeight * 0.6f)
            val toggleDemoWindow: () -> Unit = {
                if (!windowedDemo) {
                    preWindowPanelSnap = panelSnap
                    windowedDemo = true
                    panelSnap = 2
                    // 点击「小窗」直接离开内置引擎页，回到来源页面显示应用级小窗；
                    // 同步写入快照，确保离场时按小窗态保留会话而不是直接销毁。
                    latestPersistence.value = latestPersistence.value?.copy(
                        windowedDemo = true,
                        preWindowPanelSnap = preWindowPanelSnap,
                    )
                    onBack()
                } else {
                    windowedDemo = false
                    panelSnap = preWindowPanelSnap
                }
            }

            val collapsedPx = with(density) { collapsedHeight.toPx() }
            val halfPx = with(density) { halfHeight.toPx() }
            val expandedPx = with(density) { expandedHeight.toPx() }
            val totalHeightPx = with(density) { maxHeight.toPx() }

            // 演示画面三档高度（含顶部紧凑控制条）：紧凑默认→标准→大屏。
            // 大屏时底部仅留 36dp 收起 tab 栏；紧凑/标准时下方栏目自动获得剩余空间且无空洞。
            val demoLargePx = (totalHeightPx - collapsedPx).coerceAtLeast(0f)
            val demoCompactPx = demoLargePx * 0.56f
            val demoStandardPx = demoLargePx * 0.78f
            val demoPresetPx = floatArrayOf(demoCompactPx, demoStandardPx, demoLargePx)
            val maxPanelPx = if (layoutDemoActive) (totalHeightPx - demoCompactPx).coerceAtLeast(collapsedPx) else expandedPx
            val nearestDemoSnap: (Float) -> Int = { height ->
                var best = 0
                for (i in demoPresetPx.indices) {
                    if (kotlin.math.abs(demoPresetPx[i] - height) < kotlin.math.abs(demoPresetPx[best] - height)) best = i
                }
                best
            }

            // 吸附档位：0=收起，1=半展开，2=大展开；状态可保存（声明在页面顶层，见 panelSnap）
            var wasSessionPlaying by remember { mutableStateOf(false) }
            LaunchedEffect(sessionPlaying) {
                if (sessionPlaying && !wasSessionPlaying) {
                    preDemoSnap = panelSnap
                    panelSnap = 0
                } else if (!sessionPlaying && wasSessionPlaying) {
                    panelSnap = preDemoSnap
                }
                wasSessionPlaying = sessionPlaying
            }

            var isDragging by remember { mutableStateOf(false) }
            var dragHeightPx by remember { mutableFloatStateOf(0f) }
            var isDraggingDemo by remember { mutableStateOf(false) }
            var dragDemoPx by remember { mutableFloatStateOf(0f) }
            val targetHeightPx = when (panelSnap) {
                0 -> collapsedPx
                1 -> halfPx
                else -> expandedPx
            }
            val animatedHeightPx by animateFloatAsState(
                targetValue = if (isDragging) dragHeightPx else targetHeightPx,
                animationSpec = if (isDragging) snap() else spring(dampingRatio = 0.82f, stiffness = 460f),
                label = "engineBottomPanelHeight"
            )
            val targetDemoHeightPx = when (demoSnap) {
                0 -> demoCompactPx
                1 -> demoStandardPx
                else -> demoLargePx
            }
            val animatedDemoHeightPx by animateFloatAsState(
                targetValue = when {
                    isDraggingDemo -> dragDemoPx
                    isDragging && layoutDemoActive -> totalHeightPx - dragHeightPx
                    else -> targetDemoHeightPx
                },
                animationSpec = if (isDragging || isDraggingDemo) snap() else spring(dampingRatio = 0.82f, stiffness = 460f),
                label = "engineDemoHeight"
            )
            val currentPanelHeightPx = if (layoutDemoActive) {
                (totalHeightPx - animatedDemoHeightPx).coerceAtLeast(0f)
            } else {
                animatedHeightPx.coerceAtLeast(0f)
            }
            val latestPanelHeight = rememberUpdatedState(currentPanelHeightPx)
            val latestDemoHeight = rememberUpdatedState(animatedDemoHeightPx)
            val panelHeight = with(density) { currentPanelHeightPx.toDp() }
            val demoPanelHeight = with(density) { animatedDemoHeightPx.coerceAtLeast(0f).toDp() }

            val snapPanelToNearest = {
                if (layoutDemoActive) {
                    val split = totalHeightPx - dragHeightPx
                    val best = nearestDemoSnap(split)
                    persistDemoSnap(best)
                    android.util.Log.i("RwxDemo", "demo screen snap=$best by=panel-handle splitPx=$split totalPx=$totalHeightPx presets=$demoCompactPx/$demoStandardPx/$demoLargePx")
                } else {
                    val targets = floatArrayOf(collapsedPx, halfPx, expandedPx)
                    var best = 0
                    for (i in targets.indices) {
                        if (kotlin.math.abs(targets[i] - dragHeightPx) < kotlin.math.abs(targets[best] - dragHeightPx)) best = i
                    }
                    panelSnap = best
                }
                isDragging = false
            }
            val snapDemoToNearest = {
                val best = nearestDemoSnap(dragDemoPx)
                persistDemoSnap(best)
                android.util.Log.i("RwxDemo", "demo screen snap=$best by=demo-handle splitPx=$dragDemoPx totalPx=$totalHeightPx presets=$demoCompactPx/$demoStandardPx/$demoLargePx")
                isDraggingDemo = false
            }
            // 底部栏拖动手势只挂在面板把手 + tab 栏头，和演示画面下边缘把手完全分开。
            val dragHandleModifier = Modifier
                .fillMaxWidth()
                .pointerInput(collapsedPx, maxPanelPx, layoutDemoActive, demoCompactPx, demoStandardPx, demoLargePx, totalHeightPx) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            isDragging = true
                            dragHeightPx = latestPanelHeight.value.coerceIn(collapsedPx, maxPanelPx)
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            dragHeightPx = (dragHeightPx - dragAmount).coerceIn(collapsedPx, maxPanelPx)
                        },
                        onDragEnd = { snapPanelToNearest() },
                        onDragCancel = { isDragging = false }
                    )
                }
            // 演示画面下边缘把手：只作用于单单位演示画面高度，不与底部面板拖动区重叠。
            val demoResizeModifier = Modifier.pointerInput(demoCompactPx, demoStandardPx, demoLargePx, totalHeightPx) {
                detectVerticalDragGestures(
                    onDragStart = {
                        isDraggingDemo = true
                        dragDemoPx = latestDemoHeight.value.coerceIn(demoCompactPx, demoLargePx)
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        dragDemoPx = (dragDemoPx + dragAmount).coerceIn(demoCompactPx, demoLargePx)
                    },
                    onDragEnd = { snapDemoToNearest() },
                    onDragCancel = { isDraggingDemo = false }
                )
            }

            val fullscreenChrome = fullscreen && (demoStarted || replayStarted)
            val renderDemoPanel: @Composable (Modifier, Boolean) -> Unit = { panelModifier, isWindowed ->
                DemoPanel(
                    context = context,
                    controller = controller,
                    loaded = result,
                    demoStarted = demoStarted,
                    fullDemo = fullDemo,
                    openedUnitConfig = openedUnitConfig,
                    activeDemoUnitName = demoUnitName,
                    onStartDemo = startSingleDemoAction,
                    onStartFullDemo = startFullDemoAction,
                    onStopDemo = stopDemoAction,
                    demoSpeed = demoSpeed,
                    onSpeedChange = { v -> val s = v.coerceIn(0.2f, 30f); demoSpeed = s; controller.setDemoSpeed(s) },
                    targetPresets = targetPresets,
                    selectedTargetPresetId = selectedTargetPreset.id,
                    unitNameResolver = unitNameResolver,
                    onTargetPresetSelect = onSelectDemoTarget,
                    onCreateTargetPreset = onCreateTargetPreset,
                    onDeleteTargetPreset = onDeleteTargetPreset,
                    onClearDemoTargets = onClearDemoTargets,
                    demoPaused = demoPaused,
                    onToggleDemoPause = onToggleDemoPause,
                    demoStatus = demoStatus,
                    onStatus = { demoStatus = it },
                    replayStarted = replayStarted,
                    replayPath = replayPath,
                    replayLoading = replayLoading,
                    replayErrorText = replayErrorText,
                    replayEnded = replayEnded,
                    replaySeeking = replaySeeking,
                    replayFiles = replayFiles,
                    replayDirs = replayDirs,
                    replayScanning = replayScanning,
                    replayImporting = replayImporting,
                    replayMetadataByPath = replayMetadataByPath,
                    replayLocalMods = replayLocalMods,
                    replayPreparing = replayPreparing,
                    replaySourceText = if (replayStarted) {
                        val meta = replayPath?.let { replayMetadataByPath[it] }
                        if (replayActiveModFiles.isNotEmpty()) {
                            "加载：${replayActiveModTitles.joinToString("、")} · 指定"
                        } else {
                            when {
                                meta == null -> "模组：读取中"
                                meta.readingFailed -> "模组信息不可用"
                                meta.modTitles.isEmpty() -> "模组：无"
                                else -> "模组：${meta.modTitles.joinToString("、")}"
                            }
                        }
                    } else null,
                    onRefreshReplays = { replayReloadTick++ },
                    onImportReplay = { replayImportLauncher.launch(arrayOf("*/*")) },
                    onStartReplay = { file, selectedMods ->
                        if (!replayPreparing) {
                            scope.launch {
                                replayPreparing = true
                                controller.stopReplay(); controller.detach()
                                windowedDemo = false
                                demoStarted = false; fullDemo = false; waterDemo = false; demoStatus = null
                                hasSuspendedSession = false; demoUnitName = null
                                replayStarted = false
                                replayPath = null
                                replayLoading = false; replayErrorText = null; replayEnded = false; replaySeeking = false
                                try {
                                    if (selectedMods.isNotEmpty()) {
                                        val prep = withContext(Dispatchers.IO) {
                                            RwxSingleModValidator.loadReplayMods(context, selectedMods)
                                        }
                                        val titles = withContext(Dispatchers.IO) {
                                            selectedMods.map { RwxReplayModLocator.readModTitle(it) }
                                        }
                                        replayActiveModFiles = selectedMods
                                        replayActiveModTitles = titles
                                        val meta = RwxReplayMetadataReader.read(file)
                                        replayMetadataByPath = replayMetadataByPath + (file.absolutePath to meta)
                                        if (!meta.readingFailed) {
                                            val match = matchReplayUnits(meta, prep.activeConfigs)
                                            if (!match.allMatched) {
                                                Toast.makeText(
                                                    context,
                                                    "指定模组与回放记录存在差异：匹配 ${match.matched}，缺失 ${match.missing}，配置不同 ${match.changed}",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    } else {
                                        replayActiveModFiles = emptyList()
                                        replayActiveModTitles = emptyList()
                                        restoreBaseModAfterReplayOverride()
                                    }
                                    replayPath = file.absolutePath
                                    replayLoading = true; replayErrorText = null; replayEnded = false; replaySeeking = false
                                    replayStarted = true
                                } catch (t: Throwable) {
                                    Toast.makeText(
                                        context,
                                        "加载回放模组失败：${t.message ?: t.javaClass.simpleName}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    replayActiveModFiles = emptyList()
                                    replayActiveModTitles = emptyList()
                                } finally {
                                    replayPreparing = false
                                }
                            }
                        }
                    },
                    onRewindReplay = { controller.restartReplay() },
                    onStopReplay = {
                        controller.stopReplay(); controller.detach()
                        replayStarted = false; replayPath = null; replayLoading = false; replayErrorText = null; replayEnded = false; replaySeeking = false
                    },
                    onReplayError = { msg ->
                        replayLoading = false
                        replayErrorText = friendlyReplayError(msg)
                    },
                    onDeleteReplay = deleteReplayFile,
                    demoResizeModifier = demoResizeModifier,
                    fullscreen = fullscreenChrome,
                    onToggleFullscreen = setFullscreen,
                    battleMapKey = selectedBattleMapKey,
                    battleMapLabel = selectedBattleMap?.let { map ->
                        "${map.displayName} · ${if (map.playerCount > 0) "${map.playerCount}人" else "人数未知"}"
                    } ?: "",
                    battleMaps = battleMaps,
                    mapScanning = battleMapScanning,
                    mapWarnings = battleMapWarnings,
                    onRefreshBattleMaps = { battleMapScanTick++ },
                    onSelectBattleMap = { key ->
                        selectedBattleMapKey = key
                        SettingsManager.builtInBattleMapKey = key
                    },
                    battleRoomOptions = battleRoomOptions,
                    onBattleRoomOptionsChange = { battleRoomOptions = it },
                    saveEntries = saveEntries,
                    saveWarnings = saveWarnings,
                    saveScanning = saveScanning,
                    onRefreshSaves = { saveScanTick++ },
                    targetInvulnerable = targetInvulnerable,
                    targetRespawn = targetRespawn,
                    onTargetInvulnerableChange = onTargetInvulnerableChange,
                    onTargetRespawnChange = onTargetRespawnChange,
                    persistenceEnabled = persistenceEnabled,
                    windowed = isWindowed,
                    onToggleWindow = toggleDemoWindow,
                    onReloaded = onEngineReloaded,
                    modifier = panelModifier
                )
            }
            Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // 演示态：上方演示区按三档固定高度占位，下方栏目填充剩余空间（无空洞、互不遮挡）；
                // 全屏态：同一原版视图保持同槽位，仅把上方区域扩为全屏并隐藏底部栏目；
                // 非演示态：沿用原有上方自适应 + 底部面板吸附布局。
                val topAreaModifier = if (fullscreenChrome) {
                    Modifier.fillMaxWidth().weight(1f).clipToBounds()
                } else if (layoutDemoActive) {
                    Modifier.fillMaxWidth().height(demoPanelHeight).clipToBounds()
                } else {
                    Modifier.fillMaxWidth().weight(1f).clipToBounds()
                }
                Box(topAreaModifier) {
                    val loaded = result
                    if (loaded == null) {
                        when {
                            loading -> Column(
                                Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                CircularProgressIndicator(color = EngineHighlight, modifier = Modifier.size(30.dp))
                                Spacer(Modifier.height(8.dp))
                                Text("正在加载模组…", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.65f))
                            }
                            loadError != null -> Column(
                                Modifier.fillMaxSize().padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text("加载失败：$loadError", fontSize = 13.sp, color = RustedError)
                                Spacer(Modifier.height(8.dp))
                                Button(onClick = { loadTick++ }) { Text("重试") }
                            }
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("无加载结果", fontSize = 13.sp, color = RustedOnBackground.copy(alpha = 0.6f))
                            }
                        }
                    } else {
                        if (replayStarted) {
                            renderDemoPanel(Modifier.fillMaxSize(), false)
                        } else if (!demoActive) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                renderDemoPanel(Modifier.fillMaxWidth(), false)
                            }
                        }
                    }
                }

                // ===== 可拖动底部面板：不可见 tab 栏拖动区 + 独立可滚动内容区（全屏时整体隐藏） =====
                if (!fullscreenChrome) {
                Surface(
                    color = engineCardColor(),
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.10f)),
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth().height(panelHeight).clipToBounds()
                ) {
                    Column(Modifier.fillMaxSize()) {
                        // 无可见横条/空白占位：整个紧凑 tab 栏头都是不可见拖动手势区。
                        val tabLabels = listOf(
                            if (replayStarted) "调试" else "沙盒",
                            "错误 ${result?.errors?.size ?: 0}",
                            "警告 ${result?.warnings?.size ?: 0}"
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(collapsedHeight)
                                .then(dragHandleModifier)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Row(
                                Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(RustedBackground)
                                    .padding(3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                tabLabels.forEachIndexed { index, label ->
                                    val selected = bottomTab == index
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(
                                                if (selected) RustedOnBackground.copy(alpha = 0.12f)
                                                else Color.Transparent
                                            )
                                            .clickable {
                                                bottomTab = index
                                                if (demoActive) {
                                                    if (demoSnap == 2) persistDemoSnap(0)
                                                } else if (panelSnap == 0) {
                                                    panelSnap = 1
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            label,
                                            fontSize = 11.sp,
                                            color = if (selected) RustedOnBackground
                                            else RustedOnBackground.copy(alpha = 0.62f),
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        Box(
                            Modifier.fillMaxWidth().weight(1f).background(RustedBackground)
                        ) {
                            val loaded = result
                            when {
                                loading -> {
                                    Column(
                                        Modifier.fillMaxSize(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        CircularProgressIndicator(color = EngineHighlight, modifier = Modifier.size(30.dp))
                                        Spacer(Modifier.height(8.dp))
                                        Text("正在加载模组…", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.65f))
                                    }
                                }

                                loadError != null -> {
                                    Column(
                                        Modifier.fillMaxSize().padding(20.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text("加载失败：$loadError", fontSize = 13.sp, color = RustedError)
                                        Spacer(Modifier.height(8.dp))
                                        Button(onClick = { loadTick++ }) { Text("重试") }
                                    }
                                }

                                loaded == null -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("无加载结果", fontSize = 13.sp, color = RustedOnBackground.copy(alpha = 0.6f))
                                    }
                                }

                                bottomTab == 1 -> MessageList(loaded.errors, isError = true, modDir = loaded.modDir, onJumpToEditor = onJumpToEditor)
                                bottomTab == 2 -> MessageList(loaded.warnings, isError = false, modDir = loaded.modDir, onJumpToEditor = onJumpToEditor)
                                else -> if (replayStarted) {
                                    Column(Modifier.fillMaxSize()) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Spacer(Modifier.weight(1f))
                                            Text(
                                                "减少调试信息",
                                                fontSize = 10.sp,
                                                color = if (reduceReplayDebugInfo) EngineHighlight
                                                else RustedOnBackground.copy(alpha = 0.55f),
                                                fontWeight = if (reduceReplayDebugInfo) FontWeight.SemiBold else FontWeight.Normal,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(5.dp))
                                                    .clickable { reduceReplayDebugInfo = !reduceReplayDebugInfo }
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            )
                                        }
                                        Box(Modifier.fillMaxWidth().weight(1f)) {
                                            if (replayDebugInfo != null) {
                                                ReplayDebugInfoContent(
                                                    info = replayDebugInfo!!,
                                                    selectedTeamKey = replayTeamKey,
                                                    onSelectTeam = { replayTeamKey = it },
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                    Text(
                                                        if (reduceReplayDebugInfo) "已暂停记录" else "—",
                                                        fontSize = 12.sp,
                                                        color = RustedOnBackground.copy(alpha = 0.35f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    SandboxPanel(
                                        controller = controller,
                                        active = if (demoActive) demoSnap != 2 else panelSnap != 0,
                                        onRequestedHide = {
                                            if (demoActive) {
                                                if (demoSnap != 2) persistDemoSnap(2)
                                            } else {
                                                panelSnap = 0
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }
            if (demoActive && result != null) {
                val overlayModifier = when {
                    fullscreenChrome -> Modifier.fillMaxSize()
                    windowedDemo -> Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 8.dp)
                        .width(windowWidth).height(windowHeight).clip(RoundedCornerShape(10.dp))
                    else -> Modifier.align(Alignment.TopStart).fillMaxWidth().height(demoPanelHeight)
                }
                renderDemoPanel(overlayModifier, windowedDemo)
            }
            }
        }
    }
    if (showEngineSettings) {
        EngineSettingsDialog(onDismiss = { showEngineSettings = false })
    }
    val nameAction = pendingNameAction
    if (nameAction != null) {
        val isSave = nameAction == EngineNameAction.Save
        EngineNameInputDialog(
            title = if (isSave) I18n.ingame.save.title() else I18n.ingame.export.title(),
            message = if (isSave) I18n.ingame.save.message() else I18n.ingame.export.message(),
            hint = if (isSave) I18n.ingame.save.hint() else I18n.ingame.export.hint(),
            initialText = nameInput,
            confirmLabel = if (isSave) I18n.common.save() else I18n.common.ok(),
            cancelLabel = I18n.common.cancel(),
            onDismiss = { pendingNameAction = null },
            onConfirm = { name ->
                if (isSave) controller.requestSaveGame(name) else controller.requestExportMap(name)
                pendingNameAction = null
            },
        )
    }
    if (showExitConfirm) {
        AppDialog(
            onDismissRequest = { showExitConfirm = false },
            title = "警告",
            actions = {
                DialogActionButton("取消", color = RustedOnBackground.copy(alpha = 0.7f)) { showExitConfirm = false }
                DialogActionButton("退出", color = RustedError) {
                    showExitConfirm = false
                    runCatching { controller.stopReplay(); controller.detach() }
                    onBack()
                }
            },
        ) {
            Text(
                "退出后将丢失当前游戏进度",
                fontSize = 12.sp,
                color = RustedOnBackground.copy(alpha = 0.8f),
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}
@Composable
private fun engineCardColor(): Color = if (ThemeState.isDark) Color(0xFF252526) else RustedSurface

private enum class EngineNameAction { Save, Export }

@Composable
private fun EngineCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = engineCardColor(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.10f)),
        shadowElevation = 0.dp
    ) {
        Column(Modifier.padding(contentPadding), content = content)
    }
}

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String? = null,
    accent: Color = EngineHighlight,
    badge: String? = null
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = RustedOnBackground.copy(alpha = 0.72f)
                )
                if (!badge.isNullOrBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Surface(color = accent.copy(alpha = 0.14f), shape = RoundedCornerShape(50)) {
                        Text(
                            badge,
                            fontSize = 8.sp,
                            color = accent,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.55f))
            }
        }
    }
}

private val ENGINE_PREVENTIVE_TIPS = listOf(
    "包括值=假 时 统计值 必须为 0",
    "统计值 不能小于 0",
    "在HUD里显示:真 仅支持全局资源",
    "在HUD里显示:真 不能用于隐藏资源",
    "在HUD中显示前缀 与 显示文本前缀 不要同时设置",
    "在HUD中显示后缀 与 显示文本后缀 不要同时设置",
    "显示文本里添加资源 与 在HUD中追加资源 不要同时设置",
    "图标 不能超过 100×100",
    "缺少 图标 时不能用 文本显示名称在HUD中显示图标时隐藏",
    "缺少 图标 时不能用 显示名称在文本中显示图标时隐藏",
    "资源不能使用内置名称",
    "作为AI的全局资源 必须指向存在的全局资源",
    "显示文本里添加资源 的目标必须存在",
    "资源 codename 不能包含空格",
    "资源 codename 不能包含 = | : , ( ) < > $",
    "同一文件不能重复定义资源名称",
    "单位必须设置 直接伤害 或 范围伤害",
    "波束图像 高度不能低于 20 像素",
    "波束开始图像 和 波束命中图像 前必须先设置 波束图像",
    "命中回收抛射体且改变瞄准 需要 瞬间命中回收最后抛射体",
    "instantReuseLast_acrossTurrets 需要 瞬间命中回收最后抛射体",
    "摆动频率 必须大于 0",
    "闪电效果 不能使用 目标为地面",
    "激光效果 不能使用 目标为地面",
    "自动切换目标检索范围 不能大于 1500",
    "重新瞄准在飞行时搜索范围 不能大于 1500",
    "队伍色相 必须在 0 到 1 之间",
    "阵营色色相比例 必须在 0 到 1 之间",
    "设置 阵营色色相比例 前必须先设置 队伍色相",
    "触发器需要 unitWithTags 或 unitWithoutTags",
    "addResourcesDirectHit 不能与 目标为地面 一起使用",
    "addResourcesAreaHit 前必须先设置 范围半径",
    "不能同时使用 阵营色模式 和 阵营色色相",
    "阵营色模式 只能填已知模式",
    "特效格式只能是内置特效或 CUSTOM",
    "引用的自定义特效或内置特效名称必须存在",
    "mod-info.txt 必须放在模组根目录",
    "minVersion 必须在根目录 mod-info.txt 中设置",
    "复制与 最多嵌套 10 层，不能循环引用",
    "复制与 不支持“..”",
    "复制节 最多嵌套 10 层，不能循环引用",
    "复制节 在目标节中必须能找到对应键",
    "[ai]升级自 的目标必须存在",
    "能建造 的目标必须存在",
    "覆盖单位 的目标必须存在",
    "动作不能缺少 Target",
    "actionType 必须存在",
    "单位名称不能使用保留名称",
    "单位名称不能以 self. 开头",
    "[核心]tags 标签中不能有空格",
    "每个 @内存 只能定义一个变量",
    "总帧数 必须大于等于 1",
    "自定义单位必须设置 [graphics]image",
    "炮塔图像缩放 前必须先设置 炮塔图像",
    "严格级别 必须在 0 到 1 之间",
    "科技等级 必须在 1 到 3 之间",
    "自动触发间隔 必须在 0 到 2 秒之间",
    "未使用 override 时 自动触发间隔 不能设得过低",
    "[核心]资金获取时间 不能小于 0",
    "[核心]流式造价 不能与 切换价格为流造价=真 同时使用",
    "[核心]回收速率 不能与 切换价格为流造价=真 同时使用",
    "绘制位置 只能填已知类型",
    "underConstruction 与 underConstructionWithLinkedBuiltTime 不能同时使用",
    "禁止直接攻击 与 仅许带此标签单位攻击 不能同时使用",
    "仅允许回收特定标签单位 需要 可以修单位:真 或 可以修建筑:真",
    "仅允许维修特定标签单位 需要 可以修单位:真 或 可以修建筑:真",
    "运输槽位数量 不能小于 0",
    "AI 不能把 是建造者:假 的单位用于 用作建造者",
    "[运动]忽略移动指令 要求 移动速度=0",
    "[运动]忽略移动指令=假 不支持建筑",
    "[运动]Y轴速度比例 必须大于 0",
    "落到地面上 只能填 真、假 或 onlyIdle",
    "近战索敌距离 只能与 近战:真 一起使用",
    "抛射体、炮塔、动作的名称不能重复",
    "炮塔不能挂载到另一个已挂载炮塔的炮塔上",
    "每个单位最多 31 个炮塔",
    "限制范围 小于 攻击距离 时会给出提示",
    "设置主炮塔 的目标炮塔必须存在",
    "死亡武器 使用的炮塔必须存在",
    "不被动地被其他单位瞄准 不能用于可攻击单位",
    "推荐在每个基地的数量 应小于 每个基地最大数量",
    "推荐在每个基地的数量 和 推荐条件不满足时优先级 仅适用于建筑",
    "AI升级优先级 必须在 0 到 1 之间，或用 -1 表示默认",
    "动作 id 不能包含空格、逗号、冒号、括号或 null",
    "动作 id 长度不能超过 15 个字符",
    "动作 id 不能重复",
    "可见性 用于隐藏动作没有意义",
    "界面显示单位 与 转换成 不能用于同一动作",
    "UI中显示的单位 与 图标 同时使用没有意义",
    "界面显示单位 与 未设置 指定攻击地面坐标 的 指定攻击地面炮塔 不能用于同一动作",
    "自动触发事件递归限制 必须在 0 到 100 之间",
    "自动触发事件 至少要有 1 个选项",
    "自动触发事件 的参数必须使用带引号的字符串",
    "自动触发事件 的标签不能重复设置",
    "比较相等用 ==，不要用单个 =",
    "布尔值不能填数字或字符串",
    "括号必须成对闭合",
    "全局字段和函数名称必须存在",
    "需要返回布尔值的函数不能返回其他类型",
    "函数参数不能留空，必填参数不能缺少",
    "表达式不能除以零",
    "节名和键名不能重复",
    "名称不能为空、不能以数字开头、不能含非法字符",
    "坐标格式为 x,y 或 x,y,高度",
    "时间数值只能使用 s 或 ms 后缀",
    "getRect 需要 4 个整数",
    "声音只支持 ogg 和 wav 格式",
    "文件不能位于模组目录之外",
    "地图对象 id 不能为空且必须唯一",
    "地图对象边界必须为有限数值，尺寸不能为负值",
    "建造队列大小必须大于 0",
    "单位生命值不能为负值，建造进度必须在 0 到 1 之间",
    "damageAvoidChance 必须在 0 到 1 之间",
    "exposureWidth 与 exposureHeight 必须同时设置且不能为负值",
    "rayDamageRange 必须大于 0，射线伤害宽度不能为负值",
    "rayDamage 需要 瞬间命中 抛射体",
    "Localized text key 和 literal 不能为空",
    "Form field id 必须唯一",
    "Game mode id 不能为空且不能重复注册",
    "music folder 中必须有 .ogg 文件",
    "minVersion 不能低于 v1.10",
    "resourceLoadPath 必须为相对路径且不能逃出模组目录",
    "JVM mod packed resource 必须位于 assets/ 下",
    "JVM mod 入口类必须公开、无参并实现 JvmModEntryPoint",
    "JAR entry 不能重复，Shader uniform 名称必须唯一",
    "模组没有 mod-info.txt 时检查是否多套了一层文件夹",
)

@Composable
private fun RotatingEngineTip(modifier: Modifier = Modifier) {
    val tips = ENGINE_PREVENTIVE_TIPS
    var tipIndex by rememberSaveable { mutableIntStateOf(Random.nextInt(tips.size)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000L)
            if (tips.size > 1) {
                var next = Random.nextInt(tips.size)
                if (next == tipIndex) next = (next + 1) % tips.size
                tipIndex = next
            }
        }
    }
    Box(modifier) {
        Crossfade(targetState = tipIndex, label = "enginePreventiveTip") { index ->
            Text(
                tips[index],
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 14.sp,
                color = RustedOnBackground,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatsCard(
    result: RwxModLoadResult?,
    loading: Boolean,
    loadError: String?,
    openedUnitConfig: CustomUnitConfig?,
    onStartDemo: () -> Unit,
    persistenceEnabled: Boolean,
    onPersistenceChange: (Boolean) -> Unit,
    onRefresh: () -> Unit
) {
    val r = result
    EngineCard(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (loading) {
                Text(
                    "正在加载模组…",
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RustedOnBackground,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                RotatingEngineTip(Modifier.weight(1f))
            }
            Spacer(Modifier.width(4.dp))
            EngineTargetToggleChip(
                text = "持久化",
                checked = persistenceEnabled,
                onToggle = { onPersistenceChange(!persistenceEnabled) },
            )
            Spacer(Modifier.width(4.dp))
            Row(
                Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(onClick = onRefresh)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Refresh, null, Modifier.size(12.dp), tint = EngineHighlight)
                Spacer(Modifier.width(3.dp))
                Text("重载", fontSize = 9.sp, color = EngineHighlight, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.width(6.dp))
            Button(
                onClick = onStartDemo,
                enabled = openedUnitConfig != null,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EngineHighlight,
                    contentColor = Color(0xFF161616)
                ),
                modifier = Modifier.height(28.dp)
            ) {
                Text("开始演示", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF161616))
            }
        }
        if (openedUnitConfig == null && !loading && r != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                "当前文件不含单位配置",
                fontSize = 10.sp,
                color = RustedError,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loadError != null) {
            Spacer(Modifier.height(6.dp))
            Text("加载失败：$loadError", fontSize = 10.sp, color = RustedError, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (r != null && !r.lastErrorMessage.isNullOrEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "最后错误：${r.lastErrorMessage}",
                fontSize = 10.sp, color = RustedError, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private val SANDBOX_QUICK_ACTIONS = listOf(
    "reload" to "重载单位",
    "quick_reload" to "快速重载",
    "search" to "搜索单位",
    "add_credits" to "添加资金",
    "pause" to "暂停：关",
    "hide" to "隐藏界面",
)

private val SANDBOX_CATEGORIES = listOf(
    "team" to "队伍",
    "unit" to "单位",
    "terrain" to "地形",
    "speed" to "速度",
    "debug" to "调试",
    "extend" to "扩展",
)

private fun sandboxCategoryOf(item: RwxSessionController.SandboxAction): String {
    if (item.key in setOf("reload", "quick_reload", "search", "add_credits", "pause", "hide")) return ""
    return when {
        item.key.startsWith("team_") || item.key == "alliance" -> "team"
        item.key.startsWith("tab_") || item.key.startsWith("mod_") || item.key.startsWith("type_") -> "unit"
        item.key in setOf("remove_units", "clone_units", "kill_units", "nuke", "finish_queue") -> "unit"
        item.unitAction -> "unit"
        item.key.startsWith("terrain_") -> "terrain"
        item.key in setOf("slow", "fast_forward", "freeze_all_ai", "freeze_ai") -> "speed"
        item.key in setOf("debug", "ai_debug", "trigger_debug", "clear_history") -> "debug"
        else -> "extend"
    }
}

@Composable
private fun SandboxPanel(
    controller: RwxSessionController,
    active: Boolean,
    onRequestedHide: () -> Unit,
) {
    var snapshot by remember { mutableStateOf<RwxSessionController.SandboxSnapshot?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var category by rememberSaveable { mutableStateOf("unit") }

    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (true) {
            snapshot = controller.sandboxSnapshot()
            delay(600)
        }
    }
    LaunchedEffect(refreshTick, active) {
        if (active) snapshot = controller.sandboxSnapshot()
    }

    val actions = snapshot?.actions ?: emptyList()
    val invoke: (RwxSessionController.SandboxAction) -> Unit = { item ->
        if (item.enabled && item.affordable) {
            val collapseAfter = item.targeted || item.key == "hide"
            controller.performSandboxAction(item.index, item.actionId)
            if (collapseAfter) onRequestedHide()
            refreshTick++
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SANDBOX_QUICK_ACTIONS.forEach { (key, text) ->
                val item = actions.firstOrNull { it.key == key }
                val enabled = item != null && item.enabled && item.affordable
                val active = item?.active == true
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .clickable(enabled = enabled) { item?.let { invoke(it) } },
                    color = if (active) EngineHighlight.copy(alpha = 0.20f) else engineCardColor(),
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(
                        1.dp,
                        if (active) EngineHighlight.copy(alpha = 0.55f)
                        else RustedOnBackground.copy(alpha = 0.10f)
                    )
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            item?.label?.takeIf { it.isNotBlank() } ?: text,
                            fontSize = 10.sp,
                            color = when {
                                !enabled -> RustedOnBackground.copy(alpha = 0.32f)
                                active -> EngineHighlight
                                else -> RustedOnBackground.copy(alpha = 0.88f)
                            },
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(engineCardColor())
                .padding(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SANDBOX_CATEGORIES.forEach { (key, text) ->
                val selected = category == key
                Box(
                    Modifier
                        .weight(1f)
                        .height(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) RustedOnBackground.copy(alpha = 0.12f) else Color.Transparent)
                        .clickable { category = key },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text,
                        fontSize = 10.sp,
                        color = if (selected) RustedOnBackground else RustedOnBackground.copy(alpha = 0.62f),
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }
        val filtered = actions.filter { it.visible && sandboxCategoryOf(it) == category }
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("—", fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.35f))
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 78.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                gridItems(filtered, key = { "${it.index}_${it.actionId}" }) { item ->
                    val enabled = item.enabled && item.affordable
                    val active = item.active
                    Surface(
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(enabled = enabled) { invoke(item) },
                        color = if (active) EngineHighlight.copy(alpha = 0.20f) else engineCardColor(),
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(
                            1.dp,
                            if (active) EngineHighlight.copy(alpha = 0.55f)
                            else RustedOnBackground.copy(alpha = 0.10f)
                        )
                    ) {
                        Box(
                            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                item.label,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                color = when {
                                    !enabled -> RustedOnBackground.copy(alpha = 0.32f)
                                    active -> EngineHighlight
                                    else -> RustedOnBackground.copy(alpha = 0.88f)
                                },
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnitPanel(
    configs: List<CustomUnitConfig>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    if (configs.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("未加载到单位", fontSize = 13.sp, color = RustedOnBackground.copy(alpha = 0.6f))
        }
        return
    }
    val safeIndex = selectedIndex.coerceIn(0, configs.lastIndex)
    val selected = configs[safeIndex]

    Row(
        Modifier.fillMaxSize().padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            color = engineCardColor(),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.10f))
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "单位列表",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = RustedOnBackground.copy(alpha = 0.72f)
                    )
                    Spacer(Modifier.weight(1f))
                    Text("${configs.size} 个", fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.5f))
                }
                HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.07f))
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp)) {
                    items(configs.size) { index ->
                        val cfg = configs[index]
                        val name = RwxUnitFields.displayName(cfg).ifBlank { RwxUnitFields.id(cfg) }
                        val isSelected = index == safeIndex
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isSelected) EngineHighlight.copy(alpha = 0.15f)
                                    else Color.Transparent
                                )
                                .clickable { onSelect(index) }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .width(3.dp)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (isSelected) EngineHighlight else RustedOnBackground.copy(alpha = 0.14f))
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    name,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) EngineHighlight else RustedOnBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    RwxUnitFields.id(cfg),
                                    fontSize = 9.sp,
                                    color = RustedOnBackground.copy(alpha = 0.48f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = EngineHighlight,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        Surface(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            color = engineCardColor(),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.10f))
        ) {
            VerticalUnitDetail(Modifier.fillMaxSize(), selected)
        }
    }
}

@Composable
private fun VerticalUnitDetail(modifier: Modifier, config: CustomUnitConfig) {
    val statRows = listOf(
        "造价" to RwxUnitFields.credits(config).toString(),
        "生命" to RwxUnitFields.maxHp(config).toString(),
        "移速" to RwxUnitFields.moveSpeed(config).toString(),
        "护盾" to RwxUnitFields.maxShield(config).toString(),
        "护甲" to RwxUnitFields.armour(config).toString(),
        "能量" to RwxUnitFields.maxEnergy(config).toString(),
        "射程" to RwxUnitFields.maxAttackRange(config).toString(),
        "视野" to RwxUnitFields.sightRange(config).toString()
    )
    val flagRows = listOf(
        "建造者" to RwxUnitFields.isBuilder(config).toString(),
        "可建造单位" to RwxUnitFields.canBuildUnits(config).toString(),
        "建筑单位" to RwxUnitFields.isBuildingUnit(config).toString(),
        "可维修" to RwxUnitFields.canRepairUnits(config).toString(),
        "工厂" to RwxUnitFields.isFactory(config).toString(),
        "移动类型" to RwxUnitFields.movementTypeLabel(config)
    )
    val pathRows = listOf(
        "标识" to RwxUnitFields.id(config),
        "配置路径" to RwxUnitFields.configPath(config)
    )
    LazyColumn(modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp)
            ) {
                Text(
                    "单位属性",
                    fontSize = 9.sp,
                    color = RustedOnBackground.copy(alpha = 0.5f)
                )
            }
        }
        items(statRows.chunked(2)) { pair ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                pair.forEach { (label, value) ->
                    Surface(
                        modifier = Modifier.weight(1f),
                        color = EngineHighlight.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, EngineHighlight.copy(alpha = 0.16f))
                    ) {
                        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                            Text(label, fontSize = 9.sp, color = RustedOnBackground.copy(alpha = 0.55f), maxLines = 1)
                            Text(
                                value,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = EngineHighlight,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item {
            Spacer(Modifier.height(4.dp))
            HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.08f))
            Spacer(Modifier.height(4.dp))
        }
        items(flagRows.chunked(2)) { pair ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                pair.forEach { (label, value) ->
                    Row(
                        Modifier.weight(1f).padding(horizontal = 2.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.58f), modifier = Modifier.weight(1f))
                        Text(value, fontSize = 10.sp, color = RustedOnBackground, fontWeight = FontWeight.Medium)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item {
            Spacer(Modifier.height(4.dp))
            HorizontalDivider(color = RustedOnBackground.copy(alpha = 0.08f))
            Spacer(Modifier.height(4.dp))
        }
        items(pathRows.size) { i ->
            val (label, value) = pathRows[i]
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(label, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.52f), modifier = Modifier.width(56.dp))
                Text(value, fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.88f), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DemoPanel(
    context: Context,
    controller: RwxSessionController,
    loaded: RwxModLoadResult?,
    demoStarted: Boolean,
    fullDemo: Boolean,
    openedUnitConfig: CustomUnitConfig?,
    activeDemoUnitName: String? = null,
    onStartDemo: () -> Unit,
    onStartFullDemo: () -> Unit,
    onStopDemo: () -> Unit,
    demoSpeed: Float,
    onSpeedChange: (Float) -> Unit,
    targetPresets: List<EngineTargetPreset>,
    selectedTargetPresetId: String,
    unitNameResolver: (String) -> String,
    onTargetPresetSelect: (EngineTargetPreset) -> Unit,
    onCreateTargetPreset: (String, List<String>) -> Unit,
    onDeleteTargetPreset: (EngineTargetPreset) -> Unit,
    onClearDemoTargets: () -> Unit,
    demoPaused: Boolean,
    onToggleDemoPause: (Boolean) -> Unit,
    demoStatus: String?,
    onStatus: (String?) -> Unit,
    replayStarted: Boolean,
    replayPath: String?,
    replayLoading: Boolean,
    replayErrorText: String?,
    replayEnded: Boolean,
    replaySeeking: Boolean,
    replayFiles: List<RwxReplayLocator.ReplayEntry>,
    replayDirs: List<File>,
    replayScanning: Boolean,
    replayImporting: Boolean,
    replayMetadataByPath: Map<String, RwxReplayMetadata> = emptyMap(),
    replayLocalMods: List<RwxReplayLocalMod> = emptyList(),
    replayPreparing: Boolean = false,
    replaySourceText: String? = null,
    onRefreshReplays: () -> Unit,
    onImportReplay: () -> Unit,
    onStartReplay: (File, List<File>) -> Unit,
    onRewindReplay: () -> Unit,
    onStopReplay: () -> Unit,
    onReplayError: (String) -> Unit,
    onDeleteReplay: (File) -> Unit,
    fullscreen: Boolean = false,
    onToggleFullscreen: (Boolean) -> Unit = {},
    battleMapKey: String = "",
    battleMapLabel: String = "",
    battleMaps: List<RwxDemoMapLocator.DemoMapOption> = emptyList(),
    mapScanning: Boolean = false,
    mapWarnings: List<String> = emptyList(),
    onRefreshBattleMaps: () -> Unit = {},
    onSelectBattleMap: (String) -> Unit = {},
    battleRoomOptions: RwxBattleRoomOptions = RwxBattleRoomOptions(),
    onBattleRoomOptionsChange: (RwxBattleRoomOptions) -> Unit = {},
    saveEntries: List<RwxSaveLocator.SaveEntry> = emptyList(),
    saveWarnings: List<String> = emptyList(),
    saveScanning: Boolean = false,
    onRefreshSaves: () -> Unit = {},
    targetInvulnerable: Boolean = true,
    targetRespawn: Boolean = true,
    onTargetInvulnerableChange: (Boolean) -> Unit = {},
    onTargetRespawnChange: (Boolean) -> Unit = {},
    persistenceEnabled: Boolean = false,
    windowed: Boolean = false,
    onToggleWindow: () -> Unit = {},
    onReloaded: () -> Unit = {},
    modifier: Modifier = Modifier,
    demoResizeModifier: Modifier = Modifier,
) {
    if (loaded == null) return
    if (replayStarted) {
        ReplayActiveView(
            context = context,
            controller = controller,
            replayPath = replayPath,
            replayLoading = replayLoading,
            replayErrorText = replayErrorText,
            replayEnded = replayEnded,
            replaySeeking = replaySeeking,
            sourceText = replaySourceText,
            onRewindReplay = onRewindReplay,
            onStopReplay = onStopReplay,
            onReplayError = onReplayError,
            fullscreen = fullscreen,
            onToggleFullscreen = onToggleFullscreen,
            modifier = modifier.fillMaxSize()
        )
        return
    }
    if (demoStarted) {
        DemoActiveView(
            context = context,
            controller = controller,
            fullDemo = fullDemo,
            openedUnitConfig = openedUnitConfig,
            activeDemoUnitName = activeDemoUnitName,
            targetPresets = targetPresets,
            selectedTargetPresetId = selectedTargetPresetId,
            unitNameResolver = unitNameResolver,
            onTargetPresetSelect = onTargetPresetSelect,
            onCreateTargetPreset = onCreateTargetPreset,
            onDeleteTargetPreset = onDeleteTargetPreset,
            onClearDemoTargets = onClearDemoTargets,
            demoPaused = demoPaused,
            onToggleDemoPause = onToggleDemoPause,
            demoSpeed = demoSpeed,
            onSpeedChange = onSpeedChange,
            demoStatus = demoStatus,
            onStatus = onStatus,
            onStopDemo = onStopDemo,
            demoResizeModifier = demoResizeModifier,
            fullscreen = fullscreen,
            onToggleFullscreen = onToggleFullscreen,
            battleMapKey = battleMapKey,
            battleMapLabel = battleMapLabel,
            battleRoomOptions = battleRoomOptions,
            targetInvulnerable = targetInvulnerable,
            targetRespawn = targetRespawn,
            onTargetInvulnerableChange = onTargetInvulnerableChange,
            onTargetRespawnChange = onTargetRespawnChange,
            persistenceEnabled = persistenceEnabled,
            windowed = windowed,
            onToggleWindow = onToggleWindow,
            onReloaded = onReloaded,
            modifier = modifier.fillMaxSize()
        )
        return
    }
    Column(
        modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // ===== 真实对局卡片 =====
        EngineCard {
            SectionHeader(title = "真实对局")
            Spacer(Modifier.height(8.dp))
            if (battleRoomOptions.entryMode == BattleEntryMode.SavedGame) {
                // 选「继续开始（加载存档）」后，上方地图选择器切换为存档选择器。
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("存档选择器", fontSize = 10.sp, color = RustedOnBackground.copy(alpha = 0.62f))
                    Spacer(Modifier.weight(1f))
                    Surface(
                        color = EngineHighlight.copy(alpha = 0.10f),
                        shape = RoundedCornerShape(8.dp),
                        onClick = onRefreshSaves,
                        enabled = !saveScanning
                    ) {
                        Text(
                            if (saveScanning) "扫描…" else "刷新",
                            fontSize = 9.sp,
                            color = EngineHighlight,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                EngineSaveSelector(
                    entries = saveEntries,
                    selectedPath = battleRoomOptions.saveFilePath,
                    onSelect = { path -> onBattleRoomOptionsChange(battleRoomOptions.copy(saveFilePath = path)) },
                    scanning = saveScanning,
                    warnings = saveWarnings,
                    accentColor = EngineHighlight,
                    textColor = RustedOnBackground,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                EngineMapPicker(
                    maps = battleMaps,
                    selectedKey = battleMapKey,
                    onSelect = { option -> onSelectBattleMap(option.key) },
                    scanning = mapScanning,
                    warnings = mapWarnings,
                    onRefresh = onRefreshBattleMaps,
                    modifier = Modifier.fillMaxWidth(),
                    label = "地图",
                )
            }
            Spacer(Modifier.height(8.dp))
            Surface(
                color = RustedBackground,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.08f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
                    RwxBattleRoomSetupPanel(
                        options = battleRoomOptions,
                        onOptionsChange = onBattleRoomOptionsChange,
                        accentColor = EngineHighlight,
                        textColor = RustedOnBackground,
                        modifier = Modifier.padding(vertical = 1.dp),
                    )
                }
            }
            Spacer(Modifier.height(9.dp))
            val savedGameMode = battleRoomOptions.entryMode == BattleEntryMode.SavedGame
            Button(
                onClick = {
                    // 对局方式已在上方「对局方式」中选定，这里直接按当前选择开始，不再二次弹窗询问。
                    if (savedGameMode) {
                        val path = battleRoomOptions.saveFilePath
                        if (path.isNullOrBlank() || !File(path).exists()) {
                            onStatus("未选择存档或存档不存在")
                        } else {
                            onStartFullDemo()
                        }
                    } else {
                        onStartFullDemo()
                    }
                },
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EngineHighlight,
                    contentColor = Color(0xFF161616)
                ),
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(
                    if (savedGameMode) "继续" else "开始",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF161616)
                )
            }
            demoStatus?.let {
                Spacer(Modifier.height(6.dp))
                Surface(
                    color = (if (it.contains("失败")) RustedError else RustedAccent).copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        it,
                        fontSize = 10.sp,
                        color = if (it.contains("失败")) RustedError else RustedAccent,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // ===== 回放卡片 =====
        EngineCard {
            ReplaySection(
                replayFiles = replayFiles,
                replayDirs = replayDirs,
                replayScanning = replayScanning,
                replayImporting = replayImporting,
                replayMetadataByPath = replayMetadataByPath,
                replayLocalMods = replayLocalMods,
                replayPreparing = replayPreparing,
                onRefresh = onRefreshReplays,
                onImport = onImportReplay,
                onStartReplay = onStartReplay,
                onDeleteReplay = onDeleteReplay
            )
        }
    }
}

/**
 * 单单位/完整对局演示态：原生画面区域按三档高度可调，顶部紧凑控制条不占多余留白；
 * 画面内支持单指拖动查看、双指缩放与角落「− / 100% / +」镜头按钮（直接改原版 targetZoom / viewpoint）。
 */
@Composable
private fun DemoActiveView(
    context: Context,
    controller: RwxSessionController,
    fullDemo: Boolean,
    openedUnitConfig: CustomUnitConfig?,
    activeDemoUnitName: String? = null,
    targetPresets: List<EngineTargetPreset>,
    selectedTargetPresetId: String,
    unitNameResolver: (String) -> String,
    onTargetPresetSelect: (EngineTargetPreset) -> Unit,
    onCreateTargetPreset: (String, List<String>) -> Unit,
    onDeleteTargetPreset: (EngineTargetPreset) -> Unit,
    onClearDemoTargets: () -> Unit,
    demoPaused: Boolean,
    onToggleDemoPause: (Boolean) -> Unit,
    demoSpeed: Float,
    onSpeedChange: (Float) -> Unit,
    demoStatus: String?,
    onStatus: (String?) -> Unit,
    onStopDemo: () -> Unit,
    demoResizeModifier: Modifier = Modifier,
    fullscreen: Boolean = false,
    onToggleFullscreen: (Boolean) -> Unit = {},
    battleMapKey: String = "",
    battleMapLabel: String = "",
    battleRoomOptions: RwxBattleRoomOptions = RwxBattleRoomOptions(),
    targetInvulnerable: Boolean = true,
    targetRespawn: Boolean = true,
    onTargetInvulnerableChange: (Boolean) -> Unit = {},
    onTargetRespawnChange: (Boolean) -> Unit = {},
    persistenceEnabled: Boolean = false,
    windowed: Boolean = false,
    onToggleWindow: () -> Unit = {},
    onReloaded: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val headerText = if (fullDemo) battleEntryModeLabel(battleRoomOptions.entryMode)
        else "单位演示 · " + (activeDemoUnitName ?: openedUnitConfig?.let { RwxUnitFields.displayName(it) } ?: "未知单位")
    val selectedPreset = EngineTargetPresetStore.resolveSelected(targetPresets, selectedTargetPresetId)
    var pendingPlacement by remember { mutableStateOf(controller.isPendingTargetPlacement) }
    LaunchedEffect(fullDemo) {
        while (true) {
            val pending = controller.isPendingTargetPlacement
            if (pending != pendingPlacement) pendingPlacement = pending
            delay(150)
        }
    }
    var controlsExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(fullDemo) { controlsExpanded = false }
    Column(modifier.background(RustedBackground)) {
        // 顶部控制条占固定槽位：全屏时高度归零，保持下方原版 AndroidView 同槽位不重建会话。
        Box(Modifier.fillMaxWidth().then(if (fullscreen) Modifier.height(0.dp) else Modifier)) {
            if (!fullscreen) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.72f))
                ) {
                    // 只保留必要入口：退出（固定在左侧）、标题、暂停、设置；其余收进可展开的设置面板。
                    Row(
                        Modifier.fillMaxWidth().height(38.dp).padding(start = 2.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DemoIconChip(
                            icon = Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = "返回",
                            onClick = onStopDemo,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            headerText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        DemoControlChip(
                            text = if (windowed) "最大化" else "小窗",
                            color = Color.White,
                            fontSize = 10,
                            onClick = onToggleWindow,
                        )
                        DemoIconChip(
                            icon = if (demoPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (demoPaused) "继续" else "暂停",
                            onClick = { onToggleDemoPause(!demoPaused) },
                        )
                        DemoIconChip(
                            icon = Icons.Default.Settings,
                            contentDescription = "游戏设置",
                            onClick = { controlsExpanded = !controlsExpanded },
                            tint = if (controlsExpanded) EngineHighlight else Color.White,
                        )
                    }
                    if (controlsExpanded) {
                        Column(
                            Modifier.fillMaxWidth()
                                .background(Color.Black.copy(alpha = 0.36f))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!fullDemo) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                EngineTargetPresetPicker(
                                    presets = targetPresets,
                                    selectedId = selectedTargetPresetId,
                                    unitNameResolver = unitNameResolver,
                                    onSelect = onTargetPresetSelect,
                                    onCreate = onCreateTargetPreset,
                                    onDelete = onDeleteTargetPreset,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!pendingPlacement) {
                                    DemoControlChip(
                                        text = "放置标靶",
                                        color = Color.White,
                                        fontSize = 10,
                                        onClick = {
                                            controller.requestPlaceDemoTargets(selectedPreset.unitIds)
                                            pendingPlacement = controller.isPendingTargetPlacement
                                        }
                                    )
                                }
                                DemoIconChip(
                                    icon = Icons.Default.Delete,
                                    contentDescription = "清空标靶",
                                    onClick = onClearDemoTargets,
                                )
                            }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("${"%.1f".format(demoSpeed)}倍", fontSize = 10.sp, color = Color.White, maxLines = 1)
                                Slider(
                                    value = demoSpeed,
                                    onValueChange = onSpeedChange,
                                    valueRange = 0.2f..30f,
                                    modifier = Modifier.weight(1f).height(24.dp).padding(horizontal = 2.dp)
                                )
                                DemoControlChip(
                                    text = "快速重载",
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 9,
                                    onClick = {
                                        controller.reloadModsInPlace(quick = true)
                                        onReloaded()
                                    }
                                )
                                DemoControlChip(
                                    text = "重载",
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 9,
                                    onClick = {
                                        controller.reloadModsInPlace(quick = false)
                                        onReloaded()
                                    }
                                )
                            }
                            if (!fullDemo) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                EngineTargetToggleChip(
                                    text = "前0.2s无敌",
                                    checked = targetInvulnerable,
                                    onToggle = { onTargetInvulnerableChange(!targetInvulnerable) },
                                    accentColor = Color.White,
                                    textColor = Color.White,
                                )
                                EngineTargetToggleChip(
                                    text = "死亡后复活",
                                    checked = targetRespawn,
                                    onToggle = { onTargetRespawnChange(!targetRespawn) },
                                    accentColor = Color.White,
                                    textColor = Color.White,
                                )
                            }
                            }
                        }
                    }
                    if (demoPaused || (!fullDemo && pendingPlacement)) {
                        Row(
                            Modifier.wrapContentWidth().padding(horizontal = 6.dp, vertical = 1.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (demoPaused) {
                                Text(
                                    "已暂停",
                                    fontSize = 10.sp,
                                    color = Color(0xFFFFD54F),
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                            if (pendingPlacement) {
                                Text(
                                    "待放置",
                                    fontSize = 10.sp,
                                    color = Color(0xFFFFD54F),
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                                DemoControlChip(
                                    text = "结束放置",
                                    color = Color.White,
                                    fontSize = 10,
                                    onClick = {
                                        controller.cancelPendingTargetPlacement()
                                        pendingPlacement = false
                                    }
                                )
                            }
                        }
                    }
                    if (demoStatus != null && (demoStatus.contains("失败") || demoStatus.contains("回退"))) {
                        Text(
                            demoStatus,
                            fontSize = 10.sp,
                            color = if (demoStatus.contains("失败")) RustedError else Color(0xFFFFB74D),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
            }
        }
        // 原版游戏画面：嵌入态与全屏都尽量铺满可用区域，原版引擎按实际视口适配镜头；
        // 手势/按钮只叠加在画面内部。
        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f).background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { ctx -> FrameLayout(ctx) },
                update = { container ->
                    val activity = context.findActivity()
                    controller.setTargetLifecycleOptions(targetInvulnerable, targetRespawn)
                    if (activity != null && controller.isAttached &&
                        controller.rebindHostIfNeeded(activity, container)
                    ) {
                        controller.setHostLiveReloadDisabled(persistenceEnabled)
                        controller.setDemoSpeed(demoSpeed)
                        controller.setDemoPaused(demoPaused)
                        controller.showGame(true)
                    }
                    if (activity != null && !controller.isAttached && (fullDemo || openedUnitConfig != null)) {
                        runCatching {
                            controller.attach(activity, container, RwxRenderBackend.CANVAS)
                            controller.setHostLiveReloadDisabled(persistenceEnabled)
                            val launched = if (fullDemo) {
                                if (battleRoomOptions.entryMode == BattleEntryMode.SavedGame) {
                                    val savePath = battleRoomOptions.saveFilePath
                                    if (savePath.isNullOrBlank() || !File(savePath).exists()) {
                                        onStatus("未选择存档或存档不存在")
                                        false
                                    } else {
                                        controller.requestFullBattleDemo(null, battleRoomOptions)
                                    }
                                } else {
                                    controller.requestFullBattleDemo(battleMapKey, battleRoomOptions)
                                }
                            } else {
                                controller.requestSingleUnitDemo(openedUnitConfig!!.name, selectedPreset.unitIds)
                                true
                            }
                            if (!launched) {
                                if (demoStatus?.startsWith("未选择存档") != true) {
                                    onStatus("启动失败：地图不存在或不可读")
                                }
                            } else {
                                controller.setDemoSpeed(demoSpeed)
                                controller.setDemoPaused(demoPaused)
                                controller.showGame(true)
                                onStatus(null)
                            }
                        }.onFailure { onStatus("启动失败：${it.message ?: it.javaClass.simpleName}") }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            // 真实对局与单单位演示都不叠加 Compose 手势层：
            // 全部交给原版 CanvasGameView 直接接收触摸事件，拖动镜头/点击/缩放和原版一致；
            // 待放置标靶的单击由原版触摸监听在 ACTION_UP 时按点击坐标识别。
            if (!fullDemo) {
                // 角落半透明镜头按钮：− / 100%（重置）/ +，范围 1.5x–8x（写原版 targetZoom）。
                Row(
                    Modifier.align(Alignment.BottomStart)
                        .padding(start = 8.dp, bottom = if (fullscreen) 8.dp else 30.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color.Black.copy(alpha = 0.45f)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DemoZoomIconChip(Icons.Default.Remove, "缩小", Modifier.width(30.dp).height(28.dp)) {
                        controller.adjustDemoZoom(1f / RwxSessionController.DEMO_ZOOM_STEP)
                    }
                    Box(Modifier.width(1.dp).height(14.dp).background(Color.White.copy(alpha = 0.25f)))
                    DemoZoomChip("100%", Modifier.width(48.dp).height(28.dp)) {
                        controller.resetDemoCamera()
                    }
                    Box(Modifier.width(1.dp).height(14.dp).background(Color.White.copy(alpha = 0.25f)))
                    DemoZoomIconChip(Icons.Default.Add, "放大", Modifier.width(30.dp).height(28.dp)) {
                        controller.adjustDemoZoom(RwxSessionController.DEMO_ZOOM_STEP)
                    }
                }
            }
            if (!fullscreen && !fullDemo) {
                // 画面下边缘不可见拖动手势区：无横条/无背景/无视觉占位，上下拖动仍可吸附三档高度。
                // 真实对局让开底部 HUD 按钮区域，避免拦截原版操作。
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .width(132.dp)
                        .height(24.dp)
                        .then(demoResizeModifier)
                )
            }
            // 画面右上角全屏/退出全屏按钮：单单位演示与真实对局均可用，全屏内保持紧凑退出入口。
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.5f))
            ) {
                DemoControlChip(
                    text = if (fullscreen) "退出全屏" else "全屏",
                    color = Color.White,
                    fontSize = 10,
                    onClick = { onToggleFullscreen(!fullscreen) }
                )
            }
            }
        }
    }
}

@Composable
private fun DemoControlChip(
    text: String,
    color: Color,
    fontSize: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = fontSize.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EngineTargetToggleChip(
    text: String,
    checked: Boolean,
    onToggle: () -> Unit,
    accentColor: Color = EngineHighlight,
    textColor: Color = RustedOnBackground,
) {
    FilterChip(
        selected = checked,
        onClick = onToggle,
        label = {
            Text(
                text,
                fontSize = 9.sp,
                color = if (checked) Color.Black else textColor.copy(alpha = 0.85f),
                maxLines = 1
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.Transparent,
            labelColor = textColor.copy(alpha = 0.85f),
            selectedContainerColor = accentColor,
            selectedLabelColor = Color.Black,
        ),
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.height(26.dp)
    )
}

@Composable
private fun DemoIconChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = Color.White,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(5.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun DemoZoomIconChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(15.dp)
        )
    }
}

@Composable
private fun DemoZoomChip(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 回放播放态：紧凑状态条在上、原版画面占满剩余高度；加载与错误态都保留退出入口。 */
@Composable
private fun ReplayActiveView(
    context: Context,
    controller: RwxSessionController,
    replayPath: String?,
    replayLoading: Boolean,
    replayErrorText: String?,
    replayEnded: Boolean,
    replaySeeking: Boolean,
    sourceText: String? = null,
    onRewindReplay: () -> Unit,
    onStopReplay: () -> Unit,
    onReplayError: (String) -> Unit,
    fullscreen: Boolean = false,
    onToggleFullscreen: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val replayName = replayPath?.let { File(it).name } ?: "回放"
    Column(modifier.background(RustedBackground)) {
        // 顶部状态条占固定槽位：全屏归零高度，保持原版 AndroidView 同槽位不重建会话。
        Box(Modifier.fillMaxWidth().then(if (fullscreen) Modifier.height(0.dp) else Modifier)) {
        if (!fullscreen) {
        Row(
            Modifier.fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "回放：$replayName",
                    fontSize = 11.sp,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!sourceText.isNullOrBlank()) {
                    Text(
                        sourceText,
                        fontSize = 9.sp,
                        color = Color.White.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(
                onClick = onRewindReplay,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
            ) {
                Text("重播", fontSize = 11.sp, color = Color.White)
            }
            TextButton(
                onClick = onStopReplay,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
            ) {
                Text("退出回放", fontSize = 11.sp, color = Color.White)
            }
        }
        }
        }
        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f).background(RustedBackground),
            contentAlignment = Alignment.Center
        ) {
            if (replayErrorText != null) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("回放无法播放", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = RustedError)
                    Spacer(Modifier.height(8.dp))
                    Text(replayErrorText, fontSize = 12.sp, color = RustedOnBackground, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onStopReplay,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EngineHighlight,
                            contentColor = Color(0xFF161616)
                        )
                    ) {
                        Text("退出回放", fontSize = 12.sp)
                    }
                }
            } else {
                Box(Modifier.fillMaxSize().background(RustedBackground)) {
                AndroidView(
                    factory = { ctx -> FrameLayout(ctx) },
                    update = { container ->
                        val activity = context.findActivity()
                        if (activity != null && replayPath != null && !controller.isAttached) {
                            runCatching {
                                controller.attach(activity, container, RwxRenderBackend.CANVAS)
                                controller.requestReplayPlayback(replayPath)
                                controller.showGame(true)
                            }.onFailure { onReplayError(it.message ?: it.javaClass.simpleName) }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                if (replayLoading) {
                    Column(
                        Modifier.align(Alignment.Center)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = EngineHighlight, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(6.dp))
                        Text("正在加载回放…", fontSize = 11.sp, color = Color.White)
                    }
                }
                // 画面右上角全屏/退出全屏按钮（回放同样适用；全屏内保留紧凑退出入口）。
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.5f))
                ) {
                    DemoControlChip(
                        text = if (fullscreen) "退出全屏" else "全屏",
                        color = Color.White,
                        fontSize = 10,
                        onClick = { onToggleFullscreen(!fullscreen) }
                    )
                }
                }
            }
        }
    }
}

@Composable
private fun ReplayDebugInfoContent(
    info: RwxSessionController.ReplayUnitDebugInfo,
    selectedTeamKey: Int?,
    onSelectTeam: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (info.selectedCount == 0) {
                    ReplayDebugTeamResourcesSection(
                        teams = info.teamResources,
                        selectedKey = selectedTeamKey,
                        onSelectTeam = onSelectTeam,
                    )
                    ReplayDebugGlobalRankingSection(info.globalActionRanks, info.globalOperationRanks)
                } else {
                    if (info.debugFields.isNotEmpty()) {
                        ReplayDebugFieldSection(
                            "调试信息",
                            info.debugFields,
                            Color(0xFFFFB86B),
                            badge = if (info.selectedCount > 1) "已选 ${info.selectedCount} 个" else null
                        )
                    }
                    if (info.memoryLines.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            ReplayDebugSectionHeader("内存变量", Color(0xFFFFD79A))
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                info.memoryLines.forEach { line ->
                                    Text(
                                        line,
                                        fontSize = 9.5.sp,
                                        lineHeight = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color(0xFFFFD79A)
                                    )
                                }
                            }
                        }
                    }
                    if (info.extraLines.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            ReplayDebugSectionHeader("其他", Color(0xFFB8C4D0))
                            info.extraLines.forEach { line ->
                                Text(line, fontSize = 9.5.sp, lineHeight = 12.sp, color = Color(0xFFB8C4D0))
                            }
                        }
                    }
                    ReplayDebugActionSection(info)
                }
                info.perf?.let { ReplayDebugPerfSection(it) }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun ReplayDebugPerfSection(perf: RwxSessionController.ReplayPerfMetrics) {
    val accent = Color(0xFF7FD1AE)
    fun ms(v: Double): String = String.format(Locale.US, "%.1f", v)
    fun avgMax(avg: Double, max: Double): String = "均 ${ms(avg)} · 峰 ${ms(max)} ms"
    fun count(v: Long): String =
        if (v >= 10000L) String.format(Locale.US, "%.1f万", v / 10000.0) else v.toString()

    val cells = listOf(
        "帧率" to "${perf.fps} FPS · 30秒均 ${String.format(Locale.US, "%.1f", perf.fps30Avg)}",
        "卡顿" to "${perf.jankPerSec} 次/秒",
        "调试轮询" to avgMax(perf.debugPollAvgMs, perf.debugPollMaxMs),
        "调试记录" to avgMax(perf.debugRecordAvgMs, perf.debugRecordMaxMs),
        "帧间隔" to avgMax(perf.frameIntervalAvgMs, perf.frameIntervalMaxMs),
        "帧耗时" to avgMax(perf.frameTotalAvgMs, perf.frameTotalMaxMs),
        "逻辑合计" to avgMax(perf.logicAvgMs, perf.logicMaxMs),
        "自定义单位" to "${avgMax(perf.customUnitAvgMs, perf.customUnitMaxMs)} · ${perf.customUnitCount} 个",
        "自动触发检查" to avgMax(perf.autoTriggerAvgMs, perf.autoTriggerMaxMs),
        "行动执行" to "${avgMax(perf.actionAvgMs, perf.actionMaxMs)} · ${count(perf.actionExecsPerSec)} 次/秒",
        "动作执行" to "${avgMax(perf.actionOperationAvgMs, perf.actionOperationMaxMs)} · ${count(perf.actionOperationExecsPerSec)} 次/秒",
        "事件处理" to avgMax(perf.eventsAvgMs, perf.eventsMaxMs),
    )
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("性能", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.weight(1f))
            Text("最近 1 秒", fontSize = 8.5.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        cells.chunked(2).forEach { rowCells ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                rowCells.forEach { (label, value) ->
                    ReplayPerfCell(label, value, accent, Modifier.weight(1f))
                }
                if (rowCells.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ReplayPerfCell(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(5.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(horizontal = 5.dp, vertical = 3.dp)
    ) {
        Text(
            label,
            fontSize = 8.5.sp,
            lineHeight = 10.sp,
            color = accent.copy(alpha = 0.85f)
        )
        Text(
            value,
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            color = Color.White
        )
    }
}

@Composable
private fun ReplayDebugTeamResourcesSection(
    teams: List<RwxSessionController.ReplayTeamResources>,
    selectedKey: Int?,
    onSelectTeam: (Int) -> Unit,
) {
    val accent = Color(0xFFFFD79A)
    val selected = teams.firstOrNull { it.key == selectedKey } ?: teams.firstOrNull()
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("全局资源", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.weight(1f))
            if (selected != null) {
                Box {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable { expanded = true }
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (selected.colorArgb == 0) Color(0xFF9E9E9E) else Color(selected.colorArgb))
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            selected.label.ifBlank { "队伍 ${selected.key + 1}" },
                            fontSize = 9.sp,
                            lineHeight = 11.sp,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 165.dp)
                        )
                        Icon(
                            Icons.Default.ArrowDropDown,
                            contentDescription = null,
                            tint = accent.copy(alpha = 0.85f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        modifier = Modifier.widthIn(min = 150.dp, max = 280.dp)
                    ) {
                        teams.forEach { team ->
                            DropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier
                                                .size(7.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(if (team.colorArgb == 0) Color(0xFF9E9E9E) else Color(team.colorArgb))
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            team.label.ifBlank { "队伍 ${team.key + 1}" },
                                            fontSize = 10.sp,
                                            color = if (team.key == selected.key) accent else Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                onClick = {
                                    expanded = false
                                    onSelectTeam(team.key)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(34.dp)
                            )
                        }
                    }
                }
            }
        }
        val resources = selected?.resources.orEmpty()
        if (resources.isEmpty()) {
            Text("—", fontSize = 10.5.sp, color = Color.White.copy(alpha = 0.6f))
        } else {
            val shortFields = resources.filter { !it.fullWidth }
            val fullFields = resources.filter { it.fullWidth }
            shortFields.chunked(2).forEach { rowFields ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    rowFields.forEach { field ->
                        ReplayDebugFieldCell(field, accent, Modifier.weight(1f))
                    }
                    if (rowFields.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            fullFields.forEach { field ->
                ReplayDebugFieldCell(field, accent, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ReplayDebugGlobalRankingSection(
    ranks: List<RwxSessionController.ReplayActionRank>,
    operationRanks: List<RwxSessionController.ReplayOperationRank>,
) {
    val accent = Color(0xFF7FD1AE)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("行动排行", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.weight(1f))
            Text("全部单位 · 最近 1000 次 · 前 10", fontSize = 8.5.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        ReplayActionRankList(ranks, accent)
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("动作排行", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.weight(1f))
            Text("全部单位 · 最近 1000 次 · 前 10", fontSize = 8.5.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        ReplayOperationRankList(operationRanks, accent)
    }
}

@Composable
private fun ReplayDebugActionSection(info: RwxSessionController.ReplayUnitDebugInfo) {
    val accent = Color(0xFF7FD1AE)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        ReplayDebugSectionHeader("最近触发", accent)
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 5.dp, vertical = 3.dp)
        ) {
            Text("行动", fontSize = 8.5.sp, lineHeight = 10.sp, color = accent.copy(alpha = 0.85f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (info.hasLastAction) info.lastActionName.ifBlank { "—" } else "—",
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                if (info.hasLastAction) {
                    Spacer(Modifier.width(4.dp))
                    ReplayActionKindTag(info.lastActionHidden)
                }
            }
            if (info.hasLastAction) {
                val sourceText = buildString {
                    if (info.lastActionSource.isNotBlank()) append(info.lastActionSource)
                    if (info.lastActionParent.isNotBlank()) {
                        if (length > 0) append(" · ")
                        append("父行动「").append(info.lastActionParent).append("」")
                    }
                }
                Text(
                    sourceText.ifBlank { "—" },
                    fontSize = 8.8.sp,
                    lineHeight = 11.sp,
                    color = accent.copy(alpha = 0.9f)
                )
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 5.dp, vertical = 3.dp)
        ) {
            Text("触发条件", fontSize = 8.5.sp, lineHeight = 10.sp, color = accent.copy(alpha = 0.85f))
            Text(
                if (info.hasLastAction && info.lastActionCondition.isNotBlank()) info.lastActionCondition else "—",
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                color = Color.White
            )
        }
        if (info.recentActions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("最近 ${info.recentActions.size} 次", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
                Spacer(Modifier.weight(1f))
                Text("最新在前", fontSize = 8.5.sp, color = RustedOnBackground.copy(alpha = 0.55f))
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                info.recentActions.forEach { item ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (item.depth > 0) {
                                Spacer(Modifier.width((6 * item.depth.coerceAtMost(3)).dp))
                            }
                            Text(
                                item.name.ifBlank { "—" },
                                fontSize = 9.5.sp,
                                lineHeight = 11.sp,
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(4.dp))
                            ReplayActionKindTag(item.hidden)
                            Spacer(Modifier.width(4.dp))
                            val sourceShort = when {
                                item.source == "子行动" && item.parentName.isNotBlank() -> "子行动·${item.parentName}"
                                item.source.isNotBlank() -> item.source
                                else -> "其他"
                            }
                            Text(
                                sourceShort,
                                fontSize = 8.5.sp,
                                lineHeight = 10.sp,
                                color = accent.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 115.dp)
                            )
                        }
                        if (item.operations.isNotBlank()) {
                            Text(
                                "动作：${item.operations}",
                                fontSize = 8.5.sp,
                                lineHeight = 10.sp,
                                color = RustedOnBackground.copy(alpha = 0.78f)
                            )
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("行动排行", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.weight(1f))
            Text("最近 100 次 · 前 5", fontSize = 8.5.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        ReplayActionRankList(info.actionRanks, accent)
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("动作排行", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.weight(1f))
            Text("最近 100 次 · 前 5", fontSize = 8.5.sp, color = RustedOnBackground.copy(alpha = 0.55f))
        }
        ReplayOperationRankList(info.operationRanks, accent)
    }
}

@Composable
private fun ReplayActionRankList(
    ranks: List<RwxSessionController.ReplayActionRank>,
    accent: Color,
) {
    if (ranks.isEmpty()) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 5.dp, vertical = 3.dp)
        ) {
            Text("—", fontSize = 10.5.sp, lineHeight = 13.sp, color = Color.White)
        }
        return
    }
    fun ms(v: Double): String = String.format(Locale.US, "%.1f", v)
    fun rate(v: Double): String = when {
        v >= 10000.0 -> String.format(Locale.US, "%.1f万", v / 10000.0)
        v >= 100.0 -> String.format(Locale.US, "%.0f", v)
        else -> String.format(Locale.US, "%.1f", v)
    }
    ranks.forEachIndexed { index, stat ->
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 5.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "${index + 1}",
                fontSize = 9.5.sp,
                color = accent.copy(alpha = 0.85f),
                modifier = Modifier.width(16.dp)
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stat.name.ifBlank { "—" },
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(4.dp))
                    ReplayActionKindTag(stat.hidden)
                }
                Text(
                    "调度 ${ms(stat.selfMs)} · 动作 ${ms(stat.actionMs)}",
                    fontSize = 8.3.sp,
                    lineHeight = 10.sp,
                    color = accent.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "含子 ${ms(stat.inclusiveMs)} · 峰 ${ms(stat.peakMs)} ms",
                    fontSize = 8.3.sp,
                    lineHeight = 10.sp,
                    color = accent.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(6.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "${rate(stat.perSec)} 次/秒",
                    fontSize = 9.3.sp,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    "${stat.count} 次",
                    fontSize = 8.sp,
                    color = RustedOnBackground.copy(alpha = 0.6f),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun ReplayOperationRankList(
    ranks: List<RwxSessionController.ReplayOperationRank>,
    accent: Color,
) {
    if (ranks.isEmpty()) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 5.dp, vertical = 3.dp)
        ) {
            Text("—", fontSize = 10.5.sp, lineHeight = 13.sp, color = Color.White)
        }
        return
    }
    fun ms(v: Double): String = String.format(Locale.US, "%.1f", v)
    fun rate(v: Double): String = when {
        v >= 10000.0 -> String.format(Locale.US, "%.1f万", v / 10000.0)
        v >= 100.0 -> String.format(Locale.US, "%.0f", v)
        else -> String.format(Locale.US, "%.1f", v)
    }
    ranks.forEachIndexed { index, stat ->
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 5.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "${index + 1}",
                fontSize = 9.5.sp,
                color = accent.copy(alpha = 0.85f),
                modifier = Modifier.width(16.dp)
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stat.name.ifBlank { "—" },
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(4.dp))
                    ReplayActionKindTag(stat.hidden)
                    if (stat.actionName.isNotBlank()) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "← ${stat.actionName}",
                            fontSize = 8.3.sp,
                            lineHeight = 10.sp,
                            color = accent.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
                Text(
                    "合计 ${ms(stat.totalMs)} · 峰 ${ms(stat.peakMs)} ms",
                    fontSize = 8.3.sp,
                    lineHeight = 10.sp,
                    color = accent.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(6.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "${rate(stat.perSec)} 次/秒",
                    fontSize = 9.3.sp,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    "${stat.count} 次",
                    fontSize = 8.sp,
                    color = RustedOnBackground.copy(alpha = 0.6f),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun ReplayActionKindTag(hidden: Boolean) {
    val color = if (hidden) Color(0xFFD1A3FF) else Color(0xFF9EC5FF)
    Box(
        Modifier.clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 4.dp, vertical = 1.dp)
    ) {
        Text(
            if (hidden) "隐藏行动" else "行动",
            fontSize = 8.sp,
            color = color,
            maxLines = 1
        )
    }
}

@Composable
private fun ReplayDebugSectionHeader(title: String, accent: Color, badge: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(2.dp).height(8.dp).background(accent, RoundedCornerShape(1.dp)))
        Spacer(Modifier.width(4.dp))
        Text(title, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = accent)
        if (!badge.isNullOrBlank()) {
            Spacer(Modifier.width(5.dp))
            Box(
                Modifier.clip(RoundedCornerShape(4.dp))
                    .background(accent.copy(alpha = 0.18f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text(badge, fontSize = 8.5.sp, color = accent)
            }
        }
    }
}

@Composable
private fun ReplayDebugFieldSection(
    title: String,
    fields: List<RwxSessionController.ReplayDebugField>,
    accent: Color,
    badge: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        ReplayDebugSectionHeader(title, accent, badge)
        val shortFields = fields.filter { !it.fullWidth }
        val fullFields = fields.filter { it.fullWidth }
        shortFields.chunked(2).forEach { rowFields ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                rowFields.forEach { field ->
                    ReplayDebugFieldCell(field, accent, Modifier.weight(1f))
                }
                if (rowFields.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
        fullFields.forEach { field ->
            ReplayDebugFieldCell(field, accent, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ReplayDebugFieldCell(
    field: RwxSessionController.ReplayDebugField,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(5.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(horizontal = 5.dp, vertical = 3.dp)
    ) {
        if (field.label.isNotBlank()) {
            Text(
                field.label,
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                color = accent.copy(alpha = 0.85f)
            )
        }
        Text(
            field.value.ifBlank { "—" },
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            color = Color.White
        )
    }
}

@Composable
private fun ReplaySection(
    replayFiles: List<RwxReplayLocator.ReplayEntry>,
    replayDirs: List<File>,
    replayScanning: Boolean,
    replayImporting: Boolean,
    replayMetadataByPath: Map<String, RwxReplayMetadata>,
    replayLocalMods: List<RwxReplayLocalMod>,
    replayPreparing: Boolean,
    onRefresh: () -> Unit,
    onImport: () -> Unit,
    onStartReplay: (File, List<File>) -> Unit,
    onDeleteReplay: (File) -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<RwxReplayLocator.ReplayEntry?>(null) }
    var pendingModReplay by remember { mutableStateOf<RwxReplayLocator.ReplayEntry?>(null) }
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(
            title = "回放",
            accent = RustedSecondary,
        )
        Spacer(Modifier.height(7.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (replayScanning) "扫描中…" else "刷新列表",
                fontSize = 9.sp,
                color = EngineHighlight,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = !replayScanning) { onRefresh() }
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            )
            Text(
                if (replayImporting) "导入中…" else "导入 .replay",
                fontSize = 9.sp,
                color = EngineHighlight,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = !replayImporting) { onImport() }
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            )
        }
        if (replayScanning && replayFiles.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                CircularProgressIndicator(color = EngineHighlight, modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text("正在扫描回放目录…", fontSize = 11.sp, color = RustedOnBackground.copy(alpha = 0.65f))
            }
        } else if (replayFiles.isEmpty()) {
            Text(
                "未找到回放文件（.replay）",
                fontSize = 10.sp,
                color = RustedOnBackground.copy(alpha = 0.65f),
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
            )
            replayDirs.forEach { dir ->
                Text(
                    dir.absolutePath,
                    fontSize = 9.sp,
                    color = RustedOnBackground.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Spacer(Modifier.height(6.dp))
            replayFiles.forEach { entry ->
                val metadata = replayMetadataByPath[entry.file.absolutePath]
                Surface(
                    color = RustedBackground.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.06f)),
                    onClick = { if (!replayPreparing) onStartReplay(entry.file, emptyList()) },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = EngineHighlight,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.file.name,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = RustedOnBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${formatReplaySize(entry.sizeBytes)} · ${formatReplayTime(entry.lastModified)}",
                                    fontSize = 9.sp,
                                    color = RustedOnBackground.copy(alpha = 0.55f),
                                    maxLines = 1,
                                )
                                Text(
                                    " · ",
                                    fontSize = 9.sp,
                                    color = RustedOnBackground.copy(alpha = 0.55f),
                                    maxLines = 1,
                                )
                                when {
                                    metadata == null -> Text(
                                        "模组读取中",
                                        fontSize = 9.sp,
                                        color = RustedOnBackground.copy(alpha = 0.55f),
                                        maxLines = 1,
                                    )
                                    metadata.readingFailed -> Text(
                                        "模组信息不可用",
                                        fontSize = 9.sp,
                                        color = RustedOnBackground.copy(alpha = 0.55f),
                                        maxLines = 1,
                                    )
                                    metadata.modTitles.isEmpty() -> Text(
                                        "无模组",
                                        fontSize = 9.sp,
                                        color = RustedOnBackground.copy(alpha = 0.55f),
                                        maxLines = 1,
                                    )
                                    else -> ReplayModMarqueeText(
                                        text = metadata.modTitles.joinToString("、"),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        Text(
                            "模组",
                            fontSize = 9.sp,
                            color = RustedOnBackground.copy(alpha = if (replayPreparing) 0.3f else 0.72f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = !replayPreparing) { pendingModReplay = entry }
                                .padding(horizontal = 5.dp, vertical = 4.dp)
                        )
                        Text(
                            "删除",
                            fontSize = 9.sp,
                            color = RustedError,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { pendingDelete = entry }
                                .padding(horizontal = 5.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
        pendingDelete?.let { entry ->
            AppDialog(
                onDismissRequest = { pendingDelete = null },
                title = "删除该回放？",
                actions = {
                    DialogActionButton("取消", RustedOnBackground.copy(alpha = 0.8f)) { pendingDelete = null }
                    DialogActionButton("删除", RustedError) {
                        val file = entry.file
                        pendingDelete = null
                        onDeleteReplay(file)
                    }
                }
            ) {
                Text(
                    "将从磁盘删除：${entry.file.name}",
                    fontSize = 12.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        pendingModReplay?.let { entry ->
            ReplayModPickerDialog(
                entry = entry,
                metadata = replayMetadataByPath[entry.file.absolutePath],
                localMods = replayLocalMods,
                preparing = replayPreparing,
                onDismiss = { pendingModReplay = null },
                onConfirm = { selectedMods ->
                    pendingModReplay = null
                    onStartReplay(entry.file, selectedMods)
                }
            )
        }
    }
}

@Composable
private fun ReplayModMarqueeText(text: String, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    var containerWidth by remember { mutableIntStateOf(0) }
    var contentWidth by remember { mutableIntStateOf(0) }
    val gapPx = with(density) { 20.dp.roundToPx() }
    val scrolling = containerWidth > 0 && contentWidth > containerWidth
    val distance = contentWidth + gapPx
    val durationMs = with(density) {
        ((distance.coerceAtLeast(1) / this.density) / 28f * 1000f).toInt().coerceAtLeast(1200)
    }
    val transition = rememberInfiniteTransition(label = "replayModMarquee")
    val offset by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (scrolling) -distance.toFloat() else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "replayModMarqueeOffset",
    )
    Box(modifier.clipToBounds().onSizeChanged { containerWidth = it.width }) {
        Row(
            modifier = Modifier.offset {
                IntOffset(if (scrolling) kotlin.math.round(offset).toInt() else 0, 0)
            }
        ) {
            Text(
                text,
                fontSize = 9.sp,
                color = RustedOnBackground.copy(alpha = 0.55f),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.onSizeChanged { contentWidth = it.width }
            )
            if (scrolling) {
                Spacer(Modifier.width(20.dp))
                Text(
                    text,
                    fontSize = 9.sp,
                    color = RustedOnBackground.copy(alpha = 0.55f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun ReplayModPickerDialog(
    entry: RwxReplayLocator.ReplayEntry,
    metadata: RwxReplayMetadata?,
    localMods: List<RwxReplayLocalMod>,
    preparing: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (List<File>) -> Unit,
) {
    var useSpecifiedMods by remember(entry.file.absolutePath) { mutableStateOf(false) }
    var selectedPaths by remember(entry.file.absolutePath) { mutableStateOf<List<String>>(emptyList()) }
    fun pathOf(mod: RwxReplayLocalMod): String = mod.dir.absolutePath

    fun toggle(mod: RwxReplayLocalMod) {
        val path = pathOf(mod)
        selectedPaths = if (selectedPaths.contains(path)) selectedPaths - path else selectedPaths + path
    }
    fun move(path: String, delta: Int) {
        val index = selectedPaths.indexOf(path)
        if (index < 0) return
        val next = index + delta
        if (next !in selectedPaths.indices) return
        val mutable = selectedPaths.toMutableList()
        val item = mutable.removeAt(index)
        mutable.add(next, item)
        selectedPaths = mutable
    }

    val selectedMods = selectedPaths.mapNotNull { path -> localMods.firstOrNull { pathOf(it) == path } }
    val canConfirm = !preparing && (!useSpecifiedMods || selectedPaths.isNotEmpty())
    val recordedModsText = when {
        metadata == null -> "读取中"
        metadata.readingFailed -> "模组信息不可用"
        metadata.modTitles.isEmpty() -> "无模组"
        else -> metadata.modTitles.joinToString("、")
    }
    val gameVersionText = when {
        metadata == null -> "读取中"
        metadata.readingFailed || metadata.gameVersion.isBlank() -> "不可用"
        else -> metadata.gameVersion
    }

    AppDialog(
        onDismissRequest = { if (!preparing) onDismiss() },
        title = "指定模组播放",
        actions = {
            DialogActionButton("取消", RustedOnBackground.copy(alpha = 0.8f)) { if (!preparing) onDismiss() }
            DialogActionButton(
                text = if (useSpecifiedMods && selectedPaths.isEmpty()) "请选择模组" else if (preparing) "加载中…" else "开始回放",
                color = if (canConfirm) EngineHighlight else EngineHighlight.copy(alpha = 0.3f),
            ) {
                if (canConfirm) {
                    onConfirm(if (useSpecifiedMods) selectedMods.map { it.dir.absoluteFile } else emptyList())
                }
            }
        }
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                entry.file.name,
                fontSize = 12.sp,
                color = RustedOnBackground,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            ReplayPickerInfoRow("游戏版本", gameVersionText)
            ReplayPickerInfoRow("记录模组", recordedModsText)
            Spacer(Modifier.height(6.dp))
            Text(
                "本次加载",
                fontSize = 10.sp,
                color = RustedOnBackground.copy(alpha = 0.55f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "回放原配置",
                    fontSize = 12.sp,
                    color = if (!useSpecifiedMods) EngineHighlight else RustedOnBackground.copy(alpha = 0.55f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(enabled = !preparing) { useSpecifiedMods = false }
                        .padding(vertical = 4.dp)
                )
                Text(
                    "指定模组",
                    fontSize = 12.sp,
                    color = if (useSpecifiedMods) EngineHighlight else RustedOnBackground.copy(alpha = 0.55f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(enabled = !preparing) { useSpecifiedMods = true }
                        .padding(vertical = 4.dp)
                )
            }
            if (useSpecifiedMods) {
                if (localMods.isEmpty()) {
                    Text(
                        "未找到本机模组",
                        fontSize = 11.sp,
                        color = RustedOnBackground.copy(alpha = 0.55f),
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                } else {
                    localMods.forEach { mod ->
                        val path = pathOf(mod)
                        val selectedIndex = selectedPaths.indexOf(path)
                        val selected = selectedIndex >= 0
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = !preparing) { toggle(mod) }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                mod.title,
                                fontSize = 12.sp,
                                color = if (selected) EngineHighlight else RustedOnBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Text(
                                    "↑",
                                    fontSize = 11.sp,
                                    color = RustedOnBackground.copy(alpha = if (selectedIndex > 0) 0.75f else 0.25f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable(enabled = selectedIndex > 0 && !preparing) { move(path, -1) }
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                                Text(
                                    "↓",
                                    fontSize = 11.sp,
                                    color = RustedOnBackground.copy(alpha = if (selectedIndex < selectedPaths.lastIndex) 0.75f else 0.25f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable(enabled = selectedIndex < selectedPaths.lastIndex && !preparing) { move(path, 1) }
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                                Text(
                                    "${selectedIndex + 1}",
                                    fontSize = 11.sp,
                                    color = EngineHighlight,
                                    modifier = Modifier.padding(start = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplayPickerInfoRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            label,
            fontSize = 11.sp,
            color = RustedOnBackground.copy(alpha = 0.55f),
            modifier = Modifier.width(58.dp),
        )
        Text(
            value,
            fontSize = 11.sp,
            color = RustedOnBackground,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 原版文本输入框请求的统一宿主（如沙盒菜单的「Search units」）。
 * 放在应用顶层，确保完整引擎页和顶部分屏都能弹出并回传结果。
 */
@Composable
internal fun EnginePasswordDialogHost() {
    val request = BuiltInEngineSessionKeeper.pendingPasswordDialog ?: return
    EngineNameInputDialog(
        title = request.title,
        message = request.prompt,
        hint = "",
        initialText = "",
        confirmLabel = request.confirmButtonLabel,
        cancelLabel = request.cancelButtonLabel,
        allowBlank = true,
        onDismiss = {
            BuiltInEngineSessionKeeper.pendingPasswordDialog = null
            runCatching { request.handler.cancelPasswordEntry() }
        },
        onConfirm = { text ->
            BuiltInEngineSessionKeeper.pendingPasswordDialog = null
            runCatching { request.handler.submitPassword(text) }
        },
    )
}

private fun formatReplaySize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatReplayTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun friendlyReplayError(raw: String?): String {
    if (raw.isNullOrBlank()) return "回放加载失败"
    val lower = raw.lowercase(Locale.ROOT)
    return when {
        lower.contains("different version") || raw.contains("版本不匹配") ->
            "回放版本不匹配：$raw"
        lower.contains("missing header") || lower.contains("not a replay") ->
            "回放文件损坏或不是有效的 .replay 文件：$raw"
        lower.contains("eofexception") || lower.contains("optionaldataexception") || lower.contains("streamcorrupted") ->
            "回放文件损坏或内容不完整：$raw"
        lower.contains("failed to read replay file") || lower.contains("filenotfound") || lower.contains("nosuchfile") ->
            "回放文件不存在或无法读取：$raw"
        lower.contains("level did not load") || lower.contains("error loading map") || lower.contains("map load") ->
            "回放引用的地图缺失或加载失败：$raw"
        lower.contains("unable to load replay") ->
            "无法加载回放（地图/模组可能缺失，或回放文件损坏）：$raw"
        (lower.contains("map") || raw.contains("地图") || raw.contains("模组")) &&
            (lower.contains("load") || lower.contains("failed") || lower.contains("missing") || lower.contains("error")) ->
            "回放引用的地图或模组缺失/加载失败：$raw"
        else -> "回放加载失败：$raw"
    }
}

private fun targetKeyOf(config: CustomUnitConfig): String =
    config.name?.takeIf { it.isNotBlank() } ?: RwxUnitFields.id(config)

private fun normalizeUnitConfigPath(path: String): String {
    var p = path.trim().replace('\\', '/')
    p = p.replace("[INTERNAL-PATH]", "")
    p = p.replace(Regex("/+"), "/")
    return p.trim('/')
}

/**
 * 找出当前打开文件对应的原版 CustomUnitConfig：
 * 归一化 `/`、去掉 `[INTERNAL-PATH]` 前缀，并与 modDir 相对路径 / 绝对路径比对。
 * 返回 null 表示当前文件（如 all-units.template 或地图/翻译文件）不含单位配置。
 */
private fun findCurrentFileUnitConfig(result: RwxModLoadResult, filePath: String): CustomUnitConfig? {
    val modNorm = normalizeUnitConfigPath(result.modDir.absolutePath)
    val fileNorm = normalizeUnitConfigPath(filePath)
    if (fileNorm.isEmpty() || modNorm.isEmpty()) return null
    val rel = if (fileNorm.startsWith("$modNorm/")) fileNorm.removePrefix("$modNorm/") else null
    val candidates = (result.activeConfigs + result.allConfigs).distinctBy { it.name }
    val matched = candidates.firstOrNull { cfg ->
        val raw = cfg.configPath?.takeIf { it.isNotBlank() } ?: cfg.sourceFilePath
        if (raw.isNullOrBlank()) return@firstOrNull false
        val cp = normalizeUnitConfigPath(raw)
        if (cp.isEmpty()) return@firstOrNull false
        cp == fileNorm ||
            (rel != null && (cp == rel || cp.endsWith("/$rel"))) ||
            cp.startsWith("$modNorm/") && rel != null && cp.removePrefix("$modNorm/") == rel
    }
    android.util.Log.i("RwxDemo", "findCurrentFileUnitConfig file=$fileNorm mod=$modNorm rel=$rel -> ${matched?.name} path=${matched?.configPath}")
    return matched
}
private fun Context.findActivity(): ComponentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        current = current.baseContext
    }
    return null
}

@Composable
private fun MessageList(
    messages: List<String>,
    isError: Boolean,
    modDir: File? = null,
    onJumpToEditor: (EngineMessageLocation) -> Unit = {}
) {
    val accent = if (isError) RustedError else RustedAccent
    if (messages.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(50))
                        .background(RustedSecondary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        tint = RustedSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (isError) "无错误" else "无警告",
                    fontSize = 12.sp,
                    color = RustedOnBackground.copy(alpha = 0.62f)
                )
            }
        }
        return
    }
    // 定位要遍历目录/读文件，统一在 IO 线程一次性预计算并缓存，滚动时不再阻塞主线程。
    val locations by produceState<List<EngineMessageLocation?>>(
        initialValue = emptyList(),
        modDir,
        messages,
    ) {
        value = withContext(Dispatchers.IO) {
            EngineMessageLocator.locateAll(messages, modDir)
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
                Box(Modifier.size(6.dp).clip(RoundedCornerShape(50)).background(accent))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (isError) "错误 ${messages.size} 条" else "警告 ${messages.size} 条",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = RustedOnBackground
                )
            }
        }
        items(messages.size) { i ->
            val location = locations.getOrNull(i)
            Surface(
                color = accent.copy(alpha = 0.08f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.20f)),
                modifier = Modifier.fillMaxWidth().then(
                    if (location != null) Modifier.clickable {
                        onJumpToEditor(location)
                    } else Modifier
                )
            ) {
                Row(Modifier.padding(horizontal = 9.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(50))
                            .background(accent.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (isError) "!" else "i", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent)
                    }
                    Spacer(Modifier.width(7.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            messages[i],
                            fontSize = 11.sp,
                            color = if (isError) RustedError else RustedOnBackground.copy(alpha = 0.82f)
                        )
                        if (location != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "${location.file.name}:${location.line}",
                                fontSize = 9.sp,
                                color = EngineHighlight.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (location != null) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "定位",
                            fontSize = 10.sp,
                            color = EngineHighlight,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}












