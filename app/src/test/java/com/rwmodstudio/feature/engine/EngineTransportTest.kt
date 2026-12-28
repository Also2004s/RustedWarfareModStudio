package com.rwmodstudio.feature.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 运输搭载模型测试（对齐 CustomUnit.loadUnit/loadTransportedUnit/removeTransportedUnit/
 * unloadTransportedUnit/hasTransportSpaceFor/changeTeam/dropTransportedUnits；
 * GameViewUtils.canTransport；UnitEventType enteredTransport/leftTransport/
 * transportingNewUnit/transportUnloadedOrRemovedUnit/teamChanged）。
 */
class EngineTransportTest {

    private fun cargo(
        id: String,
        mass: Float,
        x: Float = 0f,
        y: Float = 0f,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        team: Int = 0,
        slotsNeeded: Int = 1,
        tags: Set<String> = emptySet(),
        movementType: String = "LAND",
        isBuilding: Boolean = false,
        isAir: Boolean = false,
        isWater: Boolean = false,
        canTransport: Boolean = false,
        alreadyOnboard: Boolean = false,
        parentAttached: Boolean = false,
        isUntransportable: Boolean = false,
        convertTeamOnLoad: Boolean = false,
    ) = TransportCargo(
        id = id, team = team, state = MovementState(x, y, 0f), mass = mass,
        offsetX = offsetX, offsetY = offsetY, slotsNeeded = slotsNeeded, tags = tags,
        movementType = movementType, isBuilding = isBuilding, isAir = isAir, isWater = isWater,
        canTransport = canTransport, alreadyOnboard = alreadyOnboard, parentAttached = parentAttached,
        isUntransportable = isUntransportable, convertTeamOnLoad = convertTeamOnLoad,
    )

    private class RecordingEvents : TransportEvents {
        val entered = mutableListOf<String>()
        val left = mutableListOf<String>()
        val loadedNew = mutableListOf<String>()
        val unloaded = mutableListOf<String>()
        val teamChanged = mutableListOf<Int>()
        override fun onTransportingNewUnit(cargo: TransportCargo) { loadedNew.add(cargo.id) }
        override fun onEnteredTransport(cargo: TransportCargo) { entered.add(cargo.id) }
        override fun onTransportUnloadedOrRemoved(cargo: TransportCargo) { unloaded.add(cargo.id) }
        override fun onLeftTransport(cargo: TransportCargo) { left.add(cargo.id) }
        override fun onTeamChanged(transport: TransportModel) { teamChanged.add(transport.team) }
    }

    @Test
    fun load_respectsCapacity() {
        val t = TransportModel(capacity = 2, team = 0)
        assertTrue(t.load(cargo("a", 1000f), 10f to 10f))
        assertTrue(t.load(cargo("b", 1000f), 10f to 10f))
        assertFalse(t.load(cargo("c", 1000f), 10f to 10f), "槽位已满不应装载")
        assertEquals(2, t.transportedUnitCount)
        assertEquals(0, t.remainingCapacity)
    }

    @Test
    fun loadSetsCargoPositionAndUnloadRemoves() {
        val t = TransportModel(capacity = 3, team = 0)
        val c = cargo("x", 1000f, offsetX = 5f, offsetY = -3f)
        assertTrue(t.load(c, 40f to 60f))
        assertEquals(45f, c.state.x, 0.001f)
        assertEquals(57f, c.state.y, 0.001f)
        assertFalse(c.state.isMoving)

        val removed = t.unload("x", 40f to 60f)
        assertTrue(removed != null)
        // 出舱落点 = 运输者位置 + 舱偏移
        assertEquals(45f, removed!!.state.x, 0.001f)
        assertEquals(57f, removed.state.y, 0.001f)
        assertEquals(0, t.transportedUnitCount)
        assertNull(t.unload("x", 40f to 60f))
    }

    @Test
    fun spawnLockTimerDoesNotGateLoadButDecays() {
        // 源码 canLoadUnit 373-400 不检查 spawnExitLockTimer；该计时只约束寻路/位移（OrderableUnit:992/2840）。
        val t = TransportModel(capacity = 2, team = 0)
        t.spawnExitLockTimer = 30f
        assertTrue(t.load(cargo("a", 1000f), 10f to 10f), "锁定计时不应阻止装载")
        repeat(30) { t.decaySpawnLock(1f) }
        assertEquals(0f, t.spawnExitLockTimer, 0.001f)
    }

    @Test
    fun cargoMassSumsAndSyncCargoPosition() {
        val t = TransportModel(capacity = 3, team = 0)
        t.load(cargo("a", 1000f, offsetX = 1f, offsetY = 2f), 0f to 0f)
        t.load(cargo("b", 2000f, offsetX = -1f, offsetY = -2f), 0f to 0f)
        assertEquals(3000f, t.cargoMass, 0.001f)

        t.syncCargoPosition(100f, 200f)
        assertEquals(101f, t.cargo[0].state.x, 0.001f)
        assertEquals(198f, t.cargo[1].state.y, 0.001f)
    }

    @Test
    fun unloadAllClearsCargo() {
        val t = TransportModel(capacity = 3, team = 0)
        t.load(cargo("a", 1000f), 0f to 0f)
        t.load(cargo("b", 1000f), 0f to 0f)
        val all = t.unloadAll(0f to 0f)
        assertEquals(2, all.size)
        assertEquals(0, t.transportedUnitCount)
    }

    @Test
    fun neutralTransportConvertsToCargoTeamOnLoad() {
        // 416-418：中立运输者开启转换 → 装载后队伍转为货物队伍。
        // 377：中立运输者载异队需 whileNeutralTransportAnyTeam（原版 ini 两标志成对出现）。
        val t = TransportModel(
            capacity = 2, team = TRANSPORT_TEAM_NEUTRAL,
            whileNeutralConvertToTransportedTeam = true,
            whileNeutralTransportAnyTeam = true,
        )
        t.load(cargo("a", 1000f, team = 3), 0f to 0f)
        assertEquals(3, t.team)
    }

    @Test
    fun convertToNeutralWhenEmptyAfterUnload() {
        // 428-430：载员清空且开启回中立 → 运输者回到中立队伍。
        val t = TransportModel(
            capacity = 2, team = 2,
            convertToNeutralIfNotTransporting = true,
        )
        t.load(cargo("a", 1000f, team = 2), 0f to 0f)
        assertEquals(2, t.team)
        t.unload("a", 0f to 0f)
        assertEquals(TRANSPORT_TEAM_NEUTRAL, t.team)
    }

    @Test
    fun eventsFiredOnLoadAndUnload() {
        val rec = RecordingEvents()
        val t = TransportModel(capacity = 2, team = 0)
        t.events = rec
        t.load(cargo("a", 1000f), 0f to 0f)
        t.load(cargo("b", 1000f), 0f to 0f)
        assertEquals(listOf("a", "b"), rec.loadedNew)
        assertEquals(listOf("a", "b"), rec.entered)
        t.unload("a", 0f to 0f)
        assertEquals(listOf("a"), rec.unloaded)
        assertEquals(listOf("a"), rec.left)
    }

    // ---- 槽位容量（hasTransportSpaceFor 5023-5033 / getUsedTransportSlots 5036-5047） ----

    @Test
    fun slotCapacitySumsNeededSlots() {
        val t = TransportModel(capacity = 3, team = 0)
        assertTrue(t.load(cargo("a", 1000f, slotsNeeded = 2), 0f to 0f))
        assertEquals(2, t.usedTransportSlots)
        // 第二名还需 2 槽：2+2=4 > 3，拒绝。
        assertFalse(t.load(cargo("b", 1000f, slotsNeeded = 2), 0f to 0f))
        assertEquals("no-space", t.lastRejectReason)
        assertTrue(t.load(cargo("c", 1000f, slotsNeeded = 1), 0f to 0f))
        assertEquals(3, t.usedTransportSlots)
        assertEquals(0, t.remainingCapacity)
    }

    @Test
    fun singleSlotPerUnitOverridesSlotsNeeded() {
        val t = TransportModel(capacity = 2, team = 0, singleSlotPerUnit = true)
        assertTrue(t.load(cargo("a", 1000f, slotsNeeded = 5), 0f to 0f))
        assertTrue(t.load(cargo("b", 1000f, slotsNeeded = 5), 0f to 0f))
        assertFalse(t.load(cargo("c", 1000f, slotsNeeded = 5), 0f to 0f))
        assertEquals(2, t.usedTransportSlots)
    }

    // ---- 装载校验（canLoadUnit 373-400 / GameViewUtils.canTransport 134-145） ----

    @Test
    fun loadBlockedWhileUnloading() {
        val t = TransportModel(capacity = 2, team = 0)
        t.startUnloading()
        assertFalse(t.load(cargo("a", 1000f), 0f to 0f))
        assertEquals("unloading", t.lastRejectReason)
    }

    @Test
    fun loadBlockedUntilBuilt() {
        val t = TransportModel(capacity = 2, team = 0)
        t.built = false
        assertFalse(t.load(cargo("a", 1000f), 0f to 0f))
        assertEquals("not-built", t.lastRejectReason)
        t.built = true
        assertTrue(t.load(cargo("a", 1000f), 0f to 0f))
    }

    @Test
    fun teamMismatchBlockedAndAllowForeignTeam() {
        val t = TransportModel(capacity = 2, team = 1)
        assertFalse(t.load(cargo("a", 1000f, team = 2), 0f to 0f))
        assertEquals("team-mismatch", t.lastRejectReason)
        // 命令级放行异队（loadUnit 第二参 z）。
        assertTrue(t.load(cargo("b", 1000f, team = 2), 0f to 0f, allowForeignTeam = true))
    }

    @Test
    fun neutralTransportMayCarryForeignTeamWhenEnabled() {
        val t = TransportModel(
            capacity = 2, team = TRANSPORT_TEAM_NEUTRAL,
            whileNeutralTransportAnyTeam = true,
        )
        assertTrue(t.load(cargo("a", 1000f, team = 5), 0f to 0f))
    }

    @Test
    fun requireTagsFilterCargo() {
        val t = TransportModel(capacity = 2, team = 0, requireTags = setOf("heavy"))
        assertFalse(t.load(cargo("a", 1000f, tags = setOf("light")), 0f to 0f))
        assertEquals("tag-required", t.lastRejectReason)
        assertTrue(t.load(cargo("b", 1000f, tags = setOf("heavy", "tank")), 0f to 0f))
    }

    @Test
    fun requireMovementTypeFilterCargo() {
        val t = TransportModel(
            capacity = 2, team = 0,
            requireMovementTypes = setOf("LAND"),
        )
        assertFalse(t.load(cargo("a", 1000f, movementType = "AIR"), 0f to 0f))
        assertEquals("movement-type-required", t.lastRejectReason)
        assertTrue(t.load(cargo("b", 1000f, movementType = "LAND"), 0f to 0f))
    }

    @Test
    fun otherTransportBlockedUnlessDisabled() {
        val blocked = TransportModel(capacity = 2, team = 0)
        assertFalse(blocked.load(cargo("a", 1000f, canTransport = true), 0f to 0f))
        assertEquals("cargo-is-transport", blocked.lastRejectReason)

        val open = TransportModel(capacity = 2, team = 0, blockOtherTransports = false)
        assertTrue(open.load(cargo("b", 1000f, canTransport = true), 0f to 0f))
    }

    @Test
    fun airAndWaterBlockedWhenEnabled() {
        val t = TransportModel(capacity = 2, team = 0, blockAirAndWater = true)
        assertFalse(t.load(cargo("a", 1000f, isAir = true), 0f to 0f))
        assertEquals("cargo-air-water", t.lastRejectReason)
        assertFalse(t.load(cargo("b", 1000f, isWater = true), 0f to 0f))
        assertTrue(t.load(cargo("c", 1000f), 0f to 0f))
    }

    @Test
    fun specialCargoGuards() {
        val t = TransportModel(capacity = 4, team = 0)
        assertFalse(t.load(cargo("building", 1000f, isBuilding = true), 0f to 0f))
        assertEquals("cargo-building", t.lastRejectReason)
        assertFalse(t.load(cargo("untransportable", 1000f, isUntransportable = true), 0f to 0f))
        assertEquals("cargo-untransportable", t.lastRejectReason)
        assertFalse(t.load(cargo("onboard", 1000f, alreadyOnboard = true), 0f to 0f))
        assertEquals("cargo-already-onboard", t.lastRejectReason)
        assertFalse(t.load(cargo("attached", 1000f, parentAttached = true), 0f to 0f))
        assertEquals("cargo-parent-attached", t.lastRejectReason)
    }

    // ---- 队伍级联（changeTeam 5051-5071） ----

    @Test
    fun changeTeamCascadesToCargo() {
        val t = TransportModel(capacity = 2, team = 0)
        t.load(cargo("a", 1000f, team = 0), 0f to 0f)
        t.load(cargo("b", 1000f, team = 0), 0f to 0f)
        t.changeTeam(4)
        assertEquals(4, t.team)
        assertTrue(t.cargo.all { it.team == 4 })
    }

    @Test
    fun changeTeamKeepsCargoTeamWhenConfigured() {
        val t = TransportModel(
            capacity = 2, team = 0,
            keepCargoTeamOnTeamChange = true,
        )
        t.load(cargo("a", 1000f, team = 0), 0f to 0f)
        t.changeTeam(4)
        assertEquals(0, t.cargo[0].team)
    }

    @Test
    fun teamChangedEventFired() {
        val rec = RecordingEvents()
        val t = TransportModel(capacity = 2, team = 0)
        t.events = rec
        t.changeTeam(0) // 同队不触发
        assertTrue(rec.teamChanged.isEmpty())
        t.changeTeam(2)
        assertEquals(listOf(2), rec.teamChanged)
    }

    @Test
    fun convertTeamOnLoadFollowsTransportTeam() {
        val t = TransportModel(capacity = 2, team = 5)
        val c = cargo("a", 1000f, team = 1, convertTeamOnLoad = true)
        assertTrue(t.load(c, 0f to 0f, allowForeignTeam = true))
        assertEquals(5, c.team)
    }

    // ---- 卸载守卫与出舱（ejectTransportedUnit 774-869） ----

    @Test
    fun unloadBlockedWhenConditionNotMet() {
        val t = TransportModel(capacity = 2, team = 0)
        t.load(cargo("a", 1000f), 0f to 0f)
        assertNull(t.unload("a", 0f to 0f, canUnload = false))
        assertEquals(1, t.transportedUnitCount)
    }

    @Test
    fun unloadKeepsCargoWhenExitBlocked() {
        val rec = RecordingEvents()
        val t = TransportModel(capacity = 2, team = 0)
        t.events = rec
        t.load(cargo("a", 1000f), 0f to 0f)
        assertNull(t.unload("a", 0f to 0f, exitBlocked = true))
        assertEquals(1, t.transportedUnitCount)
        assertTrue(rec.unloaded.isEmpty())
        assertTrue(rec.left.isEmpty())
    }

    @Test
    fun unloadLastPopsLastCargo() {
        val t = TransportModel(capacity = 3, team = 0)
        t.load(cargo("a", 1000f), 0f to 0f)
        t.load(cargo("b", 1000f), 0f to 0f)
        val last = t.unloadLast(0f to 0f)
        assertTrue(last != null)
        assertEquals("b", last!!.id)
        assertEquals(1, t.transportedUnitCount)
        val second = t.unloadLast(0f to 0f)
        assertTrue(second != null)
        assertEquals("a", second!!.id)
        assertNull(t.unloadLast(0f to 0f))
    }

    // ---- 死亡抛舱（dropTransportedUnits 597-607） ----

    @Test
    fun dropOnDeathPlacesCargoBehindAndMarks() {
        val t = TransportModel(capacity = 2, team = 0)
        t.load(cargo("a", 1000f), 100f to 100f)
        val dropped = t.dropOnDeath(killCargo = true, transportPos = 100f to 100f, headingDeg = 0f)
        assertEquals(1, dropped.size)
        // 朝 +X（0°）身后 9px：x = 100 - 9，y = 100。
        assertEquals(91f, dropped[0].state.x, 0.001f)
        assertEquals(100f, dropped[0].state.y, 0.001f)
        assertTrue(dropped[0].markedForDeath)
        assertEquals(0, t.transportedUnitCount)
    }

    @Test
    fun dropOnDeathFiresNoTransportEvents() {
        val rec = RecordingEvents()
        val t = TransportModel(capacity = 2, team = 0)
        t.events = rec
        t.load(cargo("a", 1000f), 0f to 0f)
        t.dropOnDeath(killCargo = false, transportPos = 0f to 0f)
        assertTrue(rec.left.isEmpty())
        assertTrue(rec.unloaded.isEmpty())
    }

    // ---- 卸载间隔计时（CustomUnit:446-460 / 2042-2044） ----

    @Test
    fun unloadTimerLifecycle() {
        val t = TransportModel(capacity = 2, team = 0, unloadDelayBetweenEachUnit = 30f)
        t.startUnloading()
        assertTrue(t.isUnloading)
        assertFalse(t.canEjectNext)
        repeat(30) { t.decayUnloadTimer(1f) }
        assertTrue(t.canEjectNext)
        t.resetUnloadTimer()
        assertFalse(t.canEjectNext)
        assertEquals(30f, t.transportUnloadTimer, 0.001f)
        t.finishUnloading()
        assertFalse(t.isUnloading)
    }

    @Test
    fun unloadAllReturnsToNeutralWhenConfigured() {
        val t = TransportModel(
            capacity = 2, team = 2,
            convertToNeutralIfNotTransporting = true,
        )
        t.load(cargo("a", 1000f), 0f to 0f)
        t.load(cargo("b", 1000f), 0f to 0f)
        t.unloadAll(0f to 0f)
        assertEquals(TRANSPORT_TEAM_NEUTRAL, t.team)
    }
}
