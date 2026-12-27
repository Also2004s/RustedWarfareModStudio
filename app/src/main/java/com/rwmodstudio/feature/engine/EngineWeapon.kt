package com.rwmodstudio.feature.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.max
import kotlin.math.PI

/**
 * 线路 W：武器 / 炮塔 / 投射物 / 命中 / 伤害 / 瞄准 / 残骸。
 *
 * 角度约定（对齐 RWX 逆向源码与契约更正）：
 * - 标准数学角（y 向下），0° = 朝右(+X)，顺时针为正；angle = atan2(dy, dx) 的度数；
 *   位移/朝向速度 = (cos(a), sin(a)) * v。
 *   依据：`Utility.getAngleBetweenPoints`（gameFramework/utility/Utility.java:370-372）、
 *   `Projectile.update`（game/Projectile.java:971-972，posX += fastCos(angle)*len，posY += fastSin(angle)*len）。
 * - 炮塔贴图绘制时的 +90° 旋转换算属于渲染层，本模拟器不做（见 GameViewUtils.drawUnitEffect）。
 *
 * 本文件不依赖 Android / Context / Bitmap，纯 JVM 可单测。
 *
 * 源码索引（逆向真值）：
 * - `game/Projectile.java`（实例：生命周期、运动、命中、伤害结算、弹道）
 * - `game/ProjectileTemplate.java` / `game/units/custom/CustomProjectileTemplate.java`（模板字段与 ini 键）
 * - `game/units/BaseUnit.java`（护盾/血量扣减）、`game/units/custom/CustomUnit.java`（护甲抵扣、模板→实例映射）
 * - `game/units/custom/TurretConfig.java`、`game/units/OrderableUnit.java`（瞄准角/范围校验）
 */

// ---------------------------------------------------------------------------
// 目标候选（供索敌 / 投射物命中共用）
// ---------------------------------------------------------------------------

/**
 * 索敌与命中用的目标描述。
 * 阵营判定：源码 `OrderableUnit.isValidAttackTarget`（OrderableUnit.java:3499-3513）
 * 除阵营外还检查 `attackMode`、运输容器、`canAttackUnitType`、`canBeAttackedBy` 等；
 * 本模拟器只保留阵营（可配置谓词）+ 类别（飞行/水下/陆地）+ 距离过滤，其余由上层规则补充。
 *
 * @param isBuilding 目标是否为建筑（命中半径系数 0.8、最小 6；建筑伤害倍率）。源码判定 `instanceof BaseBuilding`
 *                   （Projectile.java:870, 891）。
 * @param hasShield  目标是否带盾（命中半径系数 1.1）。源码判定 `shield > 10.0f + damage`（Projectile.java:871, 892）。
 */
data class TargetCandidate(
    val id: String,
    val x: Float,
    val y: Float,
    val team: Int,
    val isFlying: Boolean = false,
    val isUnderwater: Boolean = false,
    val radius: Float = 6f,
    val hp: Float = 0f,
    val isBuilding: Boolean = false,
    val hasShield: Boolean = false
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
 * 瞄准校验字段（本线路补齐）：
 * - `canAttackMaxAngle` 炮塔朝向夹角容差，默认 5°（TurretConfig.java:215；OrderableUnit.java:3230,3242）
 * - `limitingRange`      最大攻击距离，默认 99999（TurretConfig.java:227,515；CustomUnit.java:1314,1337）
 * - `limitingMinRange`   最小攻击距离，-1 = 关闭（TurretConfig.java:229,517；CustomUnit.java:1321,1337）
 * - `limitingAngle`      车体朝向 + idleDir 的单侧扇区限制，-1 = 关闭（TurretConfig.java:233,516；CustomUnit.java:1344-1353）
 *
 * 说明：RWX 没有 `minAngle` / `maxAngle` 两个键；源码锥角限制是单侧 `limitingAngle`，本类不臆造 min/maxAngle。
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
    val shootDelayTicks: Float = -1f,
    val canAttackMaxAngle: Float = 5f,
    val limitingRange: Float = 99999f,
    val limitingMinRange: Float = -1f
)

/**
 * 投射物参数。键名对齐 `CustomProjectileTemplate.load`
 *（game/units/custom/CustomProjectileTemplate.java:43-338）与 `ProjectileTemplate`（game/ProjectileTemplate.java）。
 *
 * 既有字段：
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
 *
 * 本线路补齐字段（全部带默认值，保旧调用）：
 * - `instant`               瞬发（模板:121；Projectile.java:75,1086-1089,1133-1143）：不位移，直接命中活动目标
 * - `delayedStartTimer`     延迟启动 tick（模板:77；Projectile.java:39,787-792）：倒计时期间不移动/转向/扣寿命
 * - `gravity`               模板 `gravity`（模板:119；Projectile.java:956-959）：posZ 直接递减
 * - `trueGravity`           模板 `trueGravity`（模板:120；Projectile.java:960-962）：velocityZ 递减
 * - `ballistic`             弹道导弹标记（模板:142；Projectile.java:188,974-995,1537）
 * - `explodesOnTimerEnd`    寿命结束爆炸（模板:227；Projectile.java:135,1090）
 * - `startZ` / `velocityZ` 初始高度 / 初始竖向速度（Projectile.java:67,1498；模板:116）
 * - `damageToBuildings`     建筑伤害倍率（Projectile.java:141,324-326；映射模板 buildingDamageMultiplier，CustomUnit.java:1504）
 * - `damageToAir`           飞行伤害倍率（Projectile.java:143,327-329；模板无直连 ini 键，默认 1）
 * - `shieldDamageMultiplier`      护盾受击倍率（Projectile.java:145,1612；映射模板 shieldDamageMultiplier，CustomUnit.java:1505）
 * - `shieldDeflectionMultiplier`  护盾溢出/衰减倍率（Projectile.java:147,1614,1622；映射模板 shieldDeflectionMultiplier，CustomUnit.java:1506）
 * - `hullDamageMultiplier`        血量(船体)倍率（Projectile.java:149,1626；映射模板 hullDamageMultiplier，CustomUnit.java:1507）
 * - `armourIgnore`          穿甲值（Projectile.java:151,4365；模板:235；CustomUnit.java:1508）
 * - `tags`                  投射物标签（Projectile.java:1575；模板:252），供拦截匹配；拦截本体未实现（见文件末「未支持项」）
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
    val friendlyFire: Boolean = false,
    val instant: Boolean = false,
    val delayedStartTimer: Float = 0f,
    val gravity: Float = 0f,
    val trueGravity: Float = 0f,
    val ballistic: Boolean = false,
    val explodesOnTimerEnd: Boolean = false,
    val startZ: Float = 0f,
    val velocityZ: Float = 0f,
    val damageToBuildings: Float = 1f,
    val damageToAir: Float = 1f,
    val shieldDamageMultiplier: Float = 1f,
    val shieldDeflectionMultiplier: Float = 1f,
    val hullDamageMultiplier: Float = 1f,
    val armourIgnore: Float = 0f,
    val tags: String? = null,
    // 视觉字段（CPT:81-220）：投射物影子 / 染色 / 光照 / 拖尾
    val shadowImage: String? = null,
    val shadowFrame: Int = -1,
    val color: Int? = null,
    val teamColorRatio: Float = 0f,
    val lightSize: Float = 0f,
    val lightColor: Int? = null,
    val trailEffect: String? = null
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
// 武器系统（索敌 / 瞄准 / 开火 / 冷却）
// ---------------------------------------------------------------------------

/**
 * 瞄准校验结果。`ok=false` 时 `reason` 给出源码对应规则（供模拟器日志/UI 展示，不做兜底开火）。
 *
 * @param distance 到目标距离（px）
 * @param angleDiff 炮塔朝向与目标方向的夹角（度），limitingAngle 失败时为扇区夹角
 */
data class AimCheck(
    val ok: Boolean,
    val reason: String? = null,
    val distance: Float = 0f,
    val angleDiff: Float = 0f
)

/**
 * 武器系统：索敌、瞄准校验、可否开火、开火生成投射物、冷却递减。
 * 依据：`OrderableUnit.updateAttackTargeting`（3168-3281）、`advanceMovementLevelTowardTarget`（3288-3336）、
 * `CustomUnit.fireTurretAt`（1386-1406）、`CustomUnit.fireTurretProjectile`（1595-1686）。
 *
 * @param isEnemy 敌我判定谓词，默认 `a != b`（保旧行为）。源码 `PlayerTeam.isEnemyTeam`（PlayerTeam.java:1328-1330）
 * 同 teamColorId 不算敌人、TEAM_ALL 为共享；本模拟器无 teamColorId/TEAM_ALL 概念，由上层按需注入谓词。
 */
class WeaponSystem(
    val params: WeaponParams,
    val isEnemy: (Int, Int) -> Boolean = { a, b -> a != b }
) {

    /** 索敌：阵营不同 + 类别可攻击 + 在 maxAttackRange 内，返回最近目标；无则 null。旧签名保留。 */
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
            if (!isEnemy(selfTeam, c.team)) continue // 源码为 isEnemyTeam；同盟/中立简化由谓词决定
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

    /**
     * 瞄准校验：距离窗（limitingRange / limitingMinRange）+ 车体扇区（limitingAngle）+ 炮塔夹角（canAttackMaxAngle）。
     * 供自动开火与手动开火共用；校验不过不开火（不在 fire 内部做静默兜底）。
     *
     * 依据：
     * - 距离：`CustomUnit.canTurretAttackLocation`（CustomUnit.java:1313-1327）、`canTurretAttackTarget`（1336-1339）
     * - 扇区：`CustomUnit.canTurretAttackTarget`（1344-1353），基准 = 车体朝向 + idleDir（联动炮塔除外）
     * - 夹角：`OrderableUnit` 仅当剩余转角 < `canAttackMaxAngle` 才激活炮塔（OrderableUnit.java:3230, 3242；默认 5°，TurretConfig.java:215）
     */
    fun checkAim(
        state: TurretState,
        turret: TurretParams,
        selfX: Float,
        selfY: Float,
        selfHeadingDeg: Float,
        targetX: Float,
        targetY: Float
    ): AimCheck {
        val dist = sqrt(distanceSq(selfX, selfY, targetX, targetY))

        if (turret.limitingRange < 99999f && dist > turret.limitingRange) {
            return AimCheck(false, "超出 limitingRange", dist)
        }
        if (turret.limitingMinRange > 0f && dist < turret.limitingMinRange) {
            return AimCheck(false, "小于 limitingMinRange", dist)
        }

        val aimAngle = angleBetweenPoints(selfX, selfY, targetX, targetY)

        // limitingAngle：车体朝向 + idleDir 的单侧扇区（-1 / null = 关闭）
        val sectorLimit = turret.limitingAngle
        if (sectorLimit != null && sectorLimit >= 0f) {
            val sectorBase = normalizeAngleDeg(selfHeadingDeg + turret.idleDir)
            val sectorDiff = abs(rotateTowardsAngle(sectorBase, aimAngle, 360f))
            if (sectorDiff > sectorLimit) {
                return AimCheck(false, "超出 limitingAngle 扇区", dist, sectorDiff)
            }
        }

        val angleDiff = abs(normalizeAngleDeg(aimAngle - state.angleDeg))
        if (angleDiff > turret.canAttackMaxAngle) {
            return AimCheck(false, "炮塔未对准（canAttackMaxAngle）", dist, angleDiff)
        }
        return AimCheck(true, distance = dist, angleDiff = angleDiff)
    }

    /**
     * 开火前综合校验：武器/炮塔可用、阵营为敌、类别可攻击、攻击距离内、瞄准通过。
     * 手动指令与自动索敌走同一入口，避免手动 fire 绕过瞄准。
     */
    fun canFireAt(
        state: TurretState,
        turret: TurretParams,
        selfX: Float,
        selfY: Float,
        selfHeadingDeg: Float,
        selfTeam: Int,
        target: TargetCandidate
    ): Boolean {
        if (!params.canAttack || !turret.canShoot) return false
        if (!isEnemy(selfTeam, target.team)) return false
        if (!canHitCategory(target)) return false
        val rangeSq = distanceSq(selfX, selfY, target.x, target.y)
        if (rangeSq > params.maxAttackRange * params.maxAttackRange) return false
        return checkAim(state, turret, selfX, selfY, selfHeadingDeg, target.x, target.y).ok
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
     * @param aimTarget 若提供，开火前必须通过 `canFireAt` 瞄准/阵营/类别/距离校验，不过则返回 null（不绕过瞄准）。
     * @param ownerTeam 仅在 `aimTarget` 提供时用于阵营校验。
     * @return 生成的投射物；炮塔未关联到有效投射物、或瞄准未通过时返回 null（不臆造默认弹道）。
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
        tick: Long,
        aimTarget: TargetCandidate? = null,
        ownerTeam: Int = Int.MIN_VALUE
    ): WeaponProjectile? {
        if (aimTarget != null) {
            if (!canFireAt(state, turret, unitX, unitY, unitHeadingDeg, ownerTeam, aimTarget)) return null
        }
        val projectile = params.projectiles[turret.projectileIndex] ?: return null
        val barrelY = if (turret.barrelY != 0f) turret.barrelY else params.turretSize

        val (baseX, baseY) = turretWorldPos(unitX, unitY, unitHeadingDeg, turret.x, turret.y)
        val c = cos(Math.toRadians(state.angleDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(state.angleDeg.toDouble())).toFloat()
        val muzzleX = baseX + c * barrelY - s * turret.barrelX
        val muzzleY = baseY + s * barrelY + c * turret.barrelX

        // 冷却重置（首发：初始 cooldown=0 可立即开火，开火后进入完整冷却）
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
            fliesToPosition = projectile.targetGround,
            posZ = projectile.startZ,
            velocityZ = projectile.velocityZ,
            delayTimer = projectile.delayedStartTimer
        )
    }

    /** 冷却按 tick 递减，对齐 `OrderableUnit.update` 中 `movementLevels[i].rotation = moveTowardsZero(rotation, f)`（OrderableUnit.java:901-904）。 */
    fun stepCooldowns(states: List<TurretState>, dt: Float = 1f) {
        for (state in states) {
            if (state.cooldownTicks != 0f) {
                state.cooldownTicks = max(0f, moveTowards(0f, state.cooldownTicks, dt))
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
 * - `posZ` / `velocityZ` ← posZ / velocityZ（Projectile.java:67,199-201）
 * - `delayTimer` ← initialDelay（Projectile.java:39,787-792）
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
    var dead: Boolean = false,
    var posZ: Float = 0f,
    var velocityZ: Float = 0f,
    var delayTimer: Float = 0f
)

/** 单步推进结果：直接命中目标与伤害、范围命中列表、是否爆炸/寿命耗尽。 */
data class WeaponProjectileStep(
    val projectile: WeaponProjectile,
    val directHit: TargetCandidate? = null,
    val directDamage: Float = 0f,
    val areaHits: List<TargetCandidate> = emptyList(),
    val areaDamage: Float = 0f,
    val exploded: Boolean = false,
    val expired: Boolean = false,
    val delayedActive: Boolean = false
)

/** 投射物碰撞半径（源码 `Projectile.update` 命中判定默认 f34=6.0f，Projectile.java:1068）。 */
const val PROJECTILE_HIT_RADIUS = 6f

/**
 * 投射物步进器：延迟启动 / 追踪转向 / 速度收敛 / 位移（扫掠命中）/ 命中判定 / 范围伤害 / 寿命结束。
 * 依据：`Projectile.update`（Projectile.java:766-1127）、`applySplashDamageToUnit`（1568-1616）、
 * `damageUnitWithSplash`（1619-1636）。
 *
 * 简化点（注释标明）：
 * - 弹道顶点/高低空交错（ballistic minHeight/maxHeight/reachedApex，Projectile.java:964-995）不模拟；
 *   仅保留 posZ/velocityZ/gravity/trueGravity 的竖向积分。
 * - 高度命中过滤（f4 = 目标 posZ - 投射物 posZ，Projectile.java:1082, 1591-1600）在 2D 模拟器中不判定。
 * - 源码命中判定本身是「当前点 → 目标圆」判定（Projectile.java:1082）；本模拟器额外用「上一位置→新位置」线段
 *   与目标圆求最近距离（扫掠），防止高速投射物单 tick 穿透目标。
 * - 范围伤害衰减公式保留源码的 `(1 - dist/explosionRadius) + 0.1`，封顶 1；`fullSplashDamage` 时全额。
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

        // 延迟启动（Projectile.java:787-792）：倒计时期间提前返回，不移动/不转向/不扣寿命；
        // 结束后才进入主流程（源码 797-802 的 onCreate 派生投射物不模拟）。
        if (p.delayTimer > 0f) {
            p.delayTimer = max(0f, moveTowards(0f, p.delayTimer, dt))
            if (p.delayTimer > 0f) {
                return WeaponProjectileStep(p, delayedActive = true)
            }
        }

        // 寿命递减（Projectile.java:803）
        p.lifeTicks = max(0f, moveTowards(0f, p.lifeTicks, dt))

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

        val prevX = p.x
        val prevY = p.y
        val stepLen = speed * dt

        // 瞬发（Projectile.java:948, 1086-1089, 1133-1143）：不做水平位移；命中在当前位置结算。
        if (!p.params.instant) {
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.traveled += stepLen

            // 竖向积分（Projectile.java:951-962）：velocityZ 初速；gravity 直接递减 posZ；trueGravity 递减 velocityZ。
            if (p.velocityZ != 0f) {
                p.posZ += p.velocityZ * dt
            }
            if (p.posZ > 0f) {
                if (p.params.gravity != 0f) p.posZ -= p.params.gravity * dt
                if (p.params.trueGravity != 0f) p.velocityZ -= p.params.trueGravity * dt
            }
        }

        // 命中判定：瞬发直接命中活动目标；普通投射物按扫掠线段判定
        val directHit = if (p.params.instant) {
            findInstantHit(p, targets)
        } else {
            findSweptHit(p, prevX, prevY, targets)
        }

        var directDamage = 0f
        val areaHits = mutableListOf<TargetCandidate>()
        var areaDamage = 0f
        var exploded = false

        if (directHit != null) {
            directDamage = effectiveDirectDamage(p, directHit)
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
            // 既有实现保留 targetGround 终点爆炸；源码字段为 explodesOnTimerEnd，二者任一满足即爆炸。
            if (p.params.areaRadius > 0f && p.params.areaDamage != 0f &&
                (p.params.targetGround || p.params.explodesOnTimerEnd)
            ) {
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

    /** 命中半径（Projectile.java:1068-1077）：默认 6；建筑 max(6, 0.8r)；带盾 1.1r（盾条件覆盖建筑）。 */
    private fun hitRadius(c: TargetCandidate): Float {
        return when {
            c.hasShield -> c.radius * 1.1f
            c.isBuilding -> max(PROJECTILE_HIT_RADIUS, c.radius * 0.8f)
            else -> PROJECTILE_HIT_RADIUS
        }
    }

    /**
     * 扫掠命中：线段 (prevX,prevY) → (x,y) 与目标圆求最近距离，≤ 半径即命中（防高速穿透）。
     * 源码本身为当前点判定（Projectile.java:1082）；线段扫掠为本模拟器的增强实现。
     * 返回距离最近的存活目标。
     */
    private fun findSweptHit(
        p: WeaponProjectile,
        prevX: Float,
        prevY: Float,
        targets: List<TargetCandidate>
    ): TargetCandidate? {
        var best: TargetCandidate? = null
        var bestSq = Float.MAX_VALUE
        for (c in targets) {
            if (c.hp <= 0f) continue
            val radius = hitRadius(c)
            val near = nearestOnSegment(prevX, prevY, p.x, p.y, c.x, c.y)
            val sq = distanceSq(near.first, near.second, c.x, c.y)
            if (sq <= radius * radius && sq < bestSq) {
                bestSq = sq
                best = c
            }
        }
        return best
    }

    /** 瞬发命中：源码直接命中 targetUnit（Projectile.java:1086-1089）；固定点瞬发不主动选单位（1134-1138 仅记落点）。 */
    private fun findInstantHit(p: WeaponProjectile, targets: List<TargetCandidate>): TargetCandidate? {
        if (p.targetId == null) return null
        return targets.firstOrNull { it.id == p.targetId && it.hp > 0f }
    }

    /** 直接命中伤害倍率（Projectile.java:324-329）：建筑/飞行类别倍率相乘。 */
    private fun effectiveDirectDamage(p: WeaponProjectile, target: TargetCandidate): Float {
        var d = p.params.directDamage
        if (target.isBuilding) d *= p.params.damageToBuildings
        if (target.isFlying) d *= p.params.damageToAir
        return d
    }

    /** 线段上离圆心最近的点，返回 (x, y)。 */
    private fun nearestOnSegment(
        ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float
    ): Pair<Float, Float> {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        var t = if (lenSq <= 1e-9f) 0f else ((cx - ax) * dx + (cy - ay) * dy) / lenSq
        t = t.coerceIn(0f, 1f)
        return ax + dx * t to ay + dy * t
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
// 单位武器状态（血量 / 护盾 / 护甲 / 残骸）
// ---------------------------------------------------------------------------

/**
 * 单位武器侧运行状态：炮塔列表 + 血量 + 护盾 + 护甲 + 死亡/残骸标记。
 * 残骸语义：hp ≤ 0 → dead=true 且 wreckReady=true；视觉层随后换 `image_wreak`，本模拟器不持有图片。
 *
 * 伤害结算顺序（对齐源码）：
 * 1. 护甲抵扣（`CustomUnit.applyDamage`，CustomUnit.java:4362-4374）：armour - armourIgnore，保底 armourMinDamageToKeep；
 * 2. 护盾吸收（`BaseUnit.applyDamage`，BaseUnit.java:1611-1624）：护盾先按 shieldDamageMultiplier 承伤，
 *    溢出部分按 shieldDeflectionMultiplier 衰减后交给血量；
 * 3. 血量扣除（BaseUnit.java:1625-1637）：剩余伤害乘 hullDamageMultiplier 后扣 currentHealth。
 *
 * 未复刻：源码护盾仅在 `energy == 0` 时吸收（BaseUnit.java:1611），本模拟器无能量模型，shield>0 即吸收；
 * 源码护甲/护盾/血量的类型倍率走 `DamageRegistry`（mod 注册表，不在本次逆向树内），此处暴露的是模板直连字段。
 */
data class WeaponUnitState(
    val turrets: List<TurretState>,
    var hp: Float,
    var dead: Boolean = false,
    var wreckReady: Boolean = false,
    var maxShield: Float = 0f,
    var shield: Float = 0f,
    var armour: Float = 0f,
    var armourMinDamageToKeep: Float = 1f
) {
    /** 承受伤害（旧重载，无类型/护甲上下文），返回本次实际扣除的血量。 */
    fun applyDamage(amount: Float): Float = applyDamage(
        amount = amount,
        damageType = null,
        armourIgnore = 0f,
        buildingMult = 1f,
        airMult = 1f,
        shieldMult = 1f,
        shieldDeflectMult = 1f,
        hullMult = 1f
    )

    /**
     * 承受伤害（带类型/护甲上下文）。
     *
     * @param damageType 预留伤害类型标识；本次逆向树内无伤害类型枚举（类型倍率在 DamageRegistry，未随附），保留参数供上层扩展。
     * @param armourIgnore 穿甲值（投射物 armourIgnore，Projectile.java:151；CustomUnit.java:1508）。
     * @param buildingMult / airMult 建筑/飞行伤害倍率（Projectile.java:324-329）。
     * @param shieldMult 护盾承伤倍率（Projectile.java:145,1612）。
     * @param shieldDeflectMult 护盾溢出/衰减倍率（Projectile.java:147,1614,1622）。
     * @param hullMult 血量(船体)倍率（Projectile.java:149,1626）。
     * @return 本次实际扣除的血量；护盾吸收部分不计入返回值（对齐旧重载语义）。
     */
    fun applyDamage(
        amount: Float,
        damageType: String? = null,
        armourIgnore: Float = 0f,
        buildingMult: Float = 1f,
        airMult: Float = 1f,
        shieldMult: Float = 1f,
        shieldDeflectMult: Float = 1f,
        hullMult: Float = 1f
    ): Float {
        if (dead || amount <= 0f) return 0f

        var f = amount * buildingMult * airMult
        if (f <= 0f) return 0f

        // 护甲抵扣（CustomUnit.java:4362-4374）
        if (armour > 0f && f > armourMinDamageToKeep) {
            val armourEffective = (armour - armourIgnore).coerceAtLeast(0f)
            f -= armourEffective
            if (f < armourMinDamageToKeep) f = armourMinDamageToKeep
        }

        // 护盾先吸收（BaseUnit.java:1611-1624）
        if (shield > 0f) {
            val shieldHit = f * shieldMult
            if (shield < shieldHit) {
                f -= shield * shieldDeflectMult
                shield = 0f
            } else {
                shield -= shieldHit
                f -= f * shieldDeflectMult
            }
            if (f < 0f) f = 0f
        }

        // 扣血（BaseUnit.java:1625-1637）
        val hull = f * hullMult
        val applied = hull.coerceAtMost(hp)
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
