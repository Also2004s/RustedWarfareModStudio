package com.rwmodstudio.feature.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 线路 D 测试：autoTrigger 条件 / 事件 / 动作语义。
 * 覆盖契约 D 章节要求的 6 类场景：created 事件、timeAlive 求值、Unsupported 不静默、事件匹配、
 * 真实节解析、alsoTriggerAction 链式；另加冷却与事件+条件组合。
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
    // 2. self.timeAlive 求值（laterThanSeconds；laterThanTicks 源码不支持）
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

    // -------------------------------------------------------------------------
    // 4. 事件匹配：事件名 / 标签 / 不支持参数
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
    fun `tookDamage matches withTag when tag present`() {
        val trigger = EngineEvents.parseEventTrigger("tookDamage(withTag='attachmentChange')").first()

        val hit = EngineEvents.matches(trigger, LogicEvent("tookDamage", tags = listOf("attachmentChange")))
        assertTrue(hit is EventMatch.Matched)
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
                    "autotriggercooldowntime" to "1",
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
        assertEquals(60, spec.cooldownTicks) // 1 秒 × 60 tick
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
    fun `parses real hiddenAction section with requireConditional event and control keys`() {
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
        assertEquals("if self.hp(lessThan=1)", spec.condition)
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
    // 7. 事件 + 条件组合：事件匹配但条件 False 时不执行
    // -------------------------------------------------------------------------

    @Test
    fun `event matched but condition false does not fire`() {
        val host = FakeHost(aliveTicks = 0) // 刚创建，timeAlive 不满足
        val specs = TriggerParser.parse(
            mapOf(
                "action_delayed" to mapOf(
                    "autotriggeronevent" to "created()",
                    "autotrigger" to "self.timeAlive(laterThanSeconds=2)",
                    "setunitmemory" to "started = 1",
                )
            )
        )
        val runner = TriggerRunner(specs, evaluator(host), host)

        runner.onEvent(LogicEvent("created"), tick = 0)

        assertNull(host.memory["started"])
    }

    // -------------------------------------------------------------------------
    // 8. 冷却：触发后冷却期内不再触发
    // -------------------------------------------------------------------------

    @Test
    fun `cooldown blocks second firing within cooldown ticks`() {
        val host = FakeHost(hpField = 10.0) // 始终满足 lowHp 条件
        val specs = TriggerParser.parse(
            mapOf(
                "action_lowhp" to mapOf(
                    "autotrigger" to "self.hp(lessThan=50)",
                    "autotriggercooldowntime" to "1", // 60 tick 冷却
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

    // -------------------------------------------------------------------------
    // 9. 未模拟动作：经 hostAction 回调；未被宿主处理时记 Unsupported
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
}
