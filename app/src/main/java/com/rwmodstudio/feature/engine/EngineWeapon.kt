package com.rwmodstudio.feature.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.PI

/**
 * 线路 C：武器 / 炮塔 / 投射物 / 命中 / 残骸。
 *
 * 角度约定（对齐 RWX 逆向源码与契约更正）：
 * - 标准数学角（y 向下），0° = 朝右(+X)，顺时针为正；angle = atan2(dy, dx) 的度数；
 *   位移/朝向速度 = (cos(a), sin(a)) * v。
 *   依据：`Utility.getAngleBetweenPoints`（gameFramework/utility/Utility.java:370-372）、
 *   `Projectile.update`（game/Projectile.java:971-972，posX += fastCos(angle)*len，posY += fastSin(angle)*len）。
 * - 炮塔贴图绘制时的 +90° 旋转换算属于渲染层，本模拟器不做（见 GameViewUtils.drawUnitEffect）。
 *
 * 本文件不依赖 Android / Context / Bitmap，纯 JVM 可单测。
 */

// ---------------------------------------------------------------------------
// 目标候选（供索敌 / 投射物命中共用）
// ---------------------------------------------------------------------------

/**
 * 索敌与命中用的目标描述。
 * 阵营判定简化：源码 `OrderableUnit.isValidAttackTarget`（OrderableUnit.java:3499-3513）
 * 除阵营外还检查 `attackMode`、运输容器、`canAttackUnitType`、`canBeAttackedBy` 等；
 * 本模拟器只保留阵营 + 类别（飞行/水下/陆地）+ 距离过滤，其余由上层规则补充。
 */
data class TargetCandidate(
    val id: String,
    val x: Float,
    val y: Float,
    val team: Int,
    val isFlying: Boolean = false,
    val isUnderwater: Boolean = false,
    val radius: Float = 6f,
    val hp: Float = 0f
)

// ---------------------------------------------------------------------------
// 炮塔 / 投射物 / 武器参数
// ---------------------------------------------------------------------------

/**
 * 炮塔参数。键名对齐 `TurretConfig.load`（game/units/custom/TurretConfig.java:341-621）。
 *
 * 字段对应 ini 键（节 `[turret_N]`，键名经 IniParser 归一化小写去下划线）：
 * - `x` / `y`            → offsetX / offsetY（TurretConfig.java:346-347, 365-366）
 * - `projectile`          → projectileIndex（TurretConfig.java:472-484）
 * - `turnSpeed`           → turnSpeed（TurretConfig.java:498）；缺省回退攻击级 `turretTurnSpeed`
 * - `turnSpeedAcceleration` / `turnSpeedDeceleration`（TurretConfig.java:499-500），<=0 表示无加速
 * - `canShoot` / `canAttack`（同义，TurretConfig.java:439-448）
 * - `recoilOffset`（TurretConfig.java:400）
 * - `shoot_flame` / `shoot_light` / `shoot_sound`（TurretConfig.java:449-455）
 * - `idleDir` / `idleDirReversing`（TurretConfig.java:424-436）
 * - `barrelX` / `barrelY`(=`size`/`barrelY`，默认继承攻击级 `turretSize`)（TurretConfig.java:501-512）
 * - `delay`（炮塔独立开火间隔，TurretConfig.java:377-383）；-1 回退攻击级 `shootDelay`
 *
 * 说明：RWX 没有 `minAngle` / `maxAngle` 两个键；源码锥角限制是单侧 `limitingAngle`
 * （TurretConfig.java:516, 233），本类以 `limitingAngle` 表达，不臆造 min/maxAngle。
 */
data class TurretParams(
    val index: Int,
    val x: Float,
    val y: Float,
    val projectileIndex: Int,
    val turnSpeed: Float,
    val turnSpeedAcceleration: Float = -1f,
    val turnSpeedDeceleration: Float = -1f,
    val canShoot: Boolean = true,
    val recoilOffset: Float = 0f,
    val shootFlame: String? = null,
    val shootLight: String? = null,
    val shootSound: String? = null,
    val idleDir: Float = 0f,
    val idleDirReversing: Float = 0f,
    val limitingAngle: Float? = null,
    val barrelX: Float = 0f,
    val barrelY: Float = 0f,
    val shootDelayTicks: Float = -1f
)

/**
 * 投射物参数。键名对齐 `CustomProjectileTemplate.load`
 *（game/units/custom/CustomProjectileTemplate.java:43-338）与 `ProjectileTemplate`（game/ProjectileTemplate.java）。
 *
 * - `directDamage` / `areaDamage` / `areaRadius`（模板:44-56；areaRadius 默认 35，ProjectileTemplate.java:126）
 * - `life`：单位 tick，`lifeTimer` 每 tick 按 moveTowardsZero 递减（Projectile.java:803）
 * - `speed`：px/tick，默认 5（ProjectileTemplate.java:150；模板:78）
 * - `frame` / `drawSize` / `image`（模板:79, 221, 82-85）
 * - `turnSpeed`：追踪转向角速度(°/tick)，<0 表示不追踪、直接朝目标（Projectile.java:910-919；模板:174）
 * - `targetSpeed` / 加速度：速度向 targetSpeed 收敛（Projectile.java:1009-1010）；
 *   源码加速度字段对应模板 `targetSpeedAcceleration`（模板:194，默认 0.1，ProjectileTemplate.java:200）
 * - `offsetX` / `offsetY`：对应模板 `initialUnguidedSpeedX/Y`（模板:117-118），未制导初速分量
 * - `targetGround`：是否打地面（hasFixedTarget，模板:49；configureProjectile:1533）
 * - 范围伤害开关：`fullSplashDamage`（ini `areaDamageNoFalloff`，模板:58）、
 *   `splashRadiusBonus`（ini `areaRadiusFromEdge`，模板:60）、
 *   `areaIgnoreUnitsCloserThan`（模板:59）、`friendlyFire`（模板:61-69）
 */
data class ProjectileParams(
    val index: Int,
    val directDamage: Float = 0f,
    val areaDamage: Float = 0f,
    val areaRadius: Float = 35f,
    val speed: Float = 5f,
    val lifeTicks: Int = 0,
    val frame: Int = -1,
    val drawSize: Float = 1f,
    val image: String? = null,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val acceleration: Float = 0.1f,
    val turnSpeed: Float = -1f,
    val targetSpeed: Float = -1f,
    val isHoming: Boolean = false,
    val targetGround: Boolean = false,
    val fullSplashDamage: Boolean = false,
    val splashRadiusBonus: Boolean = false,
    val areaIgnoreUnitsCloserThan: Float = -1f,
    val friendlyFire: Boolean = false
)

/**
 * 攻击（武器）级参数。键名对齐 `CustomUnitConfigParser` 的 `[attack]` 段：
 * - `maxAttackRange`（parser:2032-2039，默认 100）
 * - `shootDelay`（parser:2041，默认 50，单位 tick）
 * - `turretSize`（parser:2013，默认 1）、`turretTurnSpeed`（parser:2014，默认 8）
 * - `canAttack` / `canAttackLandUnits` / `canAttackFlyingUnits` / `canAttackUnderwaterUnits`（parser:2280-2289）
 * - `isFixedFiring`（parser:2320）
 */
data class WeaponParams(
    val maxAttackRange: Float = 100f,
    val shootDelayTicks: Int = 50,
    val turretSize: Float = 1f,
    val turretTurnSpeed: Float = 8f,
    val turretTurnSpeedAcceleration: Float = -1f,
    val turretTurnSpeedDeceleration: Float = -1f,
    val canAttack: Boolean = false,
    val canAttackLandUnits: Boolean = true,
    val canAttackFlyingUnits: Boolean = false,
    val canAttackUnderwaterUnits: Boolean = false,
    val isFixedFiring: Boolean = false,
    val turrets: List<TurretParams> = emptyList(),
    val projectiles: Map<Int, ProjectileParams> = emptyMap()
)

// ---------------------------------------------------------------------------
// 炮塔状态
// ---------------------------------------------------------------------------

/**
 * 炮塔运行时状态。对应源码 `UnitMovementData`（game/units/UnitMovementData.java）：
 * - `angleDeg`      ← targetX（炮塔朝向，世界角）
 * - `angleVelocityDeg` ← velocityX（炮塔角速度，°/tick）
 * - `cooldownTicks` ← rotation（开火冷却，单位 tick；0 = 可开火）
 * - `recoil`        ← 后坐位移量（本模拟器仅保留数值，后坐曲线见 getTurretBasePosition）
 */
data class TurretState(
    var angleDeg: Float,
    var angleVelocityDeg: Float = 0f,
    var cooldownTicks: Float = 0f,
    var recoil: Float = 0f
)

// ---------------------------------------------------------------------------
// 角度 / 几何工具（对齐 Utility 源码）
// ---------------------------------------------------------------------------

/** 归一化到 (-180, 180]，对齐 `Utility.rotateTowardsAngle` 取差前的取模（Utility.java:358-366）。 */
internal fun normalizeAngleDeg(a: Float): Float {
    var r = a % 360f
    if (r > 180f) r -= 360f
    if (r < -180f) r += 360f
    return r
}

/** 从 (x1,y1) 指向 (x2,y2) 的角度（度），对齐 `Utility.getAngleBetweenPoints`（Utility.java:370-372）。 */
internal fun angleBetweenPoints(x1: Float, y1: Float, x2: Float, y2: Float): Float =
    normalizeAngleDeg((atan2((y2 - y1).toDouble(), (x2 - x1).toDouble()) * 180.0 / PI).toFloat())

/** 从 current 朝 target 最多转 maxStep 度，返回本次应转的角度差；对齐 `Utility.rotateTowardsAngle`（Utility.java:358-366）。 */
internal fun rotateTowardsAngle(current: Float, target: Float, maxStep: Float): Float {
    val diff = normalizeAngleDeg(target - current)
    return when {
        diff > maxStep -> maxStep
        diff < -maxStep -> -maxStep
        else -> diff
    }
}

/** 向目标值按步长收敛（趋近不超调），对齐 `Utility.distanceSq(a, target, step)`（Utility.java:233-241）。 */
internal fun moveTowards(target: Float, value: Float, step: Float): Float {
    if (value > target + step) return value - step
    if (value < target - step) return value + step
    return target
}

/** 两点距离平方，对齐 `Utility.distanceSq(x1,y1,x2,y2)`（Utility.java:300-302）。 */
internal fun distanceSq(x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val dx = x1 - x2
    val dy = y1 - y2
    return dx * dx + dy * dy
}

/**
 * 炮塔局部偏移 → 世界坐标。
 * 对齐 `CustomUnit.getTurretPosition`（CustomUnit.java:3018-3023）：
 * ```
 * wx = baseX + cos(a)*offsetY - sin(a)*offsetX
 * wy = baseY + sin(a)*offsetY + cos(a)*offsetX   // 源码乘 yAxisScaling，默认 1.0（TurretConfig.java:368,191）
 * ```
 * 即 `offsetY` 是炮塔正前向偏移，`offsetX` 是侧向偏移。
 *
 * @param unitHeadingDeg 车体朝向（世界角）；固定开火炮塔也按此传入，渲染层不再二次换算。
 */
fun turretWorldPos(
    unitX: Float,
    unitY: Float,
    unitHeadingDeg: Float,
    turretX: Float,
    turretY: Float
): Pair<Float, Float> {
    val c = cos(Math.toRadians(unitHeadingDeg.toDouble())).toFloat()
    val s = sin(Math.toRadians(unitHeadingDeg.toDouble())).toFloat()
    val wx = unitX + c * turretY - s * turretX
    val wy = unitY + s * turretY + c * turretX
    return wx to wy
}

/**
 * 单步推进炮塔朝向。对齐 `OrderableUnit.rotateTurretTowardAngle`（OrderableUnit.java:1395-1426）。
 *
 * @param targetX/targetY 目标世界点；为 null 时回到车体 + idleDir（源码 `getTurretIdleRotation`，CustomUnit.java:2753-2771）。
 * @param dt 时间步长（tick），默认 1。
 */
fun stepTurret(
    state: TurretState,
    params: TurretParams,
    unitX: Float,
    unitY: Float,
    unitHeadingDeg: Float,
    targetX: Float?,
    targetY: Float?,
    dt: Float = 1f
): TurretState {
    val (baseX, baseY) = turretWorldPos(unitX, unitY, unitHeadingDeg, params.x, params.y)

    val targetAngle: Float = if (targetX != null && targetY != null) {
        angleBetweenPoints(baseX, baseY, targetX, targetY)
    } else {
        normalizeAngleDeg(unitHeadingDeg + params.idleDir)
    }

    val accel = params.turnSpeedAcceleration
    val restingSpeed = params.turnSpeed
    if (accel <= 0f) {
        // 无加速度：直接按上限角速度转向（OrderableUnit.java:1403-1406）
        val step = rotateTowardsAngle(state.angleDeg, targetAngle, restingSpeed * dt)
        state.angleDeg = normalizeAngleDeg(state.angleDeg + step)
        state.angleVelocityDeg = 0f
    } else {
        // 有加速度：先加速到 restingSpeed，接近目标时按减速度减速（OrderableUnit.java:1407-1423）
        val decel = if (params.turnSpeedDeceleration <= 0f) accel else params.turnSpeedDeceleration
        val diff = normalizeAngleDeg(targetAngle - state.angleDeg)
        val sign = if (diff > 0f) 1f else if (diff < 0f) -1f else 0f
        val sameSign = sign == 0f || (state.angleVelocityDeg > 0f) == (sign > 0f)
        val decelDist = abs(state.angleVelocityDeg) / decel
        state.angleVelocityDeg = if (abs(diff) < decelDist && sameSign) {
            moveTowards(sign * decel, state.angleVelocityDeg, decel * dt)
        } else {
            moveTowards(sign * restingSpeed, state.angleVelocityDeg, accel * dt)
        }
        var step = state.angleVelocityDeg * dt
        if (abs(step) > abs(diff)) {
            state.angleVelocityDeg = 0f
            step = diff
        }
        state.angleDeg = normalizeAngleDeg(state.angleDeg + step)
    }
    return state
}

// ---------------------------------------------------------------------------
// 武器系统（索敌 / 开火 / 冷却）
// ---------------------------------------------------------------------------

/**
 * 武器系统：索敌、可否开火、开火生成投射物、冷却递减。
 * 依据：`OrderableUnit.updateAttackTargeting`（3168-3281）、`advanceMovementLevelTowardTarget`（3288-3336）、
 * `CustomUnit.fireTurretAt`（1386-1406）、`CustomUnit.fireTurretProjectile`（1595-1686）。
 */
class WeaponSystem(val params: WeaponParams) {

    /** 索敌：阵营不同 + 类别可攻击 + 在 maxAttackRange 内，返回最近目标；无则 null。 */
    fun pickTarget(
        selfX: Float,
        selfY: Float,
        selfTeam: Int,
        candidates: List<TargetCandidate>
    ): TargetCandidate? {
        if (!params.canAttack) return null
        var best: TargetCandidate? = null
        var bestSq = params.maxAttackRange * params.maxAttackRange
        for (c in candidates) {
            if (c.team == selfTeam) continue // 源码为 isEnemyTeam；同盟/中立简化为非同阵营即敌人，注释见 TargetCandidate
            if (!canHitCategory(c)) continue
            val sq = distanceSq(selfX, selfY, c.x, c.y)
            if (sq <= bestSq) {
                bestSq = sq
                best = c
            }
        }
        return best
    }

    /** 类别过滤：陆地/飞行/水下。对齐 `canAttackLandUnits/FlyingUnits/UnderwaterUnits`（parser:2282-2288）。 */
    private fun canHitCategory(c: TargetCandidate): Boolean {
        if (c.isUnderwater) return params.canAttackUnderwaterUnits
        if (c.isFlying) return params.canAttackFlyingUnits
        return params.canAttackLandUnits
    }

    /** 是否可开火：武器可攻击、炮塔可射击、冷却归零。冷却语义见 advanceMovementLevelTowardTarget:3308。 */
    fun canFire(state: TurretState, turret: TurretParams): Boolean {
        return params.canAttack && turret.canShoot && state.cooldownTicks <= 0f
    }

    /**
     * 开火：从炮口位置沿炮塔朝向生成投射物，并把该炮塔冷却重置为开火间隔。
     *
     * 冷却重置：源码 `advanceMovementLevelTowardTarget:3324` 设 `rotation = getAttackDelay(i) + warmupTransfer`；
     * `getAttackDelay` = 炮塔 shootDelay * shootDelayMultiplier（CustomUnit.java:2800-2802）。
     * 本模拟器忽略 warmup 与伤害倍率，炮塔 `delay` 缺省时回退攻击级 `shootDelayTicks`。
     *
     * 炮口位置：对齐 `CustomUnit.getTurretBarrelPosition3D`（CustomUnit.java:4656-4675）：
     * ```
     * bx = baseX + cos(a)*barrelY - sin(a)*barrelX
     * by = baseY + sin(a)*barrelY + cos(a)*barrelX
     * ```
     * 炮塔未单独给 barrelY 时，使用攻击级 `turretSize`（TurretConfig.java:363, 501-511）。
     *
     * @param tick 当前 tick（仅记录到投射物，源码无显式 tick 字段，保留给上层日志）。
     * @return 生成的投射物；炮塔未关联到有效投射物时返回 null（不臆造默认弹道）。
     */
    fun fire(
        state: TurretState,
        turret: TurretParams,
        unitX: Float,
        unitY: Float,
        unitHeadingDeg: Float,
        targetX: Float,
        targetY: Float,
        ownerId: String,
        tick: Long
    ): WeaponProjectile? {
        val projectile = params.projectiles[turret.projectileIndex] ?: return null
        val barrelY = if (turret.barrelY != 0f) turret.barrelY else params.turretSize

        val (baseX, baseY) = turretWorldPos(unitX, unitY, unitHeadingDeg, turret.x, turret.y)
        val c = cos(Math.toRadians(state.angleDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(state.angleDeg.toDouble())).toFloat()
        val muzzleX = baseX + c * barrelY - s * turret.barrelX
        val muzzleY = baseY + s * barrelY + c * turret.barrelX

        // 冷却重置（首發：初始 cooldown=0 可立即开火，开火后进入完整冷却）
        val delay = if (turret.shootDelayTicks >= 0f) turret.shootDelayTicks else params.shootDelayTicks.toFloat()
        state.cooldownTicks = delay

        val angle = state.angleDeg
        val vx = c * projectile.speed
        val vy = s * projectile.speed

        return WeaponProjectile(
            id = tick.toInt(),
            ownerId = ownerId,
            x = muzzleX,
            y = muzzleY,
            vx = vx,
            vy = vy,
            lifeTicks = projectile.lifeTicks.toFloat(),
            traveled = 0f,
            params = projectile,
            targetId = null,
            sourceX = muzzleX,
            sourceY = muzzleY,
            rotationDeg = angle,
            targetX = targetX,
            targetY = targetY,
            fliesToPosition = projectile.targetGround
        )
    }

    /** 冷却按 tick 递减，对齐 `OrderableUnit.update` 中 `movementLevels[i].rotation = moveTowardsZero(rotation, f)`（OrderableUnit.java:901-904）。 */
    fun stepCooldowns(states: List<TurretState>, dt: Float = 1f) {
        for (state in states) {
            if (state.cooldownTicks != 0f) {
                state.cooldownTicks = kotlin.math.max(0f, moveTowards(0f, state.cooldownTicks, dt))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 投射物实例与步进
// ---------------------------------------------------------------------------

/**
 * 投射物运行时实例。字段对齐 `Projectile`（game/Projectile.java:36-165）。
 * - `lifeTicks`  ← lifeTimer；`traveled` 累计行程；`rotationDeg` ← angle
 * - `targetX/Y` + `fliesToPosition` ← fliesToPosition / targetX/Y（地面目标）
 */
data class WeaponProjectile(
    val id: Int,
    var ownerId: String,
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var lifeTicks: Float,
    var traveled: Float,
    val params: ProjectileParams,
    var targetId: String?,
    val sourceX: Float,
    val sourceY: Float,
    var rotationDeg: Float,
    var targetX: Float,
    var targetY: Float,
    var fliesToPosition: Boolean = false,
    var dead: Boolean = false
)

/** 单步推进结果：直接命中目标与伤害、范围命中列表、是否爆炸/寿命耗尽。 */
data class WeaponProjectileStep(
    val projectile: WeaponProjectile,
    val directHit: TargetCandidate? = null,
    val directDamage: Float = 0f,
    val areaHits: List<TargetCandidate> = emptyList(),
    val areaDamage: Float = 0f,
    val exploded: Boolean = false,
    val expired: Boolean = false
)

/** 投射物碰撞半径（源码 `Projectile.update` 命中判定默认 f34=6.0f，Projectile.java:1068）。 */
const val PROJECTILE_HIT_RADIUS = 6f

/**
 * 投射物步进器：追踪转向 / 速度收敛 / 位移 / 命中判定 / 范围伤害 / 寿命结束。
 * 依据：`Projectile.update`（Projectile.java:766-1127）、`applySplashDamageToUnit`（1568-1616）、
 * `damageUnitWithSplash`（1619-1636）。
 *
 * 简化点（注释标明）：
 * - 弹道/高度（posZ/velocityZ/gravity/ballistic）不模拟，只做水平面运动；
 * - 命中目标半径按「目标 radius + PROJECTILE_HIT_RADIUS」判定；源码对建筑(0.8r, 最小 6)、
 *   带盾目标(1.1r) 有不同系数（Projectile.java:1069-1077），本模拟器未区分；
 * - 范围伤害衰减公式保留源码的 `(1 - dist/explosionRadius) + 0.1`，封顶 1；`fullSplashDamage` 时全额；
 * - 不做掩体/地形碰撞、拦截、命中单位去重表之外的扩展规则。
 */
object ProjectileStepper {

    fun stepProjectile(
        p: WeaponProjectile,
        dt: Float = 1f,
        targets: List<TargetCandidate>
    ): WeaponProjectileStep {
        if (p.dead) {
            return WeaponProjectileStep(p, expired = true)
        }

        // 寿命递减（Projectile.java:803）
        p.lifeTicks = kotlin.math.max(0f, moveTowards(0f, p.lifeTicks, dt))

        // 追踪目标定位：优先活动目标，否则飞向固定点
        val activeTarget = targets.firstOrNull { it.id == p.targetId && it.hp > 0f }
        val aimX: Float
        val aimY: Float
        if (activeTarget != null) {
            aimX = activeTarget.x
            aimY = activeTarget.y
        } else if (p.fliesToPosition) {
            aimX = p.targetX
            aimY = p.targetY
        } else {
            aimX = p.x
            aimY = p.y
        }

        // 转向（Projectile.java:910-919）：turnSpeed>=0 限速追踪，<0 直接对准
        val targetAngle = if (activeTarget != null || p.fliesToPosition) {
            angleBetweenPoints(p.x, p.y, aimX, aimY)
        } else {
            p.rotationDeg
        }
        if (p.params.turnSpeed >= 0f) {
            p.rotationDeg = normalizeAngleDeg(
                p.rotationDeg + rotateTowardsAngle(p.rotationDeg, targetAngle, p.params.turnSpeed * dt)
            )
        } else {
            p.rotationDeg = targetAngle
        }

        // 速度向 targetSpeed 收敛（Projectile.java:1009-1010）
        var speed = hypot(p.vx, p.vy)
        if (p.params.targetSpeed > 0f) {
            speed = moveTowards(p.params.targetSpeed, speed, p.params.acceleration * dt)
        }
        val c = cos(Math.toRadians(p.rotationDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(p.rotationDeg.toDouble())).toFloat()
        p.vx = c * speed
        p.vy = s * speed

        val stepLen = speed * dt
        p.x += p.vx * dt
        p.y += p.vy * dt
        p.traveled += stepLen

        // 命中判定：直接命中（活动目标或固定目标点附近的单位）
        val directHit = findDirectHit(p, targets)
        var directDamage = 0f
        val areaHits = mutableListOf<TargetCandidate>()
        var areaDamage = 0f
        var exploded = false

        if (directHit != null) {
            directDamage = p.params.directDamage
            exploded = true
            p.dead = true
            // 范围伤害：直接命中目标之外的其他单位
            if (p.params.areaRadius > 0f && p.params.areaDamage != 0f) {
                for (c in targets) {
                    if (c.id == directHit.id) continue
    // 阵营/友军火力（Projectile.java:1578-1589）
                    if (!p.params.friendlyFire && c.team == ownerTeamOf(p, targets)) continue
                    if (c.hp <= 0f) continue
                    val dist = sqrt(distanceSq(p.x, p.y, c.x, c.y))
                    if (inAreaRadius(p.params, dist, c)) {
                        areaHits.add(c)
                    }
                }
                areaDamage = p.params.areaDamage
            }
        } else if (p.lifeTicks <= 0f) {
            // 寿命耗尽：若配置了终点爆炸则触发范围伤害（Projectile.java:1090-1092，explodeOnEndOfLife）
            if (p.params.areaRadius > 0f && p.params.areaDamage != 0f && p.params.targetGround) {
                exploded = true
                for (c in targets) {
                    if (c.hp <= 0f) continue
                    if (!p.params.friendlyFire && c.team == ownerTeamOf(p, targets)) continue
                    val dist = sqrt(distanceSq(p.x, p.y, c.x, c.y))
                    if (inAreaRadius(p.params, dist, c)) areaHits.add(c)
                }
                areaDamage = p.params.areaDamage
            }
            p.dead = true
        }

        return WeaponProjectileStep(
            projectile = p,
            directHit = directHit,
            directDamage = directDamage,
            areaHits = areaHits,
            areaDamage = areaDamage,
            exploded = exploded,
            expired = p.lifeTicks <= 0f
        )
    }

    /** 直接命中：距离 ≤ 目标 radius + 投射物碰撞半径（Projectile.java:1068-1082）。 */
    private fun findDirectHit(p: WeaponProjectile, targets: List<TargetCandidate>): TargetCandidate? {
        var best: TargetCandidate? = null
        var bestSq = Float.MAX_VALUE
        for (c in targets) {
            if (c.hp <= 0f) continue
            val radius = c.radius + PROJECTILE_HIT_RADIUS
            val sq = distanceSq(p.x, p.y, c.x, c.y)
            if (sq <= radius * radius && sq < bestSq) {
                bestSq = sq
                best = c
            }
        }
        return best
    }

    /** 范围半径判定（含 splashRadiusBonus 从边缘起算、areaIgnoreUnitsCloserThan 最近忽略距离）。 */
    private fun inAreaRadius(params: ProjectileParams, dist: Float, target: TargetCandidate): Boolean {
    // splashRadiusBonus：从目标边缘起算半径（Projectile.java:1605-1611）
        val effDist = if (params.splashRadiusBonus) (dist - target.radius).coerceAtLeast(0f) else dist
        if (effDist > params.areaRadius) return false
        if (params.areaIgnoreUnitsCloserThan >= 0f && effDist < params.areaIgnoreUnitsCloserThan) return false
        return true
    }

    /** 范围伤害衰减系数（Projectile.java:1619-1626）：全额或线性衰减 +0.1 保底，封顶 1。 */
    fun splashDamageFactor(params: ProjectileParams, dist: Float): Float {
        if (params.fullSplashDamage || params.areaRadius <= 0f) return 1f
        val factor = (1f - dist / params.areaRadius) + 0.1f
        return factor.coerceIn(0f, 1f)
    }

    private fun ownerTeamOf(p: WeaponProjectile, targets: List<TargetCandidate>): Int =
        targets.firstOrNull { it.id == p.ownerId }?.team ?: Int.MIN_VALUE

    private fun hypot(x: Float, y: Float): Float = sqrt(x * x + y * y)
}

// ---------------------------------------------------------------------------
// 单位武器状态（血量 / 残骸）
// ---------------------------------------------------------------------------

/**
 * 单位武器侧运行状态：炮塔列表 + 血量 + 死亡/残骸标记。
 * 残骸语义：hp ≤ 0 → dead=true 且 wreckReady=true；视觉层随后换 `image_wreak`，本模拟器不持有图片。
 */
data class WeaponUnitState(
    val turrets: List<TurretState>,
    var hp: Float,
    var dead: Boolean = false,
    var wreckReady: Boolean = false
) {
    /** 承受伤害，返回本次实际扣除的血量；血量耗尽时标记死亡并生成残骸。 */
    fun applyDamage(amount: Float): Float {
        if (dead || amount <= 0f) return 0f
    // 源码血量扣除在 BaseUnit.applyDamage（含护甲/护盾），本模拟器只做裸生命值扣减。
        val applied = amount.coerceAtMost(hp)
        hp -= applied
        if (hp <= 0f) {
            hp = 0f
            dead = true
            wreckReady = true
        }
        return applied
    }

    /** 是否可被索敌（存活）。 */
    val isAlive: Boolean get() = !dead
}
