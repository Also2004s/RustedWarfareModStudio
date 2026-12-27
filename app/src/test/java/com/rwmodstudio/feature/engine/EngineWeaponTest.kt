package com.rwmodstudio.feature.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 线路 C 测试：武器 / 炮塔 / 投射物 / 命中 / 残骸。
 * 基线数值取自原版 `D:\ALSO2004\Rusted Warfare\assets\units\tanks\tank.ini`：
 * maxAttackRange 130、shootDelay 75、turretTurnSpeed 4、turretSize 20、
 * projectile directDamage 25 / life 60 / speed 5。
 */
class EngineWeaponTest {

    private fun tankProjectile(index: Int = 1, directDamage: Float = 25f, speed: Float = 5f, life: Int = 60) =
        ProjectileParams(
            index = index,
            directDamage = directDamage,
            areaDamage = 0f,
            speed = speed,
            lifeTicks = life,
            frame = 1,
            drawSize = 1f
        )

    private fun tankWeapon(
        turretProjectileIndex: List<Int> = listOf(1),
        projectiles: Map<Int, ProjectileParams> = mapOf(1 to tankProjectile())
    ): WeaponSystem {
        val turrets = turretProjectileIndex.mapIndexed { i, projIdx ->
            TurretParams(
                index = i,
                x = 0f,
                y = 0f,
                projectileIndex = projIdx,
                turnSpeed = 4f,
                turnSpeedAcceleration = 1f,
                turnSpeedDeceleration = 1f,
                canShoot = true,
                recoilOffset = -2f
            )
        }
        return WeaponSystem(
            WeaponParams(
                maxAttackRange = 130f,
                shootDelayTicks = 75,
                turretSize = 20f,
                turretTurnSpeed = 4f,
                canAttack = true,
                canAttackLandUnits = true,
                canAttackFlyingUnits = false,
                canAttackUnderwaterUnits = false,
                turrets = turrets,
                projectiles = projectiles
            )
        )
    }

    // ------------------------------------------------------------------
    // 1. 开火冷却：首發可立即开火，开火后冷却 75 tick，未到点不可再开火
    // ------------------------------------------------------------------

    @Test
    fun `tank cooldown blocks second shot until delay ticks`() {
        val weapon = tankWeapon()
        val turret = weapon.params.turrets[0]
        val state = TurretState(angleDeg = 0f)

        // 初始冷却为 0，可开火（对齐源码 rotation 初始值 0）
        assertTrue(weapon.canFire(state, turret))

        val shot = weapon.fire(state, turret, 0f, 0f, 0f, 130f, 0f, "self", 0)
        assertNotNull(shot)
        // 开火后冷却重置为 shootDelay（OrderableUnit.java:3324）
        assertEquals(75f, state.cooldownTicks, 0.001f)
        assertFalse(weapon.canFire(state, turret))

        // 递减 74 tick，仍在冷却中
        weapon.stepCooldowns(listOf(state), dt = 74f)
        assertTrue(state.cooldownTicks > 0f, "冷却未结束，剩余 ${state.cooldownTicks}")

        // 再减 1 tick 到点，冷却归零，可再次开火
        weapon.stepCooldowns(listOf(state), dt = 1f)
        assertEquals(0f, state.cooldownTicks, 0.001f)
        assertTrue(weapon.canFire(state, turret))
    }

    // ------------------------------------------------------------------
    // 2. 炮塔转向：带加速度先加速到 restingSpeed，接近目标减速，不超调
    // ------------------------------------------------------------------

    @Test
    fun `turret acceleration reaches resting speed and decelerates without overshoot`() {
        val turret = TurretParams(
            index = 0,
            x = 0f,
            y = 0f,
            projectileIndex = 1,
            turnSpeed = 4f,
            turnSpeedAcceleration = 1f,
            turnSpeedDeceleration = 1f
        )
        val state = TurretState(angleDeg = 0f)

        // 第一 tick：速度从 0 按加速度 1 起步（OrderableUnit.java:1407-1423）
        // 角度约定 0°=+X、90°=+Y：目标点 (0, 90) 相对炮塔位于 90° 方向
        stepTurret(state, turret, 0f, 0f, 0f, 0f, 90f)
        assertEquals(1f, state.angleVelocityDeg, 0.001f)

        // 持续转向目标 90°；最终角度贴合目标，速度归零，不超调
        repeat(60) { stepTurret(state, turret, 0f, 0f, 0f, 0f, 90f) }
        assertEquals(90f, state.angleDeg, 0.001f)
        assertEquals(0f, state.angleVelocityDeg, 0.001f)
    }

    @Test
    fun `turret returns to idle direction when no target`() {
        val turret = TurretParams(
            index = 0,
            x = 0f,
            y = 0f,
            projectileIndex = 1,
            turnSpeed = 4f,
            turnSpeedAcceleration = -1f,
            idleDir = 0f
        )
        val state = TurretState(angleDeg = 180f)
        // 无目标时回到车体朝向 + idleDir（CustomUnit.java:2753-2771）
        repeat(60) { stepTurret(state, turret, 0f, 0f, 0f, null, null) }
        assertEquals(0f, state.angleDeg, 0.001f)
    }

    // ------------------------------------------------------------------
    // 3. 投射物寿命：life 60 tick、speed 5，走完寿命后消失
    // ------------------------------------------------------------------

    @Test
    fun `projectile lifespan expires after life ticks`() {
        val params = tankProjectile(life = 60, speed = 5f)
        val p = WeaponProjectile(
            id = 0, ownerId = "self",
            x = 0f, y = 0f, vx = 5f, vy = 0f,
            lifeTicks = params.lifeTicks.toFloat(), traveled = 0f,
            params = params, targetId = null,
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = 0f, targetY = 0f
        )

        var lastExpired = false
        repeat(60) {
            val result = ProjectileStepper.stepProjectile(p, dt = 1f, targets = emptyList())
            lastExpired = result.expired
        }
        assertTrue(p.dead)
        assertTrue(lastExpired, "寿命结束应标记 expired")
        // speed 5 px/tick × 60 tick ≈ 300 px
        assertEquals(300f, p.traveled, 0.5f)
    }

    // ------------------------------------------------------------------
    // 4. 直接命中：扣除 directDamage，血量耗尽标记死亡并生成残骸
    // ------------------------------------------------------------------

    @Test
    fun `direct hit applies damage and marks wreck ready`() {
        val params = tankProjectile(directDamage = 25f)
        val p = WeaponProjectile(
            id = 1, ownerId = "self",
            x = 0f, y = 0f, vx = 5f, vy = 0f,
            lifeTicks = 60f, traveled = 0f,
            params = params, targetId = "t",
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = 5f, targetY = 0f
        )
        val target = TargetCandidate("t", x = 5f, y = 0f, team = 1, radius = 6f, hp = 25f)

        val result = ProjectileStepper.stepProjectile(p, dt = 1f, targets = listOf(target))
        assertNotNull(result.directHit)
        assertEquals("t", result.directHit!!.id)
        assertEquals(25f, result.directDamage, 0.001f)
        assertTrue(p.dead)

        val unit = WeaponUnitState(turrets = emptyList(), hp = 25f)
        val applied = unit.applyDamage(result.directDamage)
        assertEquals(25f, applied, 0.001f)
        assertTrue(unit.dead, "血量耗尽应死亡")
        assertTrue(unit.wreckReady, "死亡后应生成残骸标记")
        assertEquals(0f, unit.hp, 0.001f)
    }

    // ------------------------------------------------------------------
    // 5. 多炮塔：按炮塔 projectile 索引选择对应投射物参数
    // ------------------------------------------------------------------

    @Test
    fun `two turrets select matching projectile by index`() {
        val p1 = tankProjectile(index = 1, directDamage = 25f, speed = 5f)
        val p2 = tankProjectile(index = 2, directDamage = 10f, speed = 7f)
        val weapon = tankWeapon(
            turretProjectileIndex = listOf(1, 2),
            projectiles = mapOf(1 to p1, 2 to p2)
        )

        val state1 = TurretState(angleDeg = 0f)
        val shot1 = weapon.fire(state1, weapon.params.turrets[0], 0f, 0f, 0f, 50f, 0f, "self", 0)
        assertNotNull(shot1)
        assertEquals(25f, shot1.params.directDamage, 0.001f)
        assertEquals(5f, shot1.params.speed, 0.001f)

        val state2 = TurretState(angleDeg = 0f)
        val shot2 = weapon.fire(state2, weapon.params.turrets[1], 0f, 0f, 0f, 50f, 0f, "self", 1)
        assertNotNull(shot2)
        assertEquals(10f, shot2.params.directDamage, 0.001f)
        assertEquals(7f, shot2.params.speed, 0.001f)
    }

    // ------------------------------------------------------------------
    // 6. 炮塔世界坐标：局部 x/y 偏移随车体朝向换算（对齐 CustomUnit.getTurretPosition）
    // ------------------------------------------------------------------

    @Test
    fun `turret world offset rotates with body heading`() {
        // 车体 0°（朝 +X）：offsetY 为前向偏移，落到 +X；offsetX 为侧向偏移，落到 +Y
        var (wx, wy) = turretWorldPos(0f, 0f, 0f, turretX = 0f, turretY = 10f)
        assertEquals(10f, wx, 0.001f)
        assertEquals(0f, wy, 0.001f)

        var (lx, ly) = turretWorldPos(0f, 0f, 0f, turretX = 10f, turretY = 0f)
        assertEquals(0f, lx, 0.001f)
        assertEquals(10f, ly, 0.001f)

        // 车体 90°：前向 10 落到 +Y
        var (wx90, wy90) = turretWorldPos(0f, 0f, 90f, turretX = 0f, turretY = 10f)
        assertEquals(0f, wx90, 0.001f)
        assertEquals(10f, wy90, 0.001f)
    }

    // ------------------------------------------------------------------
    // 7. 索敌：阵营 / 类别 / 距离过滤
    // ------------------------------------------------------------------

    @Test
    fun `pick target filters enemy category and range`() {
        val weapon = tankWeapon()
        val landEnemy = TargetCandidate("land", 50f, 0f, team = 1, hp = 30f)
        val flyingEnemy = TargetCandidate("fly", 50f, 0f, team = 1, isFlying = true, hp = 30f)
        val underwaterEnemy = TargetCandidate("under", 50f, 0f, team = 1, isUnderwater = true, hp = 30f)
        val ally = TargetCandidate("ally", 10f, 0f, team = 0, hp = 30f)
        val outOfRange = TargetCandidate("far", 200f, 0f, team = 1, hp = 30f)

        val picked = weapon.pickTarget(
            selfX = 0f, selfY = 0f, selfTeam = 0,
            candidates = listOf(landEnemy, flyingEnemy, underwaterEnemy, ally, outOfRange)
        )
        assertNotNull(picked)
        assertEquals("land", picked.id)
    }

    // ------------------------------------------------------------------
    // 8. 范围伤害：直接命中之外，areaRadius 内其他目标受到 areaDamage
    // ------------------------------------------------------------------

    @Test
    fun `splash damage hits nearby other targets`() {
        val params = ProjectileParams(
            index = 1,
            directDamage = 25f,
            areaDamage = 15f,
            areaRadius = 20f,
            speed = 5f,
            lifeTicks = 60
        )
        val p = WeaponProjectile(
            id = 2, ownerId = "self",
            x = 0f, y = 0f, vx = 5f, vy = 0f,
            lifeTicks = 60f, traveled = 0f,
            params = params, targetId = "direct",
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = 5f, targetY = 0f
        )
        val direct = TargetCandidate("direct", 5f, 0f, team = 1, radius = 6f, hp = 25f)
        val nearby = TargetCandidate("nearby", 12f, 0f, team = 1, radius = 6f, hp = 20f)

        val result = ProjectileStepper.stepProjectile(p, dt = 1f, targets = listOf(direct, nearby))
        assertNotNull(result.directHit)
        assertEquals(15f, result.areaDamage, 0.001f)
        assertTrue(result.areaHits.any { it.id == "nearby" })

        // 衰减系数：12 / 20 距离下 (1 - 12/20) + 0.1 = 0.5
        assertEquals(0.5f, ProjectileStepper.splashDamageFactor(params, 12f), 0.001f)
    }

    @Test
    fun `projectile without projectile params does not fire`() {
        val weapon = tankWeapon(turretProjectileIndex = listOf(9), projectiles = emptyMap())
        val state = TurretState(angleDeg = 0f)
        val shot = weapon.fire(state, weapon.params.turrets[0], 0f, 0f, 0f, 50f, 0f, "self", 0)
        assertEquals(null, shot)
    }
}
