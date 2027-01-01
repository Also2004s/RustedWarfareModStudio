package io.github.rwx

import com.corrodinggames.rts.game.PlayerTeam

fun battleRoomPlayerDisplayName(rawName: String?, isAi: Boolean, slotIndex: Int): String {
    val slotNumber = (slotIndex + 1).coerceAtLeast(1)
    val name = rawName?.trim()?.takeIf { it.isNotEmpty() }
    if (!isAi) {
        return name ?: "玩家 $slotNumber"
    }

    val defaultName = "AI $slotNumber"
    if (name == null || name.equals("AI", ignoreCase = true)) {
        return defaultName
    }

    val difficultyPrefix = "AI - "
    if (name.startsWith(difficultyPrefix, ignoreCase = true)) {
        val difficulty = name.substring(difficultyPrefix.length).trim()
        return if (difficulty.isEmpty()) defaultName else "$defaultName - $difficulty"
    }

    return name
}

fun battleRoomAiDifficultyLabel(aiDifficulty: Int): String =
    when (aiDifficulty) {
        -2 -> "非常简单"
        -1 -> "简单"
        0 -> "中等"
        1 -> "困难"
        2 -> "非常困难"
        3 -> "不可能"
        else -> "未知"
    }

fun battleRoomPlayerPingLabel(player: PlayerTeam): String = player.getTeamLabel()
