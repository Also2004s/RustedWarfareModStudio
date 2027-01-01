package com.rwmodstudio.ui.screens.engine

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.corrodinggames.rts.gameFramework.SettingsEngine
import com.rwmodstudio.core.ThemeState
import com.rwmodstudio.ui.components.AppDialog
import com.rwmodstudio.ui.components.DialogActionButton
import com.rwmodstudio.ui.theme.RustedBackground
import com.rwmodstudio.ui.theme.RustedOnBackground
import com.rwmodstudio.ui.theme.RustedPrimary
import com.rwmodstudio.ui.theme.RustedSurface
import io.github.rwx.i18n.I18n

/**
 * 原版引擎设置页（原版 RWX `ui` 模块未随引擎核心迁移进本仓库，
 * 这里按原版 `SettingsEngine` 字段 + 原版 `I18n.settings.*` 文案恢复页面）。
 *
 * 所有读写都直接落到原版 `SettingsEngine`，关闭时调用原版 `save()` 持久化；
 * 不引入任何宿主自有设置项，也不跳转工坊设置页。
 */
@Composable
fun EngineSettingsDialog(onDismiss: () -> Unit) {
    val settings = remember { SettingsEngine.getInstance() }
    var page by remember { mutableIntStateOf(0) }
    var rev by remember { mutableIntStateOf(0) }

    fun commit(save: Boolean = true) {
        if (save) runCatching { settings.save() }
        rev++
    }

    val close = {
        runCatching { settings.save() }
        onDismiss()
    }

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = RustedBackground) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = close) {
                        Icon(Icons.Default.ArrowBack, contentDescription = I18n.common.back(), tint = RustedOnBackground)
                    }
                    Text(
                        text = I18n.mainmenu.settings(),
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                        fontSize = 18.sp,
                        color = RustedOnBackground,
                        maxLines = 1,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val pages = listOf(
                        I18n.settings.pages.audio(),
                        I18n.settings.pages.display(),
                        I18n.settings.pages.gameplay(),
                    )
                    pages.forEachIndexed { index, label ->
                        val selected = page == index
                        Surface(
                            modifier = Modifier.weight(1f).clickable { page = index },
                            color = if (selected) RustedPrimary.copy(alpha = 0.18f) else engineSettingCardColor(),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) RustedPrimary.copy(alpha = 0.55f)
                                else RustedOnBackground.copy(alpha = 0.10f),
                            ),
                        ) {
                            Text(
                                text = label,
                                modifier = Modifier.padding(vertical = 8.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) RustedPrimary else RustedOnBackground.copy(alpha = 0.82f),
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    key(rev) {
                        when (page) {
                            0 -> AudioSettings(settings, ::commit)
                            1 -> DisplaySettings(settings, ::commit)
                            else -> GameplaySettings(settings, ::commit)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioSettings(settings: SettingsEngine, commit: (Boolean) -> Unit) {
    EngineSettingSwitch(
        label = I18n.settings.audio.enableSounds(),
        checked = settings.enableSounds,
    ) { value ->
        settings.enableSounds = value
        commit(true)
    }
    EngineSettingSlider(
        label = I18n.settings.audio.masterVolume(),
        value = settings.masterVolume,
        valueText = percent(settings.masterVolume),
        range = 0f..1f,
        onValueChange = { settings.masterVolume = it; commit(false) },
        onFinished = { commit(true) },
    )
    EngineSettingSlider(
        label = I18n.settings.audio.gameVolume(),
        value = settings.gameVolume,
        valueText = percent(settings.gameVolume),
        range = 0f..1f,
        onValueChange = { settings.gameVolume = it; commit(false) },
        onFinished = { commit(true) },
    )
    EngineSettingSlider(
        label = I18n.settings.audio.interfaceVolume(),
        value = settings.interfaceVolume,
        valueText = percent(settings.interfaceVolume),
        range = 0f..1f,
        onValueChange = { settings.interfaceVolume = it; commit(false) },
        onFinished = { commit(true) },
    )
    EngineSettingSlider(
        label = I18n.settings.audio.musicVolume(),
        value = settings.musicVolume,
        valueText = percent(settings.musicVolume),
        range = 0f..1f,
        onValueChange = { settings.musicVolume = it; commit(false) },
        onFinished = { commit(true) },
    )
}

@Composable
private fun DisplaySettings(settings: SettingsEngine, commit: (Boolean) -> Unit) {
    EngineSettingSwitch(
        label = I18n.settings.display.batterySaving(),
        checked = settings.batterySaving,
    ) { value -> settings.batterySaving = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.highRefreshRate(),
        checked = settings.highRefreshRate,
    ) { value -> settings.highRefreshRate = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.fullscreen(),
        checked = settings.immersiveFullScreen,
    ) { value -> settings.immersiveFullScreen = value; commit(true) }
    EngineSettingSlider(
        label = I18n.settings.display.uiRenderScale(),
        value = settings.uiRenderScale,
        valueText = String.format(java.util.Locale.US, "%.2fx", settings.uiRenderScale),
        range = 0.5f..2f,
        onValueChange = { settings.uiRenderScale = it; commit(false) },
        onFinished = { commit(true) },
    )
    EngineSettingSwitch(
        label = I18n.settings.display.vsync(),
        checked = settings.renderVsync,
    ) { value -> settings.renderVsync = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showUnitHp(),
        checked = settings.showHp,
    ) { value -> settings.showHp = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showWaypoints(),
        checked = settings.showUnitWaypoints,
    ) { value -> settings.showUnitWaypoints = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showZoomButton(),
        checked = settings.showZoomButton,
    ) { value -> settings.showZoomButton = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showFps(),
        checked = settings.showFps,
    ) { value -> settings.showFps = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.renderClouds(),
        checked = settings.renderClouds,
    ) { value -> settings.renderClouds = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.renderDoubleScale(),
        checked = settings.renderDoubleScale,
    ) { value -> settings.renderDoubleScale = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.softFogFading(),
        checked = settings.softFogFading,
    ) { value -> settings.softFogFading = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.shaderEffects(),
        checked = settings.shaderEffects,
    ) { value -> settings.shaderEffects = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showHpChanges(),
        checked = settings.showHpChanges,
    ) { value -> settings.showHpChanges = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showUnitIcons(),
        checked = settings.showUnitIcons,
    ) { value -> settings.showUnitIcons = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.useMinimapAllyColors(),
        checked = settings.useMinimapAllyColors,
    ) { value -> settings.useMinimapAllyColors = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showWarLogOnScreen(),
        checked = settings.showWarLogOnScreen,
    ) { value -> settings.showWarLogOnScreen = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.showBackgroundBattleDemo(),
        checked = settings.renderBackground,
    ) { value -> settings.renderBackground = value; commit(true) }
    EngineSettingSlider(
        label = I18n.settings.display.scrollSpeed(),
        value = settings.scrollSpeed,
        valueText = String.format(java.util.Locale.US, "%.2fx", settings.scrollSpeed),
        range = 0.2f..3f,
        onValueChange = { settings.scrollSpeed = it; commit(false) },
        onFinished = { commit(true) },
    )
    EngineSettingSlider(
        label = I18n.settings.display.edgeScrollSpeed(),
        value = settings.edgeScrollSpeed,
        valueText = String.format(java.util.Locale.US, "%.2fx", settings.edgeScrollSpeed),
        range = 0.2f..3f,
        onValueChange = { settings.edgeScrollSpeed = it; commit(false) },
        onFinished = { commit(true) },
    )
    EngineSettingSwitch(
        label = I18n.settings.display.experimentalAndroidOpenGlRenderer(),
        checked = settings.newRender,
    ) { value -> settings.newRender = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.display.teamShaders(),
        checked = settings.teamShaders,
    ) { value -> settings.teamShaders = value; commit(true) }

    EngineSettingSwitch(
        label = I18n.settings.`interface`.mouseCapture(),
        checked = settings.enableMouseCapture,
    ) { value -> settings.enableMouseCapture = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.mouseSupport(),
        checked = settings.mouseSupport,
    ) { value -> settings.mouseSupport = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.keyboardSupport(),
        checked = settings.keyboardSupport,
    ) { value -> settings.keyboardSupport = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.gestureZoom(),
        checked = settings.gestureZoom,
    ) { value -> settings.gestureZoom = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.useCircleSelect(),
        checked = settings.useCircleSelect,
    ) { value -> settings.useCircleSelect = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.showUnitGroups(),
        checked = settings.showUnitGroups,
    ) { value -> settings.showUnitGroups = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.unlockedScreenRotation(),
        checked = settings.unlockedScreenRotation,
    ) { value -> settings.unlockedScreenRotation = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.classicInterface(),
        checked = settings.classicInterface,
    ) { value -> settings.classicInterface = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.forceEnglish(),
        checked = settings.forceEnglish,
    ) { value -> settings.forceEnglish = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.`interface`.sendReports(),
        checked = settings.sendReports,
    ) { value -> settings.sendReports = value; commit(true) }
}

@Composable
private fun GameplaySettings(settings: SettingsEngine, commit: (Boolean) -> Unit) {
    EngineSettingSwitch(
        label = I18n.settings.gameplay.quickRally(),
        checked = settings.quickRally,
    ) { value -> settings.quickRally = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.doubleClickToAttackMove(),
        checked = settings.doubleClickToAttackMove,
    ) { value -> settings.doubleClickToAttackMove = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.showMapPingsOnBattlefield(),
        checked = settings.showMapPingsOnBattlefield,
    ) { value -> settings.showMapPingsOnBattlefield = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.showMapPingsOnMinimap(),
        checked = settings.showMapPingsOnMinimap,
    ) { value -> settings.showMapPingsOnMinimap = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.showPlayerChatInGame(),
        checked = settings.showPlayerChatInGame,
    ) { value -> settings.showPlayerChatInGame = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.showChatAndPingShortcuts(),
        checked = settings.showChatAndPingShortcuts,
    ) { value -> settings.showChatAndPingShortcuts = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.smartSelection(),
        checked = settings.smartSelection_v2,
    ) { value -> settings.smartSelection_v2 = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.autosaving(),
        checked = settings.autosaving,
    ) { value -> settings.autosaving = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.udpInMultiplayer(),
        checked = settings.udpInMultiplayer,
    ) { value -> settings.udpInMultiplayer = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.saveMultiplayerReplays(),
        checked = settings.saveMultiplayerReplays,
    ) { value -> settings.saveMultiplayerReplays = value; commit(true) }
    EngineSettingSwitch(
        label = I18n.settings.gameplay.replaysShowRecordedChat(),
        checked = settings.replaysShowRecordedChat,
    ) { value -> settings.replaysShowRecordedChat = value; commit(true) }
}

@Composable
private fun EngineSettingSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = engineSettingCardColor(),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.10f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCheckedChange(!checked) }
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                color = RustedOnBackground,
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = RustedPrimary,
                ),
            )
        }
    }
}

@Composable
private fun EngineSettingSlider(
    label: String,
    value: Float,
    valueText: String,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = engineSettingCardColor(),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, RustedOnBackground.copy(alpha = 0.10f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    fontSize = 13.sp,
                    color = RustedOnBackground,
                )
                Text(
                    text = valueText,
                    fontSize = 12.sp,
                    color = RustedOnBackground.copy(alpha = 0.65f),
                )
            }
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = onValueChange,
                onValueChangeFinished = onFinished,
                valueRange = range,
                modifier = Modifier.fillMaxWidth().height(28.dp),
                colors = SliderDefaults.colors(
                    thumbColor = RustedPrimary,
                    activeTrackColor = RustedPrimary,
                ),
            )
        }
    }
}

@Composable
private fun engineSettingCardColor(): Color =
    if (ThemeState.isDark) Color(0xFF252526) else RustedSurface

private fun percent(value: Float): String =
    "${(value.coerceIn(0f, 1f) * 100f).toInt()}%"

/**
 * 游戏内保存 / 导出地图名称输入框：文案全部来自原版 `I18n.ingame.save.*` / `ingame.export.*`，
 * 确认后分别调用控制器里的原版 `GameSession.requestSaveGame` / `requestExportMap`。
 */
@Composable
fun EngineNameInputDialog(
    title: String,
    message: String,
    hint: String,
    initialText: String,
    confirmLabel: String,
    cancelLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    allowBlank: Boolean = false,
) {
    var input by remember(initialText) { mutableStateOf(initialText) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = title,
        actions = {
            DialogActionButton(cancelLabel, color = RustedOnBackground.copy(alpha = 0.7f), onClick = onDismiss)
            DialogActionButton(
                confirmLabel,
                color = if (!allowBlank && input.isBlank()) RustedOnBackground.copy(alpha = 0.35f) else RustedPrimary,
            ) {
                val name = input.trim()
                if (allowBlank || name.isNotBlank()) onConfirm(name)
            }
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(message, fontSize = 12.sp, color = RustedOnBackground.copy(alpha = 0.75f))
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                label = if (hint.isNotBlank()) ({ Text(hint, fontSize = 12.sp) }) else null,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
            )
        }
    }
}