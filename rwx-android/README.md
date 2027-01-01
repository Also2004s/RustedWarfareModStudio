# rwx-android

原版 RWX Android 图形/渲染/运行时实现搬运库。游戏核心（解析、模拟、规则）全部来自 `:rwx-engine`，本模块不自写任何游戏规则或解析表。

## 一、模块定位

- 依赖 `project(":rwx-engine")`（纯 JVM 游戏核心 + 宿主边界桩）。
- 搬运范围：原版 RWX `android` 模块中运行渲染/游戏循环所必需的 Java/Kotlin 实现，优先原样复制。
- 不包含原版独立的 `RwxApplication` / `MainActivity` 全功能界面。

## 二、构建接线（需主线在根工程补两行）

`settings.gradle.kts`：

```kotlin
include(":rwx-android")
```

`build.gradle.kts`（root，plugins 块内）：

```kotlin
id("com.android.library") version "8.11.1" apply false
```

编译命令（JDK 17）：

```powershell
$env:JAVA_HOME="D:\ALSO2004\android-tool\RustedWarfareModStudio\tools\jdk\jdk-17.0.19+10"
.\gradlew.bat :rwx-android:compileDebugKotlin
.\gradlew.bat :rwx-android:compileDebugJavaWithJavac
```

## 三、已搬运的原版类（原样复制）

### 3.1 Java —— 渲染器 / 视图框架 / 字体 / GL 支持

- `com.corrodinggames.rts.appFramework.**`
  - `GameViewOpenGL`（GLSurfaceView 封装，含内部 `RequestRenderThread` / `RetainedContextFactory`）
  - `GLSurfaceViewShared`（EGL/GLThread 全套内部类）
  - `MultiTouchController` 内部类、`CurrTouchPoint`、`InputContext`、`MotionEventCompat`、`AndroidSAF`、`InGameActivity`（空桩）
- `com.corrodinggames.rts.gameFramework.android.graphics.**`
  - Canvas / 延迟渲染 / 批渲染 / 位图 / 着色器 / 纹理 / 顶点缓冲 / OpenGL 后端全套
  - `opengl.**`（AtlasRegion、DrawBatch、DrawCommand、CanvasDrawOperation、GraphicsOperation、ShapeType）
- `com.corrodinggames.rts.gameFramework.gl.font.**`（FontPage/FontRenderer/GlyphInfo/TextMesh/TextRenderer/ShaderUtils + shaders/FontShader/ShaderProgramBase）
- `com.corrodinggames.rts.gameFramework.m.**`（Canvas/GL 绘制命令、UnitTexture、TeamColorTexture、GraphicsUtils、ObjectPool、UniquePaint 等）
- `com.corrodinggames.rts.gameFramework.e.FileSystem`、`gameFramework.LogicNumberFuntion`、`game.teamColorsHueType`
- `io.github.rwx.audio.**`（`AndroidMediaMusic` / `AndroidMediaMusicFactory` / `AndroidMediaMusicTrack` / 两个 MediaPlayer 监听器）

### 3.2 Kotlin —— 原版渲染桥接 / 会话 / 帧调度 / 平台桥

- `io.github.rwx.app.FrameScheduler`、`app.FrameClock`、`app.SystemNanoFrameClock`（从 RWX `ui/commonMain` 原样复制）
- `io.github.rwx.AndroidFrameScheduler`（Choreographer 驱动的原版帧调度器，对齐 `Lifecycle`）
- `io.github.rwx.AndroidGameSession`（`core GameSession` 的 Android 子类：`attach/detach`、`updateFrame`、`loadPendingMap`、`prepareMenuBackgroundAsync`、`setGameVisible`、内部 `AndroidCoreGameView`）
- `io.github.rwx.AndroidPlatformBridge`（原版平台桥：Context、Storage、Preference、Metadata、Logger、CrashReporter、Audio、ModClassLoader、主服 HttpClient）
- `io.github.rwx.AndroidPlatformStorage`（原版 `PlatformStorage` 实现，AssetManager/SAF 回退读取）
- `io.github.rwx.AndroidPreferenceStorage`（`PreferenceStorage` 的 SharedPreferences 实现）
- `io.github.rwx.AndroidSafAccess`（`SafPlatformAccess` 的 SAF 实现）
- `io.github.rwx.AndroidFramePresenter`（Canvas / OpenGL ES 帧呈现器，内含 `AndroidRenderBackend`、`AndroidPresentedFrame`、`AndroidFramePresenter`）
- `io.github.rwx.AndroidGraphicsEngine`（核心 `GraphicsEngine` 到被搬运 Android 渲染器的原版桥接层，内含 `TextureBinding` / `AndroidShaderBinding` / `AndroidBackedTexture` / `AndroidTargetSurface` 等原版定义）
- `io.github.rwx.CanvasGameView`（Canvas 双缓冲 SurfaceView）
- `io.github.rwx.AndroidGameFontMetrics`（`GameFontMetricsProvider` 的 Android 实现）

> `io.github.rwx.render.RenderBackend` 已由 `:rwx-engine` 提供，本模块不再重复复制。

## 四、本模块新增的非原版代码（宿主边界适配，无游戏规则）

| 文件 | 说明 |
|---|---|
| `io.github.rwx.RwxSessionController` | 公开宿主控制器：`attach` 注册 Android 平台桥/会话到 Koin（先 `HeadlessDefaults.install()` 再覆盖），挂原生视图并启动原版 `AndroidFrameScheduler`；`requestMap/showGame/resume/pause/detach` 委托原版会话。无游戏规则 |
| `io.github.rwx.android.RwxAndroidRuntime` | 公开入口：透传 `RwxEngineHost.bootstrap/loadSingleMod`，并创建/持有原版 `AndroidGraphicsEngine` + `AndroidFramePresenter`，提供 `bindToGameEngine` 绑定 |
| `io.github.rwx.android.AndroidAssetSource` | 实现引擎桩 `LegacyAssetBridge.AssetSource`，把 `AssetManager` 接到引擎资产回调 |
| `io.github.rwx.AndroidRuntimeBindings` | 公开包装：`RwxRenderBackend` / `RwxFramePresenter` / `RwxPresentedFrame` / `RwxGraphicsEngine` / `RwxAndroidRuntime`，把内部 `internal` 原版类型以公开类型暴露给接入侧 |

### 4.1 原版方法体被最小调整的两处（宿主边界，非规则）

- `AndroidPlatformBridge.AndroidLogger`：原版经 timber 转发；本工程未引入 timber，改为直接 `android.util.Log`，接口签名与 `AppLogger` 一致。
- `AndroidPlatformBridge` 主服 HttpClient：编译 SDK 36 已移除 `android.net.http.AndroidHttpClient`，`createMasterServerHttpClient` 改用 Apache `DefaultHttpClient`，`closeMasterServerHttpClient` 按 `Closeable` 关闭；单模组演示不经过主服联网。

## 五、未搬运的原版 Kotlin 文件及原因（已知缺口）

这些类依赖 `:rwx-engine` 尚未引入的核心平台/会话层抽象（完整核心在 RWX `core`/`ui` 模块，超出本模块边界）。未在本模块内补造这些抽象，避免自写规则。

| 原版文件 | 阻塞依赖（引擎桩中缺失 / 本工程未接入） |
|---|---|
| `AndroidTransferTransport.kt` | `org.webrtc.*`、`io.github.rwx.p2p.WebRtcTransferConnection/WebRtcTransferPipe` |
| `AndroidWebRtcTunnelProxy.kt` | `org.webrtc.*`、`io.github.rwx.p2p.FeatureIds/FeatureMessage/FeatureMessageFramer/P2PJson/WebRtcTunnelProxy` |
| `FileLoggingTree.kt` | timber 日志树；仅 `RwxApplication` 使用，本工程不搬运 |
| `MainActivity.kt` | 完整 Compose UI、`installApp/AppSession/AppHost`、`AndroidComposeOverlay`、`P2PRoomService`、koin-android |
| `RwxApplication.kt` | koin、di、`ui.di.uiModule`、`mod.UiRegistry`、timber |
| `di/AndroidModules.kt` | koin DSL module、p2p、ui 设置仓库；本工程用 `RwxSessionController` 手工注册，未搬该模块 |

## 六、与 :rwx-engine 的边界与冲突处理

- 复用引擎桩，未在本模块重复定义同名类：`com.corrodinggames.rts.R`、`LegacyAssetBridge`、`PlatformBridge`、`PlatformStorage`、`PlatformAudio`、`PreferenceStorage`、`SafPlatformBridge`、`CoreGameView`、`GlobalLogger`、`AppMetadataBridge`、`render.RenderBackend`。
- 同名类（`GraphicsEngine`、`AtlasRegion`、`TextRenderer`、`ObjectPool`、`TeamColorTexture`）分属不同包，无 FQN 冲突。
- 本轮未改动 `:rwx-engine` 运行期源码（Koin 桩 / `HeadlessDefaults` / `RwxEngineHost` 均保持原样）。
- 已删除上一轮留在本模块的 `LoggerAdapter.kt`：引擎顶层 `val logger` 已恢复，同名 object 会重复声明，直接改用引擎桩。

## 七、已知未验证项（请勿视为已跑通对局）

- 编译验证：`:rwx-engine:compileKotlin/compileJava`、`:rwx-android:compileDebugKotlin/compileDebugJavaWithJavac`、`:app:compileDebugKotlin`、`:app:assembleDebug` 全部通过；**未在真机/模拟器验证完整对局运行**。
- 会话/帧循环已按原版 `AndroidGameSession` + `AndroidFrameScheduler` 接线（Choreographer tick → `session.updateFrame(viewport, delta, true)` → 原版 `gameLoop`/`beginFrame/endFrame`），但端到端视图绘制、地图加载、单位表现尚未在真实设备跑通。
- 地图资源：设备目录 `.tmx` 同目录的 `.tsx` tileset / 位图是否齐全，本机无 adb 未能核实；若缺失，原版地图链路会在加载阶段报错，需补全同名 tileset/贴图。
- `AndroidPlatformStorage` 的 rootDir/unitsDir/mapsDir 等位置沿用原版 `getExternalFilesDir` 默认值，尚未按本工程公开目录 `/sdcard/rustedWarfare` 覆盖；当前单模组路径以绝对路径交给 `requestMap`，基底资产仍走 `LegacyAssetBridge` 的 APK assets `engine/vanilla/`。
- 内置贴图/音效经 `R.drawable` 名字映射到 assets/drawable 的资源装载链路，需在接入侧按引擎 `LegacyAssetBridge` 约定提供资产根目录。
