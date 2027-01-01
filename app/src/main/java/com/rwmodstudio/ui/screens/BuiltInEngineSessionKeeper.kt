package com.rwmodstudio.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rwmodstudio.feature.engine.RwxModLoadResult
import io.github.rwx.RwxBattleRoomOptions
import io.github.rwx.RwxSessionController

/**
 * 内置引擎「持久化」与「画面小窗」的进程内会话保管器。
 * 离开页面时只摘下视图并暂停推进，不销毁原版会话；小窗模式会在应用页面顶层继续显示游戏画面。
 */
internal data class EnginePersistenceSnapshot(
    val persistenceEnabled: Boolean,
    val demoStarted: Boolean,
    val hasSuspendedSession: Boolean,
    val replayStarted: Boolean,
    val result: RwxModLoadResult?,
    val fullDemo: Boolean,
    val demoUnitName: String?,
    val waterDemo: Boolean,
    val demoSpeed: Float,
    val demoPaused: Boolean,
    val demoStatus: String?,
    val selectedBattleMapKey: String,
    val battleRoomOptions: RwxBattleRoomOptions,
    val windowedDemo: Boolean,
    val preWindowPanelSnap: Int,
)

internal object BuiltInEngineSessionKeeper {
    var controller: RwxSessionController? = null
    var filePath: String = ""
    var projectRoot: String = ""
    var result by mutableStateOf<RwxModLoadResult?>(null)
    var demoStarted: Boolean = false
    var fullDemo: Boolean = false
    var demoUnitName: String? = null
    var waterDemo: Boolean = false
    var demoSpeed: Float = 1f
    var demoPaused by mutableStateOf(false)
    var demoStatus: String? = null
    var selectedBattleMapKey: String = ""
    var battleRoomOptions: RwxBattleRoomOptions = RwxBattleRoomOptions()
    var preWindowPanelSnap: Int = 0

    /** 应用级游戏画面小窗：离开内置引擎页后仍悬浮在其它页面之上。 */
    var floatingWindow by mutableStateOf(false)
    /** 小窗停靠在屏幕顶部，与下方程序界面上下分屏，不再悬浮遮挡。 */
    var floatingDocked by mutableStateOf(false)
    /** 小窗位置与宽度（dp）；NaN 表示尚未手动定位，首次显示默认贴右上角。 */
    var floatingXDp by mutableStateOf(Float.NaN)
    var floatingYDp by mutableStateOf(Float.NaN)
    var floatingWidthDp by mutableStateOf(0f)
    /** 分屏高度（dp）；0 表示使用当前默认高度，只能向下拉高到半屏。 */
    var floatingDockedHeightDp by mutableStateOf(0f)
    /** 小窗/分屏里已经回读过的原版重载版本号，避免同一轮重载重复刷新。 */
    var lastReloadRevisionSynced: Long = -1L

    /** 原版文本输入框请求（如沙盒菜单 Search units），在全屏和分屏下都统一由顶层宿主显示。 */
    var pendingPasswordDialog by mutableStateOf<RwxSessionController.PasswordDialogRequest?>(null)

    fun matches(path: String, root: String): Boolean =
        controller != null && result != null && projectRoot == root

    fun save(
        controller: RwxSessionController,
        filePath: String,
        projectRoot: String,
        result: RwxModLoadResult?,
        demoStarted: Boolean,
        fullDemo: Boolean,
        demoUnitName: String? = null,
        waterDemo: Boolean,
        demoSpeed: Float,
        demoPaused: Boolean,
        demoStatus: String?,
        selectedBattleMapKey: String,
        battleRoomOptions: RwxBattleRoomOptions,
        preWindowPanelSnap: Int = 0,
    ) {
        this.controller = controller
        this.filePath = filePath
        this.projectRoot = projectRoot
        this.result = result
        this.demoStarted = demoStarted
        this.fullDemo = fullDemo
        this.demoUnitName = demoUnitName
        this.waterDemo = waterDemo
        this.demoSpeed = demoSpeed
        this.demoPaused = demoPaused
        this.demoStatus = demoStatus
        this.selectedBattleMapKey = selectedBattleMapKey
        this.battleRoomOptions = battleRoomOptions
        this.preWindowPanelSnap = preWindowPanelSnap
    }

    fun clear() {
        controller = null
        filePath = ""
        projectRoot = ""
        result = null
        demoStarted = false
        fullDemo = false
        demoUnitName = null
        waterDemo = false
        demoSpeed = 1f
        demoPaused = false
        demoStatus = null
        selectedBattleMapKey = ""
        battleRoomOptions = RwxBattleRoomOptions()
        preWindowPanelSnap = 0
        floatingWindow = false
        floatingDocked = false
        floatingXDp = Float.NaN
        floatingYDp = Float.NaN
        floatingWidthDp = 0f
        floatingDockedHeightDp = 0f
        lastReloadRevisionSynced = -1L
        pendingPasswordDialog = null
    }
}
