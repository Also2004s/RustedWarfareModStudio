package io.github.rwx

import io.github.rwx.session.BattleRoomTeamLayout

/**
 * 真实对局入口三选一：对应原版启动路径，不新增规则。
 *
 * - [Skirmish] 普通游戏：原版 `startSingleplayerServer()` 开本地遭遇战房间；
 * - [Sandbox] 沙盒模式：原版 `startSandboxServer()`（`isSandboxMode=true`、战争迷雾关闭），即原版沙盒/编辑器入口；
 * - [SavedGame] 继续开始（加载存档）：原版 `GameModeType.savedGame`，由 `gameSaver.loadSaveFile` 读取存档。
 */
public enum class BattleEntryMode {
    Sandbox,
    Skirmish,
    SavedGame,
}

/**
 * 宿主层传入原版本地房间（[com.corrodinggames.rts.gameFramework.network.GameRoomSettings]）的开房间配置。
 *
 * 所有字段直接写入原版房间设置对象，不实现任何额外规则：
 * - [entryMode] 真实对局入口三选一（普通游戏 / 沙盒模式 / 加载存档）；
 * - [gameModeId] 模组经原版 API `registerGameMode` 注册的开局方式 id，null 表示回退原版默认遭遇战；
 * - [saveFilePath] 加载存档模式下的存档绝对路径（由宿主存档选择器提供）；
 * - [aiDifficulty] 对应原版 `aiDifficulty`（-2 非常简单 / -1 简单 / 0 中等 / 1 困难 / 2 非常困难 / 3 不可能）；
 * - [startingUnits] 对应原版 `startingUnits`（1 标准 / 2 小型军队 / 3 三个工程师 / 4 三工程师无指挥中心 / 5 实验型蜘蛛）；
 * - [startingCredits] 对应原版 `startingCredits` 选项编号（0 默认 $4000，1 $0，2 $1000，3 $2000，4 $5000，5 $10000，6 $50000，7 $100000，8 $200000）；
 * - [incomeMultiplier] 对应原版 `income_array` 收入倍率（1x / 1.5x / 2x / 2.5x）；
 * - [aiPlayerCount] 对应原版 `configureLocalBattleRoom` 的 `aiPlayerCount`（1 号位为本地玩家，其余为原版 AI）；
 * - [teamLayout] 对应原版 `BattleRoomTeamLayout`，null 表示按 `addAIToGame` 原版默认着色分边（5v5）。
 *
 * 默认沙盒模式（困难）、标准开局、默认资金、1x 收入、9 个人机、原版默认 5v5 分边。
 */
public data class RwxBattleRoomOptions(
    val entryMode: BattleEntryMode = BattleEntryMode.Sandbox,
    val gameModeId: String? = null,
    val saveFilePath: String? = null,
    val aiDifficulty: Int = DEFAULT_AI_DIFFICULTY,
    val startingUnits: Int = 1,
    val startingCredits: Int = 0,
    val incomeMultiplier: Float = 1.0f,
    val aiPlayerCount: Int = 9,
    val teamLayout: BattleRoomTeamLayout? = null,
) {
    /** 是否走原版沙盒服务器（[BattleEntryMode.Sandbox]）。 */
    public val sandbox: Boolean get() = entryMode == BattleEntryMode.Sandbox

    /** 是否走原版加载存档（[BattleEntryMode.SavedGame]）。 */
    public val isSavedGame: Boolean get() = entryMode == BattleEntryMode.SavedGame

    public companion object {
        public const val DEFAULT_AI_DIFFICULTY: Int = 1

        /** 原版 1..10 号位：1 号本地玩家，其余最多 9 个人机。 */
        public const val MIN_AI_PLAYERS: Int = 0
        public const val MAX_AI_PLAYERS: Int = 9

        /** 旁观模式下由 AI 占满 10 个座位（含原本的玩家座位）。 */
        public const val SPECTATOR_AI_PLAYERS: Int = 10

        public val AI_DIFFICULTY_VALUES: List<Int> = listOf(-2, -1, 0, 1, 2, 3)
        public val STARTING_UNIT_VALUES: List<Int> = listOf(1, 2, 3, 4, 5)
        public val STARTING_CREDIT_VALUES: List<Int> = listOf(0, 1, 2, 3, 4, 5, 6, 7, 8)
        public val INCOME_MULTIPLIER_VALUES: List<Float> = listOf(1.0f, 1.5f, 2.0f, 2.5f)

        /** 开局方式下拉中代表“原版默认遭遇战”的占位 id（非模组注册 id）。 */
        public const val DEFAULT_GAME_MODE_ID: String = ""
    }
}
