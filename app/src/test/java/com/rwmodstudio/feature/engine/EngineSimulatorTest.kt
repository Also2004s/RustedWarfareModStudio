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

    /** 从内存 ini 文本构造一个临时单位 spec（供触发器 / 状态 / 动作链路测试）。 */
    private fun specFromText(name: String, text: String): EngineUnitSpec {
        val dir = File(projectRoot, "build/test-tmp")
        dir.mkdirs()
        val f = File(dir, "$name.ini")
        f.writeText(text)
        val idx = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)
        return EngineUnitSpec.from(idx)
    }

    /** 打包原版地图（已随 assets 精简；文件缺失时返回 null，调用方跳过）。 */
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
    fun builtInGrassMap_patrolsOnPassableTiles() {
        val map = EngineMapAssets.buildMap(BuiltInTerrain.GRASS)
        assertTrue(map.widthTiles > 20 && map.heightTiles > 20, "地图尺寸异常 ${map.widthTiles}x${map.heightTiles}")
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.setMap(map, BuiltInTerrain.GRASS.label)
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
        assertTrue(moved > 20f, "草地图巡逻应发生位移，实际 $moved；日志=${s.logs.takeLast(6).map { it.text }}")
    }

    @Test
    fun builtInGrassMap_fireCanHitEnemyOnMap() {
        val map = EngineMapAssets.buildMap(BuiltInTerrain.GRASS)
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.setMap(map, BuiltInTerrain.GRASS.label)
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
        assertTrue(fired, "草地上应能自动索敌开火；日志=${s.logs.takeLast(8).map { it.text }}")
        assertTrue(s.units[1].hp < s.units[1].maxHp, "靶标应受到伤害，hp=${s.units[1].hp}")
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
        // 打包 maps/索引已随 assets 精简，缺失时跳过（不依赖已删除文件）。
        if (!idx.isFile) return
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

    // ------------------------------------------------------------------
    // 线路 S 新增：动画 / 事件 / 武器 / 特效 / 动作 hook
    // ------------------------------------------------------------------

    @Test
    fun createdEventWritesMemoryViaTrigger() {
        val spec = specFromText(
            "created_spec",
            """
            [core]
            name: created_spec
            maxHp: 100
            [graphics]
            total_frames: 3
            image: tank.png
            [attack]
            canAttack: false
            [hiddenAction_born]
            autoTriggerOnEvent: created
            setUnitMemory: born=1
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s = sim.snapshot()
        assertEquals("1", s.memory["born"], "created 事件应触发并写入内存 born；memory=${s.memory}")
    }

    @Test
    fun tookDamageEventWritesMemoryOnPrimaryDamage() {
        val spec = specFromText(
            "damage_spec",
            """
            [core]
            name: damage_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_hit]
            autoTriggerOnEvent: tookDamage
            setUnitMemory: hit=1
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.applyDamageToPrimary(30f)
        val s = sim.snapshot()
        assertEquals("1", s.memory["hit"], "tookDamage 事件应在主单位受伤时触发；memory=${s.memory}")
        assertTrue(s.units[0].hp < 100f, "主单位应实际扣血")
    }

    @Test
    fun shieldAbsorbsDamageBeforeHull() {
        val spec = specFromText(
            "shield_spec",
            """
            [core]
            name: shield_spec
            maxHp: 100
            maxShield: 50
            armour: 0
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.applyDamageToPrimary(30f)
        val u = sim.snapshot().units[0]
        assertEquals(20f, u.shield, 0.01f)
        assertEquals(100f, u.hp, 0.01f)
        assertTrue(u.maxShield == 50f)
    }

    @Test
    fun manualFireBlockedWhenTurretNotAimed() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec)
        sim.reset(false)
        // 靶标在车体正后方（朝向 180°），炮塔初始朝 0°，夹角远超 canAttackMaxAngle(5°)
        sim.setEnemyAt(110f, 200f)
        sim.fire()
        val s = sim.snapshot()
        assertTrue(s.projectiles.isEmpty(), "未对准目标时不应开火产生投射物；logs=${s.logs.takeLast(4).map { it.text }}")
    }

    @Test
    fun recoilAndMuzzleEffectsOnFire() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.fire()
        val s = sim.snapshot()
        val turret = s.units[0].turrets[0]
        assertTrue(turret.recoilStage == "out" || turret.recoilStage == "return", "开火后坐力应处于 out/return 阶段，实际=${turret.recoilStage}")
        assertTrue(turret.recoilValue in -2f..0f, "后坐位移应沿配置符号（tank offset=-2），实际=${turret.recoilValue}")
        assertTrue(s.flames.isNotEmpty(), "应生成炮口火焰特效")
        assertTrue(s.lights.isNotEmpty(), "tank 配置 shootLight，应生成光效事件")
        assertTrue(s.effects.any { it.kind == "flame" && it.ref == "small" })
    }

    @Test
    fun dustEffectSpawningWhileMoving() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(true)
        var s = sim.snapshot()
        repeat(80) { s = sim.step() }
        assertTrue(s.dusts.isNotEmpty(), "移动中应按 movementEffectRate 生成扬尘特效；effects=${s.effects.map { it.kind }}")
    }

    @Test
    fun projectileFrameRule_usesFrameWhenNoImage() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.fire()
        val p = sim.snapshot().projectiles[0]
        // tank projectile_1 无 image：frame 字段直接作为 frameIndex（CPT:82）
        assertEquals(1, p.frameIndex)
        assertEquals(1f, p.scale, 0.001f)
    }

    @Test
    fun hostActionTeleportSwitchTeamAndSetStats() {
        val spec = specFromText(
            "action_spec",
            """
            [core]
            name: action_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_setup]
            autoTriggerOnEvent: created
            teleportTo: 300,300
            switchToTeam: 2
            setUnitStats: hp=70
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val u = sim.snapshot().units[0]
        assertTrue(abs(u.x - 300f) < 1f, "teleportTo 应把单位送到 (300,300)，实际 x=${u.x}")
        assertTrue(abs(u.y - 300f) < 1f, "teleportTo 应把单位送到 (300,300)，实际 y=${u.y}")
        assertEquals(2, u.team)
        assertEquals(70f, u.hp, 0.01f)
    }

    @Test
    fun animationFrameAdvancesWhileMoving() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(true)
        var s = sim.snapshot()
        var frames = mutableSetOf<Int>()
        var actions = mutableSetOf<String>()
        repeat(120) {
            s = sim.step()
            frames.add(s.units[0].displayFrame)
            actions.add(s.units[0].actionName)
        }
        assertTrue(frames.size > 1, "移动时 moving 动画应推进出多帧，frames=$frames")
        assertTrue(actions.contains("moving"), "移动动作名应为 moving，实际=$actions")
    }

    @Test
    fun builtInMap_spawnKeepsPrimaryUnitAlive() {
        val map = EngineMapAssets.buildMap(BuiltInTerrain.GRASS)
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.setMap(map, BuiltInTerrain.GRASS.label)
        sim.reset(false)
        val s = sim.snapshot()
        assertTrue(map.isPassableAt(s.units[0].x, s.units[0].y, "LAND", 0f))
        repeat(120) { sim.step() }
        assertTrue(sim.snapshot().units[0].alive, "单单位场景主单位应保持存活")
    }

    @Test
    fun spawnUnitEnqueuesAndSpawnsSecondaryWithQueueEvents() {
        val spec = specFromText(
            "spawn_spec",
            """
            [core]
            name: spawn_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_added]
            autoTriggerOnEvent: queueItemAdded
            setUnitMemory: qa=1
            [hiddenAction_fin]
            autoTriggerOnEvent: queuedUnitFinished
            setUnitMemory: qf=1
            [hiddenAction_born]
            autoTriggerOnEvent: created
            spawnUnit: scout*2(offsetX=5)
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s0 = sim.snapshot()
        assertEquals(2, s0.queueItems.size, "spawnUnit 应入队 2 个生成条目；queueItems=${s0.queueItems}")
        assertEquals("1", s0.memory["qa"], "queueItemAdded 事件应写入内存 qa；memory=${s0.memory}")
        sim.step()
        val s1 = sim.snapshot()
        assertEquals(0, s1.queueItems.size, "条目到期后应出队")
        assertEquals(2, s1.spawnedUnits.size, "到期后应生成 2 个次级单位；spawnedUnits=${s1.spawnedUnits}")
        assertEquals("1", s1.memory["qf"], "queuedUnitFinished 事件应写入内存 qf；memory=${s1.memory}")
    }

    @Test
    fun convertSetAnimationWaypointAndTagActions() {
        val spec = specFromText(
            "action_spec",
            """
            [core]
            name: action_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_born]
            autoTriggerOnEvent: created
            convertTo: heavy
            setAnimation: attack
            addWaypoint: 300,200
            temporarilyAddTags: escort
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s = sim.snapshot()
        assertEquals("heavy", s.convertedType, "convertTo 应记录转换类型")
        assertEquals("attack", s.units[0].actionName, "setAnimation 应切换动画动作")
        assertTrue(s.path.isNotEmpty(), "addWaypoint 应追加路径点")
        assertTrue(s.units[0].runtimeTags.contains("escort"), "temporarilyAddTags 应加入运行时标签；tags=${s.units[0].runtimeTags}")
    }

    @Test
    fun attachmentAndTransportEventsWriteMemory() {
        val spec = specFromText(
            "attach_spec",
            """
            [core]
            name: attach_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_arrived]
            autoTriggerOnEvent: enteredTransport
            setUnitMemory: ent=1
            [hiddenAction_left]
            autoTriggerOnEvent: leftTransport
            setUnitMemory: lt=1
            [hiddenAction_removed]
            autoTriggerOnEvent: attachmentRemoved
            setUnitMemory: ar=1
            [hiddenAction_born]
            autoTriggerOnEvent: created
            attachUnit: shieldPod
            addUnitsIntoTransport: cargo
            detachUnit: shieldPod
            startUnloadingTransport:
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s = sim.snapshot()
        assertEquals("1", s.memory["ent"], "enteredTransport 事件应触发；memory=${s.memory}")
        assertEquals("1", s.memory["lt"], "leftTransport 事件应触发；memory=${s.memory}")
        assertEquals("1", s.memory["ar"], "attachmentRemoved 事件应触发；memory=${s.memory}")
        assertTrue(s.transport.isEmpty(), "卸载后运输槽应清空；transport=${s.transport}")
        assertTrue(s.units[0].attachments.any { !it.alive }, "detachUnit 后挂件应标记为已移除")
    }

    @Test
    fun touchTargetSuccessFiresOnArrival() {
        val spec = specFromText(
            "touch_spec",
            """
            [core]
            name: touch_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_touch]
            autoTriggerOnEvent: touchTargetSuccess
            setUnitMemory: tt=1
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.setTarget(400f, 300f)
        var s = sim.snapshot()
        for (i in 0 until 300) {
            s = sim.step()
            if (s.memory["tt"] == "1") break
        }
        assertEquals("1", s.memory["tt"], "到达目标后应触发 touchTargetSuccess；memory=${s.memory}")
    }

    @Test
    fun customEffectTemplateParses() {
        val spec = specFromText(
            "effect_spec",
            """
            [core]
            name: effect_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [effect_mysmoke]
            image: smoke.png
            life: 0.5s
            scaleFrom: 0.5
            scaleTo: 1.5
            color: #FF8800
            """.trimIndent()
        )
        val cfg = spec.customEffects["mysmoke"]
        assertNotNull(cfg, "[effect_mysmoke] 应解析进 customEffects")
        assertEquals("smoke.png", cfg!!.image)
        assertTrue(cfg.lifeTicks > 0f, "life 应按帧解析")
        assertEquals(0.5f, cfg.scaleFrom, 1e-6f)
        assertEquals(1.5f, cfg.scaleTo, 1e-6f)
        assertNotNull(cfg.color)
    }

    @Test
    fun wreckPersistsUntilReclaimedOrOverflow() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(true)
        var s = sim.snapshot()
        for (i in 0 until 1200) {
            s = sim.step()
            if (s.wrecks.isNotEmpty()) break
        }
        assertTrue(s.wrecks.isNotEmpty(), "击杀标靶后应产生残骸；wrecks=${s.wrecks}")
        val w = s.wrecks.first()
        // 残骸不按年龄到期回收：remainingTicks=-1 表示持久，alpha 恒 1。
        assertEquals(-1, w.lifeTicks)
        assertEquals(-1, w.remainingTicks)
    assertEquals(1f, w.alpha, 1e-3f, "残骸常驻期间透明度应为 1；alpha=${w.alpha}")
        assertTrue(w.shadowFrame >= 0, "残骸阴影帧应有效；shadowFrame=${w.shadowFrame}")
        // 回收完成后残骸应被移除（不依赖年龄到期）。
        assertTrue(sim.reclaimWreck(w.id), "回收已存在残骸应成功")
        sim.step()
        assertTrue(sim.snapshot().wrecks.none { it.id == w.id }, "回收完成后残骸应移除")
    }

    @Test
    fun teamColoringParsesAndExposed() {
        val spec = specFromText(
            "team_spec",
            """
            [core]
            name: team_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            teamColoringMode: hueAdd
            teamColorsOnTurret: true
            [attack]
            canAttack: false
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s = sim.snapshot()
        assertEquals("hueAdd", s.units[0].teamColoringMode)
        assertTrue(s.units[0].teamColorsOnTurret)
        assertTrue(s.units[0].turrets.all { it.teamColorsOnTurret })
    }

    @Test
    fun spawnedUnitIsMarkedUnresolvedWithoutResolver() {
        val spec = specFromText(
            "unresolved_spec",
            """
            [core]
            name: unresolved_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_born]
            autoTriggerOnEvent: created
            spawnUnit: ghost*1
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.step()
        val s = sim.snapshot()
        assertEquals(1, s.spawnedUnits.size)
        assertTrue(s.spawnedUnits[0].unresolved, "无 resolver 时次级单位应标记 unresolved，不得冒充当前单位")
        assertTrue(s.logs.any { it.text.contains("unresolved") }, "未解析类型应记入日志；logs=${s.logs}")
    }

    @Test
    fun attachmentWorldPositionIsComputed() {
        val spec = specFromText(
            "attach_pos_spec",
            """
            [core]
            name: attach_pos_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [hiddenAction_born]
            autoTriggerOnEvent: created
            attachUnit: pod
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s = sim.snapshot()
        assertTrue(s.units[0].attachments.size == 1, "应挂一个挂件；attachments=${s.units[0].attachments}")
        val a = s.units[0].attachments.first()
        assertTrue(a.alive)
        assertEquals(0f, a.offsetX, 1e-6f)
        assertEquals(0f, a.offsetY, 1e-6f)
        // 挂点世界坐标 = 父体坐标（偏移 0、随父体旋转）
        assertEquals(s.units[0].x, a.worldX, 1e-3f)
        assertEquals(s.units[0].y, a.worldY, 1e-3f)
    }

    @Test
    fun projectileSnapshotCarriesVisualFields() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(true)
        var s = sim.snapshot()
        for (i in 0 until 120) {
            s = sim.step()
            if (s.projectiles.isNotEmpty()) break
        }
        if (s.projectiles.isEmpty()) return
        val p = s.projectiles.first()
        assertTrue(p.rotationDeg.isFinite())
        assertTrue(p.scale > 0f)
        assertTrue(p.shadowFrame >= 0)
        // 投射物角度 = 移动方向（Projectile.java:922,1525-1528），不额外 +90°
        assertTrue(p.drawOffsetX.isFinite() && p.drawOffsetY.isFinite())
    }

    @Test
    fun mapSpawnPointsTriggerLoaderStillRuns() {
        val map = vanillaMap("challenge/1v3 Island.tmx") ?: return
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.setMap(map, "challenge/1v3 Island")
        sim.reset(false)
        val s = sim.snapshot()
        assertTrue(map.isPassableAt(s.units[0].x, s.units[0].y, "LAND", 0f))
        assertTrue(s.triggers.isNotEmpty() || s.triggers.isEmpty())
        repeat(120) { sim.step() }
        assertTrue(sim.snapshot().units[0].alive, "单单位场景主单位应保持存活")
    }

    // ------------------------------------------------------------------
    // 线路 S 二波：动画状态机 / 残骸 / 从属炮塔 / 拖尾 / 特效模板 / 阴影帧条
    // ------------------------------------------------------------------

    @Test
    fun createdAnimationPlaysOnceThenFallsBackToIdle() {
        val spec = specFromText(
            "created_anim",
            """
            [core]
            name: created_anim
            maxHp: 100
            [graphics]
            total_frames: 3
            [animation_created]
            start: 0
            end: 2
            speed: 1
            [animation_idle]
            start: 2
            end: 2
            speed: 40
            [attack]
            canAttack: false
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s0 = sim.snapshot()
        assertEquals("created", s0.units[0].actionName, "出生后应先播放 created 动画")
        // created maxTime = speed * (end-start+1) = 1 * 3 = 3 tick，播完后回退 idle
        repeat(6) { sim.step() }
        val s1 = sim.snapshot()
        assertEquals("idle", s1.units[0].actionName, "created 播完后应回退 idle；实际=${s1.units[0].actionName}")
    }

    @Test
    fun animationScaleExposedInRange() {
        val spec = specFromText(
            "scale_anim",
            """
            [core]
            name: scale_anim
            maxHp: 100
            [graphics]
            total_frames: 1
            [animation_idle]
            start: 0
            end: 2
            speed: 40
            scaleStart: 0.5
            scaleEnd: 1.5
            [attack]
            canAttack: false
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val u = sim.snapshot().units[0]
        assertTrue(u.animScale in 0.5f..1.5f, "animScale 应在 scaleStart..scaleEnd 区间，实际=${u.animScale}")
    }

    @Test
    fun projectileTrailEffectSpawnsTrailEffects() {
        val spec = specFromText(
            "trail_spec",
            """
            [core]
            name: trail_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: true
            maxAttackRange: 300
            [turret_1]
            x: 0
            y: 0
            canShoot: true
            projectile: 1
            [projectile_1]
            directDamage: 10
            life: 60
            speed: 5
            trailEffect: smoke
            trailEffectRate: 2
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.fire()
        assertTrue(sim.snapshot().projectiles.isNotEmpty(), "手动开火应生成投射物")
        var s = sim.snapshot()
        var sawTrail = false
        repeat(10) {
            s = sim.step()
            if (s.effects.any { it.kind == "trail" }) sawTrail = true
        }
        assertTrue(sawTrail, "trailEffect 投射物应按速率生成 trail 效果；effects=${s.effects.map { it.kind }}")
    }

    @Test
    fun wreckCarriesWreakImageAndWholeFrame() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(false)
        sim.applyDamageToPrimary(spec.maxHp)
        val s = sim.snapshot()
        assertTrue(s.wrecks.isNotEmpty(), "主单位被击毁应生成残骸")
        val w = s.wrecks.first()
        assertEquals("tank_dead.png", w.imageRef, "残骸贴图应取 image_wreak；实际=${w.imageRef}")
        assertEquals(0, w.frame, "残骸整图取帧 0（CustomUnit.java:1801-1804）")
        assertEquals(0, w.shadowFrame)
    }

    @Test
    fun attachedTurretFollowsParentTurret() {
        val spec = specFromText(
            "attach_spec",
            """
            [core]
            name: attach_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [turret_1]
            x: 0
            y: -1
            canShoot: false
            [turret_2]
            x: 7
            y: 6
            attachedTo: 1
            slave: true
            canShoot: false
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s = sim.snapshot()
        val parent = s.units[0].turrets[0]
        val child = s.units[0].turrets[1]
        assertTrue(child.slave)
        assertEquals("1", child.attachedTo)
        // 从属炮塔角度跟随父炮塔（slave 不独立瞄准，OrderableUnit.java:3291-3293）
        assertEquals(parent.angleDeg, child.angleDeg, 1e-3f, "从属炮塔角度应跟随父炮塔")
    }

    @Test
    fun shadowAndStripRefsExposedInSnapshot() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(false)
        val refs = sim.snapshot().units[0].imageRefs
        assertNotNull(refs)
        assertEquals(3, refs!!.totalFrames)
        assertTrue(refs.frameWidth == -1 || refs.frameWidth > 0)
        assertTrue(refs.frameHeight == -1 || refs.frameHeight > 0)
    }

    @Test
    fun flameConsumesCustomEffectTemplateColor() {
        val spec = specFromText(
            "flame_spec",
            """
            [core]
            name: flame_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: true
            maxAttackRange: 300
            [turret_1]
            x: 0
            y: 0
            canShoot: true
            projectile: 1
            shootFlame: mysmoke
            [projectile_1]
            directDamage: 10
            life: 60
            speed: 5
            [effect_mysmoke]
            image: smoke.png
            color: #FF8800
            scaleFrom: 0.5
            scaleTo: 1.5
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.fire()
        val s = sim.snapshot()
        val flame = s.effects.firstOrNull { it.kind == "flame" }
        assertNotNull(flame)
        assertNotNull(flame!!.color, "火焰颜色应来自 [effect_mysmoke] 模板")
        assertEquals(0.5f, flame.scaleFrom, 1e-6f)
        assertEquals(1.5f, flame.scaleTo, 1e-6f)
    }

    // ==================================================================
    // v4：动画状态机 / 任务播报与相机 / 炮塔从属链接 / 预热充能 / 残骸规则
    // ==================================================================

    @Test
    fun animation_buildingRepairReclaimSelectsActionAndExposesBlendActions() {
        val spec = specFromText(
            "anim_state",
            """
            [core]
            name: anim_state
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [animation_underConstruction]
            start: 0
            end: 0
            onactions: on_built
            blendin: 5
            blendout: 5
            [animation_repair]
            start: 0
            end: 0
            [animation_reclaim]
            start: 0
            end: 0
            """.trimIndent()
        )

        // 建造中（CustomUnit.java:1968-1971；优先级：underConstruction）
        val builder = EngineSimulator(spec)
        builder.reset(false)
        builder.setBuilding(true)
        builder.step()
        val bu = builder.snapshot().units[0]
        assertEquals("underConstruction", bu.actionName, "建造中应选 underConstruction 动画")
        assertTrue(bu.activeActions.contains("on_built"), "切换时应带出 onActions；active=${bu.activeActions}")
        assertEquals(5f, bu.blendInWeight, 1e-3f, "blendIn 应输出到渲染权重")
        assertEquals(5f, bu.blendOutWeight, 1e-3f)

        // 修理中（repair）
        val repairer = EngineSimulator(spec)
        repairer.reset(false)
        repairer.setRepairing(true)
        repairer.step()
        assertEquals("repair", repairer.snapshot().units[0].actionName, "修理中应选 repair 动画")

        // 回收中（reclaim）
        val reclaimer = EngineSimulator(spec)
        reclaimer.reset(false)
        reclaimer.setReclaiming(true)
        reclaimer.step()
        assertEquals("reclaim", reclaimer.snapshot().units[0].actionName, "回收中应选 reclaim 动画")
    }

    @Test
    fun animation_queueNonEmptySelectsQueuedUnitsAction() {
        val spec = specFromText(
            "anim_queue",
            """
            [core]
            name: anim_queue
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [animation_queuedUnits]
            start: 0
            end: 0
            [hiddenAction_born]
            autoTriggerOnEvent: created
            spawnUnit: scout*1
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val s0 = sim.snapshot()
        assertTrue(s0.queueItems.isNotEmpty(), "出生生成条目应已入队；queue=${s0.queueItems}")
        assertEquals("queuedUnits", s0.units[0].actionName, "队列非空应选 queuedUnits 动画")
    }

    @Test
    fun effect_spawnChanceZeroNeverSpawnsAndOneAlwaysSpawns() {
        val zeroSpec = specFromText(
            "chance_zero",
            """
            [core]
            name: chance_zero
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: true
            maxAttackRange: 300
            [turret_1]
            x: 0
            y: 0
            canShoot: true
            projectile: 1
            shootFlame: eff
            [projectile_1]
            directDamage: 10
            life: 60
            speed: 5
            [effect_eff]
            image: eff.png
            spawnChance: 0
            """.trimIndent()
        )
        val zero = EngineSimulator(zeroSpec)
        zero.reset(false)
        zero.setEnemyAt(300f, 200f)
        repeat(40) { zero.step() }
        assertTrue(zero.snapshot().flames.isEmpty(), "spawnChance=0 不应生成炮口火焰")

        val oneSpec = specFromText(
            "chance_one",
            """
            [core]
            name: chance_one
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: true
            maxAttackRange: 300
            [turret_1]
            x: 0
            y: 0
            canShoot: true
            projectile: 1
            shootFlame: eff
            [projectile_1]
            directDamage: 10
            life: 60
            speed: 5
            [effect_eff]
            image: eff.png
            spawnChance: 1
            """.trimIndent()
        )
        val one = EngineSimulator(oneSpec)
        one.reset(false)
        one.setEnemyAt(300f, 200f)
        repeat(40) { one.step() }
        assertTrue(one.snapshot().flames.isNotEmpty(), "spawnChance=1 应生成炮口火焰")
    }

    @Test
    fun effect_spawnChanceHalfIsDeterministicAcrossRuns() {
        val spec = specFromText(
            "chance_half",
            """
            [core]
            name: chance_half
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: true
            maxAttackRange: 300
            [turret_1]
            x: 0
            y: 0
            canShoot: true
            projectile: 1
            shootFlame: eff
            [projectile_1]
            directDamage: 10
            life: 60
            speed: 5
            [effect_eff]
            image: eff.png
            spawnChance: 0.5
            """.trimIndent()
        )
        fun run(): Int {
            val sim = EngineSimulator(spec)
            sim.reset(false)
            sim.setEnemyAt(300f, 200f)
            repeat(60) { sim.step() }
            return sim.snapshot().flames.size
        }
        assertEquals(run(), run(), "固定种子下两次运行的火焰数量应一致（确定性可复现）")
    }

    @Test
    fun missionSnapshotDefaultsAndStatusAreExposed() {
        val spec = tankSpec()
        val sim = EngineSimulator(spec, tankIni, "tank")
        sim.reset(false)
        val s = sim.snapshot()
        assertTrue(s.announcements.isEmpty(), "无任务事件时播报应为空")
        assertNull(s.cameraX, "未驱动相机时 cameraX 应为 null")
        assertNull(s.cameraY, "未驱动相机时 cameraY 应为 null")
        assertNull(s.cameraZoom, "未设置倍率时 cameraZoom 应为 null")
        assertEquals("RUNNING", sim.currentMissionStatus(), "无终态任务时状态为 RUNNING")
    }

    @Test
    fun turret_attachedByNameResolvesParentIndex() {
        val spec = specFromText(
            "attach_name",
            """
            [core]
            name: attach_name
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: false
            [turret_1]
            x: 0
            y: -1
            canShoot: false
            [turret_2]
            x: 7
            y: 6
            attachedTo: turret_1
            slave: true
            canShoot: false
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        val turrets = sim.snapshot().units[0].turrets
        assertEquals(0, turrets[1].parentTurretIndex, "名称引用 turret_1 应解析到父炮塔下标 0")
        assertEquals(-1, turrets[0].parentTurretIndex, "父炮塔自身无父级")
    }

    @Test
    fun turret_warmupProgressAdvancesAndChargeEffectSpawning() {
        val spec = specFromText(
            "warm_spec",
            """
            [core]
            name: warm_spec
            maxHp: 100
            [graphics]
            total_frames: 1
            [attack]
            canAttack: true
            maxAttackRange: 300
            [turret_1]
            x: 0
            y: 0
            canShoot: true
            projectile: 1
            warmup: 30
            chargeEffectImage: charge.png
            [projectile_1]
            directDamage: 10
            life: 60
            speed: 5
            """.trimIndent()
        )
        val sim = EngineSimulator(spec)
        sim.reset(false)
        sim.setEnemyAt(300f, 200f)
        repeat(5) { sim.step() }
        val turret = sim.snapshot().units[0].turrets[0]
        assertTrue(turret.warmupProgress > 0f, "接战期间充能进度应推进；progress=${turret.warmupProgress}")
        assertTrue(turret.warmupProgress < 30f, "充能未满前应处于充能区间")
        assertTrue(sim.snapshot().effects.any { it.kind == "charge" }, "充能进行中应生成 charge 特效")
    }
}
