package com.rwmodstudio.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig
import com.rwmodstudio.feature.engine.RwxUnitFields
import io.github.rwx.BattleEntryMode
import io.github.rwx.RwxBattleRoomOptions
import io.github.rwx.session.BattleRoomTeamLayout

/**
 * 原版开房间配置面板：直接映射原版 GameRoomSettings / BattleRoomLaunchConfig 选项，
 * 不实现额外模拟规则。选项值与中文标签对齐原版 ui_zh_CN.properties。
 *
 * 真实对局入口三选一（普通游戏 / 沙盒模式 / 继续开始·加载存档）与对局参数均在此面板，
 * 状态通过 [onOptionsChange] 回传给宿主，最终由 RwxSessionController 按原版启动路径生效。
 * 说明：原版不存在"默认遭遇战"之类的开局模式选项；开局方式对应的是原版初始单位（startingUnits）。
 */
@Composable
fun RwxBattleRoomSetupPanel(
    options: RwxBattleRoomOptions,
    onOptionsChange: (RwxBattleRoomOptions) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = Color(0xFFBCAAA4),
    textColor: Color = Color(0xFFE6E1E5),
) {
    // 对齐原版 NetworkEngine 初始单位列表：1..4 内置开局 + 模组中 isPickableStartingUnit 单位（100 起）。
    val customStartingIds = CustomUnitConfig.getAllCustomUnitTypeIds().mapNotNull { it as? Int }
    val startingUnitValues = (1..4).toList() + customStartingIds.filter { it !in 1..4 }
    Column(modifier.fillMaxWidth()) {
        // ===== 真实对局入口三选一（普通游戏 / 沙盒模式 / 加载存档） =====
        OptionRow(
            title = "对局方式",
            options = BattleEntryMode.entries,
            selected = options.entryMode,
            label = { entryModeLabel(it) },
            accentColor = accentColor,
            textColor = textColor,
            onSelect = { mode ->
                onOptionsChange(
                    if (mode == BattleEntryMode.SavedGame) {
                        options.copy(entryMode = mode)
                    } else {
                        options.copy(entryMode = mode, saveFilePath = null)
                    }
                )
            }
        )

        if (options.entryMode != BattleEntryMode.SavedGame) {
        OptionRow(
            title = "AI难度",
            options = RwxBattleRoomOptions.AI_DIFFICULTY_VALUES,
            selected = options.aiDifficulty,
            label = { difficultyLabel(it) },
            accentColor = accentColor,
            textColor = textColor,
            onSelect = { onOptionsChange(options.copy(aiDifficulty = it)) }
        )
        OptionRow(
            title = "初始单位",
            options = startingUnitValues,
            selected = options.startingUnits,
            label = { startingUnitsLabel(it) },
            accentColor = accentColor,
            textColor = textColor,
            onSelect = { onOptionsChange(options.copy(startingUnits = it)) }
        )
        OptionRow(
            title = "初始资金",
            options = RwxBattleRoomOptions.STARTING_CREDIT_VALUES,
            selected = options.startingCredits,
            label = { startingCreditsLabel(it) },
            accentColor = accentColor,
            textColor = textColor,
            onSelect = { onOptionsChange(options.copy(startingCredits = it)) }
        )
        OptionRow(
            title = "收入倍率",
            options = RwxBattleRoomOptions.INCOME_MULTIPLIER_VALUES,
            selected = options.incomeMultiplier,
            label = { incomeLabel(it) },
            accentColor = accentColor,
            textColor = textColor,
            onSelect = { onOptionsChange(options.copy(incomeMultiplier = it)) }
        )
        val isSpectatorLayout = options.teamLayout == BattleRoomTeamLayout.Spectators
        if (isSpectatorLayout) {
            OptionRow(
                title = "人机数量",
                options = listOf(RwxBattleRoomOptions.SPECTATOR_AI_PLAYERS),
                selected = RwxBattleRoomOptions.SPECTATOR_AI_PLAYERS,
                label = { "$it 人机" },
                accentColor = accentColor,
                textColor = textColor,
                onSelect = {}
            )
        } else {
            OptionRow(
                title = "人机数量",
                options = (RwxBattleRoomOptions.MIN_AI_PLAYERS..RwxBattleRoomOptions.MAX_AI_PLAYERS).toList(),
                selected = options.aiPlayerCount,
                label = { "$it 人机" },
                accentColor = accentColor,
                textColor = textColor,
                onSelect = { onOptionsChange(options.copy(aiPlayerCount = it)) }
            )
        }
        val teamLayouts = listOf<BattleRoomTeamLayout?>(
            null,
            BattleRoomTeamLayout.TwoSides,
            BattleRoomTeamLayout.ThreeSides,
            BattleRoomTeamLayout.Ffa,
            BattleRoomTeamLayout.Spectators,
            BattleRoomTeamLayout.Random,
        )
        OptionRow(
            title = "队伍布局",
            options = teamLayouts,
            selected = options.teamLayout,
            label = { teamLayoutLabel(it) },
            accentColor = accentColor,
            textColor = textColor,
            onSelect = { onOptionsChange(options.copy(teamLayout = it)) }
        )
        }
    }
}

@Composable
private fun <T> OptionRow(
    title: String,
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    accentColor: Color,
    textColor: Color,
    onSelect: (T) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title,
            fontSize = 9.sp,
            color = textColor.copy(alpha = 0.72f),
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(46.dp).padding(end = 4.dp)
        )
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEach { option ->
                val active = option == selected
                FilterChip(
                    selected = active,
                    onClick = { onSelect(option) },
                    label = {
                        Text(
                            label(option),
                            fontSize = 9.sp,
                            color = if (active) Color.Black else textColor.copy(alpha = 0.85f),
                            maxLines = 1
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.Transparent,
                        labelColor = textColor.copy(alpha = 0.85f),
                        selectedContainerColor = accentColor,
                        selectedLabelColor = Color.Black,
                    ),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                    modifier = Modifier.height(26.dp)
                )
            }
        }
    }
}

/** 真实对局入口三选一中文标签（对齐原版菜单语义）。 */
private fun entryModeLabel(value: BattleEntryMode): String = when (value) {
    BattleEntryMode.Skirmish -> "普通游戏"
    BattleEntryMode.Sandbox -> "沙盒模式"
    BattleEntryMode.SavedGame -> "继续开始"
}

/** 原版 NetworkEngine.c(int) 难度标签（中文对齐 ui_zh_CN.properties）。 */
private fun difficultyLabel(value: Int): String = when (value) {
    -2 -> "非常简单"
    -1 -> "简单"
    0 -> "中等"
    1 -> "困难"
    2 -> "非常困难"
    3 -> "不可能"
    else -> "未知"
}

/** 原版 NetworkEngine.d(int) 初始单位标签；模组可挑选初始单位（100 起）直读原版 getUnitName()/显示名。 */
private fun startingUnitsLabel(value: Int): String {
    if (value >= 100) {
        val cfg = CustomUnitConfig.getConfigByUnitTypeId(value)
        if (cfg != null) {
            return RwxUnitFields.displayName(cfg).ifBlank { cfg.name?.takeIf { it.isNotBlank() } ?: "自定义单位" }
        }
    }
    return when (value) {
        1 -> "标准（1个建造者）"
        2 -> "小型军队"
        3 -> "3个工程师"
        4 -> "3个工程师（无指挥中心）"
        5 -> "实验型蜘蛛"
        9 -> "自定义"
        else -> "未知"
    }
}

/** 原版 NetworkEngine.e(int) / j() 初始资金选项。 */
private fun startingCreditsLabel(value: Int): String = when (value) {
    0 -> "默认（$4000）"
    1 -> "$0"
    2 -> "$1000"
    3 -> "$2000"
    4 -> "$5000"
    5 -> "$10000"
    6 -> "$50000"
    7 -> "$100000"
    8 -> "$200000"
    else -> "未知"
}

private fun incomeLabel(value: Float): String {
    val text = if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()
    return "${text}倍"
}

private fun teamLayoutLabel(value: BattleRoomTeamLayout?): String = when (value) {
    null -> "不变"
    BattleRoomTeamLayout.TwoSides -> "2方"
    BattleRoomTeamLayout.ThreeSides -> "3方"
    BattleRoomTeamLayout.Ffa -> "自由混战"
    BattleRoomTeamLayout.Random -> "随机队伍"
    BattleRoomTeamLayout.Spectators -> "旁观"
    else -> "不变"
}

