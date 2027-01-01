package io.github.rwx.android

import android.app.Activity
import android.content.Context
import android.view.View
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwx.CanvasGameView
import io.github.rwx.RwxAndroidRuntime
import io.github.rwx.RwxFramePresenter
import io.github.rwx.RwxGraphicsEngine
import io.github.rwx.RwxRenderBackend
import io.github.rwx.host.RwxEngineHost
import java.io.File

/**
 * rwx-android 最小公开入口（宿主薄包装，不含原版游戏规则/解析表）。
 *
 * 本模块搬运的是原版 RWX 的 Android 图形/渲染/运行时实现：
 *  - 原版 Canvas/Surface 视图：[CanvasGameView]（Canvas 双缓冲）、`GameViewOpenGL`（GLSurfaceView）
 *  - 原版渲染器：`com.corrodinggames.rts.gameFramework.android.graphics.**`、`gameFramework.m.**`
 *  - 原版字体/着色器/GL 支持类：`gameFramework.gl.font.**`
 *
 * 游戏核心（解析、模拟、规则）全部来自 :rwx-engine，本模块不自写规则。
 *
 * ─────────────────────────────────────────────────────────────────────────────
 * 当前绑定方式（已编译通过；未在真机/模拟器上验证完整对局运行，见模块 README 缺口清单）
 * ─────────────────────────────────────────────────────────────────────────────
 *
 * 1. 初始化引擎单例（在 IO 线程调用，目录约定与 :rwx-engine 宿主桩一致）：
 * ```
 * RwxAndroidRuntime.bootstrap(
 *     storageParent = File(context.getExternalFilesDir(null), "mods").parentFile,
 *     vanillaAssetsRoot = null,            // 原版 assets 根目录；无则传 null
 *     assetSource = AndroidAssetSource(context)
 * )
 * ```
 *
 * 2. 创建原版呈现器与图形引擎（Canvas / OpenGL ES 可选），把视图挂到 `AndroidView`：
 * ```
 * val presenter = RwxAndroidRuntime.createPresenter(activity, RwxRenderBackend.CANVAS)
 * AndroidView(factory = { presenter.view }, modifier = Modifier.fillMaxSize())
 *
 * val graphics = RwxAndroidRuntime.createGraphicsEngine(context, RwxRenderBackend.CANVAS)
 * // 绑定到已 bootstrap 的 GameEngine（对齐 core GameSession 赋值）：
 * RwxAndroidRuntime.bindToGameEngine(gameEngine, graphics)
 * ```
 *
 * 3. 加载单模组（走原版解析器）：
 * ```
 * val result = RwxAndroidRuntime.loadSingleMod(File(modDir))
 * // result.allConfigs / activeConfigs / errors / warnings 与 :rwx-engine 宿主桩一致
 * ```
 *
 * 4. 帧对接（原版会话帧循环 `AndroidGameSession` / `AndroidFrameScheduler` 尚未搬运，
 *    以下 API 以原版源码为准，**未在真机/模拟器验证**）：
 *    - 模拟推进：`GameLogic.update(float deltaSpeed)` / `runGameLoopFrame(...)`
 *    - 世界绘制：`GameLogic.drawThreadSafe(float)` / `drawGame(float)`
 *    - 图形帧：`graphics.beginFrame(graphicsInterface, width, height)` …绘制命令… `graphics.endFrame()`
 *    - 呈现器取帧：`presenter.acquireFrame()` → 绘制 → `submit()` / `cancel()`
 *    接入方需在自己的帧循环里按上述顺序驱动；本模块未自写循环或规则。
 */
object RwxAndroidRuntime {

    /** 引擎是否已完成单次启动（透传 :rwx-engine 宿主桩）。 */
    val isReady: Boolean
        get() = RwxEngineHost.isReady()

    /**
     * 启动原版 RWX 静态游戏上下文一次。参数语义与 `RwxEngineHost.bootstrap` 一致：
     * @param storageParent 包含所选模组文件夹的父目录
     * @param vanillaAssetsRoot 原版 `units/` 等 assets 所在文件系统根，可空
     * @param assetSource Android assets 适配源，可空
     */
    @JvmStatic
    fun bootstrap(
        storageParent: File,
        vanillaAssetsRoot: File?,
        assetSource: AndroidAssetSource?,
    ) {
        RwxEngineHost.bootstrap(storageParent, vanillaAssetsRoot, assetSource)
    }

    /** 经原版加载器加载单个模组文件夹，结果结构同 `RwxEngineHost.LoadResult`。 */
    @JvmStatic
    fun loadSingleMod(modDir: File) = RwxEngineHost.loadSingleMod(modDir)

    /**
     * 创建原版 Canvas 双缓冲视图。返回的 [View] 可直接嵌入 `AndroidView` 或 `FrameLayout`。
     * 调用方负责生命周期：暂停/恢复时通过 [CanvasGameView.paused] 控制。
     */
    @JvmStatic
    fun newCanvasGameView(context: Context): View = CanvasGameView(context)

    /**
     * 创建原版帧呈现器（Canvas 或 OpenGL ES 后端）。返回的 [RwxFramePresenter.view]
     * 可嵌入 `AndroidView` / `FrameLayout`；帧回调见 [RwxFramePresenter.acquireFrame]。
     */
    @JvmStatic
    fun createPresenter(activity: Activity, backend: RwxRenderBackend): RwxFramePresenter =
        RwxAndroidRuntime.createPresenter(activity, backend)

    /** 创建原版 Android 图形引擎（Canvas/OpenGL ES 后端可选）。 */
    @JvmStatic
    fun createGraphicsEngine(context: Context, backend: RwxRenderBackend): RwxGraphicsEngine =
        RwxAndroidRuntime.createGraphicsEngine(context, backend)

    /** 把图形引擎绑定到已有 `GameEngine`（对齐 core `GameSession` 赋值）。 */
    @JvmStatic
    fun bindToGameEngine(gameEngine: GameEngine, graphics: RwxGraphicsEngine) =
        RwxAndroidRuntime.bindToGameEngine(gameEngine, graphics)
}
