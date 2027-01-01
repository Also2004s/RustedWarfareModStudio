package io.github.rwx

import android.app.Activity
import android.content.Context
import android.view.View
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.android.graphics.GraphicsInterface
import com.corrodinggames.rts.gameFramework.graphics.GraphicsEngine
import io.github.rwx.geometry.Point
import io.github.rwx.host.HeadlessDefaults
import org.koin.mp.KoinPlatform

/**
 * 原版后端选择（对应内部 [AndroidRenderBackend]）。
 */
public enum class RwxRenderBackend {
    CANVAS,
    OPENGL_ES,
}

/**
 * 原版 `AndroidFramePresenter` 的公开包装。内部类型保留 `internal`，
 * 接入侧只通过本包装持有视图与帧回调。
 */
public class RwxFramePresenter internal constructor(
    private val delegate: AndroidFramePresenter,
) {
    /** 可直接挂到 Compose `AndroidView` 或 `FrameLayout` 的原版视图。 */
    public val view: View get() = delegate.view

    public fun isReady(): Boolean = delegate.isReady()

    /** 取一帧；返回 null 表示当前不可绘制。包装见 [RwxPresentedFrame]。 */
    public fun acquireFrame(): RwxPresentedFrame? =
        delegate.acquireFrame()?.let { RwxPresentedFrame(it) }

    public fun pause() = delegate.pause()
    public fun resume() = delegate.resume()
    public fun setVisible(visible: Boolean) = delegate.setVisible(visible)
}

/**
 * 原版 `AndroidPresentedFrame` 的公开包装：提交/取消一帧。
 */
public class RwxPresentedFrame internal constructor(
    private val delegate: AndroidPresentedFrame,
) {
    /** 帧对应的原版图形上下文（由 `AndroidFramePresenter` 提供）。 */
    public val graphics: GraphicsInterface get() = delegate.graphics

    public fun submit() = delegate.submit()
    public fun cancel() = delegate.cancel()
}

/**
 * 原版 `AndroidGraphicsEngine` 的公开包装。
 *
 * 实现 [GraphicsEngine] 接口委托给内部原版实例；`beginFrame`/`endFrame` 是原版
 * Android 渲染桥接层上的具体方法，不在核心接口里，故在此直接暴露。
 */
public class RwxGraphicsEngine internal constructor(
    internal val delegate: AndroidGraphicsEngine,
) : GraphicsEngine by delegate {

    /** 开始一帧（原版 `AndroidGraphicsEngine.beginFrame`）。 */
    public fun beginFrame(graphics: GraphicsInterface, width: Int, height: Int) {
        delegate.beginFrame(graphics, width, height)
    }

    /** 结束一帧（原版 `AndroidGraphicsEngine.endFrame`）。 */
    public fun endFrame() {
        delegate.endFrame()
    }

    /** 切换后端重建引擎（原版 `recreateForRenderBackend`）。 */
    public fun recreate(backend: RwxRenderBackend): RwxGraphicsEngine =
        RwxGraphicsEngine(delegate.recreateForRenderBackend(backend.toInternal()))
}

/**
 * 原版 Android 运行时公开工厂。创建/持有原版渲染引擎与帧呈现器。
 *
 * 与 `GameEngine` 的对接方式（沿用 core `GameSession` 的绑定语义，见 RWX core
 * `session/GameSession.kt`）：创建后把图形引擎赋给静态 `GameEngine.graphicsEngine`
 * 与实例 `renderGraphicsEngine`；每帧的模拟推进与世界绘制由接入方按原版
 * `GameLogic.update(float)` / `GameLogic.drawThreadSafe(float)` / `runGameLoopFrame(...)`
 * 驱动，原版会话帧循环（`AndroidGameSession` / `AndroidFrameScheduler`）尚未搬运，
 * 此处未自行实现规则或循环。
 */
public object RwxAndroidRuntime {

    /** 创建原版帧呈现器（Canvas 或 OpenGL ES 后端）。 */
    public fun createPresenter(activity: Activity, backend: RwxRenderBackend): RwxFramePresenter =
        RwxFramePresenter(backend.toInternal().createPresenter(activity))

    /** 创建原版 Android 图形引擎（默认内部 Canvas 图形上下文）。 */
    public fun createGraphicsEngine(context: Context, backend: RwxRenderBackend): RwxGraphicsEngine =
        RwxGraphicsEngine(AndroidGraphicsEngine(context, backend.toInternal()))

    /**
     * 把图形引擎绑定到已有 `GameEngine`（对齐 core `GameSession` 的赋值）。
     * 注意：调用前需确保 `GameEngine` 实例已由引擎宿主桩 bootstrap 完成。
     */
    public fun bindToGameEngine(gameEngine: GameEngine, graphics: RwxGraphicsEngine) {
        GameEngine.graphicsEngine = graphics.delegate
        gameEngine.renderGraphicsEngine = graphics.delegate
    }

    /**
     * 宿主边界：在完整原版 `GameLogic.init()` 之前注册 Android 平台桥并准备原版
     * `AndroidGraphicsEngine` / 初始屏幕尺寸。单模组校验与演示会话共用这一个图形引擎，
     * 保证原版 init 创建的纹理/字体/UI 与后续帧绘制绑定同一实例。
     */
    public fun prepareEngineGlobals(
        context: Context,
        backend: RwxRenderBackend = RwxRenderBackend.CANVAS,
    ): RwxGraphicsEngine {
        ensurePlatformRegistered(context)
        val graphics = sharedAndroidGraphicsEngine(context, backend.toInternal())
        GameEngine.graphicsEngine = graphics
        val metrics = context.applicationContext.resources.displayMetrics
        GameEngine.screenSize = Point(
            metrics.widthPixels.coerceAtLeast(1),
            metrics.heightPixels.coerceAtLeast(1),
        )
        GameEngine.externalGameLoopDriver = true
        return RwxGraphicsEngine(graphics)
    }

    /** 宿主边界：安装 Android 平台桥并覆盖无头默认值，已安装时复用同一实例。 */
    public fun ensurePlatformRegistered(context: Context): AndroidPlatformBridge {
        HeadlessDefaults.install()
        // 先把引擎运行时写盘根指向原版根 <外部存储>/rustedWarfare（须在引擎任何写盘/初始化之前）。
        val configured = AndroidPlatformStorage.configureEngineDataRoot()
        if (!configured) {
            android.util.Log.w("RwxRuntime", "rustedWarfare 根目录不可写，引擎运行时数据仍走默认目录")
        }
        val koin = KoinPlatform.getKoin()
        val existing = runCatching { koin.get(PlatformBridge::class.java) }.getOrNull()
        if (existing is AndroidPlatformBridge) {
            sharedPlatformBridge = existing
            return existing
        }
        val bridge = AndroidPlatformBridge(context.applicationContext)
        koin.register(PlatformBridge::class.java, bridge)
        koin.register(PlatformStorage::class.java, bridge.storage)
        koin.register(PreferenceStorage::class.java, bridge.preferenceStorage)
        koin.register(AppMetadata::class.java, bridge.appMetadata)
        koin.register(AppLogger::class.java, bridge.logger)
        koin.register(CrashReporter::class.java, bridge.crashReporter)
        sharedPlatformBridge = bridge
        return bridge
    }
}

private var sharedPlatformBridge: AndroidPlatformBridge? = null
private var sharedGraphicsEngine: AndroidGraphicsEngine? = null

internal fun sharedAndroidGraphicsEngine(
    context: Context,
    backend: AndroidRenderBackend,
): AndroidGraphicsEngine {
    sharedGraphicsEngine?.let { return it }
    return AndroidGraphicsEngine(context.applicationContext, backend).also { sharedGraphicsEngine = it }
}

internal fun replaceSharedAndroidGraphicsEngine(engine: AndroidGraphicsEngine) {
    sharedGraphicsEngine = engine
}

private fun RwxRenderBackend.toInternal(): AndroidRenderBackend =
    when (this) {
        RwxRenderBackend.CANVAS -> AndroidRenderBackend.CANVAS
        RwxRenderBackend.OPENGL_ES -> AndroidRenderBackend.OPENGL_ES
    }
