package com.rwmodstudio.feature.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 线路 F2 测试：EngineMission 地图任务 / 触发器运行时。
 * 纯 JVM（kotlin.test），不依赖 android.*；世界状态由 [MockWorld] 模拟。
 * 真实地图缺失时按通用约定跳过（参照 EngineMapTest）。
 */
class EngineMissionTest {

    private data class SpawnCall(val type: String, val team: Int, val x: Float, val y: Float, val entry: SpawnEntry)
    private data class MoveCall(val unitId: String, val x: Float, val y: Float)

    /** 记录所有回调的模拟世界。 */
    private class MockWorld(var playerTeam: Int = 0) : MissionWorld {
        override fun playerTeamId(): Int = playerTeam
        val units = mutableListOf<MissionUnit>()

        init {
            // 占位己方机动单位：避免空世界在默认失败条件下立即判负（真实任务世界由 Simulator 填充单位）。
            units.add(MissionUnit("allyHolder", "holder", team = playerTeam, x = -9000f, y = -9000f))
        }
        val spawned = mutableListOf<SpawnCall>()
        val removed = mutableListOf<String>()
        val teamChanges = mutableListOf<Pair<String, Int>>()
        val activeFlags = mutableListOf<Pair<String, Boolean>>()
        val aiFlags = mutableListOf<Pair<String, Boolean>>()
        val rotationSpeeds = mutableListOf<Pair<String, Float>>()
        val falls = mutableListOf<String>()
        val creditsSet = mutableListOf<Pair<Int, Int>>()
        val creditsAdd = mutableListOf<Pair<Int, Int>>()
        val moves = mutableListOf<MoveCall>()
        val unloads = mutableListOf<String>()
        val teamTags = mutableListOf<Pair<Int, String>>()
        val teamTagRemoves = mutableListOf<Pair<Int, String>>()
        val messages = mutableListOf<String>()
        val briefings = mutableListOf<Pair<String, String>>()
        val camera = mutableListOf<Triple<Float, Float, Int?>>()
        val tagState = mutableMapOf<Int, MutableSet<String>>()

        override fun units(): List<MissionUnit> = units
        override fun spawnUnit(type: String, team: Int, x: Float, y: Float, entry: SpawnEntry) {
            spawned.add(SpawnCall(type, team, x, y, entry))
            units.add(MissionUnit(id = "spawn#${spawned.size}", type = type, team = team, x = x, y = y))
        }
        override fun removeUnit(unit: MissionUnit) {
            removed.add(unit.id)
            units.removeIf { it.id == unit.id }
        }
        override fun setUnitTeam(unit: MissionUnit, team: Int) {
            teamChanges += unit.id to team
            units.replaceAll { if (it.id == unit.id) it.copy(team = team) else it }
        }
        override fun setUnitActive(unit: MissionUnit, active: Boolean) {
            activeFlags += unit.id to active
        }
        override fun setUnitAiControlled(unit: MissionUnit, ai: Boolean) {
            aiFlags += unit.id to ai
        }
        override fun setUnitRotationSpeed(unit: MissionUnit, speed: Float) {
            rotationSpeeds += unit.id to speed
        }
        override fun startFalling(unit: MissionUnit) {
            falls += unit.id
        }
        override fun addCredits(team: Int, amount: Int) {
            creditsAdd += team to amount
        }
        override fun setCredits(team: Int, amount: Int) {
            creditsSet += team to amount
        }
        override fun orderMove(unit: MissionUnit, x: Float, y: Float) {
            moves += MoveCall(unit.id, x, y)
        }
        override fun unload(unit: MissionUnit) {
            unloads += unit.id
        }
        override fun addTeamTag(team: Int, tag: String) {
            teamTags += team to tag
        }
        override fun removeTeamTag(team: Int, tag: String) {
            teamTagRemoves += team to tag
        }
        override fun teamHasTag(team: Int, tag: String): Boolean =
            tagState[team]?.any { it.equals(tag, ignoreCase = true) } == true
        override fun showMessage(text: String) {
            messages += text
        }
        override fun showBriefing(title: String, text: String) {
            briefings += title to text
        }
        override fun centerCamera(x: Float, y: Float, zoom: Int?) {
            camera += Triple(x, y, zoom)
        }
    }

    private fun objectXml(
        id: String,
        type: String?,
        x: Float,
        y: Float,
        w: Float = 40f,
        h: Float = 40f,
        name: String = id,
        props: List<Pair<String, String>> = emptyList(),
    ): String {
        val propsXml = if (props.isEmpty()) "" else buildString {
            append("<properties>")
            props.forEach { (k, v) -> append("<property name=\"$k\" value=\"$v\"/>") }
            append("</properties>")
        }
        val typeAttr = type?.let { "type=\"$it\"" } ?: ""
        return "<object id=\"$id\" name=\"$name\" $typeAttr x=\"$x\" y=\"$y\" width=\"$w\" height=\"$h\">$propsXml</object>"
    }

    private fun buildMap(objects: List<String>, w: Int = 20, h: Int = 20): EngineMap {
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="$w" height="$h" tilewidth="20" tileheight="20">
             <objectgroup name="Triggers">
              ${objects.joinToString("\n              ")}
             </objectgroup>
            </map>
        """.trimIndent()
        return EngineMapLoader.parse(tmx, null, null).map
    }

    // region —— map_info / team_info 读取

    @Test
    fun parsesMapInfoAndTeamInfo() {
        val objs = listOf(
            objectXml("map_info", null, 0f, 0f, name = "map_info", props = listOf(
                "type" to "mission",
                "winCondition" to "requiredObjectives",
                "introText" to "Destroy the base",
                "fog" to "los",
                "shareFogWithAllies" to "true",
                "loseCondition" to "commandCenter",
            )),
            objectXml("t0", "team_info", 0f, 0f, props = listOf("team" to "0", "credits" to "500")),
            objectXml("t1", "team_info", 0f, 0f, props = listOf("team" to "1", "basicAI" to "", "allyGroup" to "2")),
        )
        val mission = EngineMission(buildMap(objs))

        assertEquals("mission", mission.mapType)
        assertEquals(MissionWinMode.REQUIRED_OBJECTIVES, mission.winCondition)
        assertEquals("Destroy the base", mission.introText)
        assertEquals(FogMode.LOS, mission.fogMode)
        assertTrue(mission.shareFogWithAllies)
        assertEquals("commandCenter", mission.loseCondition)
        assertEquals(MissionWinMode.COMMAND_CENTER, mission.defeatCondition)
        assertEquals(2, mission.teamInfos.size)
        assertEquals(0, mission.teamInfos[0].team)
        assertEquals(500, mission.teamInfos[0].credits)
        assertTrue(mission.teamInfos[1].basicAI)
        assertEquals(2, mission.teamInfos[1].allyGroup)
        assertEquals(0, mission.objectives.size)
    }

    // endregion

    // region —— 静态标记：set_team / AI 开关

    @Test
    fun setTeamMarkerChangesTeamOfUnitsInRegion() {
        val objs = listOf(
            objectXml("st", "set_team", 100f, 100f, 40f, 40f, props = listOf("team" to "2")),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 110f, y = 110f))
        world.units.add(MissionUnit("u2", "tank", team = 1, x = 500f, y = 500f))

        mission.applyStaticMarkers(world)

        assertEquals(listOf("u1" to 2), world.teamChanges)
    }

    @Test
    fun aiMarkersSetActiveAndAiFlags() {
        val objs = listOf(
            objectXml("a1", "ai_allow_full_use", 0f, 0f, 40f, 40f, props = emptyList()),
            objectXml("a2", "disable_unit_ai", 200f, 0f, 40f, 40f, props = emptyList()),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 10f, y = 10f))
        world.units.add(MissionUnit("u2", "tank", team = 1, x = 210f, y = 10f))

        mission.applyStaticMarkers(world)

        assertEquals(listOf("u1" to false), world.activeFlags)
        assertEquals(listOf("u2" to true), world.aiFlags)
    }

    @Test
    fun rotateAndFallMarkersApplied() {
        val objs = listOf(
            objectXml("r1", "rotate", 0f, 0f, 40f, 40f, props = listOf("dir" to "90")),
            objectXml("f1", "fall", 200f, 0f, 40f, 40f, props = emptyList()),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 10f, y = 10f))
        world.units.add(MissionUnit("u2", "tank", team = 1, x = 210f, y = 10f))

        mission.applyStaticMarkers(world)

        assertEquals(listOf("u1" to 90f), world.rotationSpeeds)
        assertEquals(listOf("u2"), world.falls)
    }

    // endregion

    // region —— unitAdd / unitRemove

    @Test
    fun unitAddSpawnsConfiguredUnits() {
        val objs = listOf(
            objectXml("sp", "unitAdd", 300f, 200f, props = listOf(
                "team" to "1",
                "spawnUnits" to "tank*2, helicopter*1",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()

        mission.tick(world, 16)

        assertEquals(3, world.spawned.size)
        assertEquals("tank", world.spawned[0].type)
        assertEquals(1, world.spawned[0].team)
        assertEquals("tank", world.spawned[1].type)
        assertEquals("helicopter", world.spawned[2].type)
        val events = mission.drainEvents()
        assertTrue(events.any { it is MissionEvent.UnitSpawned })
        assertTrue(events.any { it is MissionEvent.TriggerActivated && it.type == MissionTriggerType.UNIT_ADD })
    }

    @Test
    fun unitAddWithoutTeamRecordsErrorAndDoesNotSpawn() {
        val objs = listOf(
            objectXml("sp", "unitAdd", 300f, 200f, props = listOf("spawnUnits" to "tank*1")),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        assertEquals(0, world.spawned.size)
        assertTrue(mission.errors.any { it.contains("No team") })
    }

    @Test
    fun unitRemoveRemovesUnitsInRegionOnly() {
        val objs = listOf(
            objectXml("rm", "unitRemove", 100f, 100f, 40f, 40f, props = listOf("team" to "1")),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 110f, y = 110f))
        world.units.add(MissionUnit("u2", "tank", team = 1, x = 500f, y = 500f))

        mission.tick(world, 16)

        assertEquals(listOf("u1"), world.removed)
        assertTrue(world.units.none { it.id == "u1" })
        assertTrue(world.units.any { it.id == "u2" })
    }

    // endregion

    // region —— unitDetect 区域触发

    @Test
    fun unitDetectActivatesWhenCountWithinRange() {
        val objs = listOf(
            objectXml("det", "unitDetect", 100f, 100f, 40f, 40f, props = listOf(
                "team" to "1",
                "minUnits" to "1",
                "unitType" to "tank",
                "globalMessage" to "detected",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()

        // 区域外单位不会触发。
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 500f, y = 500f))
        mission.tick(world, 16)
        assertFalse(mission.drainEvents().any { it is MissionEvent.TriggerActivated })

        // 区域内匹配单位会触发。
        world.units.add(MissionUnit("u2", "tank", team = 1, x = 110f, y = 110f))
        mission.tick(world, 16)
        val events = mission.drainEvents()
        assertTrue(events.any { it is MissionEvent.TriggerActivated && it.type == MissionTriggerType.UNIT_DETECT })
        assertEquals(listOf("detected"), world.messages)
    }

    @Test
    fun unitDetectRespectsMaxUnits() {
        val objs = listOf(
            objectXml("det", "unitDetect", 100f, 100f, 40f, 40f, props = listOf(
                "team" to "1",
                "minUnits" to "1",
                "maxUnits" to "1",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 110f, y = 110f))
        world.units.add(MissionUnit("u2", "tank", team = 1, x = 115f, y = 115f))
        mission.tick(world, 16)
        assertFalse(mission.drainEvents().any { it is MissionEvent.TriggerActivated })
    }

    // endregion

    // region —— objective 与胜利条件

    @Test
    fun objectivesCompleteAndRequiredObjectivesVictory() {
        val objs = listOf(
            objectXml("o1", "objective", 0f, 0f, props = listOf("text" to "Objective A", "team" to "0")),
            objectXml("o2", "objective", 0f, 0f, props = listOf("text" to "Objective B", "team" to "0")),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld(playerTeam = 0)

        assertEquals(2, mission.objectives.size)
        assertFalse(mission.objectives[0].completed)
        assertFalse(mission.objectives[1].completed)
        assertEquals(MissionStatus.RUNNING, mission.status)

        mission.tick(world, 16)
        // 两个 objective 都在首 tick 自动激活并完成，随后判胜。
        assertTrue(mission.objectives.all { it.completed })
        assertEquals(MissionStatus.VICTORY, mission.status)
        assertTrue(mission.drainEvents().any { it is MissionEvent.MissionVictory })
    }

    @Test
    fun requiredObjectivesNotWonUntilAllComplete() {
        val objs = listOf(
            objectXml("map_info", null, 0f, 0f, name = "map_info", props = listOf(
                "type" to "mission", "winCondition" to "requiredObjectives",
            )),
            objectXml("o1", "objective", 0f, 0f, props = listOf("text" to "A", "activatedBy" to "x")),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        // 依赖不存在的触发器激活，目标不会完成。
        assertFalse(mission.objectives[0].completed)
        assertEquals(MissionStatus.RUNNING, mission.status)
    }

    // endregion

    // region —— mapText / 相机 / move

    @Test
    fun mapTextProducesMessageAndActiveState() {
        val objs = listOf(
            objectXml("mt", "mapText", 300f, 300f, props = listOf(
                "text" to "Hold the line",
                "globalMessage" to "On map: hold",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        assertEquals(listOf("On map: hold"), world.messages)
        val events = mission.drainEvents()
        assertTrue(events.any { it is MissionEvent.TriggerActivated && it.type == MissionTriggerType.MAP_TEXT })
        assertTrue(mission.triggers.first { it.type == MissionTriggerType.MAP_TEXT }.isActive)
    }

    @Test
    fun moveCameraTriggerCentersViewpoint() {
        val objs = listOf(
            objectXml("cam", "moveCamera", 120f, 80f, props = emptyList()),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        assertEquals(1, world.camera.size)
        // 中心点 = 矩形中心：120+40/2=140，80+40/2=100。
        assertEquals(140f, world.camera[0].first, 0.001f)
        assertEquals(100f, world.camera[0].second, 0.001f)
    }

    @Test
    fun moveTriggerOrdersUnitsToPoint() {
        val objs = listOf(
            objectXml("mv", "move", 100f, 100f, 40f, 40f, props = listOf("team" to "1", "target" to "rally")),
            objectXml("pt", "point", 500f, 400f, name = "rally", props = emptyList()),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 110f, y = 110f))
        world.units.add(MissionUnit("u2", "tank", team = 2, x = 110f, y = 110f))

        mission.tick(world, 16)

        assertEquals(1, world.moves.size)
        assertEquals("u1", world.moves[0].unitId)
        assertEquals(500f, world.moves[0].x, 0.001f)
        assertEquals(400f, world.moves[0].y, 0.001f)
        val events = mission.drainEvents()
        assertTrue(events.any { it is MissionEvent.MoveOrder && it.unitCount == 1 })
    }

    @Test
    fun moveTriggerMissingTargetRecordsError() {
        val objs = listOf(
            objectXml("mv", "move", 100f, 100f, props = listOf("team" to "1", "target" to "ghost")),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        assertTrue(mission.errors.any { it.contains("Cannot find target") })
        assertEquals(0, world.moves.size)
    }

    // endregion

    // region —— 区域半开区间边界

    @Test
    fun regionContainsUsesHalfOpenInterval() {
        val objs = listOf(
            objectXml("rm", "unitRemove", 100f, 100f, 40f, 40f, props = emptyList()),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("in", "tank", team = 1, x = 120f, y = 120f))
        world.units.add(MissionUnit("rightEdge", "tank", team = 1, x = 140f, y = 120f))
        world.units.add(MissionUnit("bottomEdge", "tank", team = 1, x = 120f, y = 140f))
        world.units.add(MissionUnit("outside", "tank", team = 1, x = 99f, y = 120f))

        mission.tick(world, 16)

        assertEquals(listOf("in"), world.removed)
    }

    // endregion

    // region —— 胜负模式：按真实字段判定

    private fun missionWithWin(win: String, lose: String? = null, playerTeam: Int = 0): Pair<EngineMission, MockWorld> {
        val info = buildList {
            add("type" to "mission")
            add("winCondition" to win)
            if (lose != null) add("loseCondition" to lose)
        }
        val mission = EngineMission(buildMap(listOf(objectXml("map_info", null, 0f, 0f, name = "map_info", props = info))))
        return mission to MockWorld(playerTeam = playerTeam)
    }

    private fun unit(id: String, team: Int, x: Float = 10f, y: Float = 10f, block: MissionUnit.() -> MissionUnit = { this }) =
        MissionUnit(id, "tank", team = team, x = x, y = y).let(block)

    @Test
    fun allUnitsAndBuildingsVictoryWhenEnemyGone() {
        val (mission, world) = missionWithWin("allUnitsAndBuildings")
        world.units.add(unit("enemy", team = 1))
        mission.tick(world, 16)
        assertEquals(MissionStatus.RUNNING, mission.status)

        world.units.removeIf { it.team == 1 }
        mission.tick(world, 16)
        assertEquals(MissionStatus.VICTORY, mission.status)
    }

    @Test
    fun allBuildingsIgnoresMobileUnits() {
        val (mission, world) = missionWithWin("allBuildings")
        // 敌方仅剩机动单位（非建筑）：不计入胜利清点。
        world.units.add(unit("mobile", team = 1) { copy(isBuilding = false, canMove = true) })
        mission.tick(world, 16)
        assertEquals(MissionStatus.VICTORY, mission.status)
    }

    @Test
    fun mainBuildingsCountsBuildersButExcludesTurretAndExtractor() {
        val (mission, world) = missionWithWin("mainBuildings")
        world.units.add(unit("turret", team = 1) { copy(isBuilding = true, canBuildUnits = false, isTurretFactory = true) })
        world.units.add(unit("extractor", team = 1) { copy(isBuilding = true, canBuildUnits = false, isResourceExtractor = true) })
        mission.tick(world, 16)
        assertEquals(MissionStatus.VICTORY, mission.status)

        val (mission2, world2) = missionWithWin("mainBuildings")
        world2.units.add(unit("factory", team = 1) { copy(isBuilding = true, canBuildUnits = true) })
        mission2.tick(world2, 16)
        assertEquals(MissionStatus.RUNNING, mission2.status)
    }

    @Test
    fun commandCenterCountsCommandCenterOrTargetable() {
        val (mission, world) = missionWithWin("commandCenter")
        world.units.add(unit("truck", team = 1) { copy(isCommandCenter = false, isTargetable = false) })
        mission.tick(world, 16)
        assertEquals(MissionStatus.VICTORY, mission.status)

        val (mission2, world2) = missionWithWin("commandCenter")
        world2.units.add(unit("cc", team = 1) { copy(isTargetable = true) })
        mission2.tick(world2, 16)
        assertEquals(MissionStatus.RUNNING, mission2.status)
    }

    @Test
    fun defeatWhenAllyMatchingDefeatModeGone() {
        val (mission, world) = missionWithWin("allUnitsAndBuildings", lose = "allBuildings")
        world.units.add(unit("allyBuilder", team = 0) { copy(isBuilding = true, canBuildUnits = true) })
        world.units.add(unit("enemy", team = 1) { copy(isBuilding = true) })
        mission.tick(world, 16)
        assertEquals(MissionStatus.RUNNING, mission.status)

        world.units.removeIf { it.id == "allyBuilder" }
        mission.tick(world, 16)
        assertEquals(MissionStatus.DEFEAT, mission.status)
    }

    @Test
    fun excludedFromDefeatCheckDoesNotCount() {
        val (mission, world) = missionWithWin("allUnitsAndBuildings")
        world.units.add(unit("ghost", team = 1) { copy(excludedFromDefeatCheck = true) })
        mission.tick(world, 16)
        assertEquals(MissionStatus.VICTORY, mission.status)
    }

    // endregion

    // region —— spawnUnits 选项落地

    @Test
    fun spawnOptionsResolveNeutralTeamAndOffsets() {
        val objs = listOf(
            objectXml("sp", "unitAdd", 300f, 200f, props = listOf(
                "team" to "1",
                "spawnUnits" to "tank*2(neutralTeam=true,offsetX=10,offsetY=-5)",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)

        assertEquals(2, world.spawned.size)
        assertEquals(MissionTeams.ALL, world.spawned[0].team)
        // 触发坐标取矩形中心（RectF.d/e）：300+40/2=320，200+40/2=220，再加条目偏移。
        assertEquals(330f, world.spawned[0].x, 0.001f)
        assertEquals(215f, world.spawned[0].y, 0.001f)
        assertTrue(world.spawned[0].entry.neutralTeam)
        assertEquals(10f, world.spawned[0].entry.offsetX, 0.001f)
    }

    @Test
    fun setToTeamOfLastAttackerEntrySkippedWithError() {
        val objs = listOf(
            objectXml("sp", "unitAdd", 300f, 200f, props = listOf(
                "team" to "1",
                "spawnUnits" to "gun(setToTeamOfLastAttacker=true)",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        assertEquals(0, world.spawned.size)
        assertTrue(mission.errors.any { it.contains("setToTeamOfLastAttacker") })
    }

    @Test
    fun teamTagDetectActivatesWhenTeamHasTag() {
        val objs = listOf(
            objectXml("map_info", null, 0f, 0f, name = "map_info", props = listOf(
                "type" to "mission", "winCondition" to "none", "loseCondition" to "none",
            )),
            objectXml("det", "teamTagDetect", 0f, 0f, props = listOf(
                "team" to "1",
                "teamTag" to "boss",
                "globalMessage" to "tagged",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        assertFalse(mission.drainEvents().any { it is MissionEvent.TriggerActivated })

        world.tagState[1] = mutableSetOf("boss")
        mission.tick(world, 16)
        assertTrue(mission.drainEvents().any { it is MissionEvent.TriggerActivated && it.type == MissionTriggerType.TEAM_TAG_DETECT })
        assertEquals(listOf("tagged"), world.messages)
    }

    // endregion

    // region —— 波次 / 解析附加项 / 资格过滤补充

    @Test
    fun survivalWavesParseTimeMessageOptionsAndUnits() {
        val objs = listOf(
            objectXml("map_info", null, 0f, 0f, name = "map_info", props = listOf(
                "type" to "survival",
                "survivalWaves" to "+1:30 援军抵达 [lockSpawn] - 2 tank, 1 helicopter&#10;!纯提示文本&#10;+45 增援 [noTimer] - 3 scout",
            )),
        )
        val mission = EngineMission(buildMap(objs))

        assertTrue(mission.isSurvival)
        assertEquals(3, mission.waves.size)
        val w1 = mission.waves[0]
        assertEquals(90, w1.timeSeconds)
        assertEquals("援军抵达", w1.messageText)
        assertTrue(w1.lockSpawn)
        assertFalse(w1.unlockSpawn)
        assertFalse(w1.noTimer)
        assertEquals(2, w1.entries.size)
        assertEquals("tank", w1.entries[0].unitType)
        assertEquals(2, w1.entries[0].count)
        assertEquals("helicopter", w1.entries[1].unitType)
        assertEquals(1, w1.entries[1].count)

        val w2 = mission.waves[1]
        assertEquals("纯提示文本", w2.messageText)
        assertEquals(0, w2.entries.size)

        val w3 = mission.waves[2]
        assertEquals(45, w3.timeSeconds)
        assertTrue(w3.noTimer)
        assertEquals("scout", w3.entries[0].unitType)
        assertEquals(3, w3.entries[0].count)
    }

    @Test
    fun unitDetectMinUnitsDefaultsToZeroWhenMaxUnitsPresent() {
        val objs = listOf(
            objectXml("det", "unitDetect", 100f, 100f, 40f, 40f, props = listOf(
                "team" to "1", "maxUnits" to "1",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        // 区域内无单位：minUnits 默认 0，maxUnits 1 满足 → 首 tick 即激活。
        mission.tick(world, 16)
        assertTrue(mission.drainEvents().any { it is MissionEvent.TriggerActivated })
    }

    @Test
    fun maxSpawnLimitCapsPerEntrySpawns() {
        val objs = listOf(
            objectXml("sp", "unitAdd", 0f, 0f, props = listOf(
                "team" to "1",
                "spawnUnits" to "tank*5(maxSpawnLimit=2)",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        mission.tick(world, 16)
        assertEquals(2, world.spawned.size)
        assertTrue(mission.errors.any { it.contains("maxSpawnLimit") })
    }

    @Test
    fun offsetRandomXYAppliesToBothAxes() {
        val objs = listOf(
            objectXml("sp", "unitAdd", 0f, 0f, props = listOf(
                "team" to "1",
                "spawnUnits" to "tank*1(offsetRandomXY=7)",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val entry = mission.triggers.first().spawnEntries.first()
        assertEquals(7f, entry.offsetRandomX, 0.001f)
        assertEquals(7f, entry.offsetRandomY, 0.001f)
        assertTrue(entry.transportedUnitsToTransfer == 0)
        assertFalse(entry.alwaysStartDirAtZero)
    }

    @Test
    fun spawnTeamConflictRecordsError() {
        val objs = listOf(
            objectXml("sp", "unitAdd", 0f, 0f, props = listOf(
                "team" to "1",
                "spawnUnits" to "tank*1(neutralTeam=true,setToTeamOfLastAttacker=true)",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        assertTrue(mission.errors.any { it.contains("互斥") })
    }

    @Test
    fun teamTagDetectMissingTeamOrTagRecordsError() {
        val objs = listOf(
            objectXml("det", "teamTagDetect", 0f, 0f, props = listOf("teamTag" to "boss")),
        )
        val mission = EngineMission(buildMap(objs))
        assertTrue(mission.errors.any { it.contains("teamTagDetect") })
    }

    @Test
    fun triggerExtrasFieldsAreParsed() {
        val objs = listOf(
            objectXml("mt", "mapText", 0f, 0f, props = listOf(
                "text" to "Hold",
                "textOffsetX" to "12",
                "textOffsetY" to "-4",
                "textColor" to "#FFAA00",
                "textSize" to "18",
                "style" to "arrow",
                "globalMessage_delayPerChar" to "slow",
                "globalMessage_textColor" to "#112233",
                "debugMessage" to "debug line",
                "showOnMap" to "true",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val t = mission.triggers.first()
        assertEquals(12f, t.textOffsetX, 0.001f)
        assertEquals(-4f, t.textOffsetY, 0.001f)
        assertTrue(t.textColor != null)
        assertEquals(18, t.textSize)
        assertTrue(t.arrowStyle)
        assertEquals("slow", t.messageDelayPerChar)
        assertTrue(t.messageTextColor != null)
        assertEquals("debug line", t.debugMessage)
        assertTrue(t.showOnMap)
    }

    @Test
    fun moveAndRemoveExcludeNonOrderableUnits() {
        val objs = listOf(
            objectXml("mv", "move", 100f, 100f, 40f, 40f, props = listOf("team" to "1", "target" to "rally")),
            objectXml("rm", "unitRemove", 100f, 100f, 40f, 40f, props = listOf("team" to "1")),
            objectXml("pt", "point", 500f, 400f, name = "rally", props = emptyList()),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("orderable", "tank", team = 1, x = 110f, y = 110f, isOrderable = true))
        world.units.add(MissionUnit("ghost", "tank", team = 1, x = 110f, y = 110f, isOrderable = false))

        mission.tick(world, 16)

        assertEquals(1, world.moves.size)
        assertEquals("orderable", world.moves[0].unitId)
        assertEquals(listOf("orderable"), world.removed)
    }

    @Test
    fun unloadDoesNotRequireLoadedTransportedUnits() {
        val objs = listOf(
            objectXml("mv", "move", 100f, 100f, 40f, 40f, props = listOf(
                "team" to "1", "target" to "rally", "unload" to "true",
            )),
            objectXml("pt", "point", 500f, 400f, name = "rally", props = emptyList()),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        // 运输舱为空（transportingCount=0）也应被命令卸载。
        world.units.add(MissionUnit("tr", "transport", team = 1, x = 110f, y = 110f,
            canTransportUnits = true, transportingCount = 0))
        mission.tick(world, 16)
        assertEquals(listOf("tr"), world.unloads)
    }

    @Test
    fun startWithMusicAndSurvivalFlagExposed() {
        val objs = listOf(
            objectXml("map_info", null, 0f, 0f, name = "map_info", props = listOf(
                "type" to "survival", "startWithMusic" to "bug_attack",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        assertTrue(mission.isSurvival)
        assertEquals("bug_attack", mission.startWithMusic)
    }

    // endregion

    // region —— 生存波次运行时 / 初始相机 / 播报附加属性

    private fun survivalMission(
        waves: String,
        attackPoints: List<Pair<Float, Float>> = emptyList(),
        camera: Pair<Float, Float>? = null,
        zoom: Int? = null,
    ): EngineMission {
        val objs = buildList {
            add(objectXml("map_info", null, 0f, 0f, name = "map_info",
                props = listOf("type" to "survival", "survivalWaves" to waves)))
            attackPoints.forEachIndexed { i, (x, y) ->
                add(objectXml("ap$i", "point", x, y, name = "attack_point", props = emptyList()))
            }
            if (camera != null) {
                val props = if (zoom != null) listOf("zoomTo" to zoom.toString()) else emptyList()
                add(objectXml("cs", "point", camera.first, camera.second, name = "camera_start", props = props))
            }
        }
        return EngineMission(buildMap(objs))
    }

    @Test
    fun waveActivatesAtTimeAndSpawnsUnitsWithBroadcast() {
        val mission = survivalMission("+1 第一波 [lockSpawn] - 2 tank, 1 scout",
            attackPoints = listOf(300f to 200f))
        val world = MockWorld()

        // 未到点：不出兵、不播报。
        mission.tick(world, 16)
        assertEquals(0, world.spawned.size)
        assertTrue(mission.drainEvents().none { it is MissionEvent.UnitSpawned })

        // 到点：按 attack_point 逐条出生（队伍 1），播报波次文本并锁定出生点。
        mission.tick(world, 1000)
        assertEquals(3, world.spawned.size)
        assertEquals("tank", world.spawned[0].type)
        assertEquals(1, world.spawned[0].team)
        assertEquals(300f, world.spawned[0].x, 0.001f)
        assertEquals(200f, world.spawned[0].y, 0.001f)
        val events = mission.drainEvents()
        assertEquals(3, events.count { it is MissionEvent.UnitSpawned })
        assertTrue(events.any { it is MissionEvent.Message && it.text == "第一波" })
        assertTrue(mission.isSpawnLocked)
        assertEquals(1, mission.activatedWaveCount)
    }

    @Test
    fun messageOnlyWaveBroadcastsWithoutSpawning() {
        val mission = survivalMission("!纯提示文本", attackPoints = listOf(300f to 200f))
        val world = MockWorld()
        mission.tick(world, 16)
        assertEquals(0, world.spawned.size)
        assertEquals(listOf("纯提示文本"), world.messages)
        val events = mission.drainEvents()
        assertTrue(events.any { it is MissionEvent.Message && it.text == "纯提示文本" })
        assertEquals(1, mission.activatedWaveCount)
    }

    @Test
    fun lockSpawnKeepsLockedStateUnlockReleases() {
        val mission = survivalMission(
            "+1 甲 [lockSpawn] - 1 tank&#10;+2 乙 [unlockSpawn] - 1 scout",
            attackPoints = listOf(300f to 200f, 500f to 400f),
        )
        val world = MockWorld()
        mission.tick(world, 16)
        assertTrue(mission.drainEvents().none { it is MissionEvent.UnitSpawned })

        mission.tick(world, 1000) // 第一波（累计 1s）到点，锁定出生点。
        assertEquals(1, world.spawned.size)
        assertEquals(300f, world.spawned[0].x, 0.001f)
        assertTrue(mission.isSpawnLocked)

        mission.tick(world, 2000) // 第二波（累计 3s）到点，解锁出生点。
        assertEquals(2, world.spawned.size)
        assertFalse(mission.isSpawnLocked)
        assertEquals(2, mission.activatedWaveCount)
    }

    @Test
    fun noTimerFlagParsedAndExposed() {
        val mission = survivalMission("+45 增援 [noTimer] - 3 scout")
        assertTrue(mission.waves[0].noTimer)
        assertFalse(mission.waves[0].lockSpawn)
        assertFalse(mission.waves[0].unlockSpawn)
    }

    @Test
    fun waveWithoutAttackPointRecordsErrorAndDoesNotSpawn() {
        val mission = survivalMission("+1 突袭 - 2 tank")
        val world = MockWorld()
        mission.tick(world, 16)
        mission.tick(world, 1000)
        assertEquals(0, world.spawned.size)
        assertTrue(mission.errors.any { it.contains("attack_point") })
    }

    @Test
    fun cameraStartEmitsInitialCameraEventOnce() {
        val mission = survivalMission("!提示", camera = 120f to 80f, zoom = 3)
        val world = MockWorld()
        mission.tick(world, 16)
        assertEquals(1, world.camera.size)
        assertEquals(120f, world.camera[0].first, 0.001f)
        assertEquals(80f, world.camera[0].second, 0.001f)
        assertEquals(3, world.camera[0].third)
        val events = mission.drainEvents()
        assertTrue(events.any { it is MissionEvent.CameraMove && it.zoom == 3 })

        mission.tick(world, 16)
        assertEquals(1, world.camera.size) // 初始相机不重复下发
    }

    @Test
    fun messageDelayAndColorAttachedToEvent() {
        val objs = listOf(
            objectXml("det", "unitDetect", 100f, 100f, 40f, 40f, props = listOf(
                "team" to "1",
                "minUnits" to "1",
                "globalMessage" to "detected",
                "globalMessage_delayPerChar" to "slow",
                "globalMessage_textColor" to "#112233",
            )),
        )
        val mission = EngineMission(buildMap(objs))
        val world = MockWorld()
        world.units.add(MissionUnit("u1", "tank", team = 1, x = 110f, y = 110f))
        mission.tick(world, 16)
        val events = mission.drainEvents()
        val msg = events.first { it is MissionEvent.Message } as MissionEvent.Message
        assertEquals("detected", msg.text)
        assertEquals(18, msg.delayPerCharMs)
        assertTrue(msg.textColor != null)
    }

    @Test
    fun remainingTimeAndWaveQueriesExposed() {
        val mission = survivalMission("+10 下一波 - 1 tank")
        val world = MockWorld()
        assertEquals(mission.waves[0], mission.currentWave)
        assertEquals(10_000L, mission.remainingMs())

        mission.tick(world, 16_000)
        assertEquals(null, mission.currentWave)
        assertEquals(null, mission.remainingMs())
        assertEquals(1, mission.activatedWaveCount)
    }

    // endregion

    // region —— 真实打包地图解析 + tick 不崩

    private val bundledMapsRoot = File("D:/ALSO2004/android-tool/RustedWarfareModStudio/app/src/main/assets/engine/vanilla/maps")
    private val bundledTilesetDir = File("D:/ALSO2004/android-tool/RustedWarfareModStudio/app/src/main/assets/engine/vanilla/tilesets")

    @Test
    fun realBundledMapsParseAndTickWithoutCrash() {
        if (!bundledMapsRoot.isDirectory) return
        val samples = listOf(
            "challenge/1v3 Island.tmx",
            "normal/l020;mission_2__-__Icy_Assault.tmx",
            "skirmish/[p2]Big Island (2p).tmx",
        )
        for (rel in samples) {
            val f = File(bundledMapsRoot, rel)
            if (!f.isFile) continue
            val result = EngineMapLoader.parse(f.readText(), f.parentFile, bundledTilesetDir)
            val mission = EngineMission(result.map)
            val world = MockWorld()
            repeat(5) { mission.tick(world, 16) }
            mission.drainEvents()
            assertTrue(mission.triggers.isNotEmpty() || mission.mapType == "skirmish", "$rel 应有触发器或为遭遇战")
        }
    }

    @Test
    fun allBundledMapsParseMissionSafely() {
        if (!bundledMapsRoot.isDirectory) return
        val tmxFiles = bundledMapsRoot.walkTopDown().filter { it.isFile && it.extension == "tmx" }
        var parsed = 0
        for (f in tmxFiles) {
            val result = EngineMapLoader.parse(f.readText(), f.parentFile, bundledTilesetDir)
            val mission = EngineMission(result.map)
            val world = MockWorld()
            repeat(3) { mission.tick(world, 16) }
            mission.drainEvents()
            parsed++
        }
        assertTrue(parsed >= 70, "应解析大部分打包地图，实际 $parsed")
    }

    // endregion
}
