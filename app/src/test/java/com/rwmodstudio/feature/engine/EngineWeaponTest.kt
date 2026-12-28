package com.rwmodstudio.feature.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 线路 W 测试：武器 / 炮塔 / 投射物 / 命中 / 伤害 / 瞄准 / 残骸。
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
    // 3. 投射物寿命：life 60 tick、 speed 5，走完寿命后消失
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

    // ==================================================================
    // 线路 W 新增：延迟启动 / 瞬发 / 扫掠命中 / 半径系数 / 护盾 / 护甲 / 阵营 / 瞄准校验
    // ==================================================================

    // ------------------------------------------------------------------
    // 9. 延迟启动：倒计时期间不移动/不转向/不扣寿命，结束后才开始飞行
    //    依据：Projectile.java:787-792（initialDelay>0 时递减并提前 return）
    // ------------------------------------------------------------------

    @Test
    fun `delayed start waits before moving and draining life`() {
        val params = tankProjectile(speed = 5f, life = 60).copy(delayedStartTimer = 3f)
        val p = WeaponProjectile(
            id = 0, ownerId = "self",
            x = 0f, y = 0f, vx = 5f, vy = 0f,
            lifeTicks = 60f, traveled = 0f,
            params = params, targetId = null,
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = 0f, targetY = 0f,
            delayTimer = 3f
        )

        // 前 2 tick：延迟中，位置不动
        repeat(2) {
            val r = ProjectileStepper.stepProjectile(p, dt = 1f, targets = emptyList())
            assertTrue(r.delayedActive, "应仍在延迟启动中")
            assertEquals(0f, p.x, 0.001f)
            assertEquals(0f, p.y, 0.001f)
        }
        // 第 3 tick：倒计时结束，本 tick 开始移动
        val r3 = ProjectileStepper.stepProjectile(p, dt = 1f, targets = emptyList())
        assertFalse(r3.delayedActive)
        assertEquals(5f, p.x, 0.001f)
    }

    // ------------------------------------------------------------------
    // 10. 瞬发：不位移，直接命中活动目标，首 tick 即结算
    //     依据：Projectile.java:948, 1086-1089, 1133-1143
    // ------------------------------------------------------------------

    @Test
    fun `instant projectile hits target without moving`() {
        val params = tankProjectile(directDamage = 25f, speed = 5f).copy(instant = true)
        val p = WeaponProjectile(
            id = 1, ownerId = "self",
            x = 0f, y = 0f, vx = 5f, vy = 0f,
            lifeTicks = 60f, traveled = 0f,
            params = params, targetId = "t",
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = 5f, targetY = 0f
        )
        val target = TargetCandidate("t", 5f, 0f, team = 1, radius = 6f, hp = 25f)

        val result = ProjectileStepper.stepProjectile(p, dt = 1f, targets = listOf(target))
        assertNotNull(result.directHit)
        assertEquals("t", result.directHit!!.id)
        assertEquals(25f, result.directDamage, 0.001f)
        assertEquals(0f, p.x, 0.001f, "瞬发不应位移")
        assertEquals(0f, p.y, 0.001f)
        assertTrue(p.dead)
    }

    // ------------------------------------------------------------------
    // 11. 扫掠命中：高速投射物单 tick 穿透点位置，但线段穿过目标圆仍命中
    //     （源码本身为点判定 Projectile.java:1082；线段扫掠为本模拟器防穿透增强）
    // ------------------------------------------------------------------

    @Test
    fun `swept hit prevents fast projectile passing through target`() {
        val params = ProjectileParams(index = 1, directDamage = 10f, speed = 30f, lifeTicks = 60)
        val p = WeaponProjectile(
            id = 3, ownerId = "self",
            x = 0f, y = 0f, vx = 30f, vy = 0f,
            lifeTicks = 60f, traveled = 0f,
            params = params, targetId = "t",
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = 10f, targetY = 0f
        )
        // 目标半径 6；端点 (30,0) 距目标 20（点判定会漏），线段 0→30 穿过圆心
        val target = TargetCandidate("t", 10f, 0f, team = 1, radius = 6f, hp = 30f)

        val result = ProjectileStepper.stepProjectile(p, dt = 1f, targets = listOf(target))
        assertNotNull(result.directHit, "扫掠命中应拦截高速投射物")
        assertEquals("t", result.directHit!!.id)
    }

    // ------------------------------------------------------------------
    // 12. 命中半径系数：建筑 0.8r（最小 6）；带盾 1.1r；普通 6
    //     依据：Projectile.java:1068-1077
    // ------------------------------------------------------------------

    @Test
    fun `building hit radius is 0_8r with minimum 6`() {
        // 建筑 r=10 → R=max(6, 0.8*10)=8；目标在 14：超出 R=8，未命中
        val buildingFar = TargetCandidate("b1", 14f, 0f, team = 1, radius = 10f, isBuilding = true, hp = 30f)
        val pFar = stationaryProjectile(target = buildingFar)
        assertNull(ProjectileStepper.stepProjectile(pFar, 1f, listOf(buildingFar)).directHit)

        // 建筑 r=5 → R=max(6, 0.8*5)=6（最小半径 6）；目标在 5.5：命中
        val buildingSmall = TargetCandidate("b2", 5.5f, 0f, team = 1, radius = 5f, isBuilding = true, hp = 30f)
        val pSmall = stationaryProjectile(target = buildingSmall)
        assertNotNull(ProjectileStepper.stepProjectile(pSmall, 1f, listOf(buildingSmall)).directHit)
    }

    @Test
    fun `plain unit hit radius is 6 fixed`() {
        // 普通单位 r=10 → R=6（固定，不加目标 radius）；目标在 7：未命中
        val plain = TargetCandidate("p", 7f, 0f, team = 1, radius = 10f, hp = 30f)
        val p = stationaryProjectile(target = plain)
        assertNull(ProjectileStepper.stepProjectile(p, 1f, listOf(plain)).directHit)

        // 目标在 5：命中
        val plainClose = TargetCandidate("p2", 5f, 0f, team = 1, radius = 10f, hp = 30f)
        val pClose = stationaryProjectile(target = plainClose)
        assertNotNull(ProjectileStepper.stepProjectile(pClose, 1f, listOf(plainClose)).directHit)
    }

    @Test
    fun `shielded unit hit radius is 1_1r`() {
        // 带盾 r=10 → R=1.1*10=11；目标在 10.5：命中
        val shieldedNear = TargetCandidate("s1", 10.5f, 0f, team = 1, radius = 10f, hasShield = true, hp = 30f)
        val pNear = stationaryProjectile(target = shieldedNear)
        assertNotNull(ProjectileStepper.stepProjectile(pNear, 1f, listOf(shieldedNear)).directHit)

        // 目标在 11.5：超出 R=11，未命中
        val shieldedFar = TargetCandidate("s2", 11.5f, 0f, team = 1, radius = 10f, hasShield = true, hp = 30f)
        val pFar = stationaryProjectile(target = shieldedFar)
        assertNull(ProjectileStepper.stepProjectile(pFar, 1f, listOf(shieldedFar)).directHit)
    }

    // ------------------------------------------------------------------
    // 13. 护盾吸收：护盾先承伤，溢出部分才扣血；护盾耗尽后全额扣血
    //     依据：BaseUnit.java:1611-1624
    // ------------------------------------------------------------------

    @Test
    fun `shield absorbs damage before hull`() {
        val unit = WeaponUnitState(turrets = emptyList(), hp = 25f, maxShield = 10f, shield = 10f)

        val applied1 = unit.applyDamage(15f)
        assertEquals(0f, unit.shield, 0.001f, "15 伤害应先吃光 10 护盾")
        assertEquals(20f, unit.hp, 0.001f, "溢出 5 点扣血")
        assertEquals(5f, applied1, 0.001f, "返回值为实际扣血量")

        val applied2 = unit.applyDamage(15f)
        assertEquals(5f, unit.hp, 0.001f)
        assertEquals(15f, applied2, 0.001f)
    }

    @Test
    fun `armor subtracts armor minus armourIgnore, floor at min keep`() {
        // 护甲 5、穿甲 0、保底 1：10 伤害 → 抵扣 5，扣血 5
        val armored = WeaponUnitState(
            turrets = emptyList(), hp = 30f,
            armour = 5f, armourMinDamageToKeep = 1f
        )
        armored.applyDamage(10f)
        assertEquals(25f, armored.hp, 0.001f)

        // 穿甲 5：抵扣 0，全额扣血
        val pierced = WeaponUnitState(
            turrets = emptyList(), hp = 30f,
            armour = 5f, armourMinDamageToKeep = 1f
        )
        pierced.applyDamage(10f, armourIgnore = 5f)
        assertEquals(20f, pierced.hp, 0.001f)
    }

    // ------------------------------------------------------------------
    // 14. 建筑/飞行伤害倍率：直接命中伤害按类别倍率相乘
    //     依据：Projectile.java:324-329, 1504-1507
    // ------------------------------------------------------------------

    @Test
    fun `building damage multiplier applies to direct hit`() {
        val params = ProjectileParams(
            index = 1, directDamage = 25f, speed = 5f, lifeTicks = 60,
            damageToBuildings = 0.5f
        )
        val p = WeaponProjectile(
            id = 4, ownerId = "self",
            x = 0f, y = 0f, vx = 5f, vy = 0f,
            lifeTicks = 60f, traveled = 0f,
            params = params, targetId = "b",
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = 10f, targetY = 0f
        )
        val building = TargetCandidate("b", 10f, 0f, team = 1, radius = 6f, isBuilding = true, hp = 30f)
        val result = ProjectileStepper.stepProjectile(p, 1f, listOf(building))
        assertNotNull(result.directHit)
        assertEquals(12.5f, result.directDamage, 0.001f)
    }

    // ------------------------------------------------------------------
    // 15. 敌我判定可配置：自定义谓词下不同阵营也不算敌人
    //     依据：PlayerTeam.isEnemyTeam（PlayerTeam.java:1328-1330）
    // ------------------------------------------------------------------

    @Test
    fun `enemy predicate is configurable`() {
        val neutral = WeaponSystem(tankWeapon().params, isEnemy = { _, _ -> false })
        val enemy = TargetCandidate("e", 50f, 0f, team = 1, hp = 30f)
        assertNull(neutral.pickTarget(0f, 0f, selfTeam = 0, candidates = listOf(enemy)))

        // 默认谓词 a != b 仍为旧行为
        val default = tankWeapon()
        assertNotNull(default.pickTarget(0f, 0f, selfTeam = 0, candidates = listOf(enemy)))
    }

    // ------------------------------------------------------------------
    // 16. 瞄准校验：夹角超限不开火；距离窗超限不开火；手动 fire 走同一入口不绕过
    //     依据：OrderableUnit.java:3230,3242；CustomUnit.java:1313-1339
    // ------------------------------------------------------------------

    @Test
    fun `check aim fails when turret angle outside max angle`() {
        val weapon = tankWeapon()
        val turret = weapon.params.turrets[0].copy(canAttackMaxAngle = 5f)
        val state = TurretState(angleDeg = 0f)
        // 目标位于 90° 方向，炮塔朝向 0°，夹角 90 > 5
        val target = TargetCandidate("t", 0f, 90f, team = 1, radius = 6f, hp = 30f)

        val check = weapon.checkAim(state, turret, 0f, 0f, 0f, target.x, target.y)
        assertFalse(check.ok)
        assertFalse(weapon.canFireAt(state, turret, 0f, 0f, 0f, 0, target))

        // 手动 fire 传入 aimTarget 时同样被拦截，返回 null（不绕过瞄准）
        val shot = weapon.fire(
            state, turret, 0f, 0f, 0f, target.x, target.y,
            ownerId = "self", tick = 0, aimTarget = target, ownerTeam = 0
        )
        assertNull(shot)
    }

    @Test
    fun `check aim passes when aligned and in range`() {
        val weapon = tankWeapon()
        val turret = weapon.params.turrets[0].copy(canAttackMaxAngle = 5f)
        val state = TurretState(angleDeg = 0f)
        val target = TargetCandidate("t", 50f, 0f, team = 1, radius = 6f, hp = 30f)

        val check = weapon.checkAim(state, turret, 0f, 0f, 0f, target.x, target.y)
        assertTrue(check.ok)
        assertTrue(weapon.canFireAt(state, turret, 0f, 0f, 0f, 0, target))

        val shot = weapon.fire(
            state, turret, 0f, 0f, 0f, target.x, target.y,
            ownerId = "self", tick = 0, aimTarget = target, ownerTeam = 0
        )
        assertNotNull(shot)
    }

    @Test
    fun `limiting range and min range gate aim`() {
        val weapon = tankWeapon()

        val farTarget = TargetCandidate("far", 150f, 0f, team = 1, radius = 6f, hp = 30f)
        val rangeTurret = weapon.params.turrets[0].copy(limitingRange = 100f)
        val rangeState = TurretState(angleDeg = 0f)
        assertFalse(weapon.checkAim(rangeState, rangeTurret, 0f, 0f, 0f, farTarget.x, farTarget.y).ok)

        val closeTarget = TargetCandidate("close", 5f, 0f, team = 1, radius = 6f, hp = 30f)
        val minTurret = weapon.params.turrets[0].copy(limitingMinRange = 10f)
        val minState = TurretState(angleDeg = 0f)
        assertFalse(weapon.checkAim(minState, minTurret, 0f, 0f, 0f, closeTarget.x, closeTarget.y).ok)
    }

    // ------------------------------------------------------------------
    // 辅助：静止在原点的投射物（速度 0，单 tick 不位移）。
    // 命中判定按源码点判定（Projectile.java:1082）：以投射物当前位置（原点）到目标圆心的距离
    // 与 hitRadius 比较；用于验证半径系数（普通 6 / 建筑 max(6,0.8r) / 带盾 1.1r）。
    // 注意：半径系数用例不能让投射物沿 +X 一次越过目标——扫掠线段穿过圆心会使最近距离为 0，
    // 半径无法约束纵向距离（见下方 fastProjectile 扫掠用例）。
    // ------------------------------------------------------------------

    private fun stationaryProjectile(target: TargetCandidate): WeaponProjectile {
        val params = ProjectileParams(index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60)
        return WeaponProjectile(
            id = 99, ownerId = "self",
            x = 0f, y = 0f, vx = 0f, vy = 0f,
            lifeTicks = 60f, traveled = 0f,
            params = params, targetId = target.id,
            sourceX = 0f, sourceY = 0f,
            rotationDeg = 0f, targetX = target.x, targetY = target.y
        )
    }

    private fun projectileWith(
        params: ProjectileParams,
        x: Float = 0f, y: Float = 0f, vx: Float = 0f, vy: Float = 0f,
        targetId: String? = null, ownerTeam: Int = 0, posZ: Float = 0f, velocityZ: Float = 0f
    ): WeaponProjectile = WeaponProjectile(
        id = 99, ownerId = "self", ownerTeam = ownerTeam,
        x = x, y = y, vx = vx, vy = vy,
        lifeTicks = 60f, traveled = 0f,
        params = params, targetId = targetId,
        sourceX = x, sourceY = y,
        rotationDeg = 0f, targetX = x, targetY = y,
        posZ = posZ, velocityZ = velocityZ
    )

    // ------------------------------------------------------------------
    // 弹道高度：gravity / trueGravity / ballistic 顶点与俯冲（Projectile.java:951-995）
    // ------------------------------------------------------------------

    @Test
    fun `gravity pulls projectile z down while above ground`() {
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60,
            gravity = 2f, startZ = 10f
        )
        val p = projectileWith(params, posZ = 10f)
        ProjectileStepper.stepProjectile(p, 1f, emptyList())
        assertEquals(8f, p.posZ, 0.001f, "gravity 应递减 posZ（Projectile.java:955-958）")
    }

    @Test
    fun `trueGravity drains vertical velocity`() {
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60,
            trueGravity = 1f, startZ = 5f
        )
        val p = projectileWith(params, posZ = 5f, velocityZ = 3f)
        ProjectileStepper.stepProjectile(p, 1f, emptyList())
        assertEquals(2f, p.velocityZ, 0.001f, "trueGravity 应递减 velocityZ（Projectile.java:959-962）")
    }

    @Test
    fun `ballistic rises toward apex then flags reached`() {
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 5f, lifeTicks = 60,
            ballistic = true, maxHeight = 60f
        )
        val p = projectileWith(params, vx = 5f, vy = 0f, posZ = 0f)
        repeat(20) { ProjectileStepper.stepProjectile(p, 1f, emptyList()) }
        assertTrue(p.reachedApex, "弹道到达顶点后应置 reachedApex（Projectile.java:981-988）")
        assertTrue(p.posZ >= 59f, "顶点高度应接近 maxHeight，实际 ${p.posZ}")
    }

    // ------------------------------------------------------------------
    // 高低空 / 类别命中过滤（Projectile.java:1591-1600, 1078-1082）
    // ------------------------------------------------------------------

    @Test
    fun `excludesAirFalse blocks flying when not matching altitude`() {
        // matchesTargetAltitude=false 时走 excludesAir 分支（Projectile.java:1598-1599）
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60,
            excludesAir = false, matchesTargetAltitude = false
        )
        val flying = TargetCandidate("air", 5f, 0f, team = 1, isFlying = true, hp = 30f)
        val p = projectileWith(params, targetId = flying.id)
        assertNull(ProjectileStepper.stepProjectile(p, 1f, listOf(flying)).directHit)
    }

    @Test
    fun `default altitude matching keeps ground shell away from flying`() {
        // 源码实例默认 matchesTargetAltitude=true（Projectile.java:290）：地面弹道(z<5)不命中飞行单位
        val params = ProjectileParams(index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60)
        val flying = TargetCandidate("air", 5f, 0f, team = 1, isFlying = true, hp = 30f)
        val p = projectileWith(params, targetId = flying.id, posZ = 0f)
        assertNull(ProjectileStepper.stepProjectile(p, 1f, listOf(flying)).directHit)

        // 同层地面目标可命中
        val ground = TargetCandidate("g", 5f, 0f, team = 1, hp = 30f)
        val p2 = projectileWith(params, targetId = ground.id, posZ = 0f)
        assertNotNull(ProjectileStepper.stepProjectile(p2, 1f, listOf(ground)).directHit)
    }

    @Test
    fun `submerged target needs canHitSubmerged`() {
        val underwater = TargetCandidate("sub", 5f, 0f, team = 1, isUnderwater = true, posZ = -10f, hp = 30f)

        val blocked = projectileWith(
            ProjectileParams(index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60),
            targetId = underwater.id, posZ = 0f
        )
        assertNull(ProjectileStepper.stepProjectile(blocked, 1f, listOf(underwater)).directHit)

        val allowed = projectileWith(
            ProjectileParams(index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60, canHitSubmerged = true),
            targetId = underwater.id, posZ = -10f
        )
        assertNotNull(ProjectileStepper.stepProjectile(allowed, 1f, listOf(underwater)).directHit)
    }

    @Test
    fun `large altitude difference misses target`() {
        val params = ProjectileParams(index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60)
        val high = TargetCandidate("high", 5f, 0f, team = 1, posZ = 20f, hp = 30f)
        val p = projectileWith(params, targetId = high.id, posZ = 0f)
        assertNull(ProjectileStepper.stepProjectile(p, 1f, listOf(high)).directHit)
    }

    // ------------------------------------------------------------------
    // 伤害倍率：船体 / 飞行 / 偏转（BaseUnit.java:1611-1637；CustomUnit.java:4362-4374）
    // ------------------------------------------------------------------

    @Test
    fun `hull multiplier reduces health damage`() {
        val state = WeaponUnitState(emptyList(), hp = 100f, shield = 0f, armour = 0f)
        val applied = state.applyDamage(amount = 20f, hullMult = 0.5f)
        assertEquals(10f, applied, 0.001f)
        assertEquals(90f, state.hp, 0.001f)
    }

    @Test
    fun `shield deflect multiplier reduces spillover to hull`() {
        val state = WeaponUnitState(emptyList(), hp = 100f, shield = 10f, armour = 0f)
        // 护盾承伤倍率 1：shieldHit=20，护盾 10<20 被击穿；溢出按偏转倍率 0.5 衰减（BaseUnit.java:1614-1622）
        val applied = state.applyDamage(amount = 20f, shieldMult = 1f, shieldDeflectMult = 0.5f, hullMult = 1f)
        assertEquals(15f, applied, 0.001f)
        assertEquals(0f, state.shield, 0.001f)
    }

    // ------------------------------------------------------------------
    // 拦截 / 反导（ProjectileInterceptorHook.java:46-69；Projectile.java:1248-1255）
    // ------------------------------------------------------------------

    private fun interceptorWeapon(tags: String?): WeaponSystem {
        val turret = TurretParams(
            index = 0, x = 0f, y = 0f, projectileIndex = 1, canShoot = true,
            turnSpeed = 4f,
            interceptTags = tags
        )
        return WeaponSystem(
            WeaponParams(
                maxAttackRange = 130f,
                shootDelayTicks = 75,
                turretSize = 20f,
                turretTurnSpeed = 4f,
                canAttack = true,
                canAttackLandUnits = true,
                turrets = listOf(turret),
                projectiles = mapOf(1 to tankProjectile())
            )
        )
    }

    @Test
    fun `intercept selects matching tagged enemy missile in range`() {
        val weapon = interceptorWeapon("missile")
        val incoming = projectileWith(
            ProjectileParams(index = 1, directDamage = 10f, speed = 5f, lifeTicks = 60, tags = "missile"),
            x = 30f, y = 0f, ownerTeam = 1
        )
        val hit = weapon.findInterceptTarget(0f, 0f, 0, weapon.params.turrets[0], listOf(incoming))
        assertNotNull(hit)
        assertEquals(incoming.id, hit!!.id)
    }

    @Test
    fun `intercept ignores non matching ally or already locked missile`() {
        val weapon = interceptorWeapon("missile")
        val otherTag = projectileWith(
            ProjectileParams(index = 1, tags = "shell"), x = 30f, y = 0f, ownerTeam = 1
        )
        val ally = projectileWith(
            ProjectileParams(index = 1, tags = "missile"), x = 30f, y = 0f, ownerTeam = 0
        )
        val locked = projectileWith(
            ProjectileParams(index = 1, tags = "missile"), x = 30f, y = 0f, ownerTeam = 1
        )
        locked.intercepted = true
        assertNull(weapon.findInterceptTarget(0f, 0f, 0, weapon.params.turrets[0], listOf(otherTag)))
        assertNull(weapon.findInterceptTarget(0f, 0f, 0, weapon.params.turrets[0], listOf(ally)))
        assertNull(weapon.findInterceptTarget(0f, 0f, 0, weapon.params.turrets[0], listOf(locked)))
    }

    @Test
    fun `interceptor child destroys parent missile on hit`() {
        val parent = projectileWith(
            ProjectileParams(index = 1, directDamage = 20f, speed = 5f, lifeTicks = 60, tags = "missile"),
            ownerTeam = 1
        )
        val child = projectileWith(
            ProjectileParams(index = 2, directDamage = 5f, speed = 0f, lifeTicks = 60),
            x = 0f, y = 0f, ownerTeam = 0
        )
        child.parentProjectile = parent

        val target = TargetCandidate("t", 5f, 0f, team = 1, hp = 30f)
        val res = ProjectileStepper.stepProjectile(child, 1f, listOf(target))

        assertTrue(parent.dead, "拦截者命中后父（来袭）投射物应被销毁（Projectile.java:1249-1253）")
        assertEquals(parent.id.toString(), res.interceptedParentId)
    }

    // ------------------------------------------------------------------
    // 20. 反导门槛：高度 / 距离 / 落点距离 / 已锁定（Hook:59）
    // ------------------------------------------------------------------

    @Test
    fun `intercept rejects below height and out of range missile`() {
        // 高度门槛显式置 0（源码默认 interceptOverHeight=-999，TurretConfig.java:239；-50 高于 -999 会通过，
        // 故 fixture 用 0 才能验证高度门控）；本体距离门槛默认 2000（TurretConfig.java:237）。
        val turret = TurretParams(
            index = 0, x = 0f, y = 0f, projectileIndex = 1, turnSpeed = 4f,
            interceptTags = "missile", interceptOverHeight = 0f
        )
        val weapon = WeaponSystem(
            WeaponParams(
                maxAttackRange = 130f, shootDelayTicks = 75, turretSize = 20f,
                turretTurnSpeed = 4f, canAttack = true, canAttackLandUnits = true,
                turrets = listOf(turret), projectiles = mapOf(1 to tankProjectile())
            )
        )
        val low = projectileWith(
            ProjectileParams(index = 1, tags = "missile"), x = 30f, y = 0f, ownerTeam = 1, posZ = -50f
        )
        val far = projectileWith(
            ProjectileParams(index = 1, tags = "missile"), x = 3000f, y = 0f, ownerTeam = 1
        )
        assertNull(weapon.findInterceptTarget(0f, 0f, 0, turret, listOf(low)))
        assertNull(weapon.findInterceptTarget(0f, 0f, 0, turret, listOf(far)))
    }

    @Test
    fun `intercept gates by ground target point distance`() {
        val turret = TurretParams(
            index = 0, x = 0f, y = 0f, projectileIndex = 1, turnSpeed = 4f,
            interceptTags = "missile", interceptTargetingGroundUnderDistance = 100f
        )
        val weapon = WeaponSystem(
            WeaponParams(
                maxAttackRange = 130f, shootDelayTicks = 75, turretSize = 20f,
                turretTurnSpeed = 4f, canAttack = true, canAttackLandUnits = true,
                turrets = listOf(turret), projectiles = mapOf(1 to tankProjectile())
            )
        )
        val far = projectileWith(
            ProjectileParams(index = 1, tags = "missile"), x = 30f, y = 0f, ownerTeam = 1
        )
        far.targetX = 200f; far.targetY = 0f; far.fliesToPosition = true
        val near = projectileWith(
            ProjectileParams(index = 1, tags = "missile"), x = 30f, y = 0f, ownerTeam = 1
        )
        near.targetX = 50f; near.targetY = 0f; near.fliesToPosition = true

        assertNull(weapon.findInterceptTarget(0f, 0f, 0, turret, listOf(far)))
        assertNotNull(weapon.findInterceptTarget(0f, 0f, 0, turret, listOf(near)))
    }

    @Test
    fun `fireInterceptor launches child aimed at parent and locks it`() {
        val weapon = interceptorWeapon("missile")
        val incoming = projectileWith(
            ProjectileParams(index = 1, directDamage = 10f, speed = 5f, lifeTicks = 60, tags = "missile"),
            x = 30f, y = 0f, ownerTeam = 1
        )
        val state = TurretState(angleDeg = 0f)
        val child = weapon.fireInterceptor(
            state, weapon.params.turrets[0], 0f, 0f, 0f, 0, listOf(incoming), "self", 0
        )
        assertNotNull(child)
        assertEquals(incoming, child!!.parentProjectile)
        assertTrue(child.fliesToPosition, "拦截者应飞向固定点（Hook:66）")
        assertEquals(30f, child.targetX, 0.001f)
        assertTrue(incoming.intercepted)
        // 已被锁定的来袭弹不再被选中（hasInterceptor / intercepted 语义）
        assertNull(weapon.findInterceptTarget(0f, 0f, 0, weapon.params.turrets[0], listOf(incoming)))
    }

    @Test
    fun `existing interceptor child marks parent as locked`() {
        val parent = projectileWith(
            ProjectileParams(index = 1, tags = "missile"), x = 30f, y = 0f, ownerTeam = 1
        )
        val child = projectileWith(ProjectileParams(index = 2), ownerTeam = 0)
        child.parentProjectile = parent
        val weapon = interceptorWeapon("missile")
        // 已有 child 以 parent 为父（Hook:72-82）：parent 不再被当作可拦截目标
        assertNull(weapon.findInterceptTarget(0f, 0f, 0, weapon.params.turrets[0], listOf(parent, child)))
    }

    // ------------------------------------------------------------------
    // 21. 伤害倍率顺序：护甲 → 护盾 → 血量；类别倍率（Projectile.java:324-329；
    //     CustomUnit.java:4362-4374；BaseUnit.java:1611-1637）
    // ------------------------------------------------------------------

    @Test
    fun `armour reduces before shield and hull damage`() {
        // 护甲 5、护盾 10、血量 30；20 伤害：护甲抵扣 5 → 15；护盾吃 10 → 溢出 5 扣血
        val state = WeaponUnitState(
            emptyList(), hp = 30f, shield = 10f, armour = 5f, armourMinDamageToKeep = 1f
        )
        val applied = state.applyDamage(20f, armourIgnore = 0f)
        assertEquals(0f, state.shield, 0.001f)
        assertEquals(25f, state.hp, 0.001f)
        assertEquals(5f, applied, 0.001f)
    }

    @Test
    fun `air multiplier applies to flying direct hit`() {
        val params = ProjectileParams(
            index = 1, directDamage = 25f, speed = 5f, lifeTicks = 60, damageToAir = 0.5f
        )
        // fixture：projectileWith 初速 vx/vy=0（speed 由速度向量推导，与既有地面命中测试一致），
        // 目标置于 5px 处，落在线段扫掠半径内；高度层同为空中（posZ≥5，Projectile.java:1594-1600）。
        val p = projectileWith(params, targetId = "f", posZ = 20f)
        val flying = TargetCandidate("f", 5f, 0f, team = 1, isFlying = true, posZ = 20f, hp = 30f)
        val res = ProjectileStepper.stepProjectile(p, 1f, listOf(flying))
        assertNotNull(res.directHit)
        assertEquals(12.5f, res.directDamage, 0.001f)
    }

    // ------------------------------------------------------------------
    // 22. 未制导初速分量：initialUnguidedSpeedX/Y/Height（CPT:116-118；CustomUnit.java:1498-1500）
    // ------------------------------------------------------------------

    @Test
    fun `unguided initial speed components are added to launch velocity`() {
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 5f, lifeTicks = 60,
            offsetX = 2f, offsetY = 1f, velocityZ = 3f
        )
        val weapon = tankWeapon(projectiles = mapOf(1 to params))
        val state = TurretState(angleDeg = 0f)
        val shot = weapon.fire(state, weapon.params.turrets[0], 0f, 0f, 0f, 50f, 0f, "self", 0)
        assertNotNull(shot)
        // 朝向 0°：guided = (5, 0)；加未制导分量 (2, 1)
        assertEquals(7f, shot!!.vx, 0.001f)
        assertEquals(1f, shot.vy, 0.001f)
        assertEquals(3f, shot.velocityZ, 0.001f)
        assertEquals(2f, shot.unguidedX, 0.001f)
        assertEquals(1f, shot.unguidedY, 0.001f)

        // 推进一 tick：未制导分量保留在速度向量中
        ProjectileStepper.stepProjectile(shot, 1f, emptyList())
        assertEquals(7f, shot.vx, 0.001f)
        assertEquals(1f, shot.vy, 0.001f)
    }

    // ------------------------------------------------------------------
    // 命中派生投射物（ProjectileTemplate.java:80-84；UnitSpawnEntry.java:7-33）
    // ------------------------------------------------------------------

    @Test
    fun `explode spawns derived projectile with inherited owner and damage multiplier`() {
        val spec = DerivedProjectileSpec(reference = "child", damageMultiplier = 0.5f)
        val params = ProjectileParams(
            index = 1, directDamage = 20f, speed = 0f, lifeTicks = 60,
            spawnOnExplode = listOf(spec)
        )
        val p = projectileWith(params, targetId = "t", ownerTeam = 7)
        val target = TargetCandidate("t", 5f, 0f, team = 1, hp = 30f)

        val res = ProjectileStepper.stepProjectile(p, 1f, listOf(target))

        assertEquals(1, res.spawned.size)
        val child = res.spawned[0]
        assertEquals(p, child.parentProjectile)
        assertEquals(1, child.depth)
        assertEquals(7, child.ownerTeam)
        assertEquals("child", child.spawnReference)
        assertEquals(10f, child.params.directDamage, 0.001f)
    }

    // ------------------------------------------------------------------
    // 命中去重（Projectile.java:153,1575,1630-1634）
    // ------------------------------------------------------------------

    @Test
    fun `tracked hit unit is recorded in hitUnits`() {
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60, trackHitUnits = true
        )
        val p = projectileWith(params, targetId = "t")
        val target = TargetCandidate("t", 5f, 0f, team = 1, hp = 30f)
        ProjectileStepper.stepProjectile(p, 1f, listOf(target))
        assertTrue(p.hitUnits.contains("t"), "命中单位应记入 hitUnits")
    }

    // ------------------------------------------------------------------
    // 地形阻挡（Projectile.java:1109-1114）
    // ------------------------------------------------------------------

    @Test
    fun `terrain collision stops projectile on blocked tile`() {
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 5f, lifeTicks = 60, collidesWithTerrain = true
        )
        val blocked = projectileWith(params, x = 0f, y = 0f, vx = 5f, vy = 0f)
        val res = ProjectileStepper.stepProjectile(blocked, 1f, emptyList()) { _, _ -> false }
        assertTrue(res.hitTerrain)
        assertTrue(blocked.dead)
        assertNull(res.directHit)
    }

    @Test
    fun `open tile does not block projectile`() {
        val params = ProjectileParams(
            index = 1, directDamage = 10f, speed = 5f, lifeTicks = 60, collidesWithTerrain = true
        )
        val p = projectileWith(params, x = 0f, y = 0f, vx = 5f, vy = 0f)
        val res = ProjectileStepper.stepProjectile(p, 1f, emptyList()) { _, _ -> true }
        assertFalse(res.hitTerrain)
    }

    // ==================================================================
    // 第二波：充能（warmup）/ 近距转向速率 / 终点爆炸条件 / 高度层匹配
    // 依据：OrderableUnit.java:3288-3336；Projectile.java:910-913,1090-1092,1594-1600
    // ==================================================================

    // ------------------------------------------------------------------
    // 17. 充能：接敌累积到 warmup 才允许开火；脱离目标按 callDownRate 回落；
    //     开火后清零（warmupNoReset 除外）
    // ------------------------------------------------------------------

    private fun warmupWeapon(warmup: Float, warmupNoReset: Boolean = false, callDownRate: Float = 4f,
                             transfer: Float = 0f): WeaponSystem {
        val turret = TurretParams(
            index = 0, x = 0f, y = 0f, projectileIndex = 1, turnSpeed = 4f,
            shootDelayTicks = 75f,
            warmup = warmup, warmupNoReset = warmupNoReset,
            warmupCallDownRate = callDownRate, warmupShootDelayTransfer = transfer
        )
        return WeaponSystem(
            WeaponParams(
                maxAttackRange = 130f, shootDelayTicks = 75, turretSize = 20f,
                turretTurnSpeed = 4f, canAttack = true, canAttackLandUnits = true,
                turrets = listOf(turret), projectiles = mapOf(1 to tankProjectile())
            )
        )
    }

    @Test
    fun `warmup blocks firing until charge accumulates`() {
        val weapon = warmupWeapon(warmup = 3f)
        val turret = weapon.params.turrets[0]
        val state = TurretState(angleDeg = 0f)

        // 未充能：冷却虽归零，canFire 被充能门禁拦住
        assertFalse(weapon.canFire(state, turret))

        // 接敌累积 2 tick：进度 2 < 3，仍不可开火
        weapon.stepWarmup(state, turret, engaged = true, dt = 1f)
        weapon.stepWarmup(state, turret, engaged = true, dt = 1f)
        assertEquals(2f, state.warmupProgress, 0.001f)
        assertFalse(weapon.canFire(state, turret))

        // 再充 1 tick 满 3：可开火
        weapon.stepWarmup(state, turret, engaged = true, dt = 1f)
        assertEquals(3f, state.warmupProgress, 0.001f)
        assertTrue(weapon.canFire(state, turret))

        val shot = weapon.fire(state, turret, 0f, 0f, 0f, 50f, 0f, "self", 0)
        assertNotNull(shot)
        // 非 noReset：开火后充能清零，冷却 75
        assertEquals(0f, state.warmupProgress, 0.001f)
        assertEquals(75f, state.cooldownTicks, 0.001f)
        assertFalse(weapon.canFire(state, turret))
    }

    @Test
    fun `warmup decays toward zero when disengaged`() {
        val weapon = warmupWeapon(warmup = 3f, callDownRate = 4f)
        val turret = weapon.params.turrets[0]
        val state = TurretState(angleDeg = 0f, warmupProgress = 3f)

        // 无目标：按 callDownRate 4/tick 回落
        weapon.stepWarmup(state, turret, engaged = false, dt = 1f)
        assertEquals(0f, state.warmupProgress, 0.001f)

        // 部分进度回落不会过冲
        val state2 = TurretState(angleDeg = 0f, warmupProgress = 2f)
        weapon.stepWarmup(state2, turret, engaged = false, dt = 1f)
        assertEquals(0f, state2.warmupProgress, 0.001f)
    }

    @Test
    fun `warmupNoReset keeps charge after firing`() {
        val weapon = warmupWeapon(warmup = 3f, warmupNoReset = true)
        val turret = weapon.params.turrets[0]
        val state = TurretState(angleDeg = 0f, warmupProgress = 3f)

        weapon.fire(state, turret, 0f, 0f, 0f, 50f, 0f, "self", 0)
        assertEquals(3f, state.warmupProgress, 0.001f, "warmupNoReset 开火后保留进度")
    }

    @Test
    fun `warmup shoot delay transfer reduces cooldown by charge ratio`() {
        // transfer=4、warmup=10、充能满额 → 抵扣 4*1=4；冷却 75-4=71（CustomUnit.java:2826-2829）
        val weapon = warmupWeapon(warmup = 10f, transfer = 4f)
        val turret = weapon.params.turrets[0]
        val state = TurretState(angleDeg = 0f, warmupProgress = 10f)

        weapon.fire(state, turret, 0f, 0f, 0f, 50f, 0f, "self", 0)
        assertEquals(71f, state.cooldownTicks, 0.001f)
    }

    // ------------------------------------------------------------------
    // 18. 近距转向速率：距离²<225（15px）时切换 turnSpeedWhenNear
    //     依据：Projectile.java:910-913
    // ------------------------------------------------------------------

    private fun turningProjectile(nearTurn: Float, targetX: Float, targetY: Float) =
        ProjectileParams(index = 1, directDamage = 10f, speed = 0f, lifeTicks = 60,
            turnSpeed = 2f, turnSpeedWhenNear = nearTurn)

    @Test
    fun `near turn speed engages only within 15px`() {
        // 近距目标 (0,5)：距离²=25<225 → 用 20°/tick
        val near = projectileWith(turningProjectile(20f, 0f, 5f), x = 0f, y = 0f)
        near.targetX = 0f; near.targetY = 5f; near.fliesToPosition = true
        ProjectileStepper.stepProjectile(near, 1f, emptyList())
        val nearTurn = near.rotationDeg

        // 远距目标 (0,30)：距离²=900≥225 → 用 2°/tick
        val far = projectileWith(turningProjectile(20f, 0f, 30f), x = 0f, y = 0f)
        far.targetX = 0f; far.targetY = 30f; far.fliesToPosition = true
        ProjectileStepper.stepProjectile(far, 1f, emptyList())
        val farTurn = far.rotationDeg

        assertTrue(nearTurn > farTurn, "近距转向 $nearTurn 应快于远距 $farTurn")
        assertEquals(2f, farTurn, 0.001f, "远距 1 tick 仅转 2°")
        assertEquals(20f, nearTurn, 0.001f, "近距 1 tick 转 20°")
    }

    // ------------------------------------------------------------------
    // 19. 终点爆炸：寿命结束仅 explodesOnTimerEnd 触发范围伤害；targetGround 不触发
    //     依据：Projectile.java:1090-1092；CustomUnit.java:1533
    // ------------------------------------------------------------------

    @Test
    fun `end-of-life splash gated by explodesOnTimerEnd not targetGround`() {
        // 距 15：超出直接命中半径（6+6=12），但在范围半径 20 内，避免直接命中污染寿命结束分支
        val ground = TargetCandidate("g", 15f, 0f, team = 1, hp = 30f)

        // 仅 targetGround=true、explodesOnTimerEnd=false：寿命结束不产生范围伤害
        val noBoom = projectileWith(
            ProjectileParams(index = 1, directDamage = 0f, areaDamage = 15f, areaRadius = 20f,
                speed = 0f, lifeTicks = 1, targetGround = true, explodesOnTimerEnd = false),
            targetId = ground.id
        )
        noBoom.lifeTicks = 1f
        val resNoBoom = ProjectileStepper.stepProjectile(noBoom, 1f, listOf(ground))
        assertTrue(resNoBoom.areaHits.isEmpty())
        assertTrue(noBoom.dead)

        // explodesOnTimerEnd=true：寿命结束触发范围伤害
        val boom = projectileWith(
            ProjectileParams(index = 1, directDamage = 0f, areaDamage = 15f, areaRadius = 20f,
                speed = 0f, lifeTicks = 1, explodesOnTimerEnd = true),
            targetId = ground.id
        )
        boom.lifeTicks = 1f
        val resBoom = ProjectileStepper.stepProjectile(boom, 1f, listOf(ground))
        assertTrue(resBoom.areaHits.any { it.id == "g" })
    }
}
