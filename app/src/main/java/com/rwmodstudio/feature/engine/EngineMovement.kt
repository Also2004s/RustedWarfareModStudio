package com.rwmodstudio.feature.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 线路 B：原版运动模型（对齐 RWX `OrderableUnit.java`）。
 *
 * 角度约定（与原版 `Utility.getAngleBetweenPoints` 一致）：
 * 世界坐标像素、y 向下；0° = 朝右(+X)，y 向下时角度顺时针为正；
 * 角度 = atan2(dy, dx) 的度数；位移向量 = (cos(a), sin(a)) * 速度。
 * 依据：`Utility.fastCos/fastSin`（Utility.java:1189-1196），
 * `OrderableUnit.update` 916-917 行：fastCos(rotationSpeed) 加到 x、fastSin 加到 y。
 *
 * 速度单位 px/tick；1 tick = 1/60 秒；`dt` 为 tick 倍数（默认 1）。
 *
 * 简化点（无法完整搬运的部分已在对应函数注释中标明）：
 * - 编队/运输挂载/路径重试（pathRetryTimer、advancePathPosition、transportRecoveryTime 等）不模拟；
 * - 软碰撞中的阵营/运输挂载重质量倍率、onCollision 回调、邻近单位链表排序不模拟；
 * - 墙体碰撞只做“目标格不可通行 → 沿轴滑一步 → 都不行则原地不动”，不调用原版 PathfindingUtils 边缘求解。
 */

/**
 * 运动参数（键默认值对齐 `CustomUnitConfigParser.java` 的 movement/core 段解析）。
 *
 * 依据行号：
 * - moveSpeed：1958（默认 1.0，乘 globalScale）
 * - moveAccelerationSpeed：1959（默认 1.0）
 * - moveDecelerationSpeed：1960（默认 1.0）
 * - moveYAxisScaling：1975（默认 1.0，必须 > 0）
 * - reverseSpeedPercentage：1980（默认 0.6）
 * - maxTurnSpeed：2007（默认 1.0）
 * - turnAcceleration：2008（默认 1.0；<=0 表示无转向加速度，直接按 maxTurnSpeed 转）
 * - moveSlidingMode：2009（默认 false）
 * - moveIgnoringBody：2010（默认 false）
 * - softCollisionOnAll：1720（默认 0）
 * - radius：1695（core/radius，严格必填）；displayRadius：1696（默认 = radius）
 * - mass：1488（core/mass，严格必填；`BaseUnit.getPushMass` 默认 3000，见 BaseUnit.java:934）
 * - movementType：1883（UnitMovementType：NONE/LAND/BUILDING/AIR/WATER/HOVER/OVER_CLIFF/OVER_CLIFF_WATER）
 */
data class MovementParams(
    val moveSpeed: Float = 1f,
    val maxTurnSpeed: Float = 1f,
    val moveAccelerationSpeed: Float = 1f,
    val moveDecelerationSpeed: Float = 1f,
    val turnAcceleration: Float = 1f,
    val movementType: String = "LAND",
    val moveSlidingMode: Boolean = false,
    val moveIgnoringBody: Boolean = false,
    val moveYAxisScaling: Float = 1f,
    val reverseSpeedPercentage: Float = 0.6f,
    val isFixedFiring: Boolean = false,
    val radius: Float = 10f,
    val displayRadius: Float = 10f,
    val mass: Float = 3000f,
    val softCollisionOnAll: Int = 0,
    /** 对应 ignoreMoveOrders（CustomUnitConfigParser:1961-1974）；建筑单位为 true。 */
    val ignoreMoveOrders: Boolean = false,
)

/**
 * 通行世界接口：总控用 EngineMap 适配；测试用简单假实现。
 * 对应原版 `pathfindingEngine.isTileBlockedForMovement` / `isTileBlockedIgnoringBuildings`。
 */
interface MovementWorld {
    /** 目标点（含 radius 外延）对该运动类型是否可通行。 */
    fun isPassableAt(x: Float, y: Float, movementType: String, radius: Float): Boolean

    /** 阻挡等级（0 = 可通行；参照 MapTile movementBlockLevel）。 */
    fun blockLevelAt(x: Float, y: Float): Int
}

/**
 * 运动状态。字段对应原版 OrderableUnit/BaseUnit：
 * - x/y = posX/posY（像素）
 * - headingDeg = rotationSpeed（朝向角，度）
 * - throttle = rotation（油门，-1..1；原版字段名 `rotation`）
 * - turnVelocityDeg = direction（转向角速度，度/tick）
 * - velocityX/velocityY = 滑行模式速度向量（px/tick）
 * - isMoving / isRotating 对应原版同名字段
 */
data class MovementState(
    var x: Float,
    var y: Float,
    var headingDeg: Float,
    var throttle: Float = 0f,
    var turnVelocityDeg: Float = 0f,
    var velocityX: Float = 0f,
    var velocityY: Float = 0f,
    var isMoving: Boolean = false,
    var isRotating: Boolean = false,
) {
    fun reset(x: Float, y: Float, headingDeg: Float) {
        this.x = x
        this.y = y
        this.headingDeg = normalizeAngle(headingDeg)
        throttle = 0f
        turnVelocityDeg = 0f
        velocityX = 0f
        velocityY = 0f
        isMoving = false
        isRotating = false
    }
}

/** 运动目标：路径点 / 停止。 */
sealed class MoveTarget {
    /**
     * @param singleWaypoint 是否为路径最后一个点（原版 activePathCount==1，影响近终点减速分支，OrderableUnit.java:2964/2992）
     * @param arriveRadius 到达判定半径（原版默认 4px 阈值，见 2965/3012 行）
     */
    data class Point(
        val x: Float,
        val y: Float,
        val singleWaypoint: Boolean = true,
        val arriveRadius: Float = 4f,
    ) : MoveTarget()

    object Stop : MoveTarget()
}

/** 角度归一化到 (-180, 180]，对齐 `Utility.rotateTowardsAngle`（Utility.java:358-367）。 */
fun normalizeAngle(deg: Float): Float {
    var a = deg % 360f
    if (a > 180f) a -= 360f
    if (a < -180f) a += 360f
    return a
}

/** 当前朝向到目标朝向的最短有符号角（度），对齐 `Utility.rotateTowardsAngle(current, target, 360)`。 */
fun angleTo(currentDeg: Float, targetDeg: Float): Float =
    normalizeAngle(targetDeg - currentDeg)

/** 点到点朝向角（度），对齐 `Utility.getAngleBetweenPoints`（Utility.java:370-372）：atan2(dy, dx)。 */
fun headingTo(fromX: Float, fromY: Float, toX: Float, toY: Float): Float =
    Math.toDegrees(atan2((toY - fromY).toDouble(), (toX - fromX).toDouble())).toFloat()

/** 向目标靠拢（最大步长），对齐 `Utility.distanceSq(a, b, step)`（Utility.java:233-241）。 */
private fun moveToward(current: Float, target: Float, maxStep: Float): Float =
    when {
        current > target + maxStep -> current - maxStep
        current < target - maxStep -> current + maxStep
        else -> target
    }

/** 距离平方，对齐 `Utility.distanceSq(x1,y1,x2,y2)`（Utility.java:300-302）。 */
private fun distSq(x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val dx = x1 - x2
    val dy = y1 - y2
    return dx * dx + dy * dy
}

/** 角度制余弦（原版 fastCos 查表以度为索引，Utility.java:1194）。 */
private fun cosDeg(deg: Float): Float = cos(Math.toRadians(deg.toDouble())).toFloat()

/** 角度制正弦（原版 fastSin 查表以度为索引，Utility.java:1189）。 */
private fun sinDeg(deg: Float): Float = sin(Math.toRadians(deg.toDouble())).toFloat()

/**
 * 原版运动模型。运动主流程对齐 `OrderableUnit.update`（860-976）、
 * `rotateToward`（1305-1355）、`applyMovementToward`（2904-3068）、
 * 非滑行位移（914-927）、滑行位移（928-953）、墙体阻挡（978-1049）。
 */
class MovementModel(val params: MovementParams, val world: MovementWorld? = null) {

    /**
     * 推进一个 tick。
     *
     * @param state 单位状态（原地修改）
     * @param target 运动目标；null 或 Stop 表示无运动指令
     * @param dt tick 倍数（默认 1，即 1/60 秒）
     */
    fun step(state: MovementState, target: MoveTarget? = null, dt: Float = 1f) {
        if (target == null || target is MoveTarget.Stop) {
            // 无目标：油门归零，保留朝向（原版停止指令分支，throttle 按减速靠拢）
            applyThrottle(state, desired = 0f, dt = dt)
            state.isMoving = false
            state.isRotating = false
            integrateVelocity(state, dt)
            return
        }

        val goal = target as MoveTarget.Point
        val distSq = distSq(state.x, state.y, goal.x, goal.y)
        val targetHeading = headingTo(state.x, state.y, goal.x, goal.y)

        // 1. 转向：对齐 rotateToward（1305-1355），返回剩余有符号角 fRotateToward
        val remaining = rotateToward(state, targetHeading, dt)

        // 2. 计算期望油门 fBc（applyMovementToward 2934-3007）
        val desiredThrottle = computeThrottleTarget(state, distSq, remaining, goal.singleWaypoint)

        // 3. 倒车：对齐 3051-3053；原版 isRotating（倒车全速标志）由 rotateToward 内部置位，
        //    这里简化为“目标朝向与当前朝向差 > 90°”即按倒车比例后退。
        val reversing = abs(remaining) > 90f && params.reverseSpeedPercentage > 0f && !params.ignoreMoveOrders
        val throttleTarget = if (reversing) {
            state.isRotating = true
            -desiredThrottle * params.reverseSpeedPercentage
        } else {
            state.isRotating = false
            desiredThrottle
        }

        applyThrottle(state, throttleTarget, dt)
        state.isMoving = true
        integrateVelocity(state, dt)
    }

    /** 主动停止：油门与滑行速度清零，保留朝向。 */
    fun stop(state: MovementState) {
        state.throttle = 0f
        state.velocityX = 0f
        state.velocityY = 0f
        state.isMoving = false
        state.isRotating = false
    }

    /** 是否到达目标点（默认 4px 阈值，对齐 2965/3012 行的 4.0*4.0 判定）。 */
    fun isArrived(state: MovementState, targetX: Float, targetY: Float, arrivalRadius: Float = 4f): Boolean =
        sqrt(distSq(state.x, state.y, targetX, targetY)) <= arrivalRadius

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    /**
     * 转向：对齐 `OrderableUnit.rotateToward`（1305-1355）。
     * - turnAcceleration <= 0：按 maxTurnSpeed 直接转（1333-1338）；
     * - 否则：角速度 direction 向 ±maxTurnSpeed 加速，接近目标时按 |angle| < |direction|/accel 减速（1341-1345）；
     *   单步转角超过剩余角时角速度清零、转角取剩余角（1346-1350）。
     *
     * @return 转向前剩余的有符号角（度），供油门角度阈值 f4 判定使用
     */
    private fun rotateToward(state: MovementState, targetHeading: Float, dt: Float): Float {
        val remaining = angleTo(state.headingDeg, targetHeading)
        if (abs(remaining) < 0.01f) {
            state.turnVelocityDeg = 0f
            return 0f
        }

        val accel = params.turnAcceleration
        if (accel <= 0f) {
            // 1333-1338：无转向加速度，直接按最大转角
            val maxStep = (if (remaining > 0f) 1f else -1f) * params.maxTurnSpeed * dt
            val step = if (abs(maxStep) > abs(remaining)) remaining else maxStep
            state.headingDeg = normalizeAngle(state.headingDeg + step)
            state.turnVelocityDeg = if (dt != 0f) step / dt else 0f
            return remaining
        }

        val dir = if (remaining > 0f) 1f else -1f
        if (abs(remaining) < abs(state.turnVelocityDeg) / accel) {
            // 1341-1342：接近目标，向加速度方向减速
            state.turnVelocityDeg = moveToward(state.turnVelocityDeg, dir * accel, accel * dt)
        } else {
            // 1344：向最大转向角速度加速
            state.turnVelocityDeg = moveToward(state.turnVelocityDeg, dir * params.maxTurnSpeed, accel * dt)
        }
        var step = state.turnVelocityDeg * dt
        if (abs(step) > abs(remaining)) {
            // 1347-1350：不超调
            state.turnVelocityDeg = 0f
            step = remaining
        }
        state.headingDeg = normalizeAngle(state.headingDeg + step)
        return remaining
    }

    /**
     * 期望油门 fBc：对齐 `applyMovementToward` 2934-3007。
     * 角度阈值 f4 随距离平方分档 20 / 46 / 89；低速单位、高速单位、忽略移动指令等分支按源码条件保留。
     */
    private fun computeThrottleTarget(
        state: MovementState,
        distSq: Float,
        remaining: Float,
        singleWaypoint: Boolean,
    ): Float {
        // f4 角度阈值（2934-2963）
        var f4 = 20f
        if (distSq > 361f) f4 = 46f
        if (distSq > 3600f) f4 = 89f
        if (params.maxTurnSpeed < 1.4f) {
            f4 = if (distSq > 6400f) f4 * 0.5f else 17f
        }
        if (params.moveSpeed > 5f && abs(state.throttle) < 0.01f) f4 = 1f
        if (params.maxTurnSpeed < 1.1f) f4 *= 0.7f
        if (state.throttle > 0.4f && distSq > 16900f) f4 = 180f
        if (params.ignoreMoveOrders) f4 = 181f

        // fBc（2965-2990）：未对准或非末点且距离不足 4px 时不给油门
        var fBc = 0f
        if ((singleWaypoint || distSq >= 4f * 4f) && abs(remaining) <= f4) {
            fBc = 1f
        }
        // 2967-2987：stateFlag3（跟随编队减速）/ transportedBy（运输单位加减速）分支不模拟。
        if (distSq < 9f) fBc = 0f

        // 2992-3006：末点近距减速分支
        if (singleWaypoint && fBc != 0f) {
            if (distSq < 324f && params.moveDecelerationSpeed < 0.13f && params.moveSpeed > 1f) fBc *= 0.5f
            if (distSq < 169f && params.moveDecelerationSpeed < 0.15f && params.moveSpeed > 0.9f) fBc *= 0.5f
            if (params.moveSpeed > 5f) {
                if (distSq < 324f && fBc > 0.5f) fBc = 0.5f
                if (distSq < 81f && fBc > 0.25f) fBc = 0.25f
            }
        }
        return fBc
    }

    /**
     * 油门靠拢：对齐 3057-3066。
     * 滑行模式直接令 rotation = fBc（3058）；非滑行模式上升用加速度、下降用减速度。
     */
    private fun applyThrottle(state: MovementState, desired: Float, dt: Float) {
        if (params.moveSlidingMode) {
            state.throttle = desired
            return
        }
        if (state.throttle < desired) {
            state.throttle = moveToward(state.throttle, desired, params.moveAccelerationSpeed * dt)
        }
        if (state.throttle > desired) {
            state.throttle = moveToward(state.throttle, desired, params.moveDecelerationSpeed * dt)
        }
    }

    /**
     * 位移积分：对齐 `update` 914-953。
     * 非滑行：朝向位移 + 残留滑行速度衰减；滑行：速度向量向目标速度加速/减速，再按速度位移。
     * 位移结果先过通行阻挡检查（978-1049 简化版）。
     */
    private fun integrateVelocity(state: MovementState, dt: Float) {
        var stepX: Float
        var stepY: Float

        if (params.moveSlidingMode) {
            // 滑行模式（928-953）
            val targetVx: Float
            val targetVy: Float
            val accel: Float
            if (state.throttle != 0f) {
                accel = params.moveAccelerationSpeed * 1.41f
                targetVx = cosDeg(state.headingDeg) * params.moveSpeed * state.throttle
                targetVy = sinDeg(state.headingDeg) * params.moveSpeed * state.throttle
            } else {
                accel = params.moveDecelerationSpeed * 1.41f
                targetVx = 0f
                targetVy = 0f
            }
            // 超速衰减（939-942）
            if (distSq(state.velocityX, state.velocityY, 0f, 0f) > params.moveSpeed * params.moveSpeed) {
                state.velocityX -= state.velocityX * 0.05f * dt
                state.velocityY -= state.velocityY * 0.05f * dt
            }
            val a = accel * dt
            if (distSq(state.velocityX, state.velocityY, targetVx, targetVy) < a * a) {
                // 945-946：已在加速步长内，直接到目标速度
                state.velocityX = targetVx
                state.velocityY = targetVy
            } else {
                // 948-950：沿当前速度与目标速度的夹角转向加速
                val steerAngle = Math.toDegrees(atan2(
                    (targetVy - state.velocityY).toDouble(),
                    (targetVx - state.velocityX).toDouble()
                )).toFloat()
                state.velocityX += cosDeg(steerAngle) * a
                state.velocityY += sinDeg(steerAngle) * a
            }
            stepX = state.velocityX * dt
            stepY = state.velocityY * dt * params.moveYAxisScaling
        } else {
            // 非滑行（915-917）
            val f3 = params.moveSpeed * state.throttle * dt
            stepX = cosDeg(state.headingDeg) * f3
            stepY = sinDeg(state.headingDeg) * f3 * params.moveYAxisScaling

            // 残留滑行速度（918-927）
            if (state.velocityX != 0f || state.velocityY != 0f) {
                if (distSq(state.velocityX, state.velocityY, 0f, 0f) > params.moveSpeed * params.moveSpeed) {
                    state.velocityX -= state.velocityX * 0.05f * dt
                    state.velocityY -= state.velocityY * 0.05f * dt
                }
                state.velocityX = moveToward(state.velocityX, 0f, 0.5f * params.moveSpeed * dt)
                state.velocityY = moveToward(state.velocityY, 0f, 0.5f * params.moveSpeed * dt)
                stepX += state.velocityX * dt
                stepY += state.velocityY * dt * params.moveYAxisScaling
            }
        }

        applyPositionChange(state, stepX, stepY)
    }

    /**
     * 墙体阻挡（`applyPositionChange` 978-1049 简化版）。
     * 原版：目标格阻挡时先尝试两个对角替代格，再用 PathfindingUtils.findBlockingEdgePoint 求边缘点；
     * 本模型：先整体移动；不可通行则沿 x 轴滑一步、再沿 y 轴滑一步；都不行则原地不动。
     * 不允许把单位放进不可通行区。
     */
    private fun applyPositionChange(state: MovementState, stepX: Float, stepY: Float) {
        val worldRef = world
        if (worldRef == null) {
            state.x += stepX
            state.y += stepY
            return
        }
        val nx = state.x + stepX
        val ny = state.y + stepY
        if (worldRef.isPassableAt(nx, ny, params.movementType, params.radius)) {
            state.x = nx
            state.y = ny
            return
        }
        // 沿轴滑动（对应 994-1006 的两个替代格尝试）
        if (worldRef.isPassableAt(nx, state.y, params.movementType, params.radius)) {
            state.x = nx
            return
        }
        if (worldRef.isPassableAt(state.x, ny, params.movementType, params.radius)) {
            state.y = ny
            return
        }
        // 完全阻挡：原地不动（原版 blockedRecoveryTime 分支不模拟）
    }

    companion object {
        /**
         * 软碰撞推开：对齐 `OrderableUnit.resolveSoftCollisionWithUnit`（1080-1241）。
         *
         * 重叠量 = (radiusA + radiusB) - 距离；按 softCollisionOnAll 较大值作除数减速；
         * 推开距离 f9 经过 0.95 与 1/3/6/10 档位的衰减；按质量比 f10 = massA/(massA+massB)
         * 把 b 沿连线推 f9*f10、把 a 反方向推 f9*(1-f10)。
         *
         * 简化点（与源码差异）：
         * - 不检查 collisionGroup、targetUnit 互指、destroyed、onCollision 回调；
         * - 运输挂载 / 静止单位的 1.7、5.0 倍质量倍率（1180-1207）不模拟；
         * - 邻近单位链表（nearbyUnits 排序）不模拟；
         * - 推开直接落到 state 坐标上（原版先写 worldX/worldY，下一 tick 并入 posX）。
         */
        fun resolveSoftCollision(
            a: MovementState,
            b: MovementState,
            paramsA: MovementParams,
            paramsB: MovementParams,
            dt: Float = 1f,
        ) {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val dSq = distSq(a.x, a.y, b.x, b.y)
            val combinedRadius = paramsA.radius + paramsB.radius
            if (dSq >= combinedRadius * combinedRadius) return

            val dist = sqrt(dSq)
            var fSqrt = combinedRadius - dist + 0.001f
            if (fSqrt <= 0f) return

            // 1150-1159：除数减速
            val divisor = maxOf(paramsA.softCollisionOnAll, paramsB.softCollisionOnAll)
            if (divisor != 0) {
                var f8 = (fSqrt / divisor) * dt
                if (f8 > fSqrt) f8 = fSqrt
                fSqrt = f8
            }

            // 1160-1172：推开距离档位衰减
            var f9 = fSqrt * 0.95f
            if (f9 > 1f) f9 *= 0.7f
            if (f9 > 3f) f9 = 3f + (f9 - 3f) * 0.7f
            if (f9 > 6f) f9 = 6f + (f9 - 6f) * 0.7f
            if (f9 > 10f) f9 = 10f + (f9 - 10f) * 0.7f

            // 1173-1212：质量分配（baseUnit 为可移动单位时）
            val f10 = paramsA.mass / (paramsA.mass + paramsB.mass)
            val f12 = 1f - f10

            val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
            val cosA = cosDeg(angle)
            val sinA = sinDeg(angle)

            b.x += cosA * f9 * f10
            b.y += sinA * f9 * f10
            a.x -= cosA * f9 * f12
            a.y -= sinA * f9 * f12
        }
    }
}
