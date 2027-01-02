package io.github.rwx

import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import com.corrodinggames.rts.gameFramework.network.PasswordHandler
import io.github.rwx.app.FrameClock
import io.github.rwx.app.SystemNanoFrameClock
import io.github.rwx.geometry.Viewport
import io.github.rwx.host.HeadlessDefaults
import io.github.rwx.mod.registry.GameModeRegistry
import io.github.rwx.session.GameSession
import io.github.rwx.session.SessionEvent
import io.github.rwx.session.SessionEventQueue
import org.koin.mp.KoinPlatform

/**
 * 宿主边界控制器（非原版游戏逻辑，只做平台接线与生命周期挂载）。
 *
 * 本控制器不实现任何模拟规则、渲染规则或帧内游戏逻辑：
 * - 会话/引擎/帧推进全部来自原版 [AndroidGameSession]（core `GameSession` 的 Android 子类）；
 * - 帧调度来自原版 [AndroidFrameScheduler]（Choreographer 驱动）；
 * - 平台桥/存储/日志/崩溃上报来自原版 [AndroidPlatformBridge]。
 *
 * 对接顺序对齐原版 `MainActivity`：先 `HeadlessDefaults.install()` 安装无头默认值，
 * 再把 Android 实现注册进 Koin 覆盖默认项；随后构造原版会话、挂载原生视图、启动调度器。
 * 每帧仅把原版 `session.updateFrame(viewport, deltaSeconds, drainVisibleLayerBuffers)`
 * 交给 Choreographer tick，不自行编写物理或绘制。
 */
public class RwxSessionController {

    private var session: AndroidGameSession? = null
    private var scheduler: AndroidFrameScheduler? = null
    private var bridge: AndroidPlatformBridge? = null
    private var clock: FrameClock? = null
    private var overlay: ComposeView? = null
    private var boundContainer: FrameLayout? = null
    private var hostSuspended = false
    private var hostLiveReloadDisabled = false
    private var savedLiveReloading: Boolean? = null
    private var demoCameraDirty = false

    // 单单位原版演示：地图加载完成后只保留一个由原版沙盒生成/控制的可移动可攻击模组单位，并把原版镜头拉近居中。
    private var singleUnitDemoRequested = false
    private var singleUnitDemoApplied = false
    private var singleUnitDemoUnit: com.corrodinggames.rts.game.units.BaseUnit? = null
    private var singleUnitDemoConfig: com.corrodinggames.rts.game.units.custom.CustomUnitConfig? = null
    private var singleUnitDemoTargetIds: List<String> = emptyList()
    private data class DemoTargetSlot(
        var config: com.corrodinggames.rts.game.units.custom.CustomUnitConfig,
        var spawnX: Float,
        var spawnY: Float,
        var unit: com.corrodinggames.rts.game.units.BaseUnit? = null,
        var deadAtMs: Long? = null,
        var invulnerableUntilMs: Long = 0L,
    )
    private val singleUnitDemoTargets = ArrayList<DemoTargetSlot>()
    private var demoUnitSpawnX: Float = 0f
    private var demoUnitSpawnY: Float = 0f
    private var demoUnitTeam: com.corrodinggames.rts.game.PlayerTeam? = null
    private var demoTargetTeam: com.corrodinggames.rts.game.PlayerTeam? = null
    private var demoUnitDeadAtMs: Long? = null
    private var demoPaused: Boolean = false
    private var demoUnitInvulnerableUntilMs: Long = 0L
    private var demoUnitInvulnerabilityStartedAtMs: Long = 0L
    private var demoUnitInvulnerabilityStartHealth: Float = 0f
    private var demoUnitAwaitingPostInvulnerabilityDamage: Boolean = false
    private var demoUnitInvulnerabilityDamageLogged: Boolean = false
    // 标靶放置模式：选择标靶后先进入待放置状态，点击游戏画面换算世界坐标后再用原版 API 生成。
    private var pendingTargetPlacement: Boolean = false
    private var pendingTargetIds: List<String> = emptyList()
    // 标靶生命周期开关（宿主设置下发，默认保留原行为）：关闭出生 0.2s 无敌 / 关闭死亡复活。
    private var targetInvulnerabilityEnabled: Boolean = true
    private var targetRespawnEnabled: Boolean = true
    private var demoSpeed: Float = 1.0f
    // 宿主层镜头控制：直接写原版 GameEngine.targetZoom / viewpointX/Y，不改原版镜头/游戏逻辑。
    private var demoZoomTarget: Float = DEMO_DEFAULT_TARGET_ZOOM
    private var demoPanX: Float = 0f
    private var demoPanY: Float = 0f
    private var lastDemoCamX: Float = 0f
    private var lastDemoCamY: Float = 0f
    private var appContext: android.content.Context? = null
    private var replayPath: String? = null
    private var replayDebugForced: Boolean = false
    private var replayPerfActive: Boolean = false
    @Volatile private var reduceReplayDebugInfo: Boolean = false
    private var pendingReplaySeekTick: Int = -1
    private var pendingReplaySeekRestoreSpeed: Float = 1f
    private var lastReplayTick: Int = 0

    // 宿主层 HUD 隐藏：单单位演示默认隐藏，全屏游戏（演示/回放）也隐藏；仅通过原版 ModFrontend.isNativeHudVisible 控制。
    // 宿主层局部控件可见性：仅单单位演示隐藏原版设置（暂停菜单）按钮、缩放按钮与
    // Editor Active 字样；整块 HUD 与其余触摸保持不变。全屏按经验文档保留原版 HUD/按钮。
    private var singleUnitDemoHudHidden: Boolean = false
    private var fullscreenHudHidden: Boolean = false
    private var hostHudFrontend: DemoHudFrontend? = null
    private var battleRoomRequested: Boolean = false
    private var battleRoomLogged: Boolean = false

    /** 宿主回调：游戏内菜单「设置」被选中（原版 `InGameSettingsRequested`）。 */
    public var onOpenInGameSettings: (() -> Unit)? = null

    /** 宿主回调：游戏内菜单「保存」被选中（原版 `InGameSaveRequested`）；宿主弹出存档名确认后调用 [requestSaveGame]。 */
    public var onInGameSaveRequested: (() -> Unit)? = null

    /** 宿主回调：游戏内菜单「导出地图」被选中（原版 `InGameExportMapRequested`）。 */
    public var onInGameExportMapRequested: (() -> Unit)? = null

    /** 原版密码/文本输入框请求（`PasswordDialogRequested`），例如沙盒菜单的「Search units」。 */
    public data class PasswordDialogRequest(
        val handler: PasswordHandler,
        val title: String,
        val prompt: String,
        val confirmButtonLabel: String,
        val cancelButtonLabel: String,
    )

    public var onPasswordDialogRequested: ((PasswordDialogRequest) -> Unit)? = null

    public data class ReplayPlaybackStatus(
        val loading: Boolean,
        val playing: Boolean,
        val ended: Boolean,
        val error: String?,
        val seeking: Boolean = false,
    )

    public data class ReplayDebugField(
        val label: String,
        val value: String,
        val fullWidth: Boolean,
    )

    public data class ReplayActionRank(
        val name: String,
        val hidden: Boolean,
        val count: Int,
        val perSec: Double = 0.0,
        val selfMs: Double = 0.0,
        val actionMs: Double = 0.0,
        val inclusiveMs: Double = 0.0,
        val peakMs: Double = 0.0,
    )

    public data class ReplayOperationRank(
        val name: String,
        val actionName: String,
        val hidden: Boolean,
        val count: Int,
        val perSec: Double = 0.0,
        val totalMs: Double = 0.0,
        val peakMs: Double = 0.0,
    )

    public data class ReplayRecentAction(
        val name: String,
        val hidden: Boolean,
        val source: String,
        val parentName: String,
        val condition: String,
        val operations: String = "",
        val depth: Int,
    )

    public data class ReplayTeamResources(
        val key: Int,
        val label: String,
        val colorArgb: Int,
        val resources: List<ReplayDebugField>,
    )

    public data class ReplayPerfMetrics(
        val fps: Int,
        val fps30Avg: Double,
        val frameIntervalAvgMs: Double,
        val frameIntervalMaxMs: Double,
        val jankPerSec: Int,
        val frameTotalAvgMs: Double,
        val frameTotalMaxMs: Double,
        val submitAvgMs: Double,
        val submitMaxMs: Double,
        val logicAvgMs: Double,
        val logicMaxMs: Double,
        val customUnitAvgMs: Double,
        val customUnitMaxMs: Double,
        val customUnitCount: Int,
        val autoTriggerAvgMs: Double,
        val autoTriggerMaxMs: Double,
        val conditionAvgMs: Double,
        val conditionMaxMs: Double,
        val conditionChecksPerSec: Long,
        val actionAvgMs: Double,
        val actionMaxMs: Double,
        val actionExecsPerSec: Long,
        val actionOperationAvgMs: Double = 0.0,
        val actionOperationMaxMs: Double = 0.0,
        val actionOperationExecsPerSec: Long = 0L,
        val collisionAvgMs: Double,
        val collisionMaxMs: Double,
        val pathfindingAvgMs: Double,
        val pathfindingMaxMs: Double,
        val aiFormationAvgMs: Double,
        val aiFormationMaxMs: Double,
        val eventsAvgMs: Double,
        val eventsMaxMs: Double,
        val otherLogicAvgMs: Double,
        val otherLogicMaxMs: Double,
        val hotUnitName: String,
        val hotUnitSharePercent: Double,
        val hotActionName: String,
        val hotActionSharePercent: Double,
        val debugPollAvgMs: Double,
        val debugPollMaxMs: Double,
        val debugRecordAvgMs: Double,
        val debugRecordMaxMs: Double,
    )

    public data class ReplayUnitDebugInfo(
        val title: String,
        val typeShort: String,
        val selectedCount: Int,
        val baseFields: List<ReplayDebugField>,
        val debugFields: List<ReplayDebugField>,
        val memoryLines: List<String>,
        val extraLines: List<String>,
        val hasLastAction: Boolean,
        val lastActionName: String,
        val lastActionHidden: Boolean,
        val lastActionCondition: String,
        val lastActionSource: String = "",
        val lastActionParent: String = "",
        val recentActions: List<ReplayRecentAction> = emptyList(),
        val actionRanks: List<ReplayActionRank>,
        val operationRanks: List<ReplayOperationRank> = emptyList(),
        val globalActionRanks: List<ReplayActionRank>,
        val globalOperationRanks: List<ReplayOperationRank> = emptyList(),
        val teamResources: List<ReplayTeamResources> = emptyList(),
        val perf: ReplayPerfMetrics? = null,
    )

    public data class SandboxAction(
        val index: Int,
        val actionId: String,
        val key: String,
        val label: String,
        val targeted: Boolean,
        val unitAction: Boolean,
        val enabled: Boolean,
        val affordable: Boolean,
        val visible: Boolean,
        val active: Boolean,
    )

    public data class SandboxSnapshot(
        val tabName: String,
        val actions: List<SandboxAction>,
    )

    public val isAttached: Boolean get() = session != null

    /**
     * 挂载原版会话到给定原生容器。
     *
     * @param activity  宿主 Activity（提供 lifecycle 与 Context）
     * @param container 承载原版 presenter 视图的 FrameLayout（由接入方在 AndroidView/FrameLayout 中提供）
     * @param backend   图形后端（Canvas 或 OpenGL ES），默认 Canvas
     */
    public fun attach(
        activity: ComponentActivity,
        container: FrameLayout,
        backend: RwxRenderBackend = RwxRenderBackend.CANVAS,
    ) {
        if (session != null) return
        appContext = activity.applicationContext
        val internalBackend = when (backend) {
            RwxRenderBackend.CANVAS -> AndroidRenderBackend.CANVAS
            RwxRenderBackend.OPENGL_ES -> AndroidRenderBackend.OPENGL_ES
        }

        // 1. Android 平台桥已由 prepareEngine 安装到 Koin；此处复用同一实例，避免重建桥/存储。
        val b = RwxAndroidRuntime.ensurePlatformRegistered(activity.applicationContext)
        bridge = b

        // 2. 构造原版会话并注册到 Koin（对齐原版 di/AndroidModules.kt 的单例注册）。
        val koin = KoinPlatform.getKoin()
        val s = AndroidGameSession(internalBackend)
        session = s
        boundContainer = container
        hostSuspended = false
        s.onSingleTap = { x, y -> pendingTargetPlacement && placeDemoTargetAt(x, y) }
        koin.register(GameSession::class.java, s)
        koin.register(AndroidGameSession::class.java, s)

        // 3. 占位 ComposeView 叠加层（原版 attach 签名需要；本工程不挂原版 Compose UI）。
        val composeView = ComposeView(activity)
        overlay = composeView

        // 4. 把 presenter 原生视图挂进容器（原版 attach 内部完成视图添加与生命周期观察）。
        s.attach(activity, container, composeView)

        // 5. 原版帧调度器：Choreographer tick 驱动原版 updateFrame。
        clock = SystemNanoFrameClock()
        val frameScheduler = AndroidFrameScheduler(activity.lifecycle)
        scheduler = frameScheduler
        frameScheduler.start {
            if (hostSuspended) return@start
            val current = session ?: return@start
            if (hostLiveReloadDisabled) {
                runCatching {
                    com.corrodinggames.rts.gameFramework.GameEngine.getInstance()?.settingsEngine?.liveReloading = false
                }
            }
            val viewport: Viewport = current.viewport()
            val delta = clock?.deltaSeconds() ?: 0f
            applyReplayDebugMode()
            current.updateFrame(viewport, delta, true)
            drainSessionEvents()
            logBattleRoomTeamsIfReady(current)
            applySingleUnitDemoIfReady(current)
        }
    }

    /** 经原版 `GameSession.requestMap` 请求加载地图（绝对路径或原版可解析路径）。 */
    public fun requestMap(mapPath: String) {
        session?.requestMap(mapPath)
    }

    /**
     * 走原版 `GameSession.requestSaveGame` 落盘存档：存档名由原版 `toRwSaveName` 清洗、
     * 追加 `.rwsave`，保存目录与格式全部沿用原版 GameSaver，宿主不自造存档格式。
     */
    public fun requestSaveGame(name: String) {
        session?.requestSaveGame(name)
    }

    /**
     * 走原版 `GameSession.requestExportMap` 导出地图：名称由原版 `toRwExportMapName` 清洗，
     * 导出路径与 TMX 写出全部沿用原版 TileMap.exportMapToPath。
     */
    public fun requestExportMap(name: String) {
        session?.requestExportMap(name)
    }

    /**
     * 每帧排空原版会话事件队列（对齐原版 CoreEventDispatcher.drain 链路）。
     * 设置 / 保存 / 导出地图转发给宿主回调；退出游戏 / 返回房间 / 回标题类事件按宿主要求静默忽略，
     * 不触发原版退出链路；其余原版事件在当前宿主无对应对话框，保持原样丢弃。
     */
    private fun drainSessionEvents() {
        runCatching {
            SessionEventQueue.drain { event ->
                when (event) {
                    SessionEvent.InGameSettingsRequested -> onOpenInGameSettings?.invoke()
                    SessionEvent.InGameSaveRequested -> onInGameSaveRequested?.invoke()
                    SessionEvent.InGameExportMapRequested -> onInGameExportMapRequested?.invoke()
                    is SessionEvent.PasswordDialogRequested -> onPasswordDialogRequested?.invoke(
                        PasswordDialogRequest(
                            handler = event.handler,
                            title = event.title,
                            prompt = event.prompt,
                            confirmButtonLabel = event.confirmButtonLabel,
                            cancelButtonLabel = event.cancelButtonLabel,
                        )
                    )
                    SessionEvent.InGameExitRequested,
                    SessionEvent.InGameReturnToBattleRoomRequested -> Unit
                    else -> Unit
                }
            }
        }.onFailure { error ->
            android.util.Log.w("RwxDemo", "drain session events failed", error)
        }
    }

    /**
     * 通过原版本地遭遇战房间流程启动地图：原版 `configureLocalBattleRoom` +
     * `startBattleRoomGame` + `BattleRoomRuntime.setupGame` 会创建本地玩家/AI 队伍并生成初始单位，
     * 避免直接单机 `loadGame` 没有队伍初始单位而立即结算。
     */
    /**
     * 真实对局模拟（非沙盒遭遇战）：[mapSpec] 支持 `asset:maps/skirmish/xxx.tmx`（内置原版地图，复制到本地缓存后加载）、
     * `file:/abs/path.tmx`（当前模组地图）或空（原版默认 10 人真实遭遇战地图）。
     * 队伍直接使用原版默认 5v5：本地玩家 teamId=0 + 9 个原版 AIController，原版 addAIToGame 按 0..9 顺序分配并
     * 以 teamId%2 染色 → 1/3/5/7/9（teamId 0/2/4/6/8，我方颜色）vs 2/4/6/8/10（teamId 1/3/5/7/9，敌方颜色）。
     */
    public fun requestFullBattleDemo(
        mapSpec: String? = null,
        options: RwxBattleRoomOptions = RwxBattleRoomOptions(),
    ): Boolean {
        val ctx = appContext ?: return false
        // 加载存档：地图入参改为存档绝对路径，由原版 GameModeType.savedGame 流程读档。
        val spec = if (options.isSavedGame) {
            options.saveFilePath?.trim().orEmpty()
        } else {
            mapSpec?.trim().orEmpty()
        }
        if (options.isSavedGame && spec.isBlank()) {
            android.util.Log.e("RwxDemo", "requestFullBattleDemo: saved game selected but no save file")
            return false
        }
        val builtInAssetRel: String? = when {
            options.isSavedGame -> null
            spec.startsWith("asset:") -> spec.removePrefix("asset:").trim()
            spec.startsWith("file:") -> null
            spec.isNotBlank() -> null
            else -> "maps/skirmish/[z;p10]Crossing Large (10p).tmx"
        }
        val targetPath: String? = if (builtInAssetRel != null) {
            copyBuiltInMapToDemoDir(ctx, builtInAssetRel)
        } else if (options.isSavedGame) {
            // 原版 GameSaver.loadSaveFile(saveName) 会自行拼接 saves/ 目录：
            // 位于存档目录内的传文件名；位于其它目录（如原版外部文件夹）的传相对 saves/ 的路径。
            val saveFile = spec.takeIf { it.isNotBlank() }?.let { java.io.File(it) }?.takeIf { it.isFile }
            saveFile?.let {
                relativeSavePath(
                    java.io.File(android.os.Environment.getExternalStorageDirectory(), "rustedWarfare/saves"),
                    it,
                )
            }
        } else if (spec.startsWith("file:")) {
            spec.removePrefix("file:").trim().takeIf { it.isNotBlank() && java.io.File(it).isFile }
        } else {
            spec.takeIf { it.isNotBlank() && java.io.File(it).isFile }
        }
        if (targetPath.isNullOrBlank()) {
            android.util.Log.e("RwxDemo", "requestFullBattleDemo: map/save not found spec=$mapSpec entryMode=${options.entryMode}")
            return false
        }
        android.util.Log.i(
            "RwxDemo",
            "requestFullBattleDemo spec=$mapSpec map=$targetPath entryMode=${options.entryMode} " +
                "gameModeId=${options.gameModeId} options(aiDifficulty=${options.aiDifficulty}, " +
                "startingUnits=${options.startingUnits}, startingCredits=${options.startingCredits}, " +
                "incomeMultiplier=${options.incomeMultiplier}, aiPlayerCount=${options.aiPlayerCount}, " +
                "teamLayout=${options.teamLayout}) direct=${builtInAssetRel == null}"
        )
        requestSkirmishMap(targetPath, options)
        return true
    }

    /**
     * 读取当前模组经原版 API 注册的开局方式列表（GameModeRegistry 只读快照）。
     * 模组未注册任何游戏模式时返回空列表，宿主回退原版默认遭遇战并显示说明。
     */
    public fun listRegisteredGameModes(): List<GameModeRegistry.GameModeOption> =
        runCatching { GameModeRegistry.listOptions() }.getOrDefault(emptyList())

    private fun relativeSavePath(baseDir: java.io.File, target: java.io.File): String {
        val base = runCatching { baseDir.canonicalPath }.getOrDefault(baseDir.absolutePath)
        val file = runCatching { target.canonicalPath }.getOrDefault(target.absolutePath)
        if (base.isNotBlank() && file.startsWith("$base/")) return file.substring(base.length + 1).replace('\\', '/')
        val baseParts = base.split('/', '\\').filter { it.isNotEmpty() }
        val fileParts = file.split('/', '\\').filter { it.isNotEmpty() }
        var common = 0
        while (common < baseParts.size && common < fileParts.size && baseParts[common] == fileParts[common]) common++
        val up = List((baseParts.size - common).coerceAtLeast(0)) { ".." }
        val down = fileParts.drop(common)
        return (up + down).joinToString("/")
    }

    private fun copyBuiltInMapToDemoDir(ctx: android.content.Context, assetRel: String): String? {
        val root = java.io.File(android.os.Environment.getExternalStorageDirectory(), "RWmod/exports/rwx_demo")
        root.mkdirs()
        val safeName = assetRel.substringAfterLast('/').ifBlank { "skirmish_map.tmx" }
        val out = java.io.File(root, "skirmish_${safeName.hashCode().toUInt().toString(16)}_$safeName")
        return runCatching {
            ctx.assets.open(LegacyAssetPaths.resolve(assetRel)).use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
            out.absolutePath
        }.onFailure {
            android.util.Log.e("RwxDemo", "copy built-in map failed asset=$assetRel", it)
        }.getOrNull()
    }

    /** 真实非沙盒遭遇战：按原版开房间参数启动（默认困难、标准开局、默认资金、1x 收入、9 个原版 AI、原版默认 5v5 分边）。 */
    public fun requestSkirmishMap(
        mapPath: String,
        options: RwxBattleRoomOptions = RwxBattleRoomOptions(),
    ) {
        resetSingleUnitDemoState()
        val s = session ?: return
        // 原版默认 5v5：teamId 0..9，原版 addAIToGame 逐队分配并 teamColorId=teamId%2，
        // 偶数 teamId=1/3/5/7/9 队（我方），奇数 teamId=2/4/6/8/10 队（敌方，由原版 AIController 控制）。
        // 地图容纳不下全部玩家/出生点时如何处理完全由原版战斗房间加载逻辑决定，这里不做额外补位或删队。
        val settings = com.corrodinggames.rts.gameFramework.network.GameRoomSettings().apply {
            this.mapPath = mapPath
            this.startingUnits = options.startingUnits
            this.startingCredits = options.startingCredits
            this.incomeMultiplier = options.incomeMultiplier
            this.fogMode = 0
            this.revealedMap = true
            this.aiDifficulty = options.aiDifficulty
            // 加载存档走原版 GameModeType.savedGame；其余遭遇战走 skirmishMap。
            this.gameModeType = if (options.isSavedGame) {
                com.corrodinggames.rts.gameFramework.network.GameModeType.savedGame
            } else {
                com.corrodinggames.rts.gameFramework.network.GameModeType.skirmishMap
            }
        }
        // 加载存档由原版读档恢复队伍，不再额外添加 AI；其余模式按宿主配置人数添加原版 AI。
        val effectiveAiCount = if (options.isSavedGame) 0 else {
            options.aiPlayerCount.coerceIn(
                RwxBattleRoomOptions.MIN_AI_PLAYERS,
                RwxBattleRoomOptions.MAX_AI_PLAYERS,
            )
        }
        val config = io.github.rwx.session.BattleRoomLaunchConfig(
            sandbox = options.sandbox,
            aiPlayerCount = effectiveAiCount,
            teamLayout = options.teamLayout,
            room = io.github.rwx.session.BattleRoomCoreConfig(mapPath, settings),
            useMapRules = false,
            gameModeId = options.gameModeId?.takeIf { it.isNotBlank() },
        )
        battleRoomRequested = true
        battleRoomLogged = false
        s.prepareLocalBattleRoom(config)
    }

    /**
     * 原版回放播放：严格走原版 `GameSession.prepareReplayAsync` →
     * `ReplayEngine.loadReplayFile(absolutePath, File(absolutePath))`，不解析回放内容。
     * 播放/命令/结束全部由原版 ReplayEngine 帧循环驱动。
     */
    public fun requestReplayPlayback(path: String) {
        val s = session ?: return
        resetSingleUnitDemoState()
        pendingReplaySeekTick = -1
        pendingReplaySeekRestoreSpeed = 1f
        lastReplayTick = 0
        replayPath = path.trim()
        runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.resetReplayActionTrace() }
        runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.resetReplayPerf() }
        replayPerfActive = false
        runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance().toastMessage = null }
        android.util.Log.i("RwxDemo", "requestReplayPlayback path=${replayPath}")
        s.prepareReplayAsync(replayPath ?: return, s.viewport())
    }

    /** 直接从头重播当前回放文件，不做倒退或快进。 */
    public fun restartReplay() {
        val path = replayPath ?: return
        val engine = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull()
        runCatching {
            if (engine != null) {
                engine.gameSpeed = 1f
            }
        }
        requestReplayPlayback(path)
    }

    public fun rewindReplay(seconds: Int = 30) {
        restartReplay()
    }

    public fun replayStatus(path: String? = replayPath): ReplayPlaybackStatus {
        val requested = path ?: return ReplayPlaybackStatus(false, false, false, null)
        val s = session ?: return ReplayPlaybackStatus(false, false, false, null)
        val engine = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull()
        val error = s.mapLoadError(requested)
        if (error != null) {
            pendingReplaySeekTick = -1
            val alert = engine?.toastMessage?.takeIf {
                it.isNotBlank() && (it.contains("replay", ignoreCase = true) || it.contains("Map", ignoreCase = true))
            }
            val message = listOfNotNull(error.message?.takeIf { it.isNotBlank() }, alert?.takeIf { it != error.message })
                .distinct().joinToString("；")
            return ReplayPlaybackStatus(false, false, false, message.ifBlank { error.javaClass.simpleName })
        }
        if (!s.isMapLoaded(requested)) {
            return ReplayPlaybackStatus(true, false, false, null)
        }
        val replaying = runCatching { engine?.replayEngine?.isReplaying == true }.getOrDefault(false)
        val stopped = runCatching { engine?.replayEngine?.isReplayStopped == true }.getOrDefault(false)
        val playing = replaying && !stopped
        if (playing) {
            lastReplayTick = maxOf(lastReplayTick, engine?.currentTick ?: 0)
            val pendingTick = pendingReplaySeekTick
            if (pendingTick >= 0) {
                pendingReplaySeekTick = -1
                val restoreSpeed = pendingReplaySeekRestoreSpeed
                runCatching { engine?.replayEngine?.beginSeekToTick(pendingTick, restoreSpeed) }
            }
        }
        val seeking = runCatching { engine?.replayEngine?.isSeeking == true }.getOrDefault(false)
        return ReplayPlaybackStatus(false, playing, !playing, null, seeking)
    }

    /** 退出回放：停掉原版 ReplayEngine 会话（原版 stopAndClose）。 */
    public fun stopReplay() {
        pendingReplaySeekTick = -1
        lastReplayTick = 0
        runCatching {
            val engine = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()
            if (engine.replayEngine?.isActive == true || engine.replayEngine?.isReplaying == true) {
                engine.replayEngine.stopAndClose()
            }
        }
        runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.setReplayPerfActive(false) }
        replayPerfActive = false
        replayPath = null
        resetSingleUnitDemoState()
    }

    /**
     * 全屏只隐藏宿主界面与系统栏；按经验文档，原版游戏自身 HUD、设置与操作按钮一律保留，
     * 因此本方法不再隐藏原版 HUD。保留入口仅为兼容既有调用，行为为空操作。
     */
    public fun setFullscreenHudHidden(hidden: Boolean) {
        fullscreenHudHidden = hidden
    }

    private fun applyHostNativeHudVisibility() {
        // 整块 HUD 始终可见（nativeHudVisible 恒为 true）；仅单单位演示关掉局部控件。
        val hideLocalControls = singleUnitDemoHudHidden
        if (hideLocalControls) {
            if (hostHudFrontend == null) {
                hostHudFrontend = DemoHudFrontend().also { frontend ->
                    frontend.nativeHudVisible = true
                    frontend.nativeSettingsButtonVisible = false
                    frontend.nativeZoomButtonVisible = false
                    frontend.editorActiveLabelVisible = false
                    runCatching {
                        io.github.rwx.mod.registry.ModFrontendBridge.install(frontend)
                    }.onFailure {
                        android.util.Log.w("RwxDemo", "install native HUD frontend failed", it)
                    }
                }
            } else {
                hostHudFrontend?.nativeHudVisible = true
                hostHudFrontend?.nativeSettingsButtonVisible = false
                hostHudFrontend?.nativeZoomButtonVisible = false
                hostHudFrontend?.editorActiveLabelVisible = false
            }
            android.util.Log.i("RwxDemo", "native local controls hidden singleDemo=$singleUnitDemoHudHidden fullscreen=$fullscreenHudHidden")
        } else {
            hostHudFrontend?.nativeHudVisible = true
            hostHudFrontend = null
            runCatching { io.github.rwx.mod.registry.ModFrontendBridge.install(null) }
            android.util.Log.i("RwxDemo", "native HUD restored")
        }
    }

    private fun resetSingleUnitDemoState() {
        runCatching { singleUnitDemoUnit?.isUnitInvulnerable = false }
        singleUnitDemoRequested = false
        singleUnitDemoApplied = false
        battleRoomRequested = false
        battleRoomLogged = false
        singleUnitDemoHudHidden = false
        applyHostNativeHudVisibility()
        singleUnitDemoUnit = null
        singleUnitDemoConfig = null
        singleUnitDemoTargetIds = emptyList()
        singleUnitDemoTargets.clear()
        demoUnitDeadAtMs = null
        pendingTargetPlacement = false
        pendingTargetIds = emptyList()
        demoPaused = false
        demoZoomTarget = DEMO_DEFAULT_TARGET_ZOOM
        demoPanX = 0f
        demoPanY = 0f
        lastDemoCamX = 0f
        lastDemoCamY = 0f
        resetDemoUnitInvulnerabilityState()
    }

    private fun resetDemoUnitInvulnerabilityState() {
        demoUnitInvulnerableUntilMs = 0L
        demoUnitInvulnerabilityStartedAtMs = 0L
        demoUnitInvulnerabilityStartHealth = 0f
        demoUnitAwaitingPostInvulnerabilityDamage = false
        demoUnitInvulnerabilityDamageLogged = false
    }

    /** 单单位演示专用小地图会话：保留原版沙盒（编辑器）能力，不影响真实对局入口。 */
    private fun requestDemoSkirmishMap(mapPath: String) {
        val s = session ?: return
        val settings = com.corrodinggames.rts.gameFramework.network.GameRoomSettings().apply {
            this.mapPath = mapPath
            this.startingUnits = 2
            this.startingCredits = 8000
            this.fogMode = 0
            this.revealedMap = true
            this.aiDifficulty = 1
        }
        val config = io.github.rwx.session.BattleRoomLaunchConfig(
            sandbox = true,
            aiPlayerCount = 1,
            teamLayout = null,
            room = io.github.rwx.session.BattleRoomCoreConfig(mapPath, settings),
            useMapRules = false,
        )
        s.prepareLocalBattleRoom(config)
    }

    /**
     * 单单位原版演示入口：严格使用当前打开文件对应的原版 CustomUnitConfig（按 name 精确匹配），
     * 不再筛选/替换成别的单位。按该单位原版 movementType 自动选地形后生成小型沙盒地图，
     * 移除地图原有单位、只生成该单位与标靶并近景居中。后续表现全部由原版逻辑驱动。
     */
    public fun requestSingleUnitDemo(demoUnitName: String, targetUnitIds: List<String> = emptyList()) {
        singleUnitDemoTargetIds = targetUnitIds.filter { it.isNotBlank() }.distinct()
        val waterTypes = listOf(
            com.corrodinggames.rts.game.units.UnitMovementType.WATER,
            com.corrodinggames.rts.game.units.UnitMovementType.OVER_CLIFF_WATER,
        )
        var cfg: com.corrodinggames.rts.game.units.custom.CustomUnitConfig? = null
        for (raw in com.corrodinggames.rts.game.units.custom.CustomUnitConfig.activeConfigs) {
            val c = raw as? com.corrodinggames.rts.game.units.custom.CustomUnitConfig ?: continue
            if (c.name == demoUnitName) { cfg = c; break }
        }
        if (cfg == null) {
            for (raw in com.corrodinggames.rts.game.units.custom.CustomUnitConfig.allConfigs) {
                val c = raw as? com.corrodinggames.rts.game.units.custom.CustomUnitConfig ?: continue
                if (c.name == demoUnitName) { cfg = c; break }
            }
        }
        if (cfg == null) {
            android.util.Log.e("RwxDemo", "requestSingleUnitDemo: config not found name=$demoUnitName")
            return
        }
        singleUnitDemoConfig = cfg
        val isWater = cfg.movementType in waterTypes || cfg.effectiveMovementType in waterTypes
        val demoMap = writeDemoMap(isWater)
        singleUnitDemoRequested = true
        singleUnitDemoApplied = false
        singleUnitDemoHudHidden = true
        applyHostNativeHudVisibility()
        runCatching { singleUnitDemoUnit?.isUnitInvulnerable = false }
        singleUnitDemoUnit = null
        singleUnitDemoTargets.clear()
        demoUnitDeadAtMs = null
        pendingTargetPlacement = false
        pendingTargetIds = emptyList()
        demoPaused = false
        resetDemoUnitInvulnerabilityState()
        demoZoomTarget = DEMO_DEFAULT_TARGET_ZOOM
        demoPanX = 0f
        demoPanY = 0f
        lastDemoCamX = 0f
        lastDemoCamY = 0f
        android.util.Log.i("RwxDemo", "requestSingleUnitDemo name=${cfg.name} isWater=$isWater map=$demoMap")
        requestDemoSkirmishMap(demoMap)
    }

    /**
     * 生成原版可直接加载的小型 TMX：水面单位→Shallow Water 海洋地块（逐字复刻原版海图
     * `[p2]Big Island (2p).tmx` 中 Shallow Water 内联瓦片定义，带 `water` 属性使 MapTile.isWater=true，
     * 供 WATER 海军单位通行），其余一律 Long Grass 平原地块。
     */
    private fun writeDemoMap(isWater: Boolean): String {
        val ctx = appContext ?: return ""
        val root = java.io.File(android.os.Environment.getExternalStorageDirectory(), "RWmod/exports/rwx_demo")
        root.mkdirs()
        val file = java.io.File(root, if (isWater) "single_water.tmx" else "single_plain.tmx")
        val w = 60; val h = 60
        val groundGid = if (isWater) 1000 else 1
        val raw = java.io.ByteArrayOutputStream()
        val gz = java.util.zip.GZIPOutputStream(raw)
        val buf = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until w * h) {
            buf.clear(); buf.putInt(groundGid); gz.write(buf.array())
        }
        gz.close()
        val b64 = android.util.Base64.encodeToString(raw.toByteArray(), android.util.Base64.NO_WRAP)
        val rawZero = java.io.ByteArrayOutputStream()
        val gzZero = java.util.zip.GZIPOutputStream(rawZero)
        for (i in 0 until w * h) {
            buf.clear(); buf.putInt(0); gzZero.write(buf.array())
        }
        gzZero.close()
        val zeroB64 = android.util.Base64.encodeToString(rawZero.toByteArray(), android.util.Base64.NO_WRAP)
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
<map version="1.2" orientation="orthogonal" renderorder="right-down" width="$w" height="$h" tilewidth="20" tileheight="20" nextobjectid="0">
 <properties>
  <property name="tag" value="RW" />
 </properties>
 <tileset source="terrain/Long Grass.tsx" firstgid="1" />
 <tileset firstgid="1000" name="Shallow Water" tilewidth="20" tileheight="20" tilecount="1" columns="1">
  <image source="terrain/bitmaps/shallowwater.png" trans="008a76" width="20" height="20"/>
  <tile id="0">
   <properties>
    <property name="water" value=""/>
   </properties>
  </tile>
 </tileset>
 <layer name="Ground" width="$w" height="$h">
  <data encoding="base64" compression="gzip">$b64</data>
 </layer>
 <layer name="Items" width="$w" height="$h">
  <data encoding="base64" compression="gzip">$zeroB64</data>
 </layer>
 <layer name="Units" width="$w" height="$h">
  <data encoding="base64" compression="gzip">$zeroB64</data>
 </layer>
 <layer name="Set" width="$w" height="$h">
  <data encoding="base64" compression="gzip">$zeroB64</data>
 </layer>
</map>
"""
        file.writeText(xml, Charsets.UTF_8)
        return file.absolutePath
    }

    private fun resolveDefaultTargetConfig(demoCfg: com.corrodinggames.rts.game.units.custom.CustomUnitConfig): com.corrodinggames.rts.game.units.custom.CustomUnitConfig? {
        val all = com.corrodinggames.rts.game.units.custom.CustomUnitConfig.activeConfigs
        var tcfg: com.corrodinggames.rts.game.units.custom.CustomUnitConfig? = null
        // 默认标靶优先选不会还手、血量较高的单位，避免和演示单位互相秒杀导致 5Hz 频繁生死。
        for (raw in all) {
            val c = raw as? com.corrodinggames.rts.game.units.custom.CustomUnitConfig ?: continue
            if (!c.isBuildingUnit() && c !== demoCfg && !c.canAttack && c.unitStats.maxHp > 300) { tcfg = c; break }
        }
        if (tcfg == null) {
            for (raw in all) {
                val c = raw as? com.corrodinggames.rts.game.units.custom.CustomUnitConfig ?: continue
                if (!c.isBuildingUnit() && c !== demoCfg && c.unitStats.maxHp > 300) { tcfg = c; break }
            }
        }
        return tcfg
    }

    /**
     * 解析一个标靶方案：方案中的单位 id 按原版 CustomUnitConfig.name 精确匹配并去重；
     * 方案为空或全部失效时回退到原版默认标靶（不写任何筛选规则以外的自造逻辑）。
     */
    private fun resolveTargetConfigs(ids: List<String>): List<com.corrodinggames.rts.game.units.custom.CustomUnitConfig> {
        val all = com.corrodinggames.rts.game.units.custom.CustomUnitConfig.activeConfigs
        val picked = ArrayList<com.corrodinggames.rts.game.units.custom.CustomUnitConfig>()
        for (raw in all) {
            val c = raw as? com.corrodinggames.rts.game.units.custom.CustomUnitConfig ?: continue
            if (ids.any { it == c.name } && picked.none { it.name == c.name }) picked.add(c)
        }
        if (picked.isNotEmpty()) return picked
        val demoCfg = singleUnitDemoConfig ?: return emptyList()
        return listOfNotNull(resolveDefaultTargetConfig(demoCfg))
    }

    private fun isDeadOrGone(u: com.corrodinggames.rts.game.units.BaseUnit): Boolean {
        if (u.isDead || u.currentHealth <= 0f) return true
        return com.corrodinggames.rts.game.units.BaseUnit.getGlobalUnitList().none { it === u }
    }

    private fun beginDemoUnitInvulnerability(unit: com.corrodinggames.rts.game.units.BaseUnit?) {
        if (unit == null) return
        val now = android.os.SystemClock.elapsedRealtime()
        unit.isUnitInvulnerable = true
        demoUnitInvulnerableUntilMs = now + DEMO_UNIT_INVULNERABLE_MS
        demoUnitInvulnerabilityStartedAtMs = now
        demoUnitInvulnerabilityStartHealth = unit.currentHealth
        demoUnitAwaitingPostInvulnerabilityDamage = false
        demoUnitInvulnerabilityDamageLogged = false
        android.util.Log.i("RwxDemo", "demo unit invulnerable start name=${singleUnitDemoConfig?.name} hpStart=${unit.currentHealth} durationMs=$DEMO_UNIT_INVULNERABLE_MS")
    }

    private fun updateDemoUnitInvulnerability(unit: com.corrodinggames.rts.game.units.BaseUnit?, now: Long) {
        if (demoUnitInvulnerableUntilMs > 0L) {
            if (unit == null || isDeadOrGone(unit)) {
                if (unit != null) runCatching { unit.isUnitInvulnerable = false }
                demoUnitInvulnerableUntilMs = 0L
                demoUnitAwaitingPostInvulnerabilityDamage = false
                return
            }
            if (now >= demoUnitInvulnerableUntilMs) {
                unit.isUnitInvulnerable = false
                val elapsed = now - demoUnitInvulnerabilityStartedAtMs
                android.util.Log.i("RwxDemo", "demo unit invulnerable end elapsed=${elapsed}ms hpStart=${demoUnitInvulnerabilityStartHealth} hpEnd=${unit.currentHealth} changed=${unit.currentHealth != demoUnitInvulnerabilityStartHealth}")
                demoUnitInvulnerableUntilMs = 0L
                demoUnitAwaitingPostInvulnerabilityDamage = true
            } else if (unit.currentHealth < demoUnitInvulnerabilityStartHealth && !demoUnitInvulnerabilityDamageLogged) {
                demoUnitInvulnerabilityDamageLogged = true
                android.util.Log.e("RwxDemo", "demo unit took damage during invulnerability window hp=${unit.currentHealth} start=${demoUnitInvulnerabilityStartHealth} remainingMs=${demoUnitInvulnerableUntilMs - now}")
            }
            return
        }
        if (demoUnitAwaitingPostInvulnerabilityDamage && unit != null && unit.currentHealth < demoUnitInvulnerabilityStartHealth) {
            demoUnitAwaitingPostInvulnerabilityDamage = false
            android.util.Log.i("RwxDemo", "demo unit took damage after invulnerability elapsedSinceStart=${now - demoUnitInvulnerabilityStartedAtMs}ms hp=${unit.currentHealth} start=${demoUnitInvulnerabilityStartHealth}")
        }
    }

    private fun spawnDemoUnit(engine: com.corrodinggames.rts.gameFramework.GameEngine, cfg: com.corrodinggames.rts.game.units.custom.CustomUnitConfig): com.corrodinggames.rts.game.units.BaseUnit {
        val unit = cfg.createUnitInstance()
        unit.posX = demoUnitSpawnX
        unit.posY = demoUnitSpawnY
        val team = demoUnitTeam ?: engine.playerTeam
        demoUnitTeam = team
        unit.setUnitTeam(team)
        com.corrodinggames.rts.game.PlayerTeam.activateUnitForTeam(unit)
        if (unit is com.corrodinggames.rts.game.units.OrderableUnit) {
            unit.movementActiveThisFrame = true
        }
        runCatching { engine.gameUI.selectUnit(unit) }
        return unit
    }

    private fun spawnTargetUnit(
        engine: com.corrodinggames.rts.gameFramework.GameEngine,
        cfg: com.corrodinggames.rts.game.units.custom.CustomUnitConfig,
        spawnX: Float,
        spawnY: Float,
        slot: DemoTargetSlot,
    ): com.corrodinggames.rts.game.units.BaseUnit? {
        val target = cfg.createUnitInstance()
        target.posX = spawnX
        target.posY = spawnY
        val enemy = demoTargetTeam ?: run {
            val teams = com.corrodinggames.rts.game.PlayerTeam.getTeamInstances()
            teams.firstOrNull { it != null && it !== engine.playerTeam && it.teamId >= 0 && !it.isSpectatorTeamColor() }
                ?: com.corrodinggames.rts.game.GameTeam(1)
        }
        demoTargetTeam = enemy
        target.setUnitTeam(enemy)
        com.corrodinggames.rts.game.PlayerTeam.activateUnitForTeam(target)
        applyTargetSpawnInvulnerability(target, slot)
        return target
    }

    /**
     * 标靶出生无敌窗口：仅在宿主开关 [targetInvulnerabilityEnabled] 打开时施加与演示单位同一
     * 时长的 0.2s 无敌；关闭时不施加，并确保已生成标靶不处于无敌状态。窗口由帧循环内
     * [updateTargetInvulnerability] 到期解除，不写任何伤害/战斗规则。
     */
    private fun applyTargetSpawnInvulnerability(
        target: com.corrodinggames.rts.game.units.BaseUnit?,
        slot: DemoTargetSlot,
    ) {
        if (target == null) return
        if (targetInvulnerabilityEnabled) {
            val now = android.os.SystemClock.elapsedRealtime()
            target.isUnitInvulnerable = true
            slot.invulnerableUntilMs = now + DEMO_UNIT_INVULNERABLE_MS
            android.util.Log.i("RwxDemo", "target invulnerable start name=${slot.config.name} durationMs=$DEMO_UNIT_INVULNERABLE_MS")
        } else {
            target.isUnitInvulnerable = false
            slot.invulnerableUntilMs = 0L
        }
    }

    /** 帧内解除标靶出生无敌窗口（到期或标靶已死亡/离场时走原版字段清掉无敌标记）。 */
    private fun updateTargetInvulnerability(now: Long) {
        for (slot in singleUnitDemoTargets) {
            if (slot.invulnerableUntilMs <= 0L) continue
            val target = slot.unit
            if (target == null || isDeadOrGone(target)) {
                if (target != null) runCatching { target.isUnitInvulnerable = false }
                slot.invulnerableUntilMs = 0L
                continue
            }
            if (now >= slot.invulnerableUntilMs) {
                target.isUnitInvulnerable = false
                slot.invulnerableUntilMs = 0L
                android.util.Log.i("RwxDemo", "target invulnerable end name=${slot.config.name}")
            }
        }
    }

    private fun orderDemoAttack() {
        val unit = singleUnitDemoUnit ?: return
        if (isDeadOrGone(unit)) return
        val target = singleUnitDemoTargets.firstOrNull { it.unit != null && !isDeadOrGone(it.unit!!) }?.unit ?: return
        if (unit is com.corrodinggames.rts.game.units.OrderableUnit) {
            runCatching { unit.appendAttackWaypoint(target) }
        }
    }

    private fun logBattleRoomTeamsIfReady(s: AndroidGameSession) {
        if (!battleRoomRequested || battleRoomLogged) return
        if (!s.isMapLoaded()) return
        val engine = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull() ?: return
        if (!engine.hasLoadedLevel || engine.tileMap == null) return
        battleRoomLogged = true
        runCatching {
            val teams = com.corrodinggames.rts.game.PlayerTeam.getTeams()
                .filter { it.teamId in 0 until 10 }
                .sortedBy { it.teamId }
            val unitCounts = IntArray(10)
            for (raw in com.corrodinggames.rts.game.units.BaseUnit.getGlobalUnitList()) {
                val u = raw as? com.corrodinggames.rts.game.units.BaseUnit ?: continue
                val tid = u.team?.teamId ?: -1
                if (tid in 0 until 10 && !u.isDead) unitCounts[tid]++
            }
            val summary = teams.joinToString(",") { t ->
                val tid = t.teamId
                "T${tid + 1}(id=$tid,color=${t.teamColorId},ai=${t.isTeamControlledByAI},units=${unitCounts[tid]},wiped=${t.isTeamWipedOut})"
            }
            android.util.Log.i("RwxDemo", "battle room teams count=${teams.size} $summary playerTeamId=${engine.playerTeam?.teamId} hasLost=${engine.hasLostGame} hasWon=${engine.hasWonGame}")
        }.onFailure { android.util.Log.w("RwxDemo", "logBattleRoomTeams failed", it) }
    }

    private fun applySingleUnitDemoIfReady(s: AndroidGameSession) {
        if (!singleUnitDemoRequested) return
        if (!singleUnitDemoApplied) {
            // 等待原版地图加载完成且引擎已进入游戏帧循环。
            if (!s.isMapLoaded()) return
            val engine = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()
            if (engine.tileMap == null || !engine.hasLoadedLevel) return
            try {
                // 清空地图自带单位，保证演示只聚焦一个模组单位（全部走原版 BaseUnit.removeFromGame）。
                val existing = ArrayList(com.corrodinggames.rts.game.units.BaseUnit.getGlobalUnitList())
                for (u in existing) {
                    runCatching { u.removeFromGame() }
                }
                val cfg = singleUnitDemoConfig ?: return
                val wx = engine.tileMap.getWorldWidth()
                val wy = engine.tileMap.getWorldHeight()
                demoUnitSpawnX = wx * 0.5f
                demoUnitSpawnY = wy * 0.72f
                demoUnitTeam = engine.playerTeam
                val unit = spawnDemoUnit(engine, cfg)
                singleUnitDemoUnit = unit
                beginDemoUnitInvulnerability(unit)
                // 标靶改为点击画面放置：按当前标靶方案解析多个待放置配置并进入待放置状态，
                // 由 placeDemoTargetAt 按点击世界坐标逐个生成标靶；每次点击可再放一组。
                val pendingConfigs = resolveTargetConfigs(singleUnitDemoTargetIds)
                if (pendingConfigs.isNotEmpty()) {
                    pendingTargetIds = pendingConfigs.map { it.name }
                    pendingTargetIds = pendingTargetIds.distinct()
                    pendingTargetPlacement = true
                    android.util.Log.i("RwxDemo", "target pending placement names=${pendingTargetIds.joinToString(",")}")
                }
                pendingTargetPlacement = pendingConfigs.isNotEmpty()
                orderDemoAttack()
                // 原版镜头：聚焦该单位并拉到默认近景（targetZoom 由宿主层统一应用）。
                applyDemoCamera(engine, unit.posX, unit.posY)
                demoCameraDirty = false
                singleUnitDemoApplied = true
                android.util.Log.i("RwxDemo", "single demo initialized unit=${cfg.name} targets=${pendingTargetIds.joinToString(",")} spawn=($demoUnitSpawnX,$demoUnitSpawnY)")
            } catch (t: Throwable) {
                android.util.Log.e("RwxDemo", "single demo init failed", t)
                singleUnitDemoApplied = true
            }
            return
        }
        val engine = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()
        if (engine.tileMap == null) return
        // 原版暂停语义：gameSpeed = 0f，恢复时写回当前倍率（不调用 session.onPause，避免停掉渲染）。
        engine.gameSpeed = if (demoPaused) 0f else demoSpeed
        val cfg = singleUnitDemoConfig
        val now = android.os.SystemClock.elapsedRealtime()

        // 独立监测演示单位存活：真实时间连续 0.2s 死亡才复活（不随 gameSpeed 变形）。
        // 演示暂停时同时冻结宿主层的死亡计时与复活，保持画面与状态完全静止。
        if (!demoPaused) {
        val unit = singleUnitDemoUnit
        if (unit == null || isDeadOrGone(unit)) {
            val since = demoUnitDeadAtMs
            if (since == null) {
                demoUnitDeadAtMs = now
                android.util.Log.i("RwxDemo", "demo unit death detected isDead=${unit?.isDead} hp=${unit?.currentHealth} inList=${unit != null && com.corrodinggames.rts.game.units.BaseUnit.getGlobalUnitList().any { it === unit }}")
            } else if (now - since >= 200L) {
                singleUnitDemoUnit = null // 先清理旧引用
                if (cfg != null) {
                    val respawned = spawnDemoUnit(engine, cfg)
                    singleUnitDemoUnit = respawned
                    demoUnitDeadAtMs = null
                    beginDemoUnitInvulnerability(respawned)
                    android.util.Log.i("RwxDemo", "demo unit respawned after ${now - since}ms alive=${!isDeadOrGone(respawned)}")
                    orderDemoAttack()
                }
            }
        } else {
            demoUnitDeadAtMs = null
        }

        // 独立监测每个标靶存活：死亡后 0.2s 真实时间在原位置 / 原队伍重新生成；
        // 关闭复活时仅清理引用，保持死亡。多标靶共用同一套原版生成逻辑。
        for (slot in singleUnitDemoTargets) {
            val target = slot.unit
            if (target == null || isDeadOrGone(target)) {
                if (!targetRespawnEnabled) {
                    if (target != null) slot.unit = null
                    slot.deadAtMs = null
                    continue
                }
                val since = slot.deadAtMs
                if (since == null) {
                    slot.deadAtMs = now
                    android.util.Log.i("RwxDemo", "target death detected name=${slot.config.name} isDead=${target?.isDead} hp=${target?.currentHealth}")
                } else if (now - since >= 200L) {
                    slot.unit = null // 先清理旧引用
                    val respawned = spawnTargetUnit(engine, slot.config, slot.spawnX, slot.spawnY, slot)
                    slot.unit = respawned
                    slot.deadAtMs = null
                    android.util.Log.i("RwxDemo", "target respawned after ${now - since}ms name=${slot.config.name} alive=${respawned != null}")
                    orderDemoAttack()
                }
            } else {
                slot.deadAtMs = null
            }
        }
        }

        updateDemoUnitInvulnerability(singleUnitDemoUnit, android.os.SystemClock.elapsedRealtime())
        updateTargetInvulnerability(now)

        // 镜头只在首次进入、重置或按宿主缩放按钮时应用一次，不再每帧覆盖，
        // 避免与玩家拖动/双指缩放镜头互相打架造成回弹。
        if (demoCameraDirty) {
            val camX = singleUnitDemoUnit?.posX ?: demoUnitSpawnX
            val camY = singleUnitDemoUnit?.posY ?: demoUnitSpawnY
            applyDemoCamera(engine, camX, camY)
            demoCameraDirty = false
        }
    }

    /**
     * 宿主层镜头应用：只写原版公开字段 targetZoom / viewpointX / viewpointY，
     * 不修改原版 GameLogic / GameInterfaceRenderer 的更新与绘制逻辑。
     */
    private fun applyDemoCamera(engine: com.corrodinggames.rts.gameFramework.GameEngine, camX: Float, camY: Float) {
        lastDemoCamX = camX
        lastDemoCamY = camY
        engine.targetZoom = demoZoomTarget.coerceIn(DEMO_MIN_TARGET_ZOOM, DEMO_MAX_TARGET_ZOOM)
        // 视野大于地图时原版 clamp 会把地图居中，此时清掉对应轴偏移，避免残留 pan 在放大后带偏画面。
        val worldWidth = runCatching { engine.tileMap?.getWorldWidth() }.getOrNull()
        val worldHeight = runCatching { engine.tileMap?.getWorldHeight() }.getOrNull()
        if (worldWidth != null && engine.viewpointWidth >= worldWidth) demoPanX = 0f
        if (worldHeight != null && engine.visibleWorldHeight >= worldHeight) demoPanY = 0f
        engine.viewpointX = camX + demoPanX - engine.viewpointWidth / 2f
        engine.viewpointY = camY + demoPanY - engine.visibleWorldHeight / 2f
        runCatching { engine.clampCameraPosition() }
    }

    /** 当前宿主层演示镜头缩放目标（原版 targetZoom）。 */
    public val demoCameraZoom: Float get() = demoZoomTarget

    /** 按倍率调整镜头缩放，范围 1.5x–8x（写原版 targetZoom）。 */
    public fun adjustDemoZoom(factor: Float): Float {
        if (!factor.isFinite() || factor <= 0f) return demoZoomTarget
        demoZoomTarget = (demoZoomTarget * factor).coerceIn(DEMO_MIN_TARGET_ZOOM, DEMO_MAX_TARGET_ZOOM)
        demoCameraDirty = true
        android.util.Log.i("RwxDemo", "demo zoom target=${demoZoomTarget} factor=$factor")
        return demoZoomTarget
    }

    /** 重置镜头到默认近景并回正拖动偏移。 */
    public fun resetDemoCamera() {
        demoZoomTarget = DEMO_DEFAULT_TARGET_ZOOM
        demoPanX = 0f
        demoPanY = 0f
        demoCameraDirty = true
        lastDemoCamX = 0f
        lastDemoCamY = 0f
        android.util.Log.i("RwxDemo", "demo zoom reset target=$demoZoomTarget")
    }

    /** 画面拖动查看：按当前实际缩放把像素位移换算为世界坐标，写入原版 viewpoint。 */
    public fun panDemoCamera(dxPx: Float, dyPx: Float) {
        if (!dxPx.isFinite() || !dyPx.isFinite()) return
        val engine = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull()
        val scale = engine?.zoom?.takeIf { it > 0.01f } ?: demoZoomTarget
        if (engine == null || (lastDemoCamX == 0f && lastDemoCamY == 0f)) {
            demoPanX -= dxPx / scale
            demoPanY -= dyPx / scale
            return
        }
        // 基于当前实际（已 clamp 的）视野中心位移，拖到地图边缘不会累积死区。
        val worldWidth = runCatching { engine.tileMap?.getWorldWidth() }.getOrNull()
        val worldHeight = runCatching { engine.tileMap?.getWorldHeight() }.getOrNull()
        if (worldWidth != null && engine.viewpointWidth >= worldWidth) {
            demoPanX = 0f
        } else {
            val curCenterX = engine.viewpointX + engine.viewpointWidth / 2f
            demoPanX = curCenterX - dxPx / scale - lastDemoCamX
        }
        if (worldHeight != null && engine.visibleWorldHeight >= worldHeight) {
            demoPanY = 0f
        } else {
            val curCenterY = engine.viewpointY + engine.visibleWorldHeight / 2f
            demoPanY = curCenterY - dyPx / scale - lastDemoCamY
        }
    }

    /** 演示进行中清空全部标靶（走原版 removeFromGame），不修改演示单位。 */
    public fun clearDemoTargets() {
        for (slot in singleUnitDemoTargets) {
            val old = slot.unit
            if (old != null) runCatching { if (!isDeadOrGone(old)) old.removeFromGame() }
        }
        singleUnitDemoTargets.clear()
        pendingTargetPlacement = false
        pendingTargetIds = emptyList()
        android.util.Log.i("RwxDemo", "clearDemoTargets")
    }

    /** 演示进行中切换标靶方案：清空现有标靶并按新方案置为待放置。 */
    public fun changeDemoTargets(targetUnitIds: List<String>) {
        singleUnitDemoTargetIds = targetUnitIds.filter { it.isNotBlank() }.distinct()
        pendingTargetIds = singleUnitDemoTargetIds
        pendingTargetPlacement = false
        for (slot in singleUnitDemoTargets) {
            val old = slot.unit
            if (old != null) runCatching { if (!isDeadOrGone(old)) old.removeFromGame() }
        }
        singleUnitDemoTargets.clear()
        requestPlaceDemoTargets(singleUnitDemoTargetIds)
        android.util.Log.i("RwxDemo", "changeDemoTargets ids=${pendingTargetIds.joinToString(",")}")
    }

    /** 兼容旧调用：切换单个标靶；传 null 清空待放置。 */
    public fun changeDemoTarget(targetUnitId: String?) {
        changeDemoTargets(if (targetUnitId.isNullOrBlank()) emptyList() else listOf(targetUnitId))
    }

    /** 是否处于“已选中标靶、等待点击画面放置”的待放置状态。 */
    public val isPendingTargetPlacement: Boolean get() = pendingTargetPlacement

    /**
     * 选择标靶方案后进入待放置状态：不立即生成，仅记录本方案的单位列表；
     * 之后每次点击游戏画面都由 [placeDemoTargetAt] 按世界坐标走原版 API 放下一组标靶。
     */
    public fun requestPlaceDemoTargets(targetUnitIds: List<String>) {
        pendingTargetIds = targetUnitIds.filter { it.isNotBlank() }.distinct()
        pendingTargetPlacement = true
        if (pendingTargetIds.isNotEmpty()) singleUnitDemoTargetIds = pendingTargetIds
        android.util.Log.i("RwxDemo", "requestPlaceDemoTargets ids=${pendingTargetIds.joinToString(",")} pending=true")
    }

    /**
     * 选择标靶后进入待放置状态（旧单标靶接口）。传 null 取消待放置。
     */
    public fun requestPlaceDemoTarget(targetUnitId: String?) {
        if (targetUnitId.isNullOrBlank()) {
            cancelPendingTargetPlacement()
            return
        }
        requestPlaceDemoTargets(listOf(targetUnitId))
    }

    /** 取消待放置：保留当前已生成标靶，不做任何原版操作。 */
    public fun cancelPendingTargetPlacement() {
        pendingTargetPlacement = false
        pendingTargetIds = emptyList()
        android.util.Log.i("RwxDemo", "cancelPendingTargetPlacement")
    }

    /**
     * 待放置状态下，把游戏画面点击的像素坐标按原版视角/相机换算成世界坐标
     * （对齐原版 GameUI.screenToWorldX/Y：world = screen / zoom + viewpoint），
     * 再用原版 createUnitInstance / setUnitTeam / activateUnitForTeam 在该位置生成标靶。
     *
     * 支持一次点击放置方案内的全部标靶（按网格错开避免完全重叠），可反复点击追加多组；
     * 不再移除已存在的标靶。
     *
     * @return true 表示本次点击已被放置模式消费；false 表示未处于待放置状态，调用方应把点击放行给原版触摸。
     */
    public fun placeDemoTargetAt(viewX: Float, viewY: Float): Boolean {
        if (!pendingTargetPlacement) return false
        if (!viewX.isFinite() || !viewY.isFinite()) {
            cancelPendingTargetPlacement()
            return false
        }
        val engine = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull()
        if (engine == null || engine.tileMap == null) return false
        val scale = engine.zoom.takeIf { it > 0.01f } ?: demoZoomTarget
        val doubleScale = if (runCatching { engine.settingsEngine.renderDoubleScale }.getOrDefault(false)) 2f else 1f
        val screenX = viewX / doubleScale
        val screenY = viewY / doubleScale
        val worldX = screenX / scale + engine.viewpointXSnapped
        val worldY = screenY / scale + engine.viewpointYSnapped
        val configs = resolveTargetConfigs(pendingTargetIds)
        if (configs.isEmpty()) {
            android.util.Log.w("RwxDemo", "placeDemoTargetAt no config for ids=${pendingTargetIds.joinToString(",")}")
            return true
        }
        val count = configs.size
        val cols = kotlin.math.ceil(kotlin.math.sqrt(count.toDouble())).toInt().coerceAtLeast(1)
        val rows = ((count + cols - 1) / cols).coerceAtLeast(1)
        val spacing = 64f
        for ((index, targetCfg) in configs.withIndex()) {
            val col = index % cols
            val row = index / cols
            val x = worldX + (col - (cols - 1) / 2f) * spacing
            val y = worldY + (row - (rows - 1) / 2f) * spacing
            val slot = DemoTargetSlot(targetCfg, x, y)
            val target = spawnTargetUnit(engine, targetCfg, x, y, slot)
            slot.unit = target
            singleUnitDemoTargets.add(slot)
            android.util.Log.i("RwxDemo", "target placed world=($x,$y) name=${targetCfg.name} alive=${target != null}")
        }
        orderDemoAttack()
        android.util.Log.i("RwxDemo", "placeDemoTargetAt total=${singleUnitDemoTargets.size} view=($viewX,$viewY)")
        return true
    }

    /**
     * 标靶生命周期开关（宿主设置下发，默认保留原行为）。切换后立刻生效：
     * - [invulnerableEnabled] false：不施加出生无敌，并立即解除已生成标靶的无敌标记；
     * - [respawnEnabled] false：不再复活标靶，清掉待复活标记，已死亡标靶保持死亡。
     * 演示单位的无敌/复活行为不受本开关影响。
     */
    public fun setTargetLifecycleOptions(invulnerableEnabled: Boolean, respawnEnabled: Boolean) {
        targetInvulnerabilityEnabled = invulnerableEnabled
        targetRespawnEnabled = respawnEnabled
        if (!invulnerableEnabled) {
            for (slot in singleUnitDemoTargets) {
                runCatching { slot.unit?.isUnitInvulnerable = false }
                slot.invulnerableUntilMs = 0L
            }
        }
        if (!respawnEnabled) {
            for (slot in singleUnitDemoTargets) slot.deadAtMs = null
        }
        android.util.Log.i("RwxDemo", "target lifecycle options invuln=$invulnerableEnabled respawn=$respawnEnabled")
    }

    /** 演示暂停/继续：通过原版暂停语义 gameSpeed = 0f 实现，不停止渲染与触摸。 */
    public fun setDemoPaused(paused: Boolean) {
        demoPaused = paused
        val ge = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull()
        if (ge != null) ge.gameSpeed = if (paused) 0f else demoSpeed
        android.util.Log.i("RwxDemo", "demo paused=$paused speed=$demoSpeed")
    }

    public val isDemoPaused: Boolean get() = demoPaused

    public fun setDemoSpeed(speed: Float) {
        demoSpeed = speed.coerceIn(0.2f, 30.0f)
        val ge = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()
        ge.gameSpeed = if (demoPaused) 0f else demoSpeed
    }

    /** 经原版 `GameSession.setGameVisible` 控制 presenter 可见性。 */
    public fun showGame(visible: Boolean, uiOverlay: Boolean = false) {
        val s = session ?: return
        s.setGameVisible(visible, s.viewport(), uiOverlay = uiOverlay)
    }

    /** 恢复：委托原版会话 onResume。 */
    public fun resume() {
        session?.onResume()
    }

    /** 暂停：委托原版会话 onPause。 */
    public fun pause() {
        session?.onPause()
    }

    /** 画面轻点转发：通过原版 GameSession.submitPointer 注入一次短按，不经过外层手势吞事件。 */
    public fun tapDemoGame(viewX: Float, viewY: Float) {
        val s = session ?: return
        if (!viewX.isFinite() || !viewY.isFinite()) return
        android.util.Log.i("RwxDemo", "tapDemoGame x=$viewX y=$viewY")
        s.submitPointer(viewX, viewY, true, 0)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (session === s) {
                runCatching { s.submitPointer(viewX, viewY, false, 0) }
            }
        }, 70L)
    }

    /** 持久化：页面离开时保留当前原版会话，只暂停帧推进并把画面视图摘下。 */
    public fun suspendHost() {
        if (session == null) return
        hostSuspended = true
        session?.suspendHost()
        boundContainer = null
    }

    /** 持久化：页面回来时把已有原版会话重新挂到新的容器，不重载模组、不重建地图。 */
    public fun rebindHostIfNeeded(activity: ComponentActivity, container: FrameLayout): Boolean {
        val s = session ?: return false
        if (boundContainer === container) return false
        hostSuspended = false
        s.rebindHost(activity, container)
        boundContainer = container
        return true
    }

    /** 持久化开启时关闭原版自动热重载；关闭时恢复原值。 */
    public fun setHostLiveReloadDisabled(disabled: Boolean) {
        hostLiveReloadDisabled = disabled
        val settings = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance()?.settingsEngine }.getOrNull()
        if (settings != null) {
            if (disabled) {
                if (savedLiveReloading == null) savedLiveReloading = settings.liveReloading
                settings.liveReloading = false
            } else {
                savedLiveReloading?.let { settings.liveReloading = it }
                savedLiveReloading = null
            }
        } else if (!disabled) {
            savedLiveReloading = null
        }
    }

    /** 回放期间强制原版 debug 开关为开；退出回放后恢复。 */
    private fun applyReplayDebugMode() {
        val engine = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull() ?: return
        val replaying = runCatching { engine.replayEngine?.isReplaying == true }.getOrDefault(false)
        val seeking = runCatching { engine.replayEngine?.isSeeking == true }.getOrDefault(false)
        if (replaying) {
            engine.isDebugTempMode = true
            replayDebugForced = true
            if (seeking || reduceReplayDebugInfo) {
                if (replayPerfActive) {
                    runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.setReplayPerfActive(false) }
                    replayPerfActive = false
                }
            } else if (!replayPerfActive) {
                runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.setReplayPerfActive(true) }
                replayPerfActive = true
            }
        } else if (replayDebugForced) {
            engine.isDebugTempMode = false
            replayDebugForced = false
            if (replayPerfActive) {
                runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.setReplayPerfActive(false) }
                replayPerfActive = false
            }
        } else if (replayPerfActive) {
            runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.setReplayPerfActive(false) }
            replayPerfActive = false
        }
    }

    /** 回放：减少调试信息时停止性能采样与行动追踪，恢复后下一帧重新开启。 */
    public fun setReduceReplayDebugInfo(enabled: Boolean) {
        if (reduceReplayDebugInfo == enabled) return
        reduceReplayDebugInfo = enabled
        if (enabled) {
            if (replayPerfActive) {
                runCatching { com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.setReplayPerfActive(false) }
                replayPerfActive = false
            }
        } else {
            replayPerfActive = false
        }
    }

    /** 回放专用：读取当前选中单位的原版调试信息（只读，不改对局逻辑）。 */
    public fun replayUnitDebugInfo(): ReplayUnitDebugInfo? {
        val perfStart = System.nanoTime()
        try {
            val info = runCatching {
                com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.replayDebugInfo()
            }.onFailure {
                android.util.Log.e("RwxDemo", "replayUnitDebugInfo failed", it)
            }.getOrNull() ?: return null
            return ReplayUnitDebugInfo(
                title = info.title ?: "",
                typeShort = info.typeShort ?: "",
                selectedCount = info.selectedCount,
                baseFields = info.baseFields.orEmpty().map { ReplayDebugField(it.label ?: "", it.value ?: "", it.fullWidth) },
                debugFields = info.debugFields.orEmpty().map { ReplayDebugField(it.label ?: "", it.value ?: "", it.fullWidth) },
                memoryLines = info.memoryLines.orEmpty().filter { it.isNotBlank() },
                extraLines = info.extraLines.orEmpty().filter { it.isNotBlank() },
                hasLastAction = info.hasLastAction,
                lastActionName = info.lastActionName ?: "",
                lastActionHidden = info.lastActionHidden,
                lastActionCondition = info.lastActionCondition ?: "",
                lastActionSource = info.lastActionSource ?: "",
                lastActionParent = info.lastActionParent ?: "",
                recentActions = info.recentActions.orEmpty().map {
                    ReplayRecentAction(
                        name = it.name ?: "",
                        hidden = it.hidden,
                        source = it.source ?: "",
                        parentName = it.parentName ?: "",
                        condition = it.condition ?: "",
                        operations = it.operations ?: "",
                        depth = it.depth,
                    )
                },
                actionRanks = info.actionRanks.orEmpty().map {
                    ReplayActionRank(
                        name = it.name ?: "",
                        hidden = it.hidden,
                        count = it.count,
                        perSec = it.perSec,
                        selfMs = it.selfMs,
                        actionMs = it.actionMs,
                        inclusiveMs = it.inclusiveMs,
                        peakMs = it.peakMs,
                    )
                },
                operationRanks = info.operationRanks.orEmpty().map {
                    ReplayOperationRank(
                        name = it.name ?: "",
                        actionName = it.actionName ?: "",
                        hidden = it.hidden,
                        count = it.count,
                        perSec = it.perSec,
                        totalMs = it.totalMs,
                        peakMs = it.peakMs,
                    )
                },
                globalActionRanks = info.globalActionRanks.orEmpty().map {
                    ReplayActionRank(
                        name = it.name ?: "",
                        hidden = it.hidden,
                        count = it.count,
                        perSec = it.perSec,
                        selfMs = it.selfMs,
                        actionMs = it.actionMs,
                        inclusiveMs = it.inclusiveMs,
                        peakMs = it.peakMs,
                    )
                },
                globalOperationRanks = info.globalOperationRanks.orEmpty().map {
                    ReplayOperationRank(
                        name = it.name ?: "",
                        actionName = it.actionName ?: "",
                        hidden = it.hidden,
                        count = it.count,
                        perSec = it.perSec,
                        totalMs = it.totalMs,
                        peakMs = it.peakMs,
                    )
                },
                teamResources = info.teamResources.orEmpty().map { team ->
                    ReplayTeamResources(
                        key = team.key,
                        label = team.label ?: "",
                        colorArgb = team.colorArgb,
                        resources = team.resources.orEmpty().map { resource ->
                            ReplayDebugField(
                                label = resource.label ?: "",
                                value = resource.value ?: "",
                                fullWidth = resource.fullWidth,
                            )
                        },
                    )
                },
                perf = mapReplayPerf(info.perf),
            )
        } finally {
            runCatching {
                com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.recordReplayDebugPoll(System.nanoTime() - perfStart)
            }
        }
    }

    private fun mapReplayPerf(p: io.github.rwx.debug.ReplayPerfSnapshot?): ReplayPerfMetrics? {
        if (p == null) return null
        return ReplayPerfMetrics(
            fps = p.fps,
            fps30Avg = p.fps30Avg,
            frameIntervalAvgMs = p.frameIntervalAvgMs,
            frameIntervalMaxMs = p.frameIntervalMaxMs,
            jankPerSec = p.jankPerSec,
            frameTotalAvgMs = p.frameTotalAvgMs,
            frameTotalMaxMs = p.frameTotalMaxMs,
            submitAvgMs = p.submitAvgMs,
            submitMaxMs = p.submitMaxMs,
            logicAvgMs = p.logicAvgMs,
            logicMaxMs = p.logicMaxMs,
            customUnitAvgMs = p.customUnitAvgMs,
            customUnitMaxMs = p.customUnitMaxMs,
            customUnitCount = p.customUnitCount,
            autoTriggerAvgMs = p.autoTriggerAvgMs,
            autoTriggerMaxMs = p.autoTriggerMaxMs,
            conditionAvgMs = p.conditionAvgMs,
            conditionMaxMs = p.conditionMaxMs,
            conditionChecksPerSec = p.conditionChecksPerSec,
            actionAvgMs = p.actionAvgMs,
            actionMaxMs = p.actionMaxMs,
            actionExecsPerSec = p.actionExecsPerSec,
            actionOperationAvgMs = p.actionOperationAvgMs,
            actionOperationMaxMs = p.actionOperationMaxMs,
            actionOperationExecsPerSec = p.actionOperationExecsPerSec,
            collisionAvgMs = p.collisionAvgMs,
            collisionMaxMs = p.collisionMaxMs,
            pathfindingAvgMs = p.pathfindingAvgMs,
            pathfindingMaxMs = p.pathfindingMaxMs,
            aiFormationAvgMs = p.aiFormationAvgMs,
            aiFormationMaxMs = p.aiFormationMaxMs,
            eventsAvgMs = p.eventsAvgMs,
            eventsMaxMs = p.eventsMaxMs,
            otherLogicAvgMs = p.otherLogicAvgMs,
            otherLogicMaxMs = p.otherLogicMaxMs,
            hotUnitName = p.hotUnitName ?: "",
            hotUnitSharePercent = p.hotUnitSharePercent,
            hotActionName = p.hotActionName ?: "",
            hotActionSharePercent = p.hotActionSharePercent,
            debugPollAvgMs = p.debugPollAvgMs,
            debugPollMaxMs = p.debugPollMaxMs,
            debugRecordAvgMs = p.debugRecordAvgMs,
            debugRecordMaxMs = p.debugRecordMaxMs,
        )
    }

    /** 读取原版 EditorOrBuilder 当前沙盒动作列表快照（只读，不执行任何沙盒逻辑）。 */
    public fun sandboxSnapshot(): SandboxSnapshot? {
        val snap = runCatching {
            com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.snapshot()
        }.onFailure {
            android.util.Log.e("RwxDemo", "sandboxSnapshot failed", it)
        }.getOrNull() ?: return null
        return SandboxSnapshot(
            tabName = snap.tabName ?: "",
            actions = snap.actions.map { item ->
                SandboxAction(
                    index = item.index,
                    actionId = item.actionId ?: "",
                    key = item.key ?: "",
                    label = item.label ?: "",
                    targeted = item.targeted,
                    unitAction = item.unitAction,
                    enabled = item.enabled,
                    affordable = item.affordable,
                    visible = item.visible,
                    active = item.active,
                )
            }
        )
    }

    /** 执行原版 EditorOrBuilder 动作（选点动作会进入原版选点状态）。 */
    public fun performSandboxAction(index: Int, actionId: String): Boolean {
        return runCatching {
            com.corrodinggames.rts.game.units.RwxEditorSandboxBridge.perform(index, actionId)
        }.onFailure {
            android.util.Log.e("RwxDemo", "performSandboxAction failed index=$index id=$actionId", it)
        }.getOrDefault(false)
    }

    /** 局内「重载 / 快速重载」：走原版 ModManager.applyMods，在单模组分支内只处理当前模组，并返回结果提示。 */
    public fun reloadModsInPlace(quick: Boolean): String {
        val label = if (quick) "快速重载" else "重载"
        val ge = runCatching { com.corrodinggames.rts.gameFramework.GameEngine.getInstance() }.getOrNull()
            ?: return "${label}失败：游戏未启动"
        return runCatching {
            io.github.rwx.host.RwxEngineHost.bindLoadedModToEngine(ge.modManager)
            ge.modManager.applyMods(true, quick)
            for (team in com.corrodinggames.rts.game.PlayerTeam.getTeams()) {
                if (team is com.corrodinggames.rts.game.ai.AIController) {
                    runCatching { team.initializeBuildStrategies() }
                }
            }
            val report = io.github.rwx.host.RwxEngineHost.getLastReloadReport().ifBlank { "${label}完成" }
            android.util.Log.i("RwxDemo", "reloadModsInPlace quick=$quick -> $report")
            report
        }.onFailure {
            android.util.Log.e("RwxDemo", "reloadModsInPlace quick=$quick failed", it)
        }.getOrElse { "${label}失败：${it.message ?: "未知错误"}" }
    }

    /** 解绑：停掉调度器并 detach 原版会话（移除视图与生命周期观察）。 */
    public fun detach() {
        stopReplay()
        fullscreenHudHidden = false
        applyHostNativeHudVisibility()
        scheduler?.close()
        scheduler = null
        hostSuspended = false
        boundContainer = null
        session?.detach()
        session = null
        singleUnitDemoTargets.clear()
        pendingTargetPlacement = false
        pendingTargetIds = emptyList()
        demoPaused = false
        demoCameraDirty = false
        overlay = null
        bridge = null
        clock = null
        savedLiveReloading = null
    }

    public companion object {
        private const val DEMO_UNIT_INVULNERABLE_MS = 200L
        public const val DEMO_DEFAULT_TARGET_ZOOM: Float = 3.2f
        public const val DEMO_MIN_TARGET_ZOOM: Float = 1.5f
        public const val DEMO_MAX_TARGET_ZOOM: Float = 8.0f
        public const val DEMO_ZOOM_STEP: Float = 1.25f

        /**
         * 宿主边界：在完整原版引擎 `init()` 前准备 Android 平台桥与共享图形引擎。
         * 单模组校验宿主与演示会话复用同一个原版 `GameEngine` / `AndroidGraphicsEngine`。
         */
        @JvmStatic
        public fun prepareEngine(
            context: android.content.Context,
            backend: RwxRenderBackend = RwxRenderBackend.CANVAS,
        ): RwxGraphicsEngine = RwxAndroidRuntime.prepareEngineGlobals(context, backend)
    }
}







