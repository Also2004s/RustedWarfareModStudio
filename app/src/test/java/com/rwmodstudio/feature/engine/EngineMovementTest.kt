package com.rwmodstudio.feature.engine

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 线路 B 运动模型测试。
 * 车体参数对齐原版 `units/tanks/tank.ini`：
 * moveSpeed 1.1、moveAccelerationSpeed 0.07、moveDecelerationSpeed 0.17、
 * maxTurnSpeed 4.1、turnAcceleration 0.25、mass 3000、radius 11。
 */
class EngineMovementTest {

    /** 与 tank.ini 一致的车体参数（非滑行）。 */
    private fun tankParams() = MovementParams(
        moveSpeed = 1.1f,
        maxTurnSpeed = 4.1f,
        moveAccelerationSpeed = 0.07f,
        moveDecelerationSpeed = 0.17f,
        turnAcceleration = 0.25f,
        movementType = "LAND",
        radius = 11f,
        displayRadius = 11f,
        mass = 3000f,
    )

    /** 全可通行假世界。 */
    private class OpenWorld : MovementWorld {
        override fun isPassableAt(x: Float, y: Float, movementType: String, radius: Float): Boolean = true
        override fun blockLevelAt(x: Float, y: Float): Int = 0
    }

    /** 阻挡世界：x >= blockedX 视为不可通行。 */
    private class WallWorld(private val blockedX: Float) : MovementWorld {
        override fun isPassableAt(x: Float, y: Float, movementType: String, radius: Float): Boolean = x < blockedX
        override fun blockLevelAt(x: Float, y: Float): Int = if (x >= blockedX) -1 else 0
    }

    // ------------------------------------------------------------------
    // 加速度 / 油门
    // ------------------------------------------------------------------

    @Test
    fun acceleration_throttleRampsAtAccelerationRate() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
    // 目标在正前方 +X，朝向已经对准，油门目标直接为 1
        model.step(state, MoveTarget.Point(1000f, 0f))

        // 第 1 tick：油门从 0 以 0.07/tick 上升
        assertEquals(0.07f, state.throttle, 0.001f, "首 tick 油门应 = 加速度 0.07")
        // 第 1 tick 位移 = moveSpeed * throttle = 1.1 * 0.07
        assertEquals(1.1f * 0.07f, state.x, 0.001f, "首 tick 位移应符合 moveSpeed*throttle")
        assertEquals(0f, state.y, 0.0001f, "朝向 0° 时不应有 y 位移")

        // 再跑 14 tick（累计 15 tick），油门应达到满油门 1.0（1/0.07 ≈ 14.3）
        repeat(14) { model.step(state, MoveTarget.Point(1000f, 0f)) }
        assertEquals(1f, state.throttle, 0.001f, "约 15 tick 后油门应达到 1.0")
        assertTrue(state.x > 0.8f, "15 tick 后应有可观位移，实际 x=${state.x}")
    }

    @Test
    fun acceleration_positionMonotonicallyIncreasesWhenDrivingStraight() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        var prevX = 0f
        repeat(30) {
            model.step(state, MoveTarget.Point(1000f, 0f))
            assertTrue(state.x >= prevX - 0.0001f, "直行时 x 不应倒退，上一 tick=$prevX 当前=${state.x}")
            prevX = state.x
        }
        assertTrue(state.throttle == 1f, "30 tick 后应为满油门")
    }

    // ------------------------------------------------------------------
    // 转向
    // ------------------------------------------------------------------

    @Test
    fun turn_firstTickAngularVelocityEqualsTurnAcceleration() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        // 目标在 +Y（90° 方向）
        model.step(state, MoveTarget.Point(0f, 100f))

        // 首 tick 角速度 = turnAcceleration = 0.25°/tick（OrderableUnit.java:1341-1344）
        assertEquals(0.25f, state.turnVelocityDeg, 0.001f, "首 tick 角速度应 = 转向加速度 0.25")
        assertEquals(0.25f, state.headingDeg, 0.001f, "首 tick 朝向应转过 0.25°")
    }

    @Test
    fun turn_acceleratesToMaxTurnSpeedThenDeceleratesWithoutOvershoot() {
        // moveSpeed=0：只验证原地转向曲线（有位移时单位会在转向途中起步走弧线，目标方位会随位置变化）
        val model = MovementModel(tankParams().copy(moveSpeed = 0f), OpenWorld())
        val state = MovementState(0f, 0f, 0f)

    // 跑到角速度接近封顶 4.1°/tick
        repeat(12) { model.step(state, MoveTarget.Point(0f, 100f)) }
        assertTrue(state.turnVelocityDeg <= 4.1f + 0.001f, "角速度不应超过 maxTurnSpeed 4.1，实际=${state.turnVelocityDeg}")
        assertTrue(state.turnVelocityDeg > 1f, "12 tick 后角速度应已明显加速，实际=${state.turnVelocityDeg}")

        // 跑到对准目标
        repeat(60) { model.step(state, MoveTarget.Point(0f, 100f)) }
        assertTrue(state.headingDeg in 89.5f..90.5f, "对准后朝向应接近 90°，实际=${state.headingDeg}")
        assertEquals(0f, state.turnVelocityDeg, 0.001f, "对准后角速度应清零（不超调）")
    }

    @Test
    fun turn_noAcceleration_rotatesAtMaxTurnSpeedDirectly() {
        // turnAcceleration <= 0：按 maxTurnSpeed 直接转（OrderableUnit.java:1333-1338）
        val params = tankParams().copy(turnAcceleration = 0f, maxTurnSpeed = 2f)
        val model = MovementModel(params, OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        model.step(state, MoveTarget.Point(0f, 100f))
        assertEquals(2f, state.turnVelocityDeg, 0.001f, "无转向加速度时角速度应 = maxTurnSpeed")
        assertEquals(2f, state.headingDeg, 0.001f)
    }

    // ------------------------------------------------------------------
    // 刹车 / 油门下降
    // ------------------------------------------------------------------

    @Test
    fun brake_throttleDecaysAtDecelerationRate() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        state.throttle = 1f // 先模拟满油门行驶

        model.step(state, MoveTarget.Stop)
        assertEquals(0.83f, state.throttle, 0.001f, "松油门后首 tick 应降 0.17（减速度）")

        var prev = state.throttle
        repeat(6) {
            model.step(state, MoveTarget.Stop)
            assertTrue(state.throttle <= prev + 0.0001f, "油门应单调下降，上一 tick=$prev 当前=${state.throttle}")
            prev = state.throttle
        }
        assertEquals(0f, state.throttle, 0.001f, "约 6 tick 后油门应归零")
        assertFalse(state.isMoving)
    }

    // ------------------------------------------------------------------
    // 滑行模式（速度向量）
    // ------------------------------------------------------------------

    @Test
    fun sliding_velocityVectorAcceleratesTowardTargetAndCapsAtMoveSpeed() {
        val params = tankParams().copy(moveSlidingMode = true)
        val model = MovementModel(params, OpenWorld())
        val state = MovementState(0f, 0f, 0f)

        repeat(40) { model.step(state, MoveTarget.Point(1000f, 0f)) }

        val speed = sqrt(state.velocityX * state.velocityX + state.velocityY * state.velocityY)
        assertTrue(speed <= 1.1f + 0.01f, "滑行速度不应超过 moveSpeed 1.1，实际=$speed")
        assertTrue(state.velocityX > 0.9f, "稳定后速度应接近 moveSpeed 沿 +X，实际 vx=${state.velocityX}")
        assertEquals(0f, state.velocityY, 0.01f, "沿 +X 行驶时 vy 应≈0")
        assertEquals(1f, state.throttle, 0.001f, "滑行模式油门直接取目标油门")
    }

    @Test
    fun sliding_brakeVelocityDecaysToZero() {
        val params = tankParams().copy(moveSlidingMode = true)
        val model = MovementModel(params, OpenWorld())
        val state = MovementState(0f, 0f, 0f)
    // 先加速到有速度
        repeat(15) { model.step(state, MoveTarget.Point(1000f, 0f)) }
        assertTrue(sqrt(state.velocityX * state.velocityX + state.velocityY * state.velocityY) > 0.5f)

        repeat(40) { model.step(state, MoveTarget.Stop) }
        assertEquals(0f, state.velocityX, 0.01f, "停止后滑行速度应衰减到 0")
        assertEquals(0f, state.velocityY, 0.01f)
    }

    // ------------------------------------------------------------------
    // 通行阻挡
    // ------------------------------------------------------------------

    @Test
    fun blocked_tile_unitCannotEnterBlockedArea() {
        val model = MovementModel(tankParams(), WallWorld(blockedX = 50f))
        val state = MovementState(0f, 0f, 0f)
        repeat(200) { model.step(state, MoveTarget.Point(200f, 0f)) }

        assertTrue(state.x < 50f, "单位不应进入阻挡区，实际 x=${state.x}")
        assertTrue(abs(state.y) < 0.001f, "沿 X 墙滑行时 y 不应偏移，实际 y=${state.y}")
    }

    @Test
    fun blocked_worldNull_movesFreely() {
        // 未接世界接口时不做阻挡检查（总控接入 EngineMap 后才生效）
        val model = MovementModel(tankParams(), null)
        val state = MovementState(0f, 0f, 0f)
        repeat(10) { model.step(state, MoveTarget.Point(1000f, 0f)) }
        assertTrue(state.x > 0.5f)
    }

    // ------------------------------------------------------------------
    // 软碰撞
    // ------------------------------------------------------------------

    @Test
    fun softCollision_overlappingUnitsArePushedApart() {
        // 查询半径 = radius + 7（OrderableUnit.java:495）；radius=7 时 2r=14 <= r+7，可完整分离
        val params = tankParams().copy(radius = 7f, mass = 3000f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f) // 间距 2 < 半径和 22，严重重叠

        // 原版 soft collision 每 tick 推开量按 0.95 → *0.7 → 3/6/10 档位衰减（OrderableUnit.java:1160-1172），
        // 严重重叠需要连续多 tick 才能完全分离（单 tick 只推 ~9px）。
        repeat(60) { MovementModel.resolveSoftCollision(a, b, params, params) }

        val dist = sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))
        assertTrue(dist >= 13.9f, "推开后距离应 ≥ 半径和 14（误差内），实际=$dist")
        // 等质量：双方各推一半
        assertTrue(a.x < 0f, "a 应被向左推，实际 x=${a.x}")
        assertTrue(b.x > 2f, "b 应被向右推，实际 x=${b.x}")
    }

    @Test
    fun softCollision_noOverlap_noPush() {
        val params = tankParams().copy(radius = 11f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(30f, 0f, 0f) // 间距 30 > 22
        MovementModel.resolveSoftCollision(a, b, params, params)
        assertEquals(0f, a.x, 0.0001f)
        assertEquals(30f, b.x, 0.0001f)
    }

    @Test
    fun softCollision_heavierUnitMovesLess() {
        val light = tankParams().copy(radius = 10f, mass = 1000f)
        val heavy = tankParams().copy(radius = 10f, mass = 5000f)
        val a = MovementState(0f, 0f, 0f)   // 轻单位
        val b = MovementState(3f, 0f, 0f)   // 重单位
        MovementModel.resolveSoftCollision(a, b, light, heavy)

        val lightMove = abs(a.x)
        val heavyMove = abs(b.x - 3f)
        assertTrue(lightMove > heavyMove, "轻单位被推动的距离应大于重单位，轻=$lightMove 重=$heavyMove")
    }

    // ------------------------------------------------------------------
    // 墙体滑动（对角阻挡边缘）
    // ------------------------------------------------------------------

    /** 角落阻挡世界：x>=50 且 y>=50 为阻挡区（对角墙）。 */
    private class CornerWorld : MovementWorld {
        override fun isPassableAt(x: Float, y: Float, movementType: String, radius: Float): Boolean = !(x >= 50f && y >= 50f)
        override fun blockLevelAt(x: Float, y: Float): Int = if (x >= 50f && y >= 50f) -1 else 0
    }

    @Test
    fun wallSlide_diagonalIntoCorner_doesNotEnterBlockedArea() {
        val model = MovementModel(tankParams(), CornerWorld())
        val state = MovementState(10f, 10f, 45f) // 朝右下对角
        repeat(200) { model.step(state, MoveTarget.Point(200f, 200f)) }
        assertTrue(state.x < 50f || state.y < 50f, "不应进入对角阻挡区，实际 x=${state.x} y=${state.y}")
        assertTrue(state.x > 10f || state.y > 10f, "应沿墙滑动前进，实际 x=${state.x} y=${state.y}")
    }

    // ------------------------------------------------------------------
    // 多单位软碰撞
    // ------------------------------------------------------------------

    @Test
    fun softCollision_multiUnitsArePushedApart() {
        // 查询半径 = radius + 7（OrderableUnit.java:495）；radius=7 时 2r=14 <= r+7，可完整分离
        val params = tankParams().copy(radius = 7f, mass = 3000f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f)
        val c = MovementState(0f, 3f, 0f)
        val units = listOf(
            SoftCollisionUnit(a, params),
            SoftCollisionUnit(b, params),
            SoftCollisionUnit(c, params),
        )
        repeat(60) { MovementModel.resolveSoftCollisions(units) }

        fun dist(p: MovementState, q: MovementState) = sqrt((p.x - q.x) * (p.x - q.x) + (p.y - q.y) * (p.y - q.y))
        assertTrue(dist(a, b) >= 13.9f, "a-b 应分离，实际=${dist(a, b)}")
        assertTrue(dist(a, c) >= 13.9f, "a-c 应分离，实际=${dist(a, c)}")
        assertTrue(dist(b, c) >= 13.9f, "b-c 应分离，实际=${dist(b, c)}")
    }

    @Test
    fun softCollision_differentCollisionGroupDoesNotPush() {
        val land = tankParams().copy(radius = 11f, mass = 3000f, collisionGroup = 1)
        val air = tankParams().copy(radius = 11f, mass = 3000f, collisionGroup = 3)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f)
        val units = listOf(
            SoftCollisionUnit(a, land),
            SoftCollisionUnit(b, air),
        )
        repeat(20) { MovementModel.resolveSoftCollisions(units) }
        assertEquals(0f, a.x, 0.001f, "不同分组不应推开，a 位置不变")
        assertEquals(2f, b.x, 0.001f, "不同分组不应推开，b 位置不变")
    }

    // ------------------------------------------------------------------
    // attackMovement 行为
    // ------------------------------------------------------------------

    @Test
    fun attackMovement_normal_stopsAtEngagementRange() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        // 目标在 30px，交战距离 50：normal 进入范围即停车。
        repeat(30) { model.stepAttackMovement(state, 30f, 0f, engagementRange = 50f) }
        assertTrue(state.x < 6f, "normal 到交战距离内应基本停车，实际 x=${state.x}")
        assertEquals(0f, state.throttle, 0.001f)
    }

    @Test
    fun attackMovement_moveaway_backsOffWhenInsideRange() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        // 目标在 +X 30px，交战距离 50：moveaway 应朝反方向（-X）后撤。
        repeat(120) { model.stepAttackMovement(state, 30f, 0f, engagementRange = 50f, behavior = "moveaway") }
        assertTrue(state.x < -1f, "moveaway 应后撤远离目标，实际 x=${state.x}")
    }

    @Test
    fun attackMovement_strafing_orbitsTangentiallyAtRange() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        // 目标在 +X 50px（交战距离 50，处于环绕带）：顺时针环绕，切向朝 +Y。
        repeat(120) { model.stepAttackMovement(state, 50f, 0f, engagementRange = 50f, behavior = "strafing") }
        assertTrue(state.y > 1f, "strafing 应切向环绕，实际 y=${state.y}")
    }

    // ------------------------------------------------------------------
    // 卡住恢复计时（OrderableUnit.applyPositionChange 1031-1039）
    // ------------------------------------------------------------------

    @Test
    fun blocked_recoveryTimeAccumulatesAgainstWall() {
        val model = MovementModel(tankParams(), WallWorld(blockedX = 50f))
        val state = MovementState(0f, 0f, 0f)
        repeat(60) { model.step(state, MoveTarget.Point(200f, 0f)) }
        assertTrue(state.blockedRecoveryTime > 0f, "贴墙期间 blockedRecoveryTime 应累计，实际=${state.blockedRecoveryTime}")
        assertEquals(0, state.blockedRecoveryMisses, "贴墙期间 misses 应清零")
    }

    @Test
    fun blocked_recoveryTimerClearsAfterThreeFreeTicks() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        state.blockedRecoveryTime = 5f
        state.blockedRecoveryMisses = 0
        // 三个未被阻挡的 tick 后计时清零（1034-1038：misses>=3 重置）。
        repeat(3) { model.step(state, MoveTarget.Point(1000f, 0f)) }
        assertEquals(0f, state.blockedRecoveryTime, 0.001f)
    }

    // ------------------------------------------------------------------
    // 软碰撞：门控 / 非可移动 / 运输载重倍率
    // ------------------------------------------------------------------

    @Test
    fun softCollision_onCollisionUnitDoesNotPush() {
        // 查询半径 = radius + 7（OrderableUnit.java:495）；radius=7 时 2r=14 <= r+7，可完整分离
        val params = tankParams().copy(radius = 7f, mass = 3000f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f)
        val units = listOf(
            SoftCollisionUnit(a, params, onCollision = true),
            SoftCollisionUnit(b, params),
        )
        repeat(20) { MovementModel.resolveSoftCollisions(units) }
        assertEquals(0f, a.x, 0.001f, "onCollision 门控命中时不应推开，a 不变")
        assertEquals(2f, b.x, 0.001f, "onCollision 门控命中时不应推开，b 不变")
    }

    @Test
    fun softCollision_nonMovableUnitStaysFixed() {
        val light = tankParams().copy(radius = 10f, mass = 1000f)
        val heavy = tankParams().copy(radius = 10f, mass = 5000f)
        val a = MovementState(0f, 0f, 0f)   // 可移动
        val b = MovementState(3f, 0f, 0f)    // 非可移动（建筑/树类）
        val units = listOf(
            SoftCollisionUnit(a, light, isMovable = true),
            SoftCollisionUnit(b, heavy, isMovable = false),
        )
        repeat(20) { MovementModel.resolveSoftCollisions(units) }
        assertEquals(3f, b.x, 0.001f, "非可移动单位应保持固定，b=${b.x}")
        assertTrue(a.x < 0f, "可移动一方应被推开，a=${a.x}")
    }

    @Test
    fun softCollision_transportedCarrierHeavyMovesLess() {
        // a 是被搭载单位（transported），b 是承载运输者；同队时 b 质量 ×1.7（1188-1191）。
        val cargo = tankParams().copy(radius = 10f, mass = 1000f)
        val carrier = tankParams().copy(radius = 10f, mass = 3000f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(3f, 0f, 0f)
        val units = listOf(
            SoftCollisionUnit(a, cargo, sameTeam = true, isTransported = true),
            SoftCollisionUnit(b, carrier, sameTeam = true, isTransported = false),
        )
        repeat(20) { MovementModel.resolveSoftCollisions(units) }
        val carrierMove = abs(b.x - 3f)
        val cargoMove = abs(a.x)
        assertTrue(carrierMove < cargoMove, "承载方质量被放大，应移动更少，carrier=$carrierMove cargo=$cargoMove")
    }

    // ------------------------------------------------------------------
    // 角度约定钉死
    // ------------------------------------------------------------------

    @Test
    fun angle_convention_atan2Degrees() {
        // 0° = +X；90° = +Y（y 向下）；180° = -X；-90° = -Y
        assertEquals(0f, headingTo(0f, 0f, 100f, 0f), 0.001f)
        assertEquals(90f, headingTo(0f, 0f, 0f, 100f), 0.001f)
        assertEquals(-90f, headingTo(0f, 0f, 0f, -100f), 0.001f)
        assertTrue(abs(abs(headingTo(0f, 0f, -100f, 0f)) - 180f) < 0.001f)

        // 位移轴向：朝向 0° → (cos0, sin0) = (1, 0)；朝向 90° → (cos90, sin90) = (0, 1)
        val model = MovementModel(tankParams(), OpenWorld())
        val straight = MovementState(0f, 0f, 0f)
        model.step(straight, MoveTarget.Point(1000f, 0f))
        assertTrue(straight.x > 0f && abs(straight.y) < 0.0001f)
    }

    // ------------------------------------------------------------------
    // 到达判定
    // ------------------------------------------------------------------

    @Test
    fun arrived_withinDefault4pxRadius() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        assertTrue(model.isArrived(state, 3f, 0f))
        assertFalse(model.isArrived(state, 6f, 0f))
        assertTrue(model.isArrived(state, 0f, 5f, arrivalRadius = 5f))
    }

    @Test
    fun reset_restoresStateToZero() {
        val state = MovementState(10f, 20f, 45f, throttle = 1f, turnVelocityDeg = 2f, velocityX = 1f, velocityY = 1f, isMoving = true)
        state.reset(30f, 40f, 90f)
        assertEquals(30f, state.x, 0.0001f)
        assertEquals(40f, state.y, 0.0001f)
        assertEquals(90f, state.headingDeg, 0.0001f)
        assertEquals(0f, state.throttle, 0.0001f)
        assertEquals(0f, state.turnVelocityDeg, 0.0001f)
        assertEquals(0f, state.velocityX, 0.0001f)
        assertFalse(state.isMoving)
    }

    // ------------------------------------------------------------------
    // nearbyUnits 10 槽选取 / onCollision 回调
    // ------------------------------------------------------------------

    @Test
    fun nearby_centerPairsWithAtMostTenNearest() {
        val params = tankParams()
        val center = MovementState(0f, 0f, 0f)
        val units = mutableListOf(SoftCollisionUnit(center, params))
        for (i in 1..11) {
            units.add(SoftCollisionUnit(MovementState(i.toFloat(), 0f, 0f), params))
        }
        val pairs = MovementModel.selectNearbyPairs(units)
        val centerPairs = pairs.filter { it.first.state.x == 0f || it.second.state.x == 0f }
        assertEquals(10, centerPairs.size, "中心单位只与最近 10 个单位配对（nearbyUnits 槽位 10）")
    }

    @Test
    fun callback_blocksPairFromPush() {
        val light = tankParams().copy(radius = 10f, mass = 1000f)
        val heavy = tankParams().copy(radius = 10f, mass = 3000f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(3f, 0f, 0f)
        val units = listOf(SoftCollisionUnit(a, light), SoftCollisionUnit(b, heavy))
        val blocked = object : SoftCollisionCallback {
            override fun onCollision(a: SoftCollisionUnit, b: SoftCollisionUnit): Boolean = true
        }
        repeat(20) { MovementModel.resolveSoftCollisions(units, callback = blocked) }
        assertEquals(0f, a.x, 0.001f)
        assertEquals(3f, b.x, 0.001f)
    }

    // ------------------------------------------------------------------
    // bomber 撤退航线（navigateToPosition 2594-2611）
    // ------------------------------------------------------------------

    @Test
    fun bomber_retreatsWhenRechargingAndLowEnergy() {
        val model = MovementModel(tankParams(), OpenWorld())
        // 近距且副武器装填中、能量不足 → 进入装填并沿导航角反向脱离。
        model.secondaryBarRechargingProvider = { true }
        model.energyRatioProvider = { 0.2f }
        val state = MovementState(0f, 0f, 0f)
        // 目标在 +X（导航角 0°）；装填撤退应朝 -X。
        repeat(60) { model.stepAttackMovement(state, targetX = 5f, targetY = 0f, engagementRange = 100f, behavior = "bomber") }
        assertTrue(state.isSecondaryRecharging)
        assertTrue(state.x < 0f, "能量不足时 bomber 应反向脱离航线，x=$state.x")
    }

    // ------------------------------------------------------------------
    // pathRetryTimer 阈值钩子（3019-3038）
    // ------------------------------------------------------------------

    @Test
    fun pathRetry_firesHookAfterThreshold() {
        val hook = object : PathRetryHook {
            var advanceCalls = 0
            var clearCalls = 0
            override fun onAdvanceWaypoint() { advanceCalls++ }
            override fun onClearPath() { clearCalls++ }
        }
        val model = MovementModel(tankParams(), OpenWorld())
        model.pathRetryHook = hook
        val state = MovementState(0f, 0f, 0f)
        // 远目标持续给油门，累计 pathRetryTimer 越过 200/40 阈值 → 触发推进路径点。
        repeat(250) { model.step(state, MoveTarget.Point(10000f, 0f)) }
        assertTrue(hook.advanceCalls > 0, "pathRetryTimer>200/40 应触发 advanceWaypoint")
        assertTrue(state.pathRetryTimer > 0f)
    }

    // ------------------------------------------------------------------
    // 软碰撞分组 -1（运输搭载/死亡单位，OrderableUnit.java:1085）
    // ------------------------------------------------------------------

    @Test
    fun softCollision_groupMinusOneDoesNotPush() {
        val params = tankParams().copy(radius = 11f, mass = 3000f, collisionGroup = -1)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f)
        val units = listOf(SoftCollisionUnit(a, params), SoftCollisionUnit(b, params))
        repeat(20) { MovementModel.resolveSoftCollisions(units) }
        assertEquals(0f, a.x, 0.001f, "分组 -1 不参与软碰撞，a 不变")
        assertEquals(2f, b.x, 0.001f, "分组 -1 不参与软碰撞，b 不变")
    }

    // ------------------------------------------------------------------
    // 邻近空间查询半径（OrderableUnit.updateAllUnitCollisions 495/502）
    // ------------------------------------------------------------------

    @Test
    fun nearby_distantUnitBeyondQueryRadiusNotPaired() {
        val params = tankParams().copy(radius = 11f)
        val center = MovementState(0f, 0f, 0f)
        val far = MovementState(100f, 0f, 0f) // 距 100，远超 radius+7=18 的查询圆
        val units = listOf(SoftCollisionUnit(center, params), SoftCollisionUnit(far, params))
        val pairs = MovementModel.selectNearbyPairs(units)
        assertTrue(pairs.isEmpty(), "超出 radius+7 查询圆的单位不应配对，实际=${pairs.size}")
    }

    // ------------------------------------------------------------------
    // 到达半径接线（applyMovementToward 3012：4*4）
    // ------------------------------------------------------------------

    @Test
    fun arrival_customRadius_unitStopsWithinRadius() {
        val model = MovementModel(tankParams(), OpenWorld())
        val state = MovementState(0f, 0f, 0f)
        // 目标 30px，到达半径 20px：进入半径后不给油门。
        repeat(120) { model.step(state, MoveTarget.Point(30f, 0f, arriveRadius = 20f)) }
        assertTrue(state.x < 22f, "到达半径 20 内应停在半径附近，实际 x=${state.x}")
        assertEquals(0f, state.throttle, 0.001f, "进入到达半径后油门应归零，throttle=${state.throttle}")
    }

    // ------------------------------------------------------------------
    // 流场门控（pathPositionProvider != null，OrderableUnit 3025/3031）
    // ------------------------------------------------------------------

    @Test
    fun pathRetry_flowFieldActive_suppressesClearPath() {
        val hook = object : PathRetryHook {
            var advanceCalls = 0
            var clearCalls = 0
            override fun onAdvanceWaypoint() { advanceCalls++ }
            override fun onClearPath() { clearCalls++ }
        }
        val model = MovementModel(tankParams(), OpenWorld())
        model.pathRetryHook = hook
        model.flowFieldActiveProvider = { true }
        val state = MovementState(0f, 0f, 0f)
        // 跑过 600 阈值；流场激活时 3025 的 clearPathData 决策被跳过。
        repeat(650) { model.step(state, MoveTarget.Point(10000f, 0f)) }
        assertEquals(0, hook.clearCalls, "流场激活时 >600 清路径决策被跳过（3025），clearCalls=${hook.clearCalls}")
    }

    // ------------------------------------------------------------------
    // z3 建筑忽略阻挡分支（OrderableUnit.applyPositionChange 1020-1029）
    // ------------------------------------------------------------------

    /** 出生格被建筑占地覆盖、目标格忽略建筑后可通行的世界。 */
    private class BuildingStartWorld : MovementWorld {
        override fun isPassableAt(x: Float, y: Float, movementType: String, radius: Float): Boolean = x > 0f
        override fun blockLevelAt(x: Float, y: Float): Int = if (x <= 0f) -1 else 0
        override fun isBlockedIgnoringBuildings(x: Float, y: Float, movementType: String): Boolean = false
    }

    @Test
    fun blocked_z3_ignoreBuildingsDoesNotCountAsStuck() {
        val model = MovementModel(tankParams(), BuildingStartWorld())
        val state = MovementState(0f, 0f, 0f)
        repeat(40) { model.step(state, MoveTarget.Point(100f, 0f)) }
        assertTrue(state.x > 0f, "应能离开被建筑覆盖的出生格，实际 x=${state.x}")
        assertEquals(0f, state.blockedRecoveryTime, 0.001f, "z3 分支不计入卡住恢复计时，实际=${state.blockedRecoveryTime}")
    }

    // ------------------------------------------------------------------
    // 流场路径（DynamicUnitPath / FlowField，PathSolver.buildFlowFieldPath 691-1022）
    // ------------------------------------------------------------------

    /** 10x6 格、每格 20px 的开放世界（流场测试用）。 */
    private class GridWorld(private val blocked: Set<Int> = emptySet()) : MovementWorld {
        override fun isPassableAt(x: Float, y: Float, movementType: String, radius: Float): Boolean {
            val col = (x / 20f).toInt()
            val row = (y / 20f).toInt()
            return !blocked.contains(row * 10 + col)
        }
        override fun blockLevelAt(x: Float, y: Float): Int =
            if (isPassableAt(x, y, "LAND", 0f)) 0 else -1
        override fun buildingFootprintBlockedAt(col: Int, row: Int, movementType: String): Boolean =
            blocked.contains(row * 10 + col)
    }

    @Test
    fun flowField_openField_nextWaypointMovesCloserToTarget() {
        val world = GridWorld()
        val field = FlowFieldPathBuilder.build(world, endCol = 5, endRow = 2, movementType = "LAND", widthTiles = 10, heightTiles = 6)
        assertNotNull(field)
        val startX = 10f
        val startY = 10f // col0 row0 中心
        val wp = field!!.nextWaypoint(startX, startY, 20f, 20f)
        assertNotNull(wp)
        val targetX = 5 * 20f + 10f
        val targetY = 2 * 20f + 10f
        val startD = (startX - targetX) * (startX - targetX) + (startY - targetY) * (startY - targetY)
        val wpD = (wp.x - targetX) * (wp.x - targetX) + (wp.y - targetY) * (wp.y - targetY)
        assertTrue(wpD < startD, "流场路径点应比起点更靠近目标，startD=$startD wpD=$wpD")
        // 目标格自身方向场为 0（FlowField.hasNoDirection 40-42）。
        assertFalse(field.hasDirectionAt(5, 2))
    }

    @Test
    fun flowField_avoidsWall_unreachableSideHasNoDirection() {
        // 整列 col4 阻挡，仅 row2 留缺口；目标在 col8 row2。
        val blocked = HashSet<Int>()
        for (row in 0..5) {
            if (row != 2) blocked.add(row * 10 + 4)
        }
        val world = GridWorld(blocked)
        val field = FlowFieldPathBuilder.build(world, endCol = 8, endRow = 2, movementType = "LAND", widthTiles = 10, heightTiles = 6)
        assertNotNull(field)
        // 阻挡格本身无方向；不可达格距离场保持最大值。
        assertEquals(0, field!!.directionAt(4, 0))
        assertTrue(field.distanceAt(4, 0) == Int.MAX_VALUE)
        // 起点 col0 row0 沿方向场应能取到朝目标的路径点。
        val wp = field.nextWaypoint(10f, 10f, 20f, 20f)
        assertNotNull(wp)
    }

    @Test
    fun flowField_cacheReusesSameTargetAndRebuildsOnChange() {
        val world = GridWorld()
        val cache = FlowFieldCache(world)
        val t1 = FlowFieldTarget(5, 2, "LAND")
        val f1 = cache.getOrBuild(t1, widthTiles = 10, heightTiles = 6)
        assertNotNull(f1)
        // 同目标同类型复用缓存。
        assertSame(f1, cache.getOrBuild(t1, 10, 6))

        val t2 = FlowFieldTarget(8, 2, "LAND")
        val f2 = cache.getOrBuild(t2, 10, 6)
        assertNotNull(f2)
        assertNotSame(f1, f2, "目标点变化后应重建流场")

        // 失效后重建。
        cache.invalidate(t1)
        assertNotSame(f1, cache.getOrBuild(t1, 10, 6))
    }

    @Test
    fun flowField_modelActiveWhenPathAttachedAndTargetReported() {
        val model = MovementModel(tankParams(), GridWorld())
        assertFalse(model.isFlowFieldActive())
        val field = FlowFieldPathBuilder.build(GridWorld(), 5, 2, "LAND", 10, 6)
        model.flowFieldPath = field
        assertTrue(model.isFlowFieldActive())
        assertEquals(FlowFieldTarget(5, 2, "LAND"), model.currentFlowFieldTarget())
        val wp = model.flowFieldWaypoint(10f, 10f)
        assertNotNull(wp)
    }

    // ------------------------------------------------------------------
    // 建筑多格 footprint（PathCostMap.buildBuildingCost 406-444）
    // ------------------------------------------------------------------

    @Test
    fun footprint_buildingRectBlocksAllOccupiedCells() {
        // 建筑占地 2 格：col3..4, row2（对齐 Rect a..c/b..d 整段写入 e 数组，435-439）。
        val blocked = setOf(2 * 10 + 3, 2 * 10 + 4)
        val world = GridWorld(blocked)
        val model = MovementModel(tankParams(), world)
        assertTrue(model.buildingFootprintBlocked(3, 2), "占地左格应被标记为建筑阻挡")
        assertTrue(model.buildingFootprintBlocked(4, 2), "占地右格应被标记为建筑阻挡")
        assertFalse(model.buildingFootprintBlocked(3, 3), "非占地格不应被标记")

        assertTrue(model.isBlockedAt(3 * 20f + 10f, 2 * 20f + 10f), "建筑占地格完整阻挡")
        assertTrue(model.isBlockedAt(4 * 20f + 10f, 2 * 20f + 10f), "占地第二格完整阻挡")
        // 忽略建筑分支：假世界地形恒可通行，默认 isBlockedIgnoringBuildings=false → 不视为阻挡。
        assertFalse(model.isBlockedAt(3 * 20f + 10f, 2 * 20f + 10f, ignoreBuildings = true))
    }

    // ------------------------------------------------------------------
    // 软碰撞：查询半径动态 / 同组联动（OrderableUnit.java:495/502/1230-1239）
    // ------------------------------------------------------------------

    @Test
    fun softCollision_stationaryUnitsNotPairedWithinStationaryPadOnly() {
        val params = tankParams().copy(radius = 10f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(16f, 0f, 0f) // 间距 16；静止 pad=5 → 查询圆 15
        val units = listOf(
            SoftCollisionUnit(a, params, isMovingUnit = false),
            SoftCollisionUnit(b, params, isMovingUnit = false),
        )
        val pairs = MovementModel.selectNearbyPairs(units)
        assertTrue(pairs.isEmpty(), "两侧同为静止单位时 16 > radius+5=15，不应配对，实际=${pairs.size}")
    }

    @Test
    fun softCollision_movingUnitsPairedAtSameDistance() {
        val params = tankParams().copy(radius = 10f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(16f, 0f, 0f) // 间距 16；移动 pad=7 → 查询圆 17
        val units = listOf(
            SoftCollisionUnit(a, params, isMovingUnit = true),
            SoftCollisionUnit(b, params, isMovingUnit = true),
        )
        val pairs = MovementModel.selectNearbyPairs(units)
        assertEquals(1, pairs.size, "移动单位 16 <= radius+7=17，应配对")
    }

    @Test
    fun softCollision_waypointSyncHook_firesForSharedGroup() {
        val params = tankParams().copy(radius = 10f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f)
        val calls = mutableListOf<Int>()
        val hook = object : WaypointSyncHook {
            override fun onAdvanceWaypoint(unit: SoftCollisionUnit) {
                calls += unit.waypointSyncGroupId
            }
        }
        val units = listOf(
            SoftCollisionUnit(a, params, waypointSyncGroupId = 7),
            SoftCollisionUnit(b, params, waypointSyncGroupId = 7),
        )
        MovementModel.resolveSoftCollisions(units, waypointSyncHook = hook)
        assertEquals(2, calls.size, "同组配对双方都应触发联动推进回调")
    }

    @Test
    fun softCollision_waypointSyncHook_skippedForDifferentGroup() {
        val params = tankParams().copy(radius = 10f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f)
        val calls = mutableListOf<Int>()
        val hook = object : WaypointSyncHook {
            override fun onAdvanceWaypoint(unit: SoftCollisionUnit) {
                calls += unit.waypointSyncGroupId
            }
        }
        val units = listOf(
            SoftCollisionUnit(a, params, waypointSyncGroupId = 7),
            SoftCollisionUnit(b, params, waypointSyncGroupId = 9),
        )
        MovementModel.resolveSoftCollisions(units, waypointSyncHook = hook)
        assertTrue(calls.isEmpty(), "不同同步组不应触发联动推进回调")
    }
}
