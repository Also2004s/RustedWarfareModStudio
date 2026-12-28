package com.rwmodstudio.feature.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BuiltInEngineSmokeTest {

    private fun tankFile(): File = File("D:/ALSO2004/Rusted Warfare/assets/units/tanks/tank.ini")

    @Test
    fun vanillaTankParsesValidatesAndSimulates() {
        val tank = tankFile()
        if (!tank.isFile) return
        val text = tank.readText()
        val index = EngineProjectLoader.load(tank.absolutePath, text, "")
        val report = BuiltInValidator.validate(index)
        assertEquals(0, report.errors.size, "原版 tank.ini 不应有错误: ${report.errors.map { it.message }}")
        val spec = EngineUnitSpec.from(index)
        assertEquals(3, spec.graphics.totalFrames)
        assertEquals("tank.png", spec.graphics.image)
        assertEquals("tank_turret.png", spec.graphics.imageTurret)
        assertEquals("tank_dead.png", spec.graphics.imageWreak)
        assertTrue(spec.graphics.shadowIsAuto)
        assertEquals(1f, spec.graphics.shadowOffsetX, 0.001f)
        assertEquals(1.1f, spec.movement.moveSpeed, 0.001f)
        assertEquals(0.07f, spec.movement.moveAccelerationSpeed, 0.001f)
        assertEquals("LAND", spec.movement.movementType)
        assertEquals(130f, spec.maxAttackRange, 0.001f)
        assertEquals(75, spec.shootDelayTicks)
        assertEquals(210f, spec.maxHp, 0.001f)
        assertEquals(11f, spec.radius, 0.001f)
        assertEquals(1, spec.turrets.size)
        val t1 = spec.turrets[0]
        assertEquals(1, spec.projectiles[t1.projectileSection]?.index)
        assertEquals(25f, spec.projectiles[t1.projectileSection]?.directDamage!!, 0.001f)
        assertEquals(60f, spec.projectiles[t1.projectileSection]?.lifeTicks!!, 0.001f)
        assertEquals(5f, spec.projectiles[t1.projectileSection]?.speed!!, 0.001f)
        assertEquals(1f, t1.turnSpeedAcceleration, 0.001f)
        assertEquals("small", t1.shootFlame)
        assertEquals(-2f, t1.recoilOffset, 0.001f)
        assertTrue(t1.canShoot)
        // 原版 tank.ini：animation_moving_start: 0 / animation_moving_end: 2 / animation_moving_speed: 1
        assertEquals(0, spec.graphics.animMoveStart)
        assertEquals(2, spec.graphics.animMoveEnd)
        assertEquals(1f, spec.graphics.animMoveSpeed, 0.001f)

        val sim = EngineSimulator(spec, tank, "tank")
        sim.reset(false)
        sim.fire()
        var snap = sim.snapshot()
        assertEquals(1, snap.projectiles.size)
        val p0 = snap.projectiles[0]
        // tank projectile_1 无 image：frame 字段直接作为 frameIndex
        assertEquals(1, p0.frameIndex)
        assertEquals(1f, p0.scale, 0.001f)
        assertNotNull(snap.units[0].imageRefs)
        assertEquals("tank.png", snap.units[0].imageRefs?.image)
        assertEquals("tank_turret.png", snap.units[0].imageRefs?.imageTurret)
        assertEquals("tank_dead.png", snap.units[0].imageRefs?.imageWreak)
        assertEquals(1, snap.units[0].turrets.size)
        assertEquals("ground", snap.units[0].drawLayer)
        assertEquals("projectiles", p0.drawLayer)
        sim.setTarget(sim.snapshot().units[0].x + 120f, sim.snapshot().units[0].y)
        var moved = false
        var frameChanged = false
        repeat(60) {
            snap = sim.step()
            val u = snap.units[0]
            if (kotlin.math.abs(u.x - 200f) > 1f) moved = true
            if (u.displayFrame != spec.graphics.defaultFrame) frameChanged = true
        }
        assertTrue(moved, "单位应移动")
        assertTrue(frameChanged, "移动时应推进帧动画")
        val before = snap.projectiles.size
        repeat(70) { snap = sim.step() }
        assertTrue(snap.projectiles.size <= before, "投射物寿命结束后应消失")
    }

    @Test
    fun vanillaCatalogScan() {
        val root = File("D:/ALSO2004/Rusted Warfare/assets/units")
        if (!root.isDirectory) return
        val all = mutableListOf<String>()
        val allowedWarningRules = setOf("unit-ref-missing", "action-ref-missing")
        var errorCount = 0
        var parsed = 0
        root.walkTopDown().filter { it.isFile && it.extension == "ini" }.forEach { f ->
            val text = f.readText()
            val index = EngineProjectLoader.load(f.absolutePath, text, root.absolutePath)
            val report = BuiltInValidator.validate(index)
            val spec = EngineUnitSpec.from(index)
            parsed++
            errorCount += report.errors.size
            report.errors.forEach {
                all.add("E|${f.relativeTo(root).path}|${it.ruleId}|${it.message.take(50)}")
            }
            report.warnings.filter { it.ruleId !in allowedWarningRules }.forEach {
                all.add("W|${f.relativeTo(root).path}|${it.ruleId}|${it.message.take(40)}")
            }
            if (spec.graphics.totalFrames < 1) all.add("${f.name}: bad totalFrames")
        }
        File("build/vanilla_scan.txt").writeText("parsed=$parsed errors=$errorCount\n" + all.joinToString("\n"))
        assertTrue(parsed > 100, "应扫描到大量原版 ini")
        assertTrue(errorCount == 0, "原版目录出现验证错误，详情见 build/vanilla_scan.txt；前几条：${all.filter { it.startsWith("E|") }.take(8)}")
        assertTrue(all.none { it.startsWith("W|") }, "原版目录出现未列明的警告，前几条：${all.filter { it.startsWith("W|") }.take(8)}")
    }

    @Test
    fun validatorCatchesBrokenCode() {
        val f = File.createTempFile("broken_engine", ".ini")
        try {
            val text = """
                [core]
                name: broken
                maxHp: abc
                radius：12
                copyFrom: missing_template
                [graphics]
                image: nope.png
                total_frames: 0
                [hiddenAction_test]
                autoTriggerOnEvent: madeUpEvent
                isVisible: true
            """.trimIndent()
            val index = EngineProjectLoader.load(f.absolutePath, text, f.parent)
            val report = BuiltInValidator.validate(index)
            assertTrue(report.errors.any { it.ruleId == "syntax-fullwidth-colon" })
            assertTrue(report.errors.any { it.ruleId == "numeric-invalid" })
            assertTrue(report.errors.any { it.ruleId == "copyfrom-missing" })
            assertTrue(report.errors.any { it.ruleId == "numeric-range" })
            // 原版 Parser:2977 事件名未知 throw、Parser:2746 hiddenAction isVisible throw → ERROR
            assertTrue(report.errors.any { it.ruleId == "event-unknown" })
            assertTrue(report.warnings.any { it.ruleId == "image-missing" })
            assertTrue(report.errors.any { it.ruleId == "hidden-isvisible" })
        } finally {
            f.delete()
        }
    }

    @Test
    fun copyFromInheritanceMergesParentAndChild() {
        val dir = File.createTempFile("engine_project", "").let { f -> f.delete(); f.mkdirs(); f }
        try {
            val parent = File(dir, "base_tank.ini")
            parent.writeText(
                """
                [core]
                name: base
                maxHp: 200
                radius: 10
                [graphics]
                total_frames: 4
                image: base.png
                [movement]
                moveSpeed: 2
                maxTurnSpeed: 3
                """.trimIndent()
            )
            val child = File(dir, "child_tank.ini")
            val childText = """
                [core]
                copyFrom: base_tank
                name: child
                [graphics]
                animation_moving_start: 1
                animation_moving_end: 3
            """.trimIndent()
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            val spec = EngineUnitSpec.from(index)
            assertEquals(4, spec.graphics.totalFrames)
            assertEquals("base.png", spec.graphics.image)
            assertEquals(200f, spec.maxHp, 0.001f)
            assertEquals(2f, spec.movement.moveSpeed, 0.001f)
            assertEquals(1, spec.graphics.animMoveStart)
            assertEquals(3, spec.graphics.animMoveEnd)
            val report = BuiltInValidator.validate(index)
            assertTrue(report.errors.none { it.ruleId == "copyfrom-missing" })
        } finally {
            dir.deleteRecursively()
        }
    }
}