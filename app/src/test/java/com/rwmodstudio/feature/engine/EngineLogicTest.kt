package com.rwmodstudio.feature.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 线路 G 测试：autoTrigger 条件 / 事件 / 动作语义模拟器。
 *
 * 覆盖：
 * - created 事件触发；timeAlive/lastConverted/customTimer/hasTakenDamage 求值；
 * - 单位级共享 autoTrigger 冷却（周期型共享、事件型绕过）；
 * - requireConditional 与 autoTrigger 条件相互独立；
 * - 18 个事件名与参数白名单（withTag/withProjectileTag/withActionTag）；
 * - 常见 self.* 函数与参数；setUnitMemory/updateUnitMemory/alsoTriggerAction(repeat/chain)/addActionCooldownTime；
 * - 未知函数 / 动作返回 Unsupported（带原因），不静默。
 */
class EngineLogicTest {

    /** 测试用宿主：记录内存、动作冷却与未支持回调。 */
    private class FakeHost(
        var hpField: Double = 100.0,
        var maxHpField: Double = 100.0,
        var xPos: Double = 0.0,
        var yPos: Double = 0.0,
        var rotation: Double = 0.0,
        var teamIdField: Int = 0,
        var aliveTicks: Int = 0,
        var alive: Boolean = true,
        var completed: Boolean = false,
        var moving: Boolean = false,
        var attacking: Boolean = false,
        var overWater: Boolean = false,
        var energyField: Double = 50.0,
        var maxEnergyField: Double = 60.0,
        var shieldField: Double = 10.0,
        var lastConvertedTicksField: Int = 0,
        var customTimerTicksField: Int = 0,
        var takenDamage: Boolean = false,
        var heightField: Double? = null,
        var maxShieldField: Double? = null,
        var energyIncludingQueuedField: Double? = null,
        var queueSizeField: Double? = null,
        var attachedUnitsField: Double? = null,
        var connectionsField: Double? = null,
        var queuedWaypointsField: Double? = null,
        var builtAmountField: Double? = null,
        var killsField: Double? = null,
        var transportingCountField: Double? = null,
        var priceCreditsField: Double? = null,
        var resources: Map<String, Double> = emptyMap(),
        var thisActionIdx: Int? = null,
        var tagsField: String? = null,
        var flagField: Boolean? = null,
        var overOpenLandField: Boolean? = null,
        var ammoField: Double? = null,
        var activeWaypoint: Boolean? = null,
        var inMap: Boolean? = null,
        var touchingWater: Boolean? = null,
        var overCliff: Boolean? = null,
        var overPassable: Boolean? = null,
        var transportingTag: Boolean? = null,
        var transportUnloading: Boolean? = null,
        var energyRecharging: Boolean? = null,
        var hasParentFlag: Boolean? = null,
        var hasResourcesFlag: Boolean? = null,
        var reversing: Boolean? = null,
        var neutralTeam: Boolean? = null,
        var controlledByAi: Boolean? = null,
        var teamDefeatedTechFlag: Boolean? = null,
        var teamWipedOutFlag: Boolean? = null,
        var teamVictoryFlag: Boolean? = null,
        var nukesEnabled: Boolean? = null,
        var mapWidth: Double? = null,
        var mapHeight: Double? = null,
        var unitsInTeam: Double? = null,
        var moveSpeedField: Double? = null,
        var velocityXField: Double? = null,
        var velocityYField: Double? = null,
    ) : LogicHost {
        val memory: HashMap<String, String> = HashMap()
        val unsupported: ArrayList<String> = ArrayList()
        val cooldowns: ArrayList<Pair<Int, String?>> = ArrayList()
        val hostHandled: ArrayList<Pair<String, String>> = ArrayList()

        override fun getMemoryNumber(name: String): Double? =
            memory[name]?.toDoubleOrNull()

        override fun getMemoryString(name: String): String? = memory[name]

        override fun setMemory(name: String, value: String) {
            memory[name] = value
        }

        override fun getHp(): Double = hpField
        override fun getMaxHp(): Double = maxHpField
        override fun getX(): Double = xPos
        override fun getY(): Double = yPos
        override fun getRotationDeg(): Double = rotation
        override fun getTeamId(): Int = teamIdField
        override fun getTimeAliveTicks(): Int = aliveTicks
        override fun isAlive(): Boolean = alive
        override fun isCompleted(): Boolean = completed
        override fun isMoving(): Boolean = moving
        override fun isAttacking(): Boolean = attacking
        override fun isOverWater(): Boolean = overWater
        override fun getEnergy(): Double = energyField
        override fun getMaxEnergy(): Double = maxEnergyField
        override fun getShield(): Double = shieldField
        override fun getLastConvertedTicks(): Int = lastConvertedTicksField
        override fun getCustomTimerTicks(): Int = customTimerTicksField
        override fun hasTakenDamage(): Boolean = takenDamage

        override fun getMaxShield(): Double? = maxShieldField
        override fun getEnergyIncludingQueued(): Double? = energyIncludingQueuedField
        override fun getHeight(): Double? = heightField
        override fun getQueueSize(): Double? = queueSizeField
        override fun getNumberOfAttachedUnits(): Double? = attachedUnitsField
        override fun getNumberOfConnections(): Double? = connectionsField
        override fun getNumberOfQueuedWaypoints(): Double? = queuedWaypointsField
        override fun getBuiltAmount(): Double? = builtAmountField
        override fun getKills(): Double? = killsField
        override fun getTransportingCount(): Double? = transportingCountField
        override fun getPriceCredits(): Double? = priceCreditsField
        override fun getResourceAmount(name: String): Double? = resources[name]
        override fun getThisActionIndex(): Int? = thisActionIdx
        override fun hasTag(tag: String?): Boolean? =
            tagsField?.split(",")?.map { it.trim() }?.contains(tag ?: "")
        override fun hasFlag(id: Int): Boolean? = flagField
        override fun hasOverOpenLand(): Boolean? = overOpenLandField

        override fun getAmmo(): Double? = ammoField
        override fun getMoveSpeed(): Double? = moveSpeedField
        override fun getVelocityX(): Double? = velocityXField
        override fun getVelocityY(): Double? = velocityYField
        override fun hasActiveWaypoint(): Boolean? = activeWaypoint
        override fun isInMap(): Boolean? = inMap
        override fun isTouchingWater(): Boolean? = touchingWater
        override fun isOverCliff(): Boolean? = overCliff
        override fun isOverPassableTile(): Boolean? = overPassable
        override fun isTransportingUnitWithTags(tag: String?): Boolean? = transportingTag
        override fun isTransportUnloading(): Boolean? = transportUnloading
        override fun isEnergyRecharging(): Boolean? = energyRecharging
        override fun hasParent(): Boolean? = hasParentFlag
        override fun hasResources(): Boolean? = hasResourcesFlag
        override fun isReversing(): Boolean? = reversing
        override fun isOnNeutralTeam(): Boolean? = neutralTeam
        override fun isControlledByAI(): Boolean? = controlledByAi
        override fun getTeamDefeatedTech(): Boolean? = teamDefeatedTechFlag
        override fun getTeamWipedOut(): Boolean? = teamWipedOutFlag
        override fun getTeamVictory(): Boolean? = teamVictoryFlag
        override fun getGameNukesEnabled(): Boolean? = nukesEnabled
        override fun getGameMapWidth(): Double? = mapWidth
        override fun getGameMapHeight(): Double? = mapHeight
        override fun getNumberOfUnitsInTeam(): Double? = unitsInTeam

        override fun addActionCooldown(frames: Int, applyTo: String?): Boolean {
            cooldowns.add(frames to applyTo)
            return true
        }

        override fun hostAction(actionKey: String, rawValue: String, params: Map<String, String>): Boolean {
            hostHandled.add(actionKey to rawValue)
            return false
        }

        override fun onUnsupported(reason: String) {
            unsupported.add(reason)
        }
    }

    private fun evaluator(host: LogicHost) = LogicEvaluator(host)
    private fun ctx(tick: Int = 0, eventName: String? = null) =
        LogicContext(tick = tick, eventName = eventName)

    // -------------------------------------------------------------------------
    // 1. created 事件触发动作
    // -------------------------------------------------------------------------

    @Test
    fun `created event triggers action when condition true`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_spawn" to mapOf(
                    "autotriggeronevent" to "created()",
                    "autotrigger" to "true",
                    "setunitmemory" to "started = 1",
                )
            )
        )
        assertEquals(1, specs.size)
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertEquals("1", host.memory["started"])
        assertTrue(runner.logs.any { it.sectionName == "action_spawn" && !it.unsupported })
    }

    @Test
    fun `created event does not fire on other event`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_spawn" to mapOf(
                    "autotriggeronevent" to "created()",
                    "setunitmemory" to "started = 1",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("destroyed"), tick = 5)

        assertNull(host.memory["started"])
        assertTrue(runner.logs.any { it.message.startsWith("事件未匹配") })
    }

    // -------------------------------------------------------------------------
    // 2. self.timeAlive / lastConverted / customTimer / hasTakenDamage 求值
    // -------------------------------------------------------------------------

    @Test
    fun `timeAlive laterThanSeconds true after 2 seconds at tick 120`() {
        val host = FakeHost(aliveTicks = 120)
        val ev = evaluator(host)

        val result = ev.evaluateBoolean("self.timeAlive(laterThanSeconds=2)", ctx(tick = 120))

        assertEquals(LogicResult.True, result)
    }

    @Test
    fun `timeAlive laterThanSeconds false before 2 seconds`() {
        val host = FakeHost(aliveTicks = 119)
        val ev = evaluator(host)

        val result = ev.evaluateBoolean("self.timeAlive(laterThanSeconds=2)", ctx(tick = 119))

        assertEquals(LogicResult.False, result)
    }

    @Test
    fun `timeAlive laterThanTicks unsupported because source has no tick parameter`() {
        val host = FakeHost(aliveTicks = 120)
        val ev = evaluator(host)

        val result = ev.evaluateBoolean("self.timeAlive(laterThanTicks=120)", ctx())

        assertTrue(result is LogicResult.Unsupported)
        assertNotNull((result as LogicResult.Unsupported).reason)
        assertTrue(result.reason.contains("laterThanTicks"))
    }

    @Test
    fun `timeAlive withinSeconds returns false after window`() {
        val host = FakeHost(aliveTicks = 120) // 2.0s
        val ev = evaluator(host)

        val result = ev.evaluateBoolean("self.timeAlive(withinSeconds=1)", ctx(tick = 120))

        assertEquals(LogicResult.False, result)
    }

    @Test
    fun `lastConverted customTimer and hasTakenDamage evaluate from host`() {
        val host = FakeHost(lastConvertedTicksField = 120, customTimerTicksField = 60, takenDamage = true)
        val ev = evaluator(host)

        assertEquals(LogicResult.True, ev.evaluateBoolean("self.lastConverted(laterThanSeconds=1)", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.customTimer(laterThanSeconds=2)", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hasTakenDamage()", ctx()))
    }

    // -------------------------------------------------------------------------
    // 3. Unsupported 条件不静默返回 false
    // -------------------------------------------------------------------------

    @Test
    fun `unknown self function returns Unsupported not false`() {
        val host = FakeHost()
        val ev = evaluator(host)

        val result = ev.evaluateBoolean("self.mysteriousFunction(x=1)", ctx())

        assertTrue(result is LogicResult.Unsupported)
        assertNull(result.toBooleanOrNull())
        assertTrue(result.reason.contains("mysteriousFunction"))
    }

    @Test
    fun `unknown number expression returns Unsupported`() {
        val host = FakeHost()
        val ev = evaluator(host)

        val result = ev.evaluateNumber("unknownBareIdentifier", ctx())

        assertTrue(result is NumberResult.Unsupported)
    }

    @Test
    fun `unsupported condition in runner reports and does not fire`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_bad" to mapOf(
                    "autotrigger" to "self.mysteriousFunction()",
                    "setunitmemory" to "x = 1",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(0, ctx(0))

        assertNull(host.memory["x"])
        assertTrue(host.unsupported.isNotEmpty())
        assertTrue(runner.logs.any { it.unsupported && it.message.contains("条件未支持") })
    }

    @Test
    fun `arithmetic and geometry number functions evaluate`() {
        val host = FakeHost()
        val ev = evaluator(host)

        assertEquals(7.0, (ev.evaluateNumber("int(7.9)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(3.0, (ev.evaluateNumber("sqrt(9)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(5.0, (ev.evaluateNumber("max(3, 5)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(3.0, (ev.evaluateNumber("min(3, 5)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(3.0, (ev.evaluateNumber("length('abc')", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(5.0, (ev.evaluateNumber("distance(0, 0, 3, 4)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(25.0, (ev.evaluateNumber("distancesquared(0, 0, 3, 4)", ctx()) as NumberResult.Ok).value, 1.0E-9)
    }

    @Test
    fun `rnd returns a value inside configured range`() {
        val host = FakeHost()
        val ev = evaluator(host)

        val r = ev.evaluateNumber("rnd(10, 20)", ctx(tick = 3))
        assertTrue(r is NumberResult.Ok)
        val v = (r as NumberResult.Ok).value
        assertTrue(v >= 10.0 && v <= 20.0)
    }

    @Test
    fun `cos sin evaluate in radians`() {
        val host = FakeHost()
        val ev = evaluator(host)

        assertEquals(1.0, (ev.evaluateNumber("cos(0)", ctx()) as NumberResult.Ok).value, 1.0E-6)
        assertEquals(0.0, (ev.evaluateNumber("sin(0)", ctx()) as NumberResult.Ok).value, 1.0E-6)
    }

    @Test
    fun `distanceBetween unsupported when host cannot resolve other unit`() {
        val host = FakeHost()
        val ev = evaluator(host)

        val result = ev.evaluateNumber("distanceBetween(self, 'target')", ctx())
        assertTrue(result is NumberResult.Unsupported)
        assertTrue((result as NumberResult.Unsupported).reason.contains("target"))
    }

    @Test
    fun `ammo and speed need host state and stay unsupported with reason`() {
        val host = FakeHost()
        val ev = evaluator(host)

        val ammo = ev.evaluateNumber("self.ammo", ctx())
        assertTrue(ammo is NumberResult.Unsupported)
        assertTrue((ammo as NumberResult.Unsupported).reason.isNotEmpty())

        val speed = ev.evaluateNumber("self.speed", ctx())
        assertTrue(speed is NumberResult.Unsupported)
        assertTrue((speed as NumberResult.Unsupported).reason.isNotEmpty())
    }

    // -------------------------------------------------------------------------
    // 4. 事件匹配：事件名 / 标签 / 白名单参数
    // -------------------------------------------------------------------------

    @Test
    fun `queueItemAdded matches withActionTag when tag present`() {
        val trigger = EngineEvents.parseEventTrigger("queueItemAdded(withActionTag='actionCancel')").first()

        val hit = EngineEvents.matches(trigger, LogicEvent("queueItemAdded", tags = listOf("actionCancel")))
        assertTrue(hit is EventMatch.Matched)

        val miss = EngineEvents.matches(trigger, LogicEvent("queueItemAdded", tags = listOf("otherTag")))
        assertTrue(miss is EventMatch.Mismatch)
    }

    @Test
    fun `tookDamage matches withTag and withProjectileTag`() {
        val tagTrigger = EngineEvents.parseEventTrigger("tookDamage(withTag='attachmentChange')").first()
        assertTrue(
            EngineEvents.matches(tagTrigger, LogicEvent("tookDamage", tags = listOf("attachmentChange")))
                is EventMatch.Matched
        )

        val projTrigger = EngineEvents.parseEventTrigger("tookDamage(withProjectileTag='bullet')").first()
        assertTrue(
            EngineEvents.matches(projTrigger, LogicEvent("tookDamage", tags = listOf("bullet")))
                is EventMatch.Matched
        )
    }

    @Test
    fun `withTag rejected on queueItemAdded per source whitelist`() {
        val trigger = EngineEvents.parseEventTrigger("queueItemAdded(withTag='x')").first()
        val miss = EngineEvents.matches(trigger, LogicEvent("queueItemAdded", tags = listOf("x")))
        assertTrue(miss is EventMatch.Mismatch)
        assertTrue((miss as EventMatch.Mismatch).reason.contains("withTag") || miss.reason.contains("withtag"))
    }

    @Test
    fun `withActionTag rejected on tookDamage per source whitelist`() {
        val trigger = EngineEvents.parseEventTrigger("tookDamage(withActionTag='x')").first()
        val miss = EngineEvents.matches(trigger, LogicEvent("tookDamage", tags = listOf("x")))
        assertTrue(miss is EventMatch.Mismatch)
    }

    @Test
    fun `newMessage matches withTag`() {
        val trigger = EngineEvents.parseEventTrigger("newMessage(withTag='chat')").first()
        assertTrue(
            EngineEvents.matches(trigger, LogicEvent("newMessage", tags = listOf("chat"), message = "hi"))
                is EventMatch.Matched
        )
    }

    @Test
    fun `killedAnyUnit name mismatch does not match`() {
        val trigger = EngineEvents.parseEventTrigger("killedAnyUnit()").first()

        val miss = EngineEvents.matches(trigger, LogicEvent("destroyed"))
        assertTrue(miss is EventMatch.Mismatch)
    }

    @Test
    fun `unsupported event parameter reports mismatch with reason`() {
        // 源码 CustomUnitConfigParser 2992-3020 仅允许 withTag/withProjectileTag/withActionTag；
        // 其它参数（如 unit=）在解析/匹配阶段必须显式标 Unsupported，不能静默忽略。
        val trigger = EngineEvents.parseEventTrigger("killedAnyUnit(unit=tank)").first()

        val miss = EngineEvents.matches(trigger, LogicEvent("killedAnyUnit"))

        assertTrue(miss is EventMatch.Mismatch)
        assertTrue((miss as EventMatch.Mismatch).reason.contains("unit"))
    }

    @Test
    fun `event names table contains all 18 source events`() {
        assertEquals(18, EngineEvents.EVENT_NAMES.size)
        assertTrue(EngineEvents.EVENT_NAMES.contains("created"))
        assertTrue(EngineEvents.EVENT_NAMES.contains("killedanyunit"))
        assertTrue(EngineEvents.EVENT_NAMES.contains("newmessage"))
        assertTrue(EngineEvents.EVENT_NAMES.contains("attachmentremoved"))
        assertTrue(EngineEvents.EVENT_NAMES.contains("completeandactive"))
        assertTrue(EngineEvents.EVENT_NAMES.contains("tookdamage"))
    }

    // -------------------------------------------------------------------------
    // 5. 真实 ini 节解析（autoTrigger / autoTriggerOnEvent / cooldown / actions）
    // -------------------------------------------------------------------------

    @Test
    fun `parses real action section with condition event cooldown and memory action`() {
        val specs = TriggerParser.parse(
            mapOf(
                "action_oncreated" to mapOf(
                    "autotrigger" to "if self.timeAlive(laterThanSeconds=0)",
                    "autotriggeronevent" to "created()",
                    "autotriggercooldowntime" to "1s",
                    "setunitmemory" to "started = 1",
                )
            )
        )

        assertEquals(1, specs.size)
        val spec = specs.first()
        assertEquals("action_oncreated", spec.sectionName)
        assertEquals("if self.timeAlive(laterThanSeconds=0)", spec.condition)
        assertEquals(1, spec.eventTriggers.size)
        assertEquals("created", spec.eventTriggers.first().eventName)
        assertEquals(60, spec.cooldownTicks) // 1s × 60 帧（IniFile.parseUnitValue 761-779 行）
        assertEquals(1, spec.actions.size)
        assertEquals("setunitmemory", spec.actions.first().rawKey)
        assertEquals("started = 1", spec.actions.first().rawValue)
    }

    @Test
    fun `plain condition section fires on tick when condition true`() {
        val host = FakeHost(hpField = 30.0)
        val specs = TriggerParser.parse(
            mapOf(
                "action_lowhp" to mapOf(
                    "autotrigger" to "self.hp(lessThan=50)",
                    "setunitmemory" to "lowHp = 1",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(1, ctx(1))

        assertEquals("1", host.memory["lowHp"])
    }

    @Test
    fun `requireConditional parsed independently from autoTrigger condition`() {
        // 对应 common_slot.ini [hiddenAction_convertOnDeath]：
        // autoTriggerOnEvent: tookDamage / requireConditional: if self.hp(lessThan=1) / convertTo / setBuilt / alsoTriggerAction / tags
        val specs = TriggerParser.parse(
            mapOf(
                "hiddenaction_convertondeath" to mapOf(
                    "autotriggeronevent" to "tookDamage",
                    "requireconditional" to "if self.hp(lessThan=1)",
                    "converto" to "modularSpider_emptySlot",
                    "setbuilt" to "1",
                    "alsotriggeraction" to "tellChangeToParent",
                    "tags" to "actionCancel",
                )
            )
        )

        assertEquals(1, specs.size)
        val spec = specs.first()
        // 语义变更（源码 CustomUnitConfigParser 2739 / CustomUnit.java 3256）：
        // requireConditional 是动作执行门槛，独立于周期条件 autoTrigger；本周期条件字段应为 null。
        assertNull(spec.condition)
        assertEquals("if self.hp(lessThan=1)", spec.requireConditional)
        assertEquals("tookdamage", spec.eventTriggers.first().eventName)
        // tags 是动作节标签（控制键），不应成为执行动作
        assertFalse(spec.actions.any { it.rawKey == "tags" })
        assertTrue(spec.actions.any { it.rawKey == "converto" })
        assertTrue(spec.actions.any { it.rawKey == "setbuilt" })
        assertTrue(spec.actions.any { it.rawKey == "alsotriggeraction" })
    }

    @Test
    fun `requireConditional false blocks event action`() {
        val host = FakeHost(hpField = 100.0) // 不满足 lessThan=1
        val specs = TriggerParser.parse(
            mapOf(
                "hiddenaction_convert" to mapOf(
                    "autotriggeronevent" to "tookDamage",
                    "requireconditional" to "self.hp(lessThan=1)",
                    "converto" to "emptySlot",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("tookDamage"), tick = 0)

        assertFalse(runner.logs.any { it.message.startsWith("动作已执行") })
    }

    @Test
    fun `requireConditional true but periodic condition false does not fire on tick`() {
        // 周期型规则由 autoTrigger 条件把关；requireConditional 通过也不能让条件为假的周期规则触发。
        val host = FakeHost(hpField = 90.0) // 不满足 lessThan=50
        val specs = TriggerParser.parse(
            mapOf(
                "action_lowhp" to mapOf(
                    "autotrigger" to "self.hp(lessThan=50)",
                    "requireconditional" to "true",
                    "setunitmemory" to "lowHp = 1",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(1, ctx(1))

        assertNull(host.memory["lowHp"])
    }

    // -------------------------------------------------------------------------
    // 6. alsoTriggerAction：联动、repeat、链式
    // -------------------------------------------------------------------------

    @Test
    fun `alsoTriggerAction chains into other action section`() {
        val host = FakeHost(hpField = 80.0)
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotriggeronevent" to "created()",
                    "alsotriggeraction" to "action_b",
                ),
                "action_b" to mapOf(
                    "setunitmemory" to "recordedHp = self.hp",
                ),
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertEquals("80", host.memory["recordedHp"])
        assertTrue(runner.logs.any { it.message.contains("联动触发动作节: action_b") })
    }

    @Test
    fun `alsoTriggerAction repeat fires target action repeat times`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotriggeronevent" to "created()",
                    "alsotriggeraction" to "action_b",
                    "alsotriggeractionrepeat" to "3",
                ),
                "action_b" to mapOf(
                    "setunitmemory" to "hits = self.memory(hits, default=0) + 1",
                ),
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertEquals("3", host.memory["hits"])
    }

    @Test
    fun `alsoTriggerAction chains through second section`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotriggeronevent" to "created()",
                    "alsotriggeraction" to "action_b",
                ),
                "action_b" to mapOf(
                    "alsotriggeraction" to "action_c",
                ),
                "action_c" to mapOf(
                    "setunitmemory" to "reached = 1",
                ),
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertEquals("1", host.memory["reached"])
    }

    @Test
    fun `alsoTriggerAction missing target reports unsupported`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotriggeronevent" to "created()",
                    "alsotriggeraction" to "action_nonexistent",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertTrue(host.unsupported.any { it.contains("action_nonexistent") })
        assertTrue(runner.logs.any { it.unsupported && it.message.contains("找不到动作节") })
    }

    // -------------------------------------------------------------------------
    // 7. 事件 + 条件组合：源码语义
    // -------------------------------------------------------------------------

    @Test
    fun `event matched and requireConditional false does not fire`() {
        val host = FakeHost(aliveTicks = 0)
        val specs = TriggerParser.parse(
            mapOf(
                "action_delayed" to mapOf(
                    "autotriggeronevent" to "created()",
                    "requireconditional" to "self.timeAlive(laterThanSeconds=2)",
                    "setunitmemory" to "started = 1",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertNull(host.memory["started"])
    }

    // -------------------------------------------------------------------------
    // 8. 冷却：单位级共享；事件型绕过冷却
    // -------------------------------------------------------------------------

    @Test
    fun `cooldown blocks second firing within cooldown ticks`() {
        val host = FakeHost(hpField = 10.0) // 始终满足 lowHp 条件
        val specs = TriggerParser.parse(
            mapOf(
                "action_lowhp" to mapOf(
                    "autotrigger" to "self.hp(lessThan=50)",
                    "autotriggercooldowntime" to "1s", // 60 tick 冷却
                    "setunitmemory" to "fires = self.memory(count, default=0) + 1",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(0, ctx(0))
        runner.onTick(1, ctx(1)) // 冷却内，不应再触发

        val fireLogs = runner.logs.filter { it.message.startsWith("动作已执行") }
        assertEquals(1, fireLogs.size)
    }

    @Test
    fun `shared cooldown suppresses other periodic rule in same unit`() {
        // 源码 CustomUnit.autoTriggerCooldownTimer 是单位级单一计时器（120 行），任一周期条件触发后重置；
        // 冷却期内同单位的其它周期规则也被跳过（updateAutoTriggers 4508-4514）。
        val host = FakeHost(hpField = 10.0, aliveTicks = 120)
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotrigger" to "self.hp(lessThan=50)",
                    "autotriggercooldowntime" to "1s",
                    "setunitmemory" to "aFired = 1",
                ),
                "action_b" to mapOf(
                    "autotrigger" to "self.timeAlive(laterThanSeconds=0)",
                    "setunitmemory" to "bFired = 1",
                ),
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(0, ctx(0))
        runner.onTick(1, ctx(1)) // 冷却期内：action_b 也被共享冷却压制

        assertEquals("1", host.memory["aFired"])
        assertNull(host.memory["bFired"])
    }

    @Test
    fun `event action bypasses periodic cooldown`() {
        // 源码事件绑定在 triggerUnitEvent 直接入队执行（4435-4459），不经过 autoTriggerCooldownTimer。
        val host = FakeHost(hpField = 10.0)
        val specs = TriggerParser.parse(
            mapOf(
                "action_periodic" to mapOf(
                    "autotrigger" to "self.hp(lessThan=50)",
                    "autotriggercooldowntime" to "1s",
                    "setunitmemory" to "periodic = 1",
                ),
                "action_onhit" to mapOf(
                    "autotriggeronevent" to "tookDamage",
                    "setunitmemory" to "hit = 1",
                ),
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(0, ctx(0)) // 周期规则触发并进入冷却
        runner.onEvent(LogicEvent("tookDamage"), tick = 1) // 事件型不受冷却影响

        assertEquals("1", host.memory["periodic"])
        assertEquals("1", host.memory["hit"])
    }

    // -------------------------------------------------------------------------
    // 9. 动作：setUnitMemory / updateUnitMemory / addActionCooldownTime
    // -------------------------------------------------------------------------

    @Test
    fun `setUnitMemory writes number expression and string literal`() {
        val host = FakeHost(hpField = 42.0, xPos = 13.0)
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotrigger" to "true",
                    "setunitmemory" to "hpNow = self.hp",
                    "setunitmemory2" to "tag = 'front'",
                )
            )
        )
        // 注意：第二个 setUnitMemory2 不是已知动作键，走 hostAction；仅验证已知键 setUnitMemory
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(0, ctx(0))

        assertEquals("42", host.memory["hpNow"])
    }

    @Test
    fun `updateUnitMemory writes memory like setUnitMemory`() {
        val host = FakeHost(hpField = 77.0)
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotriggeronevent" to "created()",
                    "updateunitmemory" to "hpSaved = self.hp",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertEquals("77", host.memory["hpSaved"])
    }

    @Test
    fun `addActionCooldownTime records frames and applyTo`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_a" to mapOf(
                    "autotrigger" to "true",
                    "addactioncooldowntime" to "30",
                    "addactioncooldownapplytoactions" to "action_b, action_c",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(0, ctx(0))

        assertEquals(30, host.cooldowns.first { it.second == null }.first)
        assertEquals("action_b, action_c", host.cooldowns.last { it.second != null }.second)
    }

    // -------------------------------------------------------------------------
    // 10. 常见 self.* 函数与参数、逻辑链
    // -------------------------------------------------------------------------

    @Test
    fun `self property reads and comparison parameters`() {
        val host = FakeHost(
            hpField = 40.0, maxHpField = 100.0, energyField = 55.0,
            xPos = 120.0, yPos = 80.0, rotation = 90.0, teamIdField = 2,
            completed = true, moving = true, attacking = false, overWater = false,
        )
        val ev = evaluator(host)

        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hp(lessThan=50)", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.maxHp() == 100", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.energy(greaterThan=50)", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.x == 120", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.dir == 90", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.teamId == 2", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.completed", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isMoving", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.isAttacking", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.overWater", ctx()))

        assertEquals(40.0, (ev.evaluateNumber("self.hp", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(120.0, (ev.evaluateNumber("self.x", ctx()) as NumberResult.Ok).value, 1.0E-9)
    }

    @Test
    fun `bare property and paren property evaluate equivalently`() {
        val host = FakeHost(hpField = 40.0, completed = true, moving = true)
        val ev = evaluator(host)

        // 无括号与带括号写法等价（源码注册名见 LogicCatalog）
        assertEquals(ev.evaluateBoolean("self.completed", ctx()), ev.evaluateBoolean("self.completed()", ctx()))
        assertEquals(ev.evaluateBoolean("self.isMoving", ctx()), ev.evaluateBoolean("self.isMoving()", ctx()))
        assertEquals(ev.evaluateBoolean("self.hp", ctx()), ev.evaluateBoolean("self.hp()", ctx()))

        // 数值路径无括号取值
        assertEquals(40.0, (ev.evaluateNumber("self.hp", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(100.0, (ev.evaluateNumber("self.maxHp", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(1.0, (ev.evaluateNumber("self.completed", ctx()) as NumberResult.Ok).value, 1.0E-9)
    }

    @Test
    fun `and or not and brace chain evaluate`() {
        val host = FakeHost(hpField = 10.0, moving = true)
        val ev = evaluator(host)

        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hp(lessThan=50) and self.isMoving", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hp(greaterThan=90) or self.isMoving", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("not self.isMoving", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("{ self.hp(lessThan=50) and self.isMoving }", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("always", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("never", ctx()))
    }

    @Test
    fun `max min and memory default number functions`() {
        val host = FakeHost()
        host.memory["saved"] = "7"
        val ev = evaluator(host)

        assertEquals(10.0, (ev.evaluateNumber("max(7, 10)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(7.0, (ev.evaluateNumber("min(7, 10)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(7.0, (ev.evaluateNumber("memory(saved)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(3.0, (ev.evaluateNumber("memory(missing, default=3)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(2.0, (ev.evaluateNumber("memory(missing, index=0, default=2)", ctx()) as NumberResult.Ok).value, 1.0E-9)
    }

    // -------------------------------------------------------------------------
    // 11. LogicCatalog 导出
    // -------------------------------------------------------------------------

    @Test
    fun `catalog exposes events boolean functions number functions and action keys`() {
        assertEquals(18, LogicCatalog.eventNames.size)
        assertTrue(LogicCatalog.booleanFunctions.containsKey("hp"))
        assertTrue(LogicCatalog.booleanFunctions.containsKey("timealive"))
        assertTrue(LogicCatalog.numberFunctions.containsKey("memory"))
        assertTrue(LogicCatalog.numberFunctions.containsKey("max"))
        assertTrue(LogicCatalog.actionKeys.contains("setunitmemory"))
        assertTrue(LogicCatalog.actionKeys.contains("alsotriggeraction"))
        assertTrue(LogicCatalog.actionKeys.contains("addactioncooldowntime"))

        val hpArgs = LogicCatalog.booleanFunctions.getValue("hp").argNames
        assertTrue(hpArgs.contains("greaterThan"))
        assertTrue(hpArgs.contains("lessThan"))
        assertTrue(hpArgs.contains("equalTo"))
        val timeArgs = LogicCatalog.booleanFunctions.getValue("timealive").argNames
        assertTrue(timeArgs.contains("laterThanSeconds"))
        assertTrue(timeArgs.contains("withinSeconds"))
    }

    // -------------------------------------------------------------------------
    // 12. 未模拟动作：经 hostAction 回调；未被宿主处理时记 Unsupported
    // -------------------------------------------------------------------------

    @Test
    fun `unknown action logs unsupported and calls host callback`() {
        val host = FakeHost()
        val specs = TriggerParser.parse(
            mapOf(
                "action_mystery" to mapOf(
                    "autotrigger" to "true",
                    "spawnUnit" to "tank",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onTick(0, ctx(0))

        assertTrue(host.hostHandled.any { it.first == "spawnunit" })
        assertTrue(runner.logs.any { it.unsupported && it.message.contains("spawnunit") })
    }

    // -------------------------------------------------------------------------
    // 13. 补齐：高度 / 标签 / 旗标 / 地形布尔（源码 HeightBoolean/TagsBoolean/HasFlagBoolean）
    // -------------------------------------------------------------------------

    @Test
    fun `flying underwater ground derive from host height`() {
        val ev = evaluator(FakeHost(heightField = 10.0))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.flying", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.underwater", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.ground", ctx()))

        val evLow = evaluator(FakeHost(heightField = -5.0))
        assertEquals(LogicResult.True, evLow.evaluateBoolean("self.underwater", ctx()))
        assertEquals(LogicResult.False, evLow.evaluateBoolean("self.flying", ctx()))

        val evMid = evaluator(FakeHost(heightField = 0.0))
        assertEquals(LogicResult.True, evMid.evaluateBoolean("self.ground", ctx()))
    }

    @Test
    fun `height boolean unsupported when host does not provide posZ`() {
        val ev = evaluator(FakeHost())
        val r = ev.evaluateBoolean("self.flying", ctx())
        assertTrue(r is LogicResult.Unsupported)
        assertTrue((r as LogicResult.Unsupported).reason.contains("posZ"))
    }

    @Test
    fun `tags matches includes against host tag list`() {
        val ev = evaluator(FakeHost(tagsField = "infantry, heavy"))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.tags(includes='infantry')", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.tags(includes='air')", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hasTags(includes='heavy')", ctx()))
    }

    @Test
    fun `tags unsupported when host does not provide tags`() {
        val ev = evaluator(FakeHost())
        val r = ev.evaluateBoolean("self.tags(includes='x')", ctx())
        assertTrue(r is LogicResult.Unsupported)
        assertTrue((r as LogicResult.Unsupported).reason.contains("标签"))
    }

    @Test
    fun `hasFlag reads host flag state and rejects missing id`() {
        val ev = evaluator(FakeHost(flagField = true))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hasFlag(3)", ctx()))

        val evUnset = evaluator(FakeHost(flagField = false))
        assertEquals(LogicResult.False, evUnset.evaluateBoolean("self.hasFlag(3)", ctx()))

        val evNoHost = evaluator(FakeHost())
        val r = evNoHost.evaluateBoolean("self.hasFlag(3)", ctx())
        assertTrue(r is LogicResult.Unsupported)

        val rNoId = evNoHost.evaluateBoolean("self.hasFlag()", ctx())
        assertTrue(rNoId is LogicResult.Unsupported)
        assertTrue((rNoId as LogicResult.Unsupported).reason.contains("id"))
    }

    @Test
    fun `isOverOpenLand reads host terrain state`() {
        assertEquals(LogicResult.True, evaluator(FakeHost(overOpenLandField = true))
            .evaluateBoolean("self.isOverOpenLand", ctx()))
        val r = evaluator(FakeHost()).evaluateBoolean("self.isOverOpenLand", ctx())
        assertTrue(r is LogicResult.Unsupported)
    }

    // -------------------------------------------------------------------------
    // 14. 补齐：单位数值读取（队列 / 挂载 / 连接 / 建造 / 击杀 / 资源 / 序号）
    // -------------------------------------------------------------------------

    @Test
    fun `number getters read host state`() {
        val host = FakeHost(
            maxShieldField = 40.0,
            energyIncludingQueuedField = 22.0,
            heightField = 3.0,
            queueSizeField = 4.0,
            attachedUnitsField = 2.0,
            connectionsField = 1.0,
            queuedWaypointsField = 3.0,
            builtAmountField = 0.5,
            killsField = 7.0,
            transportingCountField = 5.0,
            priceCreditsField = 120.0,
            resources = mapOf("metal" to 88.0),
            thisActionIdx = 2,
        )
        val ev = evaluator(host)
        val num = { expr: String -> (ev.evaluateNumber(expr, ctx()) as NumberResult.Ok).value }
        assertEquals(40.0, num("self.maxShield"))
        assertEquals(22.0, num("self.energyIncludingQueued"))
        assertEquals(3.0, num("self.height"))
        assertEquals(4.0, num("self.queueSize"))
        assertEquals(2.0, num("self.numberOfAttachedUnits"))
        assertEquals(1.0, num("self.numberOfConnections"))
        assertEquals(3.0, num("self.numberOfQueuedWaypoints"))
        assertEquals(0.5, num("self.builtAmount"))
        assertEquals(7.0, num("self.kills"))
        assertEquals(5.0, num("self.transportingCount"))
        assertEquals(120.0, num("self.priceCredits"))
        assertEquals(88.0, num("self.resource(type='metal')"))
        assertEquals(2.0, num("thisActionIndex"))
    }

    @Test
    fun `resource unsupported when host lacks resource`() {
        val ev = evaluator(FakeHost(resources = emptyMap()))
        val r = ev.evaluateNumber("self.resource(type='metal')", ctx())
        assertTrue(r is NumberResult.Unsupported)
        assertTrue((r as NumberResult.Unsupported).reason.contains("metal"))
    }

    @Test
    fun `number getter unsupported when host does not provide state`() {
        val ev = evaluator(FakeHost())
        val r = ev.evaluateNumber("self.queueSize", ctx())
        assertTrue(r is NumberResult.Unsupported)
    }

    // -------------------------------------------------------------------------
    // 15. 补齐：eventData 事件参数与 squareRoot 源码注册名
    // -------------------------------------------------------------------------

    @Test
    fun `eventData reads event args with default`() {
        val ev = evaluator(FakeHost())
        val withArgs = LogicContext(tick = 0, eventArgs = mapOf("count" to "5", "text" to "abc"))
        assertEquals(5.0, (ev.evaluateNumber("eventData(name='count')", withArgs) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(3.0, (ev.evaluateNumber("eventData('missing', default=3)", withArgs) as NumberResult.Ok).value, 1.0E-9)

        val bad = ev.evaluateNumber("eventData('text')", withArgs)
        assertTrue(bad is NumberResult.Unsupported)
        assertTrue((bad as NumberResult.Unsupported).reason.contains("不是数值"))
    }

    @Test
    fun `squareRoot registered name and sqrt alias both work`() {
        val ev = evaluator(FakeHost())
        assertEquals(3.0, (ev.evaluateNumber("squareRoot(9)", ctx()) as NumberResult.Ok).value, 1.0E-9)
        assertEquals(3.0, (ev.evaluateNumber("sqrt(9)", ctx()) as NumberResult.Ok).value, 1.0E-9)
    }

    // -------------------------------------------------------------------------
    // 16. 目录：新增源码有据的函数/动作键；非源码键不再列入
    // -------------------------------------------------------------------------

    @Test
    fun `catalog includes newly routed functions and source action keys`() {
        assertTrue(LogicCatalog.booleanFunctions.containsKey("flying"))
        assertTrue(LogicCatalog.booleanFunctions.containsKey("tags"))
        assertTrue(LogicCatalog.booleanFunctions.containsKey("hasflag"))
        assertTrue(LogicCatalog.numberFunctions.containsKey("queuesize"))
        assertTrue(LogicCatalog.numberFunctions.containsKey("resource"))
        assertTrue(LogicCatalog.numberFunctions.containsKey("eventdata"))
        assertTrue(LogicCatalog.numberFunctions.containsKey("squareroot"))

        val keys = LogicCatalog.actionKeys
        assertTrue(keys.contains("deleteself"))
        assertTrue(keys.contains("produceunits"))
        assertTrue(keys.contains("fireturretxatground"))
        assertTrue(keys.contains("sendmessageto"))
        // 下列键在源码中并非单位动作键（spawnUnit 属投射物模板；setAnimation/资源增减为非源码命名），不应列入目录
        assertFalse(keys.contains("setanimation"))
        assertFalse(keys.contains("addglobalresource"))
        assertFalse(keys.contains("setunittarget"))
    }

    // -------------------------------------------------------------------------
    // 17. v4 补齐：宿主状态布尔 / 数值（源码注册表 22-96 行；宿主缺失返回 Unsupported，不假 false）
    // -------------------------------------------------------------------------

    @Test
    fun `new host-backed booleans evaluate from state and stay unsupported`() {
        val ev = evaluator(
            FakeHost(
                activeWaypoint = true, inMap = true, touchingWater = false,
                overCliff = true, overPassable = false, transportingTag = true, transportUnloading = true,
                energyRecharging = true, hasParentFlag = true, hasResourcesFlag = true, reversing = true,
                neutralTeam = true, controlledByAi = true, teamDefeatedTechFlag = true, teamWipedOutFlag = true,
                teamVictoryFlag = true, nukesEnabled = true,
            )
        )
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hasActiveWaypoint()", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isInMap", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.inwater", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isOverClift", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.isOverPassableTile", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.transportingUnitWithTags(includes='infantry')", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isTransportUnloading", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isEnergyRecharging", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hasParent", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.hasResources", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isReversing", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isOnNeutralTeam", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isControlledByAI", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.teamDefeatedTech", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.teamWipedOut", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.teamVictory", ctx()))
        assertEquals(LogicResult.True, ev.evaluateBoolean("game.nukesEnabled", ctx()))

        val evNone = evaluator(FakeHost())
        assertTrue(evNone.evaluateBoolean("self.hasActiveWaypoint()", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isInMap", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.inwater", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isOverCliff", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isOverPassableTile", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.transportingUnitWithTags(includes='x')", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isTransportUnloading", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isEnergyRecharging", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.hasParent", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.hasResources", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isReversing", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isOnNeutralTeam", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.isControlledByAI", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.teamDefeatedTech", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.teamWipedOut", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("self.teamVictory", ctx()) is LogicResult.Unsupported)
        assertTrue(evNone.evaluateBoolean("game.nukesEnabled", ctx()) is LogicResult.Unsupported)
    }

    @Test
    fun `new game and team numbers evaluate and stay unsupported`() {
        val ev = evaluator(FakeHost(mapWidth = 1024.0, mapHeight = 768.0, unitsInTeam = 5.0, nukesEnabled = false))
        assertEquals(1024.0, (ev.evaluateNumber("game.mapWidth", ctx()) as NumberResult.Ok).value, 1e-9)
        assertEquals(768.0, (ev.evaluateNumber("game.mapHeight", ctx()) as NumberResult.Ok).value, 1e-9)
        assertEquals(5.0, (ev.evaluateNumber("self.numberOfUnitsInTeam", ctx()) as NumberResult.Ok).value, 1e-9)
        assertEquals(0.0, (ev.evaluateNumber("game.nukesEnabled", ctx()) as NumberResult.Ok).value, 1e-9)

        val evNone = evaluator(FakeHost())
        assertTrue(evNone.evaluateNumber("game.mapWidth", ctx()) is NumberResult.Unsupported)
        assertTrue(evNone.evaluateNumber("game.mapHeight", ctx()) is NumberResult.Unsupported)
        assertTrue(evNone.evaluateNumber("self.numberOfUnitsInTeam", ctx()) is NumberResult.Unsupported)
        assertTrue(evNone.evaluateNumber("game.nukesEnabled", ctx()) is NumberResult.Unsupported)
    }

    @Test
    fun `energy ammo and team derived booleans`() {
        val half = evaluator(FakeHost(energyField = 50.0, maxEnergyField = 60.0))
        assertEquals(LogicResult.False, half.evaluateBoolean("self.isEnergyFull", ctx()))
        assertEquals(LogicResult.False, half.evaluateBoolean("self.isEnergyEmpty", ctx()))
        val empty = evaluator(FakeHost(energyField = 0.0, maxEnergyField = 60.0))
        assertEquals(LogicResult.True, empty.evaluateBoolean("self.isEnergyEmpty", ctx()))
        val full = evaluator(FakeHost(energyField = 60.0, maxEnergyField = 60.0))
        assertEquals(LogicResult.True, full.evaluateBoolean("self.isEnergyFull", ctx()))

        val ammo = evaluator(FakeHost(ammoField = 0.0))
        assertEquals(LogicResult.True, ammo.evaluateBoolean("self.isAmmoEmpty", ctx()))
        val ammoNone = evaluator(FakeHost())
        assertTrue(ammoNone.evaluateBoolean("self.isAmmoEmpty", ctx()) is LogicResult.Unsupported)

        val team = evaluator(FakeHost(unitsInTeam = 3.0))
        assertEquals(LogicResult.True, team.evaluateBoolean("self.hasUnitInTeam", ctx()))
        assertEquals(LogicResult.False, team.evaluateBoolean("self.noUnitInTeam", ctx()))
        val alone = evaluator(FakeHost(unitsInTeam = 0.0))
        assertEquals(LogicResult.False, alone.evaluateBoolean("self.hasUnitInTeam", ctx()))
        assertEquals(LogicResult.True, alone.evaluateBoolean("self.noUnitInTeam", ctx()))
        val teamNone = evaluator(FakeHost())
        assertTrue(teamNone.evaluateBoolean("self.hasUnitInTeam", ctx()) is LogicResult.Unsupported)
    }

    @Test
    fun `isResourceLargerThan compares two host resources`() {
        val ev = evaluator(FakeHost(resources = mapOf("metal" to 100.0, "crystal" to 30.0)))
        assertEquals(LogicResult.True, ev.evaluateBoolean("self.isResourceLargerThan(source='metal', compareTarget='crystal')", ctx()))
        assertEquals(LogicResult.False, ev.evaluateBoolean("self.isResourceLargerThan(source='crystal', compareTarget='metal')", ctx()))
        val evMissing = evaluator(FakeHost())
        assertTrue(evMissing.evaluateBoolean("self.isResourceLargerThan(source='a', compareTarget='b')", ctx()) is LogicResult.Unsupported)
    }

    @Test
    fun `top speed derives from velocity and move speed`() {        val fast = evaluator(FakeHost(moveSpeedField = 5.0, velocityXField = 6.0, velocityYField = 0.0))
        assertEquals(LogicResult.True, fast.evaluateBoolean("self.maxspeed", ctx()))
        val slow = evaluator(FakeHost(moveSpeedField = 5.0, velocityXField = 1.0, velocityYField = 0.0))
        assertEquals(LogicResult.False, slow.evaluateBoolean("self.isAtTopSpeed", ctx()))
        val none = evaluator(FakeHost())
        assertTrue(none.evaluateBoolean("self.maxspeed", ctx()) is LogicResult.Unsupported)
    }

    @Test
    fun `v4 catalog exposes new booleans numbers and attachment action keys`() {
        listOf(
            "hasactivewaypoint", "isinmap", "inwater", "isoverclift", "isoverpassabletile",
            "transportingunitwithtags", "istransportunloading", "isenergyrecharging", "hasparent",
            "hasresources", "isreversing", "isresourcelargerthan", "isonneutralteam", "iscontrolledbyai", "teamdefeatedtech",
            "teamwipedout", "teamvictory", "nukesenabled", "isenergyfull", "isenergyempty", "isammoempty",
            "hasunitinteam", "nouniteam", "maxspeed",
        ).forEach {
            assertTrue(LogicCatalog.booleanFunctions.containsKey(it), "缺布尔函数目录: $it")
        }
        listOf("mapwidth", "mapheight", "numberofunitsinteam", "nukesenabled").forEach {
            assertTrue(LogicCatalog.numberFunctions.containsKey(it), "缺数值函数目录: $it")
        }
        val keys = LogicCatalog.actionKeys
        assertTrue(keys.contains("attachmentsaddnewunits"))
        assertTrue(keys.contains("attachmentsdeletenumunits"))
        assertTrue(keys.contains("attachmentsdisconnect"))
        assertTrue(keys.contains("attachmentsunload"))
    }
}
