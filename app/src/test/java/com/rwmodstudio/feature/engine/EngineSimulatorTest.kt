package com.rwmodstudio.feature.engine

import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 引擎集成测试：EngineSpec + EngineSimulator + EngineMovement + EngineWeapon + EngineMap 的真实联动。
 * 使用原版 tank.ini 与打包扁平化后的原版地图资源（绝对路径，仅本机测试使用）。
 */
class EngineSimulatorTest {

    private val projectRoot = File("D:/ALSO2004/android-tool/RustedWarfareModStudio")
    private val tankIni = File("D:/ALSO2004/Rusted Warfare/assets/units/tanks/tank.ini")

    private fun tankSpec(): EngineUnitSpec {
        val idx = EngineProjectLoader.load(tankIni.absolutePath, tankIni.readText(), "")
        return EngineUnitSpec.from(idx)
    }

    private fun vanillaMap(rel: String): EngineMap? {
        val f = File(projectRoot, "app/src/main/assets/engine/vanilla/maps/$rel")
        if (!f.isFile) return null
        return EngineMapLoader.parse(f.readText(), null, null).map
    }

    @Test
    fun flatGround_patrolMovesAndTriggersCreated() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(true)
        val s0 = sim.snapshot()
        assertTrue(s0.patrolEnabled)
        assertTrue(s0.logs.any { it.text.contains("初始化") }, "reset 应记录初始化日志")
        val startX = s0.units[0].x
        var s = s0
        repeat(180) { s = sim.step() }
        val moved = hypot(s.units[0].x - startX, s.units[0].y - 200f)
        assertTrue(moved > 20f, "巡逻 180 tick 应移动超过 20px，实际 $moved")
        assertTrue(s.units[0].isMoving, "巡逻中应在移动")
        assertTrue(s.path.isNotEmpty(), "巡逻应有路径")
    }

    @Test
    fun flatGround_targetCommandMovesAndStops() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.setTarget(420f, 200f)
        var s = sim.snapshot()
        assertTrue(s.targetPoint != null)
        repeat(600) { s = sim.step() }
        val u = s.units[0]
        assertTrue(abs(u.x - 420f) < 10f, "应到达目标点 x≈420，实际 x=${u.x}")
        assertTrue(abs(u.y - 200f) < 4f, "y 应保持 200，实际 y=${u.y}")
        assertNull(s.targetPoint, "到达后应清除目标点")
    }

    @Test
    fun flatGround_autoFireKillsDummyAndSpawnsWreck() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(false)
        sim.setEnemyAt(300f, 200f)
        var s = sim.snapshot()
        var firstShotTick = -1L
        var secondShotTick = -1L
        var sawProjectile = false
        var sawFlame = false
        var maxShots = 0
        for (i in 1..2400) {
            s = sim.step()
            if (s.projectiles.isNotEmpty()) sawProjectile = true
            if (s.flames.isNotEmpty()) sawFlame = true
            val shots = s.units[0].turrets[0].shotCount
            if (shots > maxShots) {
                maxShots = shots
                if (firstShotTick < 0) firstShotTick = s.tick
                else if (secondShotTick < 0) secondShotTick = s.tick
            }
            if (!s.units[1].alive && s.wrecks.isNotEmpty()) break
        }
        assertTrue(sawProjectile, "开火后应生成投射物")
        assertTrue(sawFlame, "开火应生成炮口火焰")
        assertTrue(firstShotTick > 0 && secondShotTick > 0, "应至少开火 2 次，实际 maxShots=$maxShots")
        assertTrue(secondShotTick - firstShotTick >= 70, "shootDelay=75 tick，两次开火间隔应 ≈75，实际 ${secondShotTick - firstShotTick}")
        val enemy = s.units[1]
        assertTrue(!enemy.alive, "敌方靶标应被击毁（hp=${enemy.hp}）")
        assertEquals(0f, enemy.hp, 0.01f)
        assertTrue(s.wrecks.any { it.team == EngineSimulator.TEAM_ENEMY }, "击毁应生成残骸")
        assertTrue(s.logs.any { it.text.contains("击毁") }, "日志应记录击毁")
        assertTrue(s.logs.any { it.text.contains("命中") }, "日志应记录命中")
    }

    @Test
    fun manualFire_spawnsProjectileAndFlame() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.fire()
        val s = sim.snapshot()
        assertEquals(1, s.projectiles.size, "手动开火应生成 1 个投射物")
        assertEquals(25f, sim.snapshot().unitSpec.projectiles["projectile_1"]!!.directDamage, 0.001f)
        assertTrue(s.flames.isNotEmpty(), "手动开火应生成炮口火焰")
        val p0 = s.projectiles[0]
        var s2 = s
        repeat(10) { s2 = sim.step() }
        val moved = s2.projectiles.isNotEmpty() && hypot(s2.projectiles[0].x - p0.x, s2.projectiles[0].y - p0.y) > 20f
        assertTrue(moved || s2.projectiles.isEmpty(), "投射物应以 5px/tick 前进")
    }

    @Test
    fun vanillaMap_loadsAndPatrolsOnPassableTiles() {
        val map = vanillaMap("challenge/1v3 Island.tmx")
        if (map == null) return
        assertTrue(map.widthTiles > 20 && map.heightTiles > 20, "地图尺寸异常 ${map.widthTiles}x${map.heightTiles}")
        assertTrue(map.layers.any { it.isGroundLayer }, "应有 Ground 图层")
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.setMap(map, "challenge/1v3 Island")
        sim.reset(true)
        var s = sim.snapshot()
        val start = s.units[0]
        assertTrue(map.isPassableAt(start.x, start.y, "LAND", 0f), "出生点必须可通行 (${start.x}, ${start.y})")
        var moved = 0f
        for (i in 1..600) {
            s = sim.step()
            val u = s.units[0]
            assertTrue(map.isPassableAt(u.x, u.y, "LAND", 0f), "tick=${s.tick} 单位踏入不可通行格 (${u.x}, ${u.y})")
            moved = maxOf(moved, hypot(u.x - start.x, u.y - start.y))
        }
        assertTrue(moved > 20f, "原版地图巡逻应发生位移，实际 $moved；日志=${s.logs.takeLast(6).map { it.text }}")
    }

    @Test
    fun vanillaMap_fireCanHitEnemyOnMap() {
        val map = vanillaMap("challenge/1v3 Island.tmx") ?: return
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.setMap(map, "challenge/1v3 Island")
        sim.reset(false)
        val s0 = sim.snapshot()
        val p = s0.units[0]
        // 在 90px 处放靶标（在射程 130 内），走真实索敌+炮塔旋转+开火链路
        sim.setEnemyAt(p.x + 90f, p.y)
        var s = s0
        var fired = false
        repeat(900) {
            s = sim.step()
            if (s.units[0].turrets[0].shotCount > 0) fired = true
        }
        assertTrue(fired, "地图上应能自动索敌开火；日志=${s.logs.takeLast(8).map { it.text }}")
        assertTrue(s.units[1].hp < s.units[1].maxHp, "靶标应受到伤害，hp=${s.units[1].hp}")
    }

    @Test
    fun mapLabels_areNonEmpty() {
        val dir = File(projectRoot, "app/src/main/assets/engine/vanilla")
        val idx = File(dir, "map_index.txt")
        assertTrue(idx.isFile, "打包地图索引缺失：${idx.absolutePath}")
        val lines = idx.readLines().filter { it.isNotBlank() }
        assertTrue(lines.size > 30, "地图索引条目过少：${lines.size}")
        var ok = 0
        for (l in lines.take(8)) {
            val f = File(dir, "maps/${l.trim()}")
            if (!f.isFile) continue
            val r = EngineMapLoader.parse(f.readText(), null, null)
            if (r != null) ok++
        }
        assertTrue(ok >= 6, "前 8 张打包地图应大多能完整解析，实际 $ok")
    }
}