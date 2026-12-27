package com.rwmodstudio.feature.engine

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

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
        val params = tankParams().copy(radius = 11f, mass = 3000f)
        val a = MovementState(0f, 0f, 0f)
        val b = MovementState(2f, 0f, 0f) // 间距 2 < 半径和 22，严重重叠

        // 原版 soft collision 每 tick 推开量按 0.95 → *0.7 → 3/6/10 档位衰减（OrderableUnit.java:1160-1172），
        // 严重重叠需要连续多 tick 才能完全分离（单 tick 只推 ~9px）。
        repeat(60) { MovementModel.resolveSoftCollision(a, b, params, params) }

        val dist = sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))
        assertTrue(dist >= 21.9f, "推开后距离应 ≥ 半径和 22（误差内），实际=$dist")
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
}
