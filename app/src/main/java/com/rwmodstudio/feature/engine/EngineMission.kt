package com.rwmodstudio.feature.engine

/**
 * 线路 F2：地图任务 / 触发器脚本运行时（Mission / Triggers）。
 *
 * 对齐 RWX 逆向源码（只读参考，未改动）：
 *  - gameFramework/mission/MissionEngine.java（任务状态机、map_info/team_info 解析、trigger 装载、
 *    updateTriggers 激活周期、胜负判定 1004-1053、matchesWaveMode 1073-1099）
 *  - gameFramework/mission/TriggerFactory.java（触发器类型映射、字段解析、id 去重 22-146）
 *  - gameFramework/mission/MapTrigger.java（激活条件 shouldActivate:289-339、资格判定 277-286）
 *  - gameFramework/mission/TriggerExecutor.java（激活后动作：34-55 消息、100-118 生成、119-133
 *    资金、134-148 队伍标签、151-167 移除、173-211 移动/卸载）
 *  - gameFramework/mission/TriggerType.java（11 种枚举 + fromTypeName:88-95）
 *  - gameFramework/mission/conditions/UnitCountCondition.java（unitDetect 计数条件 66-133）
 *  - gameFramework/mission/conditions/TeamTagDetectCondition.java（teamTagDetect 41-46）
 *  - game/units/custom/UnitSpawner.java（spawnUnits 选项解析 55-170、出生队伍/坐标 213-459）
 *  - game/map/MapObject.java（对象矩形 142-147、区域包含 230-232）
 *  - OPEN-RW android/graphics/RectF.java:107-109（半开区间包含判定）
 *  - game/map/TileMap.java:705-712（普通游戏不做世界坐标缩放；仅 space game 缩放）
 *
 * 纯 Kotlin/JVM，不依赖 android.* / Context / Bitmap；与现有 EngineMap/EngineSimulator 解耦：
 * 通过 [MissionWorld] 回调查询单位世界状态并执行动作，由 Simulator / UI 接线。
 *
 * 源码证据备注：
 *  - MissionHooks.kt（io.github.rwx.mod.impl）是 mod 游戏模式注册表的转发层
 *    （hasMode/reset/ownsObject/validateMap/start/update/draw/序列化，13-68 行），
 *    内置引擎不挂载 mod 注册表，故无对应 hook 回调；详见回报清单。
 *  - 反编译 MissionEngine 未读取 `loseCondition` 属性：defeatWaveMode 默认 allUnitsAndBuildings
 *    （MissionEngine.java:75），遭遇战取 waveSpawnMode（397-398），mod 地图置 none（400-402）；
 *    生存地图里出现的 loseCondition=commandCenter 在本运行时按同名模式解析为失败条件，
 *    以兼容地图意图，差异在回报中列明。
 */

// region —— 触发器 / 胜利条件 / 状态枚举

/** 触发器类型（对齐 TriggerType.java 的 typeName 映射，TriggerType.java:6-82，共 11 种）。 */
enum class MissionTriggerType {
    OBJECTIVE,
    MOVE,
    CHANGE_CREDITS,
    TEAM_TAGS,
    UNIT_ADD,
    UNIT_REMOVE,
    MAP_TEXT,
    MOVE_CAMERA,
    UNIT_DETECT,
    TEAM_TAG_DETECT,
    BASIC,
    /** tmx type 未识别（保留对象与原始属性，便于排查）。 */
    UNKNOWN;

    companion object {
        /** 对齐 TriggerType.fromTypeName（TriggerType.java:88-95），大小写不敏感。 */
        fun fromTypeName(name: String?): MissionTriggerType = when (name?.trim()?.lowercase()) {
            "objective" -> OBJECTIVE
            "move" -> MOVE
            "changecredits" -> CHANGE_CREDITS
            "teamtags" -> TEAM_TAGS
            "unitadd" -> UNIT_ADD
            "unitremove" -> UNIT_REMOVE
            "maptext" -> MAP_TEXT
            "movecamera" -> MOVE_CAMERA
            "unitdetect" -> UNIT_DETECT
            "teamtagdetect" -> TEAM_TAG_DETECT
            "basic" -> BASIC
            else -> UNKNOWN
        }
    }
}

/**
 * 胜利 / 失败判定模式（对齐 WaveSpawnMode 枚举 7 值 + 未识别占位）。
 * 源码枚举：none / allUnitsAndBuildings / allBuildings / mainBuildings / commandCenter /
 * noConstructionOrTech / requiredObjectives（WaveSpawnMode.java:5-13；matchesWaveMode:1073-1099）。
 */
enum class MissionWinMode {
    NONE,
    ALL_UNITS_AND_BUILDINGS,
    ALL_BUILDINGS,
    MAIN_BUILDINGS,
    COMMAND_CENTER,
    NO_CONSTRUCTION_OR_TECH,
    REQUIRED_OBJECTIVES,
    UNKNOWN;

    companion object {
        /** 对齐 MissionEngine.java:377-395 的 winCondition 解析（含 mainBuilings 拼写别名）。 */
        fun fromName(name: String?): MissionWinMode = when (name?.trim()?.lowercase()) {
            "none" -> NONE
            "allunitsandbuildings" -> ALL_UNITS_AND_BUILDINGS
            "allbuildings" -> ALL_BUILDINGS
            "mainbuilings", "mainbuildings" -> MAIN_BUILDINGS
            "commandcenter" -> COMMAND_CENTER
            "noconstructionortechnology", "noconstructionortech" -> NO_CONSTRUCTION_OR_TECH
            "requiredobjectives" -> REQUIRED_OBJECTIVES
            else -> UNKNOWN
        }
    }
}

/** 地图迷雾模式（对齐 TileMap.java:1179-1187）。 */
enum class FogMode { NONE, LOS, MAP, DEFAULT }

/** 任务最终状态。 */
enum class MissionStatus { RUNNING, VICTORY, DEFEAT }

/** 系统队伍编号（对齐 PlayerTeam.java:236/239：TEAM_UNKNOWN=-2，TEAM_ALL=-1）。 */
object MissionTeams {
    const val UNKNOWN: Int = -2
    const val ALL: Int = -1
}

// endregion

// region —— 世界单位模型与回调接口

/**
 * 模拟器当前世界中的一个单位（对齐 BaseUnit / OrderableUnit 供触发器与胜负判定读取的字段集）。
 * 字段名与 UnitCountCondition.checkCount:119-121、matchesWaveMode:1073-1099 所读取的语义一一对应。
 */
data class MissionUnit(
    val id: String,
    val type: String?,
    val team: Int,
    val x: Float,
    val y: Float,
    val alive: Boolean = true,
    /** 是否为可下令单位（OrderableUnit；matchesWaveMode 前置过滤 1074 行）。 */
    val isOrderable: Boolean = true,
    /** 是否被排除出失败/胜负清点（BaseUnit.isExcludedFromDefeatCheck）。 */
    val excludedFromDefeatCheck: Boolean = false,
    /** 是否建筑（BaseUnit.isBuildingUnit）。 */
    val isBuilding: Boolean = false,
    /** 是否可建造单位（OrderableUnit.canBuildUnits）。 */
    val canBuildUnits: Boolean = false,
    /** 是否可被点选为目标（BaseUnit.isTargetable，commandCenter 判定用）。 */
    val isTargetable: Boolean = false,
    /** 是否为指挥中心（instanceof CommandCenter，commandCenter 判定用）。 */
    val isCommandCenter: Boolean = false,
    /** 是否为炮塔工厂（mainBuildings 排除项，TurretFactory）。 */
    val isTurretFactory: Boolean = false,
    /** 是否为资源采集器（mainBuildings 排除项，ResourceExtractor）。 */
    val isResourceExtractor: Boolean = false,
    /** 是否可移动（OrderableUnit.canMove）。 */
    val canMove: Boolean = true,
    /** 是否可运输单位（OrderableUnit.canTransportUnits，unload 判定用）。 */
    val canTransportUnits: Boolean = false,
    /** 是否处于他人运输舱内（transportContainer != null，unitDetect 排除项）。 */
    val transported: Boolean = false,
    val queueCount: Int = 0,
    val transportingCount: Int = 0,
    val upgradeLevel: Int = -1,
    val isAir: Boolean = false,
    val onResourcePool: Boolean = false,
    val canAttack: Boolean = false,
    val canAttackAir: Boolean = false,
    val isIdle: Boolean = false,
    val tags: Set<String> = emptySet(),
    val aiControlled: Boolean = false,
    val active: Boolean = true,
)

/**
 * 世界回调：由 Simulator / UI 实现，把 EngineMission 的查询与动作映射到真实单位与场景。
 * 所有方法在单线程 tick 内被调用；查询方法必须返回当前快照，动作方法即时生效。
 */
interface MissionWorld {
    /** 当前存活单位列表。 */
    fun units(): List<MissionUnit>

    /** 生成单位（unitAdd；spawnCount 由 EngineMission 按条目重复调用）。 */
    fun spawnUnit(type: String, team: Int, x: Float, y: Float, entry: SpawnEntry)

    /** 移除单位（unitRemove）。 */
    fun removeUnit(unit: MissionUnit)
    /** 修改单位队伍（set_team 静态标记）。 */
    fun setUnitTeam(unit: MissionUnit, team: Int)
    /** ai_allow_full_use：单位激活开关（原 OrderableUnit.isActive）。 */
    fun setUnitActive(unit: MissionUnit, active: Boolean)
    /** disable_unit_ai：AI 控制标记（原 OrderableUnit.isAIUnit）。 */
    fun setUnitAiControlled(unit: MissionUnit, ai: Boolean)
    /** rotate：设置单位旋转速度。 */
    fun setUnitRotationSpeed(unit: MissionUnit, speed: Float)
    /** fall：单位进入下落状态。 */
    fun startFalling(unit: MissionUnit)

    /** changeCredits：增加资金。 */
    fun addCredits(team: Int, amount: Int)
    /** changeCredits：设置资金。 */
    fun setCredits(team: Int, amount: Int)

    /** move：命令区域内单位移动到目标点。 */
    fun orderMove(unit: MissionUnit, x: Float, y: Float)
    /** move（unload）：命令运输单位卸载。 */
    fun unload(unit: MissionUnit)

    /** teamTags：队伍标签变更。 */
    fun addTeamTag(team: Int, tag: String)
    fun removeTeamTag(team: Int, tag: String)
    fun teamHasTag(team: Int, tag: String): Boolean

    /** 全局消息（globalMessage / mapText 通知）。 */
    fun showMessage(text: String)
    /** 开局简报（introText）。 */
    fun showBriefing(title: String, text: String)
    /** 相机移动（moveCamera / camera_start）。 */
    fun centerCamera(x: Float, y: Float, zoom: Int?)

    /** 当前玩家队伍编号（胜负判定用，对齐 GameEngine.playerTeam）。 */
    fun playerTeamId(): Int

    /** 敌方队伍判定（对齐 PlayerTeam.isEnemyTeam:1329；默认按非己方即敌方）。 */
    fun isEnemyTeam(team: Int): Boolean = team != playerTeamId()

    /** 友方队伍判定（对齐 PlayerTeam.isAlliedTeam:1334-1337；默认按己方即友方）。 */
    fun isAlliedTeam(team: Int): Boolean = team == playerTeamId()

    /** team_info 初始队伍属性落地（AI 开关 / 盟友组 / 观察者等；MissionEngine.java:419-458）。 */
    fun applyTeamInfo(info: TeamInfoState) {}
}

// endregion

// region —— 事件 / 目标状态

/** 任务事件（触发后产生的副作用，供 Simulator 记录日志、HUD、相机与 UI）。 */
sealed class MissionEvent {
    /** 触发器被激活（首次或重复）。 */
    data class TriggerActivated(
        val triggerId: String,
        val type: MissionTriggerType,
        val name: String,
        val activationCount: Int,
    ) : MissionEvent()

    /** unitAdd 生成单位。 */
    data class UnitSpawned(val type: String, val team: Int, val x: Float, val y: Float, val entry: SpawnEntry) : MissionEvent()

    /** unitRemove 移除单位。 */
    data class UnitRemoved(val team: Int, val x: Float, val y: Float) : MissionEvent()

    /** set_team 改队。 */
    data class UnitTeamChanged(val unitId: String, val newTeam: Int, val x: Float, val y: Float) : MissionEvent()

    /** 资金变更（delta>0 为增加；absolute 非空表示本次同时设置了绝对值）。 */
    data class CreditsChanged(val team: Int, val delta: Int, val absolute: Int?) : MissionEvent()

    /** 相机移动。 */
    data class CameraMove(val x: Float, val y: Float, val zoom: Int?) : MissionEvent()

    /**
     * 全局 / 界面消息。
     * @param delayPerCharMs 逐字延迟毫秒（TriggerExecutor.java:37-48："slow"=18ms，否则为毫秒数；null 表示未设置）。
     * @param textColor 文本颜色 ARGB（TriggerExecutor.java:49-52；null 表示未设置）。
     */
    data class Message(
        val text: String,
        val delayPerCharMs: Int? = null,
        val textColor: Int? = null,
    ) : MissionEvent()

    /** 开局简报。 */
    data class Briefing(val title: String, val text: String) : MissionEvent()

    /** 目标完成 / 状态变更。 */
    data class ObjectiveStateChange(val objectiveId: String, val text: String, val completed: Boolean) : MissionEvent()

    /** 胜利。 */
    data class MissionVictory(val reason: String) : MissionEvent()

    /** 失败。 */
    data class MissionDefeat(val reason: String) : MissionEvent()

    /** move 命令下发（统计被选中的单位数）。 */
    data class MoveOrder(val team: Int, val targetX: Float, val targetY: Float, val unitCount: Int) : MissionEvent()

    /** 单位标记变更（rotate / fall / ai_allow_full_use / disable_unit_ai）。 */
    data class UnitFlagChanged(val unitId: String, val flag: String, val value: String) : MissionEvent()

    /** 队伍标签变更。 */
    data class TeamTagsChanged(val team: Int, val added: List<String>, val removed: List<String>) : MissionEvent()

    /** 脚本错误 / 未识别项（保留状态，不崩溃）。 */
    data class TriggerError(val triggerId: String, val message: String) : MissionEvent()
}

/** 任务目标（对齐 TriggerWrapper，MissionEngine.updateObjectives:228-246）。 */
data class ObjectiveState(
    val id: String,
    val text: String,
    val trigger: MissionTrigger,
    var completed: Boolean = false,
)

// endregion

// region —— 内部模型

/** unitDetect 单位计数条件（对齐 UnitCountCondition.java:66-103）。 */
data class UnitDetectSpec(
    val minUnits: Int,
    val maxUnits: Int?,
    val teamFilter: Int?,
    val unitTypeFilter: String?,
    val requireBuilding: Boolean,
    val requireUpgradedBuilding: Boolean,
    val requireAir: Boolean,
    val requireIdle: Boolean,
    val requiredUpgradeLevel: Int,
    val requireMobile: Boolean,
    val requireNoAttack: Boolean,
    val requireCanAttack: Boolean,
    val requireAntiAir: Boolean,
    val requireNotTransporting: Boolean,
    val requiredTag: String?,
    /** includeIncomplete=true 时跳过存活校验（UnitCountCondition:102/121）。 */
    val requireAlive: Boolean,
)

/**
 * unitAdd 出生条目（对齐 UnitSpawner.java:55-170 / SpawnConfig.java:8-77 的选项解析）。
 * 括号内 `name*count(option=val,...)` 各选项落地为强类型字段；模拟器侧未实现的随机/占用判定
 * （spawnChance 掷骰、skipIfOverlapping 占位检测、gridAlign 对齐）保留字段供上层使用。
 *
 * 源码选项键（UnitSpawner.java:100-155）：
 * neutralTeam / setToTeamOfLastAttacker / aggressiveTeam / spawnChance / maxSpawnLimit /
 * techLevel / gridAlign / skipIfOverlapping / falling / transportedUnitsToTransfer /
 * alwaysStartDirAtZero（源码兼容拼写 alwayStartDirAtZero:122-123）/ offsetX / offsetY /
 * offsetRandomXY（同时写 X、Y）/ offsetRandomX / offsetRandomY / offsetHeight /
 * offsetRandomDir / offsetDir。
 * 上下文相关选项 addResources / spawnSource / copyWaypointsFrom 依赖单位引用与逻辑布尔块，
 * 任务上下文无源单位，未落地执行，仅保留在 [rawOptions] 并在解析时报 Unsupported 记录。
 */
data class SpawnEntry(
    val unitType: String,
    val count: Int,
    val neutralTeam: Boolean = false,
    val setToTeamOfLastAttacker: Boolean = false,
    val aggressiveTeam: Boolean = false,
    val spawnChance: Float = 1.0f,
    val maxSpawnLimit: Int = Int.MAX_VALUE,
    val techLevel: Int = -1,
    val gridAlign: Boolean = false,
    val skipIfOverlapping: Boolean = false,
    val falling: Boolean = false,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val offsetRandomX: Float = 0f,
    val offsetRandomY: Float = 0f,
    val offsetDir: Float = 0f,
    val offsetRandomDir: Float = 0f,
    val offsetHeight: Float = 0f,
    /** 待转运进新单位舱内的已搭载单位数量（SpawnConfig.transportedUnitsToTransfer，short）。 */
    val transportedUnitsToTransfer: Int = 0,
    /** 生成后本体朝向是否归零（SpawnConfig.alwaysStartDirAtZero）。 */
    val alwaysStartDirAtZero: Boolean = false,
    val rawOptions: String = "",
)

/** 队伍信息（对齐 MissionEngine.java:419-458）。 */
data class TeamInfoState(
    val team: Int,
    val credits: Int?,
    val basicAI: Boolean,
    val disabledAI: Boolean,
    val allyGroup: Int?,
    /** ai=survival → 观察者队伍（MissionEngine.java:454-457）。 */
    val observer: Boolean,
    /** lockAiDifficulty 冷却（MissionEngine.java:438-445），无该属性时为 null。 */
    val lockAiDifficulty: String?,
    val raw: Map<String, String>,
)

/** 生存波次中的单个单位条目（MissionWave.java:130-146）。 */
data class MissionWaveEntry(
    val unitType: String,
    val count: Int,
)

/**
 * 生存地图波次条目（对齐 MissionWave.java:49-150 的解析；运行时激活见 MissionEngine.updateSurvivalWaves）。
 */
data class MissionWaveInfo(
    /** 该波声明的开始时刻（秒；MissionWave.timeSeconds，mm:ss 换算）。 */
    val timeSeconds: Int,
    /**
     * 累计激活时刻（秒；MissionEngine.loadSurvivalWaves:717-718：startTimeSeconds = 上一波 startTimeSeconds + 本波 timeSeconds）。
     * 纯提示行（`!`）timeSeconds=0，不推进累计时刻。
     */
    val startTimeSeconds: Int = 0,
    /** 波次播报文本（MissionWave.messageText；可空）。 */
    val messageText: String?,
    val lockSpawn: Boolean,
    val unlockSpawn: Boolean,
    val noTimer: Boolean,
    val entries: List<MissionWaveEntry>,
    /** 原始波次行，便于排查。 */
    val rawLine: String,
)

/** 触发器运行时模型（对齐 MapTrigger.java 字段 + TriggerFactory.java 解析结果）。 */
data class MissionTrigger(
    val rawId: String,
    val uniqueId: String,
    val name: String,
    val type: MissionTriggerType,
    val team: Int?,
    val mapObject: MapObjectInfo,
    val delayMs: Long,
    val repeatDelayMs: Long,
    val repeatCount: Int,
    val resetActivationAfterMs: Long,
    val warmupMs: Long,
    val allToActivate: Boolean,
    val text: String?,
    val globalMessage: String?,
    val centerX: Float,
    val centerY: Float,
    val detect: UnitDetectSpec?,
    val teamTag: String?,
    val spawnEntries: List<SpawnEntry>,
    /** 本触发器激活后联动激活的其他触发器 id（activateIds/alsoActivate，外向）。 */
    val activateIds: List<String>,
    /** 可激活本触发器的其他触发器 id（whenActivatedIds/activatedBy，内向）。 */
    val incomingIds: List<String>,
    /** 可停用本触发器的其他触发器 id（deactivatedBy，内向）。 */
    val deactivateIds: List<String>,
    val raw: Map<String, String>,
    /** mapText 文本偏移（MapTrigger.textOffsetX/Y，TriggerFactory.java:73-74）。 */
    val textOffsetX: Float = 0f,
    val textOffsetY: Float = 0f,
    /** mapText 文本颜色（ARGB；null 表示未设置，TriggerFactory.java:84）。 */
    val textColor: Int? = null,
    val textSize: Int? = null,
    /** mapText 箭头样式（style=arrow，TriggerFactory.java:89-96）。 */
    val arrowStyle: Boolean = false,
    /** globalMessage 逐字延迟原值（"slow"=18ms，或毫秒数；TriggerExecutor.java:37-48）。 */
    val messageDelayPerChar: String? = null,
    /** globalMessage 文本颜色（ARGB；TriggerExecutor.java:49-52）。 */
    val messageTextColor: Int? = null,
    /** 调试日志（debugMessage；TriggerExecutor.java:56-63），仅记录。 */
    val debugMessage: String? = null,
    /** showOnMap：小地图提示标记（TriggerExecutor.java:64-67）。 */
    val showOnMap: Boolean = false,
    var isActive: Boolean = false,
    var pendingActivation: Boolean = false,
    var hasCompleted: Boolean = false,
    var activationTimeMs: Long = -1,
    var warmupStartTimeMs: Long = -1,
    var activationCount: Int = 0,
)

// endregion

/**
 * 地图任务 / 触发器运行时。
 *
 * @param map 已由 [EngineMapLoader] 解析的地图（读取 objectInfos / mapInfo / teamInfos / triggers）。
 */
class EngineMission(val map: EngineMap) {

    // —— map_info（MissionEngine.loadMap:319-410 / TileMap.java:1161-1187）——
    /** map_info 原始属性表（含 type / winCondition / loseCondition / introText 等，原样保留）。 */
    val rawMapInfo: Map<String, String> = map.mapInfo?.properties ?: emptyMap()

    /** 地图类型：mission / survival / challenge / skirmish；缺失按 skirmish 兜底（MissionEngine.java:335-339）。 */
    val mapType: String = rawMapInfo["type"]?.lowercase() ?: "skirmish"

    private val isSkirmish: Boolean = mapType == "skirmish"

    /** 胜利条件（waveSpawnMode；MissionEngine.java:368-395）。遭遇战默认 noConstructionOrTech。 */
    val winCondition: MissionWinMode = when {
        isSkirmish && rawMapInfo["winCondition"] == null -> MissionWinMode.NO_CONSTRUCTION_OR_TECH
        else -> MissionWinMode.fromName(rawMapInfo["winCondition"])
    }

    /** 原始 loseCondition 文本（保留供排查；反编译源码未消费该属性，见类注释）。 */
    val loseCondition: String? = rawMapInfo["loseCondition"]

    /**
     * 失败条件（defeatWaveMode；MissionEngine.java:75/397-402/1029-1043）。
     * 遭遇战取胜利模式；否则默认 allUnitsAndBuildings；存在 loseCondition 属性时按同名模式解析。
     */
    val defeatCondition: MissionWinMode = when {
        isSkirmish -> winCondition
        loseCondition != null -> MissionWinMode.fromName(loseCondition)
        else -> MissionWinMode.ALL_UNITS_AND_BUILDINGS
    }

    val fogMode: FogMode = when (rawMapInfo["fog"]?.lowercase()) {
        null -> FogMode.DEFAULT
        "none" -> FogMode.NONE
        "los" -> FogMode.LOS
        "map" -> FogMode.MAP
        else -> FogMode.DEFAULT
    }
    val introText: String? = rawMapInfo["introText"]?.replace("\\n", "\n")?.ifEmpty { null }
    val shareFogWithAllies: Boolean = rawMapInfo["shareFogWithAllies"] == "true"
    val survivalWavesClassic: Boolean = rawMapInfo["survivalWavesClassic"] == "true"
    val survivalWaves: String? = rawMapInfo["survivalWaves"]

    /** 生存地图标记（MissionEngine.java:342）。 */
    val isSurvival: Boolean = mapType == "survival"
    /** 开局音乐（MissionEngine.java:364-367）；音频播放由模拟器/UI 接线。 */
    val startWithMusic: String? = rawMapInfo["startWithMusic"]

    // —— team_info（MissionEngine.java:419-458）——
    val teamInfos: List<TeamInfoState>

    // —— 标记对象（MissionEngine.java:459-484）——
    val attackPoints: List<EnginePoint> = map.objectInfos
        .filter { it.name.equals("attack_point", ignoreCase = true) }
        .map { EnginePoint(it.x, it.y) }

    val cameraStart: EnginePoint? = map.objectInfos
        .firstOrNull { it.name.equals("camera_start", ignoreCase = true) }
        ?.let { EnginePoint(it.x, it.y) }
    /** camera_start 的 zoomTo 属性（MissionEngine.java:462-465）；moveCamera 触发器不带缩放（Executor:94-99）。 */
    val cameraStartZoom: Int? = map.objectInfos
        .firstOrNull { it.name.equals("camera_start", ignoreCase = true) }
        ?.prop("zoomTo")?.trim()?.toIntOrNull()

    // —— 触发器（TriggerFactory.loadTrigger + MissionEngine.java:531-603）——
    val triggers: List<MissionTrigger>
    val objectives: List<ObjectiveState>

    /** 生存波次表（MissionWave.java:49-150 解析；到点出生由 [tick] 推进，见 [updateSurvivalWaves]）。 */
    val waves: List<MissionWaveInfo>

    /** 任务状态（上层只读；由 tick 推进）。 */
    var status: MissionStatus = MissionStatus.RUNNING
        private set

    /** 当前任务简报 / 目标文本（HUD 读取）。 */
    var currentBriefing: String? = introText
        private set

    /** 累计游戏时间（毫秒，对齐 GameEngine.gameTimeMillis）。 */
    var elapsedMs: Long = 0
        private set

    private var briefingShown = false
    /** camera_start 初始相机是否已下发（MissionEngine.java:459-465 在 loadMap 时应用一次）。 */
    private var cameraStartApplied = false

    // —— 生存波次运行时状态（MissionEngine.java:113-117 / 726-737 / 967-977）——
    /** 已激活的波次数量（MissionEngine.waveNumber：下一波索引）。 */
    private var waveNumber: Int = 0
    /** 出生点锁定（MissionEngine.spawnLocked:115；lockSpawn/unlockSpawn 切换，MissionWave.activate:166-171）。 */
    private var spawnLocked: Boolean = false
    private var hasSpawnPoint: Boolean = false
    private var waveSpawnPoint: EnginePoint? = null

    /**
     * 已激活波次数（MissionEngine.waveNumber；当前未激活波次即下一波）。供 Simulator/UI 读取。
     */
    val activatedWaveCount: Int get() = waveNumber

    /** 当前（下一个待激活）波次；全部激活后为 null（MissionEngine.getCurrentWave:726-731）。 */
    val currentWave: MissionWaveInfo? get() = waves.getOrNull(waveNumber)

    /** 出生点是否被锁定（对应 MissionEngine.spawnLocked）。 */
    val isSpawnLocked: Boolean get() = spawnLocked

    /** 是否存在 camera_start 初始相机标记（MissionEngine.java:459-465）。 */
    val hasCameraStart: Boolean get() = cameraStart != null

    /**
     * 距离指定波次激活的剩余毫秒；波次已激活或为 null 时返回 null。
     * 对齐 MissionEngine.java:692：剩余秒 = startTimeSeconds - gameTimeMillis/1000。
     */
    fun remainingMs(wave: MissionWaveInfo? = currentWave): Long? {
        val w = wave ?: return null
        val deadlineMs = w.startTimeSeconds * 1000L
        return (deadlineMs - elapsedMs).coerceAtLeast(0)
    }

    private val _events = ArrayList<MissionEvent>()
    private val _errors = ArrayList<String>()
    /** 装载 / 执行阶段的脚本错误（不崩溃，供排查）。 */
    val errors: List<String> get() = _errors

    /** 内向激活链接：触发者 id -> 被其激活的触发器列表（MissionEngine.java:548-584）。 */
    private val sourcesOf = HashMap<String, MutableList<MissionTrigger>>()
    /** 内向停用链接：触发者 id -> 被其停用的触发器列表（MissionEngine.java:585-595）。 */
    private val deactivatorsOf = HashMap<String, MutableList<MissionTrigger>>()

    init {
        // team_info（MissionEngine.java:419-427）：team 缺失或非整数在源码抛 MapLoadException；这里保留
        // 解析结果并记入错误表，不中断装载。
        teamInfos = map.teamInfos.map { obj ->
            val teamRaw = obj.prop("team")?.trim()
            val team = teamRaw?.toIntOrNull() ?: -2
            if (teamRaw == null || teamRaw.toIntOrNull() == null) {
                _errors.add("team_info 缺少有效 team 属性: ${obj.name}")
            }
            TeamInfoState(
                team = team,
                credits = obj.prop("credits")?.trim()?.toIntOrNull(),
                basicAI = obj.prop("basicAI") != null,
                disabledAI = obj.prop("disabledAI") != null,
                allyGroup = obj.prop("allyGroup")?.trim()?.toIntOrNull(),
                observer = obj.prop("ai")?.equals("survival", ignoreCase = true) == true,
                lockAiDifficulty = obj.prop("lockAiDifficulty"),
                raw = obj.properties,
            )
        }

        waves = survivalWaves?.let { parseSurvivalWaves(it) }.orEmpty()

        val parsed = ArrayList<MissionTrigger>()
        val seenIds = HashMap<String, Int>()
        val triggerObjs = map.objectInfos.filter { obj ->
            val n = obj.name
            val t = obj.type
            val excluded = n.equals("team_info", ignoreCase = true) ||
                t.equals("point", ignoreCase = true) ||
                t.equals("camera_pan", ignoreCase = true) ||
                n.equals("camera_start", ignoreCase = true) ||
                n.equals("map_info", ignoreCase = true) ||
                n.equals("attack_point", ignoreCase = true) ||
                t.equals("rotate", ignoreCase = true) ||
                t.equals("fall", ignoreCase = true) ||
                t.equals("set_team", ignoreCase = true) ||
                t.equals("ai_allow_full_use", ignoreCase = true) ||
                t.equals("disable_unit_ai", ignoreCase = true)
            !excluded && !t.equals("info", ignoreCase = true)
        }
        for (obj in triggerObjs) {
            try {
                parsed.add(parseTrigger(obj, seenIds))
            } catch (e: Exception) {
                _errors.add("触发器解析失败 ${obj.name}: ${e.message}")
                _events.add(MissionEvent.TriggerError(obj.name, e.message ?: "parse error"))
            }
        }
        triggers = parsed

        // 链接解析（MissionEngine.java:548-595）：
        //  activateIds/alsoActivate：本触发器激活列出的其他触发器（外向）。
        //  whenActivatedIds/activatedBy：列出的触发器激活本触发器（内向）。
        //  deactivatedBy：列出的触发器停用本触发器（内向）。
        val byId = HashMap<String, MissionTrigger>()
        for (t in triggers) byId[t.rawId.lowercase()] = t
        for (t in triggers) {
            for (id in t.activateIds) {
                byId[id.lowercase()]?.let { sourcesOf.getOrPut(it.uniqueId) { ArrayList() }.add(t) }
            }
            for (id in t.incomingIds) {
                byId[id.lowercase()]?.let { sourcesOf.getOrPut(t.uniqueId) { ArrayList() }.add(it) }
            }
            for (id in t.deactivateIds) {
                byId[id.lowercase()]?.let { deactivatorsOf.getOrPut(t.uniqueId) { ArrayList() }.add(it) }
            }
        }

        // 目标列表（MissionEngine.updateObjectives:228-246）。
        objectives = triggers.filter { it.type == MissionTriggerType.OBJECTIVE }
            .map { ObjectiveState(id = it.uniqueId, text = it.text ?: it.name, trigger = it) }
    }

    // region —— 装载动作（一次性，供 Simulator 在单位就位后调用）

    /** 把 team_info 的初始资金与队伍属性应用到世界（MissionEngine.java:419-458）。 */
    fun applyTeamInfos(world: MissionWorld) {
        for (info in teamInfos) {
            world.applyTeamInfo(info)
            if (info.credits != null) world.setCredits(info.team, info.credits)
        }
    }

    /**
     * 应用一次性静态标记：rotate / fall / set_team / ai_allow_full_use / disable_unit_ai
     * （MissionEngine.java:470-506）。原版在 loadMap 时对已存在单位执行；模拟器单位就位后调用一次。
     */
    fun applyStaticMarkers(world: MissionWorld) {
        for (obj in map.objectInfos) {
            val units = world.units().filter { regionContains(obj, it.x, it.y) }
            when (obj.type?.lowercase()) {
                "rotate" -> {
                    val speed = obj.prop("dir")?.trim()?.toFloatOrNull() ?: continue
                    units.forEach {
                        world.setUnitRotationSpeed(it, speed)
                        _events.add(MissionEvent.UnitFlagChanged(it.id, "rotate", speed.toString()))
                    }
                }
                "fall" -> units.forEach {
                    world.startFalling(it)
                    _events.add(MissionEvent.UnitFlagChanged(it.id, "fall", "true"))
                }
                "set_team" -> {
                    val newTeam = obj.prop("team")?.trim()?.toIntOrNull() ?: continue
                    units.forEach {
                        world.setUnitTeam(it, newTeam)
                        _events.add(MissionEvent.UnitTeamChanged(it.id, newTeam, it.x, it.y))
                    }
                }
                "ai_allow_full_use" -> units.forEach {
                    world.setUnitActive(it, false)
                    _events.add(MissionEvent.UnitFlagChanged(it.id, "ai_allow_full_use", "false"))
                }
                "disable_unit_ai" -> units.forEach {
                    world.setUnitAiControlled(it, true)
                    _events.add(MissionEvent.UnitFlagChanged(it.id, "disable_unit_ai", "true"))
                }
            }
        }
    }

    // endregion

    // region —— 主循环

    /**
     * 推进一个 tick。
     * @param world 世界回调（查询与动作）。
     * @param deltaMs 本 tick 经过的毫秒；不传则内部按累计时间推进（原版 updateTriggers 以 gameTimeMillis 判时）。
     */
    fun tick(world: MissionWorld, deltaMs: Long = 16) {
        if (status != MissionStatus.RUNNING) return
        elapsedMs += deltaMs

        // camera_start 初始相机（MissionEngine.java:459-465：loadMap 时 centerViewpoint + targetZoom，仅一次）。
        if (!cameraStartApplied) {
            cameraStartApplied = true
            val start = cameraStart
            if (start != null) {
                world.centerCamera(start.x, start.y, cameraStartZoom)
                _events.add(MissionEvent.CameraMove(start.x, start.y, cameraStartZoom))
            }
        }

        // 开局简报（MissionEngine.java:979-984），仅展示一次。
        if (introText != null && !briefingShown) {
            briefingShown = true
            world.showBriefing("Briefing", introText)
            _events.add(MissionEvent.Briefing("Briefing", introText))
            currentBriefing = introText
        }

        updateSurvivalWaves(world)
        updateTriggers(world)
        evaluateMission(world)
    }

    /** 取走本 tick 产生的事件（清空队列）。 */
    fun drainEvents(): List<MissionEvent> {
        val out = ArrayList(_events)
        _events.clear()
        return out
    }

    /** 按原始 id（大小写不敏感）查找触发器（MissionEngine.findTriggerByRawId:256-264）。 */
    fun triggerById(id: String): MissionTrigger? =
        triggers.firstOrNull { it.rawId.equals(id.trim(), ignoreCase = true) }

    /** 按名称查找 point 对象（MissionEngine.findPoint:278-290）。 */
    fun findPoint(id: String): EnginePoint? {
        val p = map.objectInfos.firstOrNull {
            it.type.equals("point", ignoreCase = true) &&
                it.normalizedName.equals(id.trim().lowercase())
        }
        return p?.let { EnginePoint(it.x, it.y) }
    }

    // endregion

    // region —— 生存波次运行时（MissionEngine.java:967-977 / MissionWave.activate:153-172）

    /** 波次出生队伍（WaveUnitGroup.java:56：固定取队伍 1）。 */
    private val waveTeam: Int = 1

    /**
     * 到点激活波次（MissionEngine.java:967-973：`startTimeSeconds * 1000 < gameTimeMillis` → activate()，waveNumber++）。
     * 仅生存地图且已解析波次表时推进；纯提示波次（无单位条目）同样按累计时刻激活并播报。
     */
    private fun updateSurvivalWaves(world: MissionWorld) {
        if (!isSurvival || waves.isEmpty()) return
        if (waveNumber >= waves.size) return
        val wave = waves[waveNumber]
        if (wave.startTimeSeconds * 1000L < elapsedMs) {
            activateWave(wave, world)
            waveNumber++
        }
    }

    /** 波次激活（MissionWave.activate:153-172）：选出生点 → 逐条出生 → 播报 → 解锁/锁定出生点。 */
    private fun activateWave(wave: MissionWaveInfo, world: MissionWorld) {
        if (!hasSpawnPoint) pickWaveSpawnPoint()
        val point = waveSpawnPoint
        if (wave.entries.isNotEmpty() && point == null) {
            _errors.add("波次缺少 attack_point，无法出生: ${wave.rawLine}")
            _events.add(MissionEvent.TriggerError("wave#$waveNumber", "no attack_point for wave"))
        }
        if (point != null) {
            for (entry in wave.entries) {
                val spawnEntry = SpawnEntry(unitType = entry.unitType, count = entry.count)
                repeat(entry.count) {
                    world.spawnUnit(entry.unitType, waveTeam, point.x, point.y, spawnEntry)
                    _events.add(MissionEvent.UnitSpawned(entry.unitType, waveTeam, point.x, point.y, spawnEntry))
                }
            }
        }
        wave.messageText?.let { msg ->
            world.showMessage(msg)
            _events.add(MissionEvent.Message(msg))
        }
        // MissionWave.activate:163-165：未锁定时出生点换下一攻击点。
        if (!spawnLocked) pickWaveSpawnPoint()
        // MissionWave.activate:166-171：lockSpawn 锁定、unlockSpawn 解锁。
        if (wave.lockSpawn) spawnLocked = true
        if (wave.unlockSpawn) spawnLocked = false
    }

    /** 选取出生点（MissionEngine.pickSpawnPoint:734-737）；源码按 waveNumber 确定性随机，任务上下文无随机源，按索引轮换。 */
    private fun pickWaveSpawnPoint() {
        if (attackPoints.isEmpty()) {
            hasSpawnPoint = false
            waveSpawnPoint = null
            return
        }
        waveSpawnPoint = attackPoints[waveNumber % attackPoints.size]
        hasSpawnPoint = true
    }

    /** globalMessage 逐字延迟解析（TriggerExecutor.java:37-48："slow"=18ms，否则为毫秒数；未设置返回 null）。 */
    private fun resolveMessageDelayMs(raw: String?): Int? {
        val s = raw?.trim()?.lowercase() ?: return null
        if (s == "slow") return 18
        return s.toIntOrNull()
    }

    // endregion

    // region —— 触发器激活周期（MissionEngine.updateTriggers:1124-1151 / MapTrigger.shouldActivate:289-339）

    private fun updateTriggers(world: MissionWorld) {
        for (t in triggers) {
            // resetActivationAfter：超时后解除激活（MissionEngine.java:1126-1129）。
            if (t.isActive && t.resetActivationAfterMs != -1L &&
                elapsedMs >= t.activationTimeMs + t.resetActivationAfterMs
            ) {
                t.isActive = false
                t.pendingActivation = false
            }

            // 条件检测：是否满足进入待激活。
            if (!t.isActive && !t.pendingActivation && shouldActivate(t, world)) {
                t.pendingActivation = true
            }

            // 停用链接：满足 deactivatedBy 则停用并标记完成（MissionEngine.java:1133-1137）。
            // 源码 deactivationTriggers.requireAll 默认 false（TriggerFactory:70 只给 activationTriggers 赋值），
            // 停用组按「任一激活即停用」判定。
            if ((t.isActive || t.pendingActivation) && isGroupSatisfied(deactivatorsOf[t.uniqueId], false)) {
                t.isActive = false
                t.pendingActivation = false
                t.hasCompleted = true
            }

            // repeatDelay：重复触发（MissionEngine.java:1138-1140）；repeatCount 限制次数（Factory:67）。
            if (t.isActive && t.repeatDelayMs > 0 && elapsedMs >= t.activationTimeMs + t.repeatDelayMs) {
                if (t.activationCount < t.repeatCount) t.pendingActivation = true
            }

            if (t.pendingActivation) {
                t.pendingActivation = false
                if (t.activationCount >= t.repeatCount) continue
                t.activationTimeMs = elapsedMs
                t.activationCount++
                execute(t, world)
            }
        }
    }

    /** 激活条件（MapTrigger.shouldActivate:289-339）。 */
    private fun shouldActivate(t: MissionTrigger, world: MissionWorld): Boolean {
        // 对齐 MapTrigger.java:292-293：z3(candidate) 初始 false，z2(gate) 初始 true。
        var candidate = false
        var gate = true

        // delay：首次延时（MapTrigger.java:294-301）。
        if (!t.hasCompleted && t.delayMs != -1L) {
            if (elapsedMs >= t.delayMs) {
                t.hasCompleted = true
                candidate = true
            } else {
                gate = false
            }
        }

        // 激活链接组（activationTriggers）：声明了 incomingIds 但无已解析来源时视为门控未满足，
        // 避免 activatedBy 指向不存在触发器时目标被默认 gate=true 自动激活。
        val sources = sourcesOf[t.uniqueId]
        if (isGroupPresent(sources)) {
            if (isGroupSatisfied(sources, t.allToActivate)) {
                candidate = true
            } else {
                gate = false
            }
        } else if (t.incomingIds.isNotEmpty()) {
            gate = false
        }

        // 条件（unitDetect / teamTagDetect）。
        when (t.type) {
            MissionTriggerType.UNIT_DETECT -> {
                val met = detectMet(t, world)
                if (met) candidate = true else gate = false
            }
            MissionTriggerType.TEAM_TAG_DETECT -> {
                val met = teamTagDetectMet(t, world)
                if (met) candidate = true else gate = false
            }
            else -> Unit
        }

        val passes = if (t.allToActivate) candidate && gate else candidate || gate
        if (!passes) {
            t.warmupStartTimeMs = -1
            return false
        }
        // warmup 预热（MapTrigger.java:329-336）。
        if (t.warmupStartTimeMs == -1L) t.warmupStartTimeMs = elapsedMs
        return t.warmupMs <= 0 || elapsedMs >= t.warmupStartTimeMs + t.warmupMs
    }

    private fun isGroupPresent(group: List<MissionTrigger>?): Boolean = group != null && group.isNotEmpty()

    /** TriggerGroup.isSatisfied:28-43：任一激活；requireAll 时需全部激活。 */
    private fun isGroupSatisfied(group: List<MissionTrigger>?, requireAll: Boolean): Boolean {
        if (group.isNullOrEmpty()) return false
        var any = false
        var all = true
        for (g in group) {
            if (g.isActive) any = true else all = false
        }
        return if (requireAll) all else any
    }

    // endregion

    // region —— 条件判定

    /** unitDetect：区域内符合过滤条件的单位计数（UnitCountCondition.checkCount:113-133）。 */
    private fun detectMet(t: MissionTrigger, world: MissionWorld): Boolean {
        val spec = t.detect ?: return true
        var count = 0
        for (u in world.units()) {
            if (!u.isOrderable) continue
            if (u.transported) continue
            if (!regionContains(t.mapObject, u.x, u.y)) continue
            if (spec.teamFilter != null && u.team != spec.teamFilter) continue
            if (spec.unitTypeFilter != null && u.type != spec.unitTypeFilter) continue
            if (!spec.requireAlive && !u.alive) continue
            if (spec.requireBuilding && !u.isBuilding) continue
            if (spec.requireUpgradedBuilding && (!u.isBuilding || !u.canBuildUnits)) continue
            if (spec.requireAir && !u.onResourcePool) continue
            if (spec.requireIdle && !u.isIdle) continue
            if (spec.requiredUpgradeLevel != -1 && u.upgradeLevel != spec.requiredUpgradeLevel) continue
            if (spec.requireMobile && !u.canMove) continue
            if (spec.requireNoAttack && u.queueCount > 0) continue
            if (spec.requireCanAttack && !u.canAttack) continue
            if (spec.requireAntiAir && (!u.canAttack || !u.canAttackAir)) continue
            if (spec.requireNotTransporting && u.transportingCount > 0) continue
            if (spec.requiredTag != null && u.tags.none { it.equals(spec.requiredTag, ignoreCase = true) }) continue
            count++
        }
        return count >= spec.minUnits && (spec.maxUnits == null || count <= spec.maxUnits!!)
    }

    /** teamTagDetect：队伍标签是否包含目标标签（TeamTagDetectCondition.isMet:41-46）。 */
    private fun teamTagDetectMet(t: MissionTrigger, world: MissionWorld): Boolean {
        val team = t.team ?: return false
        val tag = t.teamTag ?: return false
        return world.teamHasTag(team, tag)
    }

    // endregion

    // region —— 动作执行（TriggerExecutor.execute:23-213）

    private fun execute(t: MissionTrigger, world: MissionWorld) {
        t.isActive = true
        _events.add(MissionEvent.TriggerActivated(t.uniqueId, t.type, t.name, t.activationCount))

        // globalMessage（TriggerExecutor.java:34-55）。
        t.globalMessage?.let { msg ->
            world.showMessage(msg)
            _events.add(MissionEvent.Message(msg, resolveMessageDelayMs(t.messageDelayPerChar), t.messageTextColor))
        }

        when (t.type) {
            MissionTriggerType.OBJECTIVE -> {
                val obj = objectives.firstOrNull { it.id == t.uniqueId }
                if (obj != null && !obj.completed) {
                    obj.completed = true
                    _events.add(MissionEvent.ObjectiveStateChange(obj.id, obj.text, completed = true))
                }
            }
            MissionTriggerType.MOVE_CAMERA -> {
                // Executor:94-99 仅 centerViewpoint(x,y)，不带缩放。
                world.centerCamera(t.centerX, t.centerY, null)
                _events.add(MissionEvent.CameraMove(t.centerX, t.centerY, null))
            }
            MissionTriggerType.UNIT_ADD -> executeUnitAdd(t, world)
            MissionTriggerType.CHANGE_CREDITS -> executeChangeCredits(t, world)
            MissionTriggerType.TEAM_TAGS -> executeTeamTags(t, world)
            MissionTriggerType.MOVE -> executeMove(t, world)
            MissionTriggerType.UNIT_REMOVE -> executeUnitRemove(t, world)
            MissionTriggerType.UNIT_DETECT, MissionTriggerType.TEAM_TAG_DETECT,
            MissionTriggerType.MAP_TEXT, MissionTriggerType.BASIC, MissionTriggerType.UNKNOWN -> Unit
        }
    }

    /** unitAdd：在触发器位置按 spawnUnits 生成单位（TriggerExecutor.java:100-118；UnitSpawner.java:213-459）。 */
    private fun executeUnitAdd(t: MissionTrigger, world: MissionWorld) {
        val baseTeam = t.team
        if (baseTeam == null) {
            recordError(t, "No team set, cannot spawn")
            return
        }
        if (t.spawnEntries.isEmpty()) {
            recordError(t, "No valid unit list to spawn")
            return
        }
        var spawnedTotal = 0
        for (entry in t.spawnEntries) {
            // 队伍解析（UnitSpawner.java:304-323）：neutralTeam→TEAM_ALL；aggressiveTeam→TEAM_UNKNOWN；
            // setToTeamOfLastAttacker 需要源单位的 unitTarget1；任务上下文无源单位，按源码 305-307 跳过并记错误。
            val team = when {
                entry.neutralTeam -> MissionTeams.ALL
                entry.aggressiveTeam -> MissionTeams.UNKNOWN
                entry.setToTeamOfLastAttacker -> {
                    recordError(t, "setToTeamOfLastAttacker: no source unit in mission context, entry skipped")
                    continue
                }
                else -> baseTeam
            }
            val sx = t.centerX + entry.offsetX
            val sy = t.centerY + entry.offsetY
            // maxSpawnLimit：跨条目累计出生上限（UnitSpawner.java:227/315，计数器 var12 在 spawnQueue 循环外声明）；
            // spawnChance 掷骰依赖源单位种子随机，任务上下文无随机源，未做掷骰（字段保留供模拟器接线）。
            repeat(entry.count) {
                if (spawnedTotal >= entry.maxSpawnLimit) {
                    recordError(t, "maxSpawnLimit reached for ${entry.unitType} (${entry.maxSpawnLimit})")
                    return@repeat
                }
                world.spawnUnit(entry.unitType, team, sx, sy, entry)
                _events.add(MissionEvent.UnitSpawned(entry.unitType, team, sx, sy, entry))
                spawnedTotal++
            }
        }
    }

    /** changeCredits：set / add 资金（TriggerExecutor.java:119-133）。 */
    private fun executeChangeCredits(t: MissionTrigger, world: MissionWorld) {
        val team = t.team ?: run { recordError(t, "Team not set for changeCredits"); return }
        val setAbs = t.raw["set"]?.trim()?.toIntOrNull()
        val add = t.raw["add"]?.trim()?.toIntOrNull()
        if (setAbs != null) world.setCredits(team, setAbs)
        if (add != null) world.addCredits(team, add)
        _events.add(MissionEvent.CreditsChanged(team, add ?: 0, setAbs))
    }

    /** teamTags：addTeamTags / removeTeamTags（TriggerExecutor.java:134-148）。 */
    private fun executeTeamTags(t: MissionTrigger, world: MissionWorld) {
        val team = t.team ?: run { recordError(t, "Team not set for event_teamTags"); return }
        val added = splitCsv(t.raw["addTeamTags"])
        val removed = splitCsv(t.raw["removeTeamTags"])
        added.forEach { world.addTeamTag(team, it) }
        removed.forEach { world.removeTeamTag(team, it) }
        _events.add(MissionEvent.TeamTagsChanged(team, added, removed))
    }

    /** move：命令区域内队伍单位移动到 target 点；unload 时命令运输卸载（TriggerExecutor.java:173-211）。 */
    private fun executeMove(t: MissionTrigger, world: MissionWorld) {
        val targetId = t.raw["target"] ?: run { recordError(t, "Move trigger has no target id"); return }
        val target = findPoint(targetId) ?: run {
            recordError(t, "Move trigger: Cannot find target for: $targetId")
            return
        }
        val team = t.team ?: run { recordError(t, "Team not set map trigger: ${t.name}"); return }
        // 源码 OrderableUnit 转型过滤（Executor:178-185）；非可下令单位不进入选择集。
        val selected = world.units().filter {
            it.isOrderable && it.team == team && regionContains(t.mapObject, it.x, it.y) && isEligible(t, it)
        }
        selected.forEach { world.orderMove(it, target.x, target.y) }
        _events.add(MissionEvent.MoveOrder(team, target.x, target.y, selected.size))
        // 源码卸载只判 canTransportUnits()（Executor:200-208），不判舱内是否已有载员。
        if (t.raw["unload"] != null) {
            selected.filter { it.canTransportUnits }.forEach { world.unload(it) }
        }
    }

    /** unitRemove：移除区域内符合条件的单位（TriggerExecutor.java:151-167）。 */
    private fun executeUnitRemove(t: MissionTrigger, world: MissionWorld) {
        val victims = world.units().filter {
            it.isOrderable && regionContains(t.mapObject, it.x, it.y) && isEligible(t, it)
        }
        victims.forEach {
            world.removeUnit(it)
            _events.add(MissionEvent.UnitRemoved(it.team, it.x, it.y))
        }
    }

    // endregion

    // region —— 胜负判定（MissionEngine.update:1004-1053 / matchesWaveMode:1073-1099）

    private fun evaluateMission(world: MissionWorld) {
        if (winCondition == MissionWinMode.NONE && defeatCondition == MissionWinMode.NONE) return
        val player = world.playerTeamId()

        // 胜利 z2：无敌方匹配胜利模式（MissionEngine.java:1016-1028）。
        val victory = when (winCondition) {
            // 原版对缺失/非法 winCondition 直接抛 MapLoadException（MissionEngine.java:368-395）；
            // 这里采取不中断装载的容错口径，但绝不能把 UNKNOWN 当成「无敌人匹配」而首帧判胜。
            MissionWinMode.NONE, MissionWinMode.UNKNOWN -> false
            MissionWinMode.REQUIRED_OBJECTIVES ->
                objectives.isNotEmpty() && objectives.all { it.completed }
            else -> world.units().none { world.isEnemyTeam(it.team) && matchesWaveMode(winCondition, it) }
        }

        // 失败 z3：无敌方（己方）匹配失败模式（MissionEngine.java:1029-1043）。
        val defeat = when (defeatCondition) {
            MissionWinMode.NONE, MissionWinMode.REQUIRED_OBJECTIVES, MissionWinMode.UNKNOWN -> false
            else -> world.units().none { world.isAlliedTeam(it.team) && matchesWaveMode(defeatCondition, it) }
        }

        // 结束顺序（MissionEngine.java:1044-1053）：先判失败（z3 && !z2），z2 胜利优先。
        when {
            victory -> {
                status = MissionStatus.VICTORY
                _events.add(MissionEvent.MissionVictory(winCondition.name))
            }
            defeat -> {
                status = MissionStatus.DEFEAT
                _events.add(MissionEvent.MissionDefeat(defeatCondition.name))
            }
            else -> Unit
        }
    }

    /**
     * matchesWaveMode:1073-1099 字段判定。前置：可下令、存活、未被排除、模式非 none。
     */
    private fun matchesWaveMode(mode: MissionWinMode, u: MissionUnit): Boolean {
        if (!u.isOrderable || !u.alive || u.excludedFromDefeatCheck || mode == MissionWinMode.NONE) return false
        return when (mode) {
            MissionWinMode.ALL_UNITS_AND_BUILDINGS -> true
            MissionWinMode.ALL_BUILDINGS -> u.isBuilding
            MissionWinMode.COMMAND_CENTER -> u.isCommandCenter || u.isTargetable
            MissionWinMode.MAIN_BUILDINGS ->
                u.isBuilding && u.canBuildUnits && !u.isTurretFactory && !u.isResourceExtractor
            MissionWinMode.NO_CONSTRUCTION_OR_TECH -> u.canBuildUnits || u.canMove
            MissionWinMode.REQUIRED_OBJECTIVES -> false
            MissionWinMode.NONE, MissionWinMode.UNKNOWN -> false
        }
    }

    // endregion

    // region —— 解析辅助

    private fun parseTrigger(obj: MapObjectInfo, seenIds: HashMap<String, Int>): MissionTrigger {
        val type = MissionTriggerType.fromTypeName(obj.type)
        // rawId：description("id") 兜底 name（TriggerFactory.java:29-32）。
        val rawId = obj.prop("id") ?: obj.name.ifEmpty { "NULL" }
        val dup = seenIds[rawId.lowercase()] ?: 0
        seenIds[rawId.lowercase()] = dup + 1
        val uniqueId = if (dup == 0) rawId else "${rawId}_$dup"

        val team = obj.prop("team")?.trim()?.toIntOrNull()
        val delayMs = parseMillis(obj.prop("delay"), -1L)
        val repeatDelayMs = parseMillis(obj.prop("repeatDelay"), -1L)
        val repeatCount = obj.prop("repeatCount")?.trim()?.toIntOrNull() ?: Int.MAX_VALUE
        val resetMs = parseMillis(obj.prop("resetActivationAfter"), -1L)
        val warmupMs = parseMillis(obj.prop("warmup"), -1L)
        val allToActivate = obj.prop("allToActivate") == "true"
        val text = obj.prop("text")
        val globalMessage = obj.prop("globalMessage")

        val activateIds = splitCsv(obj.prop("activateIds") ?: obj.prop("alsoActivate"))
        val incomingIds = splitCsv(obj.prop("whenActivatedIds") ?: obj.prop("activatedBy"))
        val deactivateIds = splitCsv(obj.prop("deactivatedBy"))

        val detect = if (type == MissionTriggerType.UNIT_DETECT) parseDetect(obj, team) else null
        val teamTag = obj.prop("teamTag")
        val spawnEntries = if (type == MissionTriggerType.UNIT_ADD) parseSpawnUnits(obj.prop("spawnUnits"), obj.name) else emptyList()

        // 展示/播报附加属性（TriggerFactory.java:73-96 / TriggerExecutor.java:37-67）。
        val textOffsetX = obj.prop("textOffsetX")?.trim()?.toFloatOrNull() ?: 0f
        val textOffsetY = obj.prop("textOffsetY")?.trim()?.toFloatOrNull() ?: 0f
        val textColor = parseColorOrNull(obj.prop("textColor"))
        val textSize = obj.prop("textSize")?.trim()?.toIntOrNull()
        val arrowStyle = obj.prop("style")?.trim()?.equals("arrow", ignoreCase = true) == true
        val messageDelayPerChar = obj.prop("globalMessage_delayPerChar")
        val messageTextColor = parseColorOrNull(obj.prop("globalMessage_textColor"))
        val debugMessage = obj.prop("debugMessage")
        val showOnMap = obj.prop("showOnMap") == "true"

        // 源码 TeamTagDetectCondition.create:35-39：team 或 teamTag 缺失抛 MapLoadException；
        // 这里保留触发器并记入错误表，不中断装载。
        if (type == MissionTriggerType.TEAM_TAG_DETECT && (team == null || teamTag.isNullOrEmpty())) {
            _errors.add("teamTagDetect 缺少 team/teamTag: ${obj.name}")
        }
        if (type == MissionTriggerType.UNKNOWN) {
            _errors.add("未知触发器类型: ${obj.name} (type=${obj.type})")
        }

        return MissionTrigger(
            rawId = rawId,
            uniqueId = uniqueId,
            name = obj.name,
            type = type,
            team = team,
            mapObject = obj,
            delayMs = delayMs,
            repeatDelayMs = repeatDelayMs,
            repeatCount = repeatCount,
            resetActivationAfterMs = resetMs,
            warmupMs = warmupMs,
            allToActivate = allToActivate,
            text = text,
            globalMessage = globalMessage,
            centerX = centerOf(obj).first,
            centerY = centerOf(obj).second,
            detect = detect,
            teamTag = teamTag,
            spawnEntries = spawnEntries,
            activateIds = activateIds,
            incomingIds = incomingIds,
            deactivateIds = deactivateIds,
            raw = obj.properties,
            textOffsetX = textOffsetX,
            textOffsetY = textOffsetY,
            textColor = textColor,
            textSize = textSize,
            arrowStyle = arrowStyle,
            messageDelayPerChar = messageDelayPerChar,
            messageTextColor = messageTextColor,
            debugMessage = debugMessage,
            showOnMap = showOnMap,
        )
    }

    /** 矩形中心（MapTrigger.getCenterX/Y:199-206 → RectF.d/e:64-70）；零宽高点对象中心即其坐标。 */
    private fun centerOf(obj: MapObjectInfo): Pair<Float, Float> =
        obj.x + obj.width / 2f to obj.y + obj.height / 2f

    /** 颜色解析：#RRGGBB / #AARRGGBB 十六进制；失败返回 null（对齐 MapTrigger.getColor 的宽容失败）。 */
    private fun parseColorOrNull(text: String?): Int? {
        val raw = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val hex = raw.removePrefix("#")
        val v = hex.toLongOrNull(16) ?: return null
        return when (hex.length) {
            6 -> (0xFF000000L or v).toInt()
            8 -> v.toInt()
            else -> null
        }
    }

    private fun parseDetect(obj: MapObjectInfo, teamFilter: Int?): UnitDetectSpec {
        val maxUnits = obj.prop("maxUnits")?.trim()?.toIntOrNull()
        // 源码 UnitCountCondition.java:69-73：存在 maxCount 时 minCount 默认 0，否则默认 1。
        val minUnits = obj.prop("minUnits")?.trim()?.toIntOrNull() ?: if (maxUnits != null) 0 else 1
        return UnitDetectSpec(
            minUnits = minUnits,
            maxUnits = maxUnits,
            teamFilter = teamFilter,
            unitTypeFilter = obj.prop("unitType"),
            requireBuilding = obj.prop("onlyBuildings") == "true",
            requireUpgradedBuilding = obj.prop("onlyMainBuildings") == "true",
            requireAir = obj.prop("onlyOnResourcePool") == "true",
            requireIdle = obj.prop("onlyIdle") == "true",
            requiredUpgradeLevel = obj.prop("onlyTechLevel")?.trim()?.toIntOrNull() ?: -1,
            requireMobile = obj.prop("onlyBuilders") == "true",
            requireNoAttack = obj.prop("onlyEmptyQueue") == "true",
            requireCanAttack = obj.prop("onlyAttack") == "true",
            requireAntiAir = obj.prop("onlyAttackAir") == "true",
            requireNotTransporting = obj.prop("onlyIfEmpty") == "true",
            requiredTag = obj.prop("onlyWithTag"),
            requireAlive = obj.prop("includeIncomplete") == "true",
        )
    }

    /**
     * 解析 spawnUnits（UnitSpawner.java:55-170）：逗号分隔，条目 `name*count(option=val,...)`。
     * 括号内选项落地为 [SpawnEntry] 强类型字段；无法在任务上下文求值的选项（掷骰/占位/对齐）
     * 保留字段供 Simulator 侧落地。
     */
    private fun parseSpawnUnits(text: String?, contextName: String): List<SpawnEntry> {
        if (text == null || text.isBlank() || text.equals("NONE", ignoreCase = true)) return emptyList()
        return splitTopLevel(text).map { entry ->
            var body = entry
            var options = ""
            val parenOpen = body.indexOf('(')
            if (parenOpen >= 0 && body.endsWith(")")) {
                options = body.substring(parenOpen + 1, body.length - 1)
                body = body.substring(0, parenOpen)
            }
            val parts = body.split("*")
            val name = parts[0].trim()
            val count = parts.getOrElse(1) { "1" }.trim().toIntOrNull() ?: 1
            val opts = parseSpawnOptions(options)

            val neutral = opts["neutralteam"]?.lowercase() == "true"
            val lastAttacker = opts["settoteamoflastattacker"]?.lowercase() == "true"
            val aggressive = opts["aggressiveteam"]?.lowercase() == "true"
            // 源码 UnitSpawner.java:162-169：三种队伍互斥组合抛 ConfigParseException。
            if ((lastAttacker && neutral) || (aggressive && neutral) || (aggressive && lastAttacker)) {
                _errors.add("unitAdd 队伍选项互斥冲突: $contextName ($name)")
            }
            // 上下文相关选项依赖单位引用/逻辑布尔块，任务上下文无源单位，记录为未支持而非静默忽略。
            for (unsupported in listOf("addresources", "spawnsource", "copywaypointsfrom")) {
                if (opts.containsKey(unsupported)) {
                    _errors.add("unitAdd 选项未在任务上下文支持: $contextName ($name): $unsupported")
                }
            }

            val offsetRandomXY = opts["offsetrandomxy"]?.toFloatOrNull() ?: 0f
            SpawnEntry(
                unitType = name,
                count = count,
                neutralTeam = neutral,
                setToTeamOfLastAttacker = lastAttacker,
                aggressiveTeam = aggressive,
                spawnChance = opts["spawnchance"]?.toFloatOrNull() ?: 1.0f,
                maxSpawnLimit = opts["maxspawnlimit"]?.toIntOrNull() ?: Int.MAX_VALUE,
                techLevel = opts["techlevel"]?.toIntOrNull() ?: -1,
                gridAlign = opts["gridalign"]?.lowercase() == "true",
                skipIfOverlapping = opts["skipifoverlapping"]?.lowercase() == "true",
                falling = opts["falling"]?.lowercase() == "true",
                offsetX = opts["offsetx"]?.toFloatOrNull() ?: 0f,
                offsetY = opts["offsety"]?.toFloatOrNull() ?: 0f,
                offsetRandomX = opts["offsetrandomx"]?.toFloatOrNull() ?: offsetRandomXY,
                offsetRandomY = opts["offsetrandomy"]?.toFloatOrNull() ?: offsetRandomXY,
                offsetDir = opts["offsetdir"]?.toFloatOrNull() ?: 0f,
                offsetRandomDir = opts["offsetrandomdir"]?.toFloatOrNull() ?: 0f,
                offsetHeight = opts["offsetheight"]?.toFloatOrNull() ?: 0f,
                transportedUnitsToTransfer = opts["transferredunitstotransfer"]?.toIntOrNull() ?: 0,
                alwaysStartDirAtZero = opts["alwaysstartdiratzero"]?.lowercase() == "true" ||
                    opts["alwaystartdiratzero"]?.lowercase() == "true",
                rawOptions = options,
            )
        }
    }

    /** 按顶层逗号拆 spawnUnits（括号内 option=val 的逗号不拆）。 */
    private fun splitTopLevel(text: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        val sb = StringBuilder()
        for (ch in text) {
            when {
                ch == '(' -> { depth++; sb.append(ch) }
                ch == ')' -> { if (depth > 0) depth--; sb.append(ch) }
                ch == ',' && depth == 0 -> { out.add(sb.toString().trim()); sb.clear() }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString().trim())
        return out.filter { it.isNotEmpty() }
    }

    /** 括号内 `key=val` 选项表（UnitSpawner.java:92-158），键名小写化。 */
    private fun parseSpawnOptions(options: String): Map<String, String> {
        if (options.isBlank()) return emptyMap()
        val out = HashMap<String, String>()
        for (pair in options.split(",")) {
            val eq = pair.indexOf('=')
            if (eq < 0) continue
            val k = pair.substring(0, eq).trim().lowercase()
            val v = pair.substring(eq + 1).trim()
            out[k] = v
        }
        return out
    }

    /** 时间解析：支持 "500ms" / "2s" / "1200"（MapTrigger.getMilliseconds:117-138）。 */
    private fun parseMillis(text: String?, fallback: Long): Long {
        if (text == null) return fallback
        val t = text.trim()
        if (t.isEmpty()) return fallback
        val multiplier = when {
            t.endsWith("ms", ignoreCase = true) -> 1.0
            t.endsWith("s", ignoreCase = true) -> 1000.0
            else -> 1.0
        }
        val num = if (multiplier == 1.0) t else t.dropLast(if (t.endsWith("ms", ignoreCase = true)) 2 else 1)
        return num.trim().toDoubleOrNull()?.let { (it * multiplier).toLong() } ?: fallback
    }

    private fun splitCsv(text: String?): List<String> =
        text?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /**
     * 解析 survivalWaves 文本（MissionWave.java:49-146；累计时刻见 MissionEngine.loadSurvivalWaves:717-718）。
     * 行格式：`+mm:ss 播报文字 [选项:lockSpawn...] - 数量 单位类型, ...`；`!播报文字` 为纯提示行。
     * 解析失败记入错误表；波次到点出生由 [updateSurvivalWaves] 推进。
     */
    private fun parseSurvivalWaves(text: String): List<MissionWaveInfo> {
        val raw = ArrayList<MissionWaveInfo>()
        for (rawLine in text.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("+") -> {
                    val m = Regex("\\+([^ ]*)([^\\[-]*)(\\[(.*?)\\])? *(-.*)?").matchEntire(line)
                    if (m == null) {
                        _errors.add("未知波次行: $line")
                        continue
                    }
                    val timeSeconds = parseWaveTime(m.groupValues[1], line)
                    val message = m.groupValues[2].trim().ifEmpty { null }
                    val optionsRaw = m.groupValues[4]
                    var lockSpawn = false
                    var unlockSpawn = false
                    var noTimer = false
                    if (optionsRaw.isNotEmpty()) {
                        for (opt in optionsRaw.split(":")) {
                            when (opt.trim().lowercase()) {
                                "lockspawn" -> lockSpawn = true
                                "unlockspawn" -> unlockSpawn = true
                                "notimer" -> noTimer = true
                                "paused", "win" -> Unit
                                else -> _errors.add("未知波次选项 '$opt' in: $line")
                            }
                        }
                    }
                    raw.add(MissionWaveInfo(
                        timeSeconds = timeSeconds,
                        startTimeSeconds = timeSeconds,
                        messageText = message,
                        lockSpawn = lockSpawn,
                        unlockSpawn = unlockSpawn,
                        noTimer = noTimer,
                        entries = parseWaveUnits(m.groupValues[5], line),
                        rawLine = line,
                    ))
                }
                line.startsWith("!") -> {
                    val msg = Regex("\\!(.*)").matchEntire(line)?.groupValues?.get(1)?.trim()
                    raw.add(MissionWaveInfo(
                        timeSeconds = 0, startTimeSeconds = 0, messageText = msg, lockSpawn = false,
                        unlockSpawn = false, noTimer = false, entries = emptyList(), rawLine = line,
                    ))
                }
                else -> _errors.add("未知波次格式: $line")
            }
        }
        // MissionEngine.loadSurvivalWaves:717-718：startTimeSeconds = 上一波 startTimeSeconds + 本波 timeSeconds。
        var cumulative = 0
        return raw.map { wave ->
            cumulative += wave.timeSeconds
            wave.copy(startTimeSeconds = cumulative)
        }
    }

    private fun parseWaveTime(raw: String, line: String): Int {
        val parts = raw.trim().split(":")
        return try {
            when (parts.size) {
                1 -> parts[0].trim().toInt()
                2 -> parts[1].trim().toInt() + parts[0].trim().toInt() * 60
                else -> throw IllegalArgumentException("time format")
            }
        } catch (e: Exception) {
            _errors.add("波次时间解析失败: $line (${e.message})")
            0
        }
    }

    private fun parseWaveUnits(unitsRaw: String?, line: String): List<MissionWaveEntry> {
        if (unitsRaw.isNullOrBlank()) return emptyList()
        var s = unitsRaw.trim()
        if (s.startsWith("-")) s = s.substring(1)
        val out = ArrayList<MissionWaveEntry>()
        for (chunk in s.split(",")) {
            val c = chunk.trim()
            if (c.isEmpty()) continue
            val sp = c.indexOf(" ")
            if (sp < 0) {
                _errors.add("未知波次单位格式 '$c' in: $line")
                continue
            }
            val count = c.substring(0, sp).trim().toIntOrNull()
            if (count == null) {
                _errors.add("波次单位数量解析失败: '$c' in: $line")
                continue
            }
            out.add(MissionWaveEntry(unitType = c.substring(sp + 1).trim(), count = count))
        }
        return out
    }

    /**
     * 区域包含（MapObject.containsUnitPosition:230-232 → RectF.b:107-109）。
     * 矩形为半开区间 [left,right) × [top,bottom)：右/下边界上的点不算包含；
     * 普通游戏不做世界坐标缩放（TileMap.java:705-712）；TMX y 为 top-left，不做 y-height 翻转。
     * 零宽/高对象（点对象）在源码中为退化矩形，包含判定恒为 false（其位置经 getCenterX/Y 取中心使用）。
     */
    private fun regionContains(obj: MapObjectInfo, x: Float, y: Float): Boolean {
        if (obj.width <= 0f || obj.height <= 0f) return false
        val left = obj.x
        val top = obj.y
        val right = obj.x + obj.width
        val bottom = obj.y + obj.height
        return x >= left && x < right && y >= top && y < bottom
    }

    /** 单位资格（MapTrigger.isUnitEligible:277-286）：队伍匹配 + onlyIfEmpty 排除已运输。 */
    private fun isEligible(t: MissionTrigger, u: MissionUnit): Boolean {
        if (t.team != null && u.team != t.team) return false
        if (t.raw["onlyIfEmpty"] != null && u.transportingCount > 0) return false
        return true
    }

    private fun recordError(t: MissionTrigger, message: String) {
        _errors.add("${t.name} (id:${t.rawId}): $message")
        _events.add(MissionEvent.TriggerError(t.uniqueId, message))
    }

    // endregion
}
