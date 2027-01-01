package io.github.rwx

import io.github.rwx.mod.api.Ui
import io.github.rwx.mod.api.UiAdapter
import io.github.rwx.mod.impl.ApiImpl
import io.github.rwx.mod.registry.ModFrontend
import io.github.rwx.mod.registry.ModMenuItem

/**
 * 宿主层渲染控制：只做原版 HUD 局部控件的可见性开关，不修改任何原版游戏逻辑。
 *
 * 整块 HUD 始终可见（[isNativeHudVisible] 恒为 true）；仅在单单位演示时由宿主关掉
 * 设置（暂停菜单）按钮、缩放按钮与 Editor Active 字样这三类局部控件，
 * 资源、小地图、命令面板等其余原版 HUD 与触摸保持不变。
 */
internal class DemoHudFrontend : ModFrontend {
    @Volatile
    var nativeHudVisible: Boolean = true

    @Volatile
    var nativeSettingsButtonVisible: Boolean = true

    @Volatile
    var nativeZoomButtonVisible: Boolean = true

    @Volatile
    var editorActiveLabelVisible: Boolean = true

    override fun createUi(owner: ApiImpl): Ui = UiAdapter()
    override fun getInGameMenuItems(): List<ModMenuItem> = emptyList()
    override fun handleInGameMenuSelection(menuId: Int): Boolean = false
    override fun isNativeHudVisible(): Boolean = nativeHudVisible
    override fun isNativeSettingsButtonVisible(): Boolean = nativeSettingsButtonVisible
    override fun isNativeZoomButtonVisible(): Boolean = nativeZoomButtonVisible
    override fun isEditorActiveLabelVisible(): Boolean = editorActiveLabelVisible
    override fun hasSettingsPanel(modId: String): Boolean = false
    override fun clear() {}
    override fun unregister(owner: ApiImpl) {}
}
