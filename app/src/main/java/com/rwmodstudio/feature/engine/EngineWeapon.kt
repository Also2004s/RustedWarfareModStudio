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
    val hasShield: Boolean = false,
    /** 目标当前高度 z（Projectile.java:864 f3 = targetUnit.posZ；命中高度差 f4 = f3 - posZ，1082）。 */
    val posZ: Float = 0f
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
    // ---- 充能（warmup）：对齐 OrderableUnit.advanceMovementLevelTowardTarget:3288-3336、
    // CustomUnit.getTurretWarmup/CallDownRate/NoReset/ShootDelayTransfer:2806-2829、TurretConfig.java:195-205,384-398 ----
    /** 充能所需 tick 数；0 = 无充能。源码 `UnitMovementData.speed` 向 `warmup` 累积。 */
    val warmup: Float = 0f,
    /** 开火后不清零充能进度（源码 warmupNoReset，TurretConfig.java:205,392-394）。 */
    val warmupNoReset: Boolean = false,
    /** 脱离目标后充能进度回落到 0 的速率（tick/tick，默认 4，TurretConfig.java:197,388-390）。 */
    val warmupCallDownRate: Float = 4f,
    /** 开火冷却中按剩余充能占比抵扣的量（负值方向；warmup=0 或 0 时不抵扣，CustomUnit.java:2826-2829）。 */
    val warmupShootDelayTransfer: Float = 0f,
    val canAttackMaxAngle: Float = 5f,
    val limitingRange: Float = 99999f,
    val limitingMinRange: Float = -1f,
    // ---- 拦截/反导配置（ProjectileInterceptorHook.java:39-69；TurretConfig.java:143,235-239,539-545） ----
    /** 可拦截的来袭投射物标签（逗号分隔，AnimationSet/AnimationTag 匹配）；null = 本炮塔不拦截。 */
    val interceptTags: String? = null,
    /** 来袭投射物距本单位上限（默认 2000，TurretConfig.java:237）。 */
    val interceptUnderDistance: Float = 2000f,
    /** 仅拦截高度高于此值的投射物（默认 -999，TurretConfig.java:239）。 */
    val interceptOverHeight: Float = -999f,
    /** 仅拦截「目标点在地面」的来袭投射物距本单位上限（-1 = 不限制，TurretConfig.java:235）。 */
    val interceptTargetingGroundUnderDistance: Float = -1f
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
 * - `shieldDamageMultiplier`      护盾承伤倍率（Projectile.java:145,1612；源码实例字段 `targetDamageMultiplier`，CustomUnit.java:1505）
 * - `shieldDeflectionMultiplier`  护盾溢出/衰减倍率（Projectile.java:147,1614,1622；源码实例字段 `splashDamageMultiplier`，CustomUnit.java:1506；ini 历史拼写 shieldDefectionMultiplier）
 * - `hullDamageMultiplier`        血量(船体)倍率（Projectile.java:149,1626；源码实例字段 `globalDamageMultiplier`，CustomUnit.java:1507）
 * - `armourIgnore`          穿甲值（Projectile.java:151,4365；模板:235；CustomUnit.java:1508）
 * - `tags`                  投射物标签（Projectile.java:1575；模板:252），供拦截匹配；拦截判定/开火/销毁见 `WeaponSystem.findInterceptTarget` / `fireInterceptor`
 *
 * 伤害倍率结算顺序（对齐源码，便于核对调用链）：
 * 1. `dealProjectileDamage`（Projectile.java:310-345）：先 DamageRegistry 命中率/无敌判定，再按 damageToBuildings/damageToAir 类别倍率相乘；
 * 2. `CustomUnit.applyDamage`（CustomUnit.java:4362-4374）：护甲抵扣 armour - armourIgnore，保底 armourMinDamageToKeep；
 * 3. `BaseUnit.applyDamage`（BaseUnit.java:1611-1637）：护盾按 shieldDamageMultiplier 承伤，溢出按 shieldDeflectionMultiplier 衰减，剩余乘 hullDamageMultiplier 扣血。
 * 本步进器 `effectiveDirectDamage` 仅完成第 1 步的类别倍率；护盾/护甲/血量倍率由 `WeaponUnitState.applyDamage` 完成，调用方不得把已含类别倍率的伤害再次乘 building/air 倍率。
 */
/**
 * 派生投射物规格（命中/爆炸/寿命结束时由父投射物生成）。
 * 对齐源码 `UnitSpawnEntry`（game/units/custom/UnitSpawnEntry.java:7-33）与
 * `spawnProjectilesOnCreate/Explode/EndOfLife`（ProjectileTemplate.java:80-84；CPT:167-169）：
 * 引用目标投射物模板，携带相对偏移、数量、触发概率与伤害倍率；父投射物 `depth+1`、
 * `parentProjectile = 父`（Projectile.java:800,1179,1520）。
 *
 * 本模拟器无模板名称解析注册表：[reference] 仅作标识，由上层映射到具体 `ProjectileParams`。
 */
data class DerivedProjectileSpec(
    val reference: String,
    val count: Int = 1,
    val spawnChance: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val offsetHeight: Float = 0f,
    val offsetDir: Float = 0f,
    val damageMultiplier: Float = 1f
)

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
    /** 距目标 <15px（距离²<225）时改用的追踪角速度（°/tick），<0 表示不启用（Projectile.java:910-913；CPT:175；ProjectileTemplate.java:170）。 */
    val turnSpeedWhenNear: Float = -1f,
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
    /** 初始竖向速度 ← 模板 `initialUnguidedSpeedHeight`（CPT:116；CustomUnit.java:1498）。 */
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
    val trailEffect: String? = null,
    // ---- 弹道高度 / 高低空过滤（Projectile.java:131-133,188-194,1591-1600） ----
    /** 弹道顶点区间（默认 minHeight 40 / maxHeight 60，Projectile.java:298-299）。 */
    val minHeight: Float = 40f,
    val maxHeight: Float = 60f,
    /** 仅命中与自身高度同层的目标（Projectile.java:133,1594-1597：空中 ⇔ hitZ≥5）；源码实例默认 true（Projectile.java:290）。 */
    val matchesTargetAltitude: Boolean = true,
    /** 不命中飞行目标（Projectile.java:131,1598-1599）。 */
    val excludesAir: Boolean = false,
    /** 可命中水下/下潜目标（Projectile.java:129,1591-1593）。 */
    val canHitSubmerged: Boolean = false,
    /** 仅伤害敌方（Projectile.java:125,1584-1585）。 */
    val damageEnemiesOnly: Boolean = false,
    // ---- 命中去重 / 地形 / 拦截链接（Projectile.java:153-161,24,161） ----
    /** 记录已命中单位，防止同一目标被重复结算（Projectile.java:153,1575,1630-1634）。 */
    val trackHitUnits: Boolean = false,
    /** 与不可通行地形/地形阻挡碰撞（Projectile.java:161,1109-1114）。 */
    val collidesWithTerrain: Boolean = false,
    /** 被本投射物拦截时，父（来袭）投射物仅清零寿命而非引爆（ProjectileTemplate.java:24；Projectile.java:1249-1253）。 */
    val killParentOnHit: Boolean = false,
    /** 伤害类型标识（透传；类型倍率表在外部 DamageRegistry，本反编译树内缺失，见回报）。 */
    val damageType: String? = null,
    // ---- 派生投射物（ProjectileTemplate.java:80-84；CPT:167-169） ----
    val spawnOnCreate: List<DerivedProjectileSpec> = emptyList(),
    val spawnOnExplode: List<DerivedProjectileSpec> = emptyList(),
    val spawnOnEndOfLife: List<DerivedProjectileSpec> = emptyList(),
    // ---- 视觉透传（S2/U2 快照需要）----
    val beamImage: String? = null,
    val beamImageStart: String? = null,
    val beamImageEnd: String? = null,
    val beamImageStartRotated: Boolean = false,
    val beamImageEndRotated: Boolean = false,
    val beamImageOffsetRate: Float = 0f,
    val trailEffectRate: Float = 0f,
    val glowScale: Float = 0f,
    val textureType: Int = 0,
    val frameWidth: Int = -1,
    val frameHeight: Int = -1,
    val frameColumns: Int = 0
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
    var recoil: Float = 0f,
    /** 充能进度（tick），对齐源码 `UnitMovementData.speed`；warmup=0 时恒为 0。 */
    var warmupProgress: Float = 0f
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

    /**
     * 反导索敌：从来袭投射物中选出可拦截的最近目标（`ProjectileInterceptorHook.interceptProjectiles`，46-69）。
     * 条件（Hook:59，按源码顺序）：
     * 1. 来袭投射物带标签（animationSet != null）；
     * 2. 高度 posZ > interceptOverHeight；
     * 3. 标签相交；
     * 4. 距本单位 < interceptUnderDistance；
     * 5. 距落点 targetX/Y < interceptTargetingGroundUnderDistance（-1 = 不限制）；
     * 6. 来源为空或非同盟、不同队；
     * 7. 寿命 > 0；8. 尚无其他投射物以其为父（hasInterceptor）。
     * 选中后由 [fireInterceptor] 锁定并生成拦截者；上层也可直接调用 [markIntercepted]。
     */
    fun findInterceptTarget(
        selfX: Float,
        selfY: Float,
        selfTeam: Int,
        turret: TurretParams,
        incoming: List<WeaponProjectile>
    ): WeaponProjectile? {
        if (turret.interceptTags == null) return null
        var best: WeaponProjectile? = null
        var bestSq = Float.MAX_VALUE
        for (q in incoming) {
            if (q.dead || q.lifeTicks <= 0f) continue
            if (q.intercepted) continue
            if (q.params.tags == null) continue
            if (q.posZ < turret.interceptOverHeight) continue
            if (!ProjectileStepper.tagsIntersects(turret.interceptTags, q.params.tags)) continue
            val dSq = distanceSq(selfX, selfY, q.x, q.y)
            if (dSq > turret.interceptUnderDistance * turret.interceptUnderDistance) continue
            val groundGate = turret.interceptTargetingGroundUnderDistance
            if (groundGate >= 0f) {
                val gSq = distanceSq(selfX, selfY, q.targetX, q.targetY)
                if (gSq > groundGate * groundGate) continue
            }
            if (!isEnemy(selfTeam, q.ownerTeam)) continue
            if (hasInterceptor(incoming, q)) continue
            if (dSq < bestSq) {
                bestSq = dSq
                best = q
            }
        }
        return best
    }

    /** 对齐 `ProjectileInterceptorHook.hasInterceptor:72-82`：是否已有其他投射物以 q 为父（即已被拦截者锁定）。 */
    private fun hasInterceptor(all: List<WeaponProjectile>, q: WeaponProjectile): Boolean =
        all.any { it !== q && it.parentProjectile === q }

    /** 锁定已选中的来袭投射物（hook 59 `hasInterceptor` 语义）。 */
    fun markIntercepted(q: WeaponProjectile) {
        q.intercepted = true
    }

    /**
     * 反导开火：选中可拦截目标后，向来袭投射物位置生成拦截者（Hook:63-68）。
     * 对齐源码：`payTurretCost`（本模拟器无费用模型，跳过）→ `fireTurretProjectile` →
     * `fliesToPosition = true`、`parentProjectile = 来袭目标`。拦截者瞄准来袭目标当前位置，
     * 命中/撞地/寿命结束后由步进器销毁父投射物（Projectile.java:1248-1255）。
     *
     * @return 生成的拦截者；无可拦截目标、或炮塔投射物未配置时返回 null（不臆造弹道）。
     */
    fun fireInterceptor(
        state: TurretState,
        turret: TurretParams,
        unitX: Float,
        unitY: Float,
        unitHeadingDeg: Float,
        selfTeam: Int,
        incoming: List<WeaponProjectile>,
        ownerId: String,
        tick: Long
    ): WeaponProjectile? {
        val target = findInterceptTarget(unitX, unitY, selfTeam, turret, incoming) ?: return null
        val child = fire(
            state = state,
            turret = turret,
            unitX = unitX,
            unitY = unitY,
            unitHeadingDeg = unitHeadingDeg,
            targetX = target.x,
            targetY = target.y,
            ownerId = ownerId,
            tick = tick,
            aimTarget = null,
            ownerTeam = selfTeam
        ) ?: return null
        child.parentProjectile = target
        child.fliesToPosition = true
        child.targetId = null
        child.targetX = target.x
        child.targetY = target.y
        markIntercepted(target)
        return child
    }

    /**
     * 是否可开火：武器可攻击、炮塔可射击、冷却归零、充能已满。
     * 冷却语义见 advanceMovementLevelTowardTarget:3308；充能门禁见 3295-3306,3313-3322。
     */
    fun canFire(state: TurretState, turret: TurretParams): Boolean {
        if (!params.canAttack || !turret.canShoot || state.cooldownTicks > 0f) return false
        if (turret.warmup > 0f && state.warmupProgress < turret.warmup) return false
        return true
    }

    /**
     * 推进充能进度。对齐 `OrderableUnit.advanceMovementLevelTowardTarget:3295-3306`（接敌累积）
     * 与 `updateAttackTargeting:3277-3279`（脱离目标按 callDownRate 回落）。
     *
     * @param engaged 本 tick 是否有有效目标（接敌 = 充能；无目标 = 回落）。
     */
    fun stepWarmup(state: TurretState, turret: TurretParams, engaged: Boolean, dt: Float = 1f) {
        if (turret.warmup <= 0f) {
            state.warmupProgress = 0f
            return
        }
        state.warmupProgress = if (engaged) {
            minOf(turret.warmup, state.warmupProgress + dt)
        } else {
            maxOf(0f, state.warmupProgress - turret.warmupCallDownRate * dt)
        }
    }

    /**
     * 开火：从炮口位置沿炮塔朝向生成投射物，并把该炮塔冷却重置为开火间隔。
     *
     * 冷却重置：源码 `advanceMovementLevelTowardTarget:3324` 设 `rotation = getAttackDelay(i) + warmupTransfer`；
     * `getAttackDelay` = 炮塔 shootDelay * shootDelayMultiplier（CustomUnit.java:2800-2802）。
     * 充能：开火后清零进度，除非 `warmupNoReset`（OrderableUnit.java:3325-3327）；
     * `warmupShootDelayTransfer` 按剩余充能占比抵扣冷却（CustomUnit.java:2826-2829）。
     * 炮塔 `delay` 缺省时回退攻击级 `shootDelayTicks`。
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
        val baseDelay = if (turret.shootDelayTicks >= 0f) turret.shootDelayTicks else params.shootDelayTicks.toFloat()
        // warmupShootDelayTransfer：仅 warmup>0 且配置了转移量时，按当前充能占比抵扣（CustomUnit.java:2826-2829）
        val transfer = if (turret.warmup > 0f && turret.warmupShootDelayTransfer != 0f) {
            -turret.warmupShootDelayTransfer * (state.warmupProgress / turret.warmup)
        } else 0f
        state.cooldownTicks = maxOf(0f, baseDelay + transfer)
        // 充能进度：warmupNoReset 保留，否则开火后清零（OrderableUnit.java:3325-3327）
        if (!turret.warmupNoReset) state.warmupProgress = 0f

        val angle = state.angleDeg
        // 未制导初速分量（CPT:117-118；CustomUnit.java:1499-1500）：guided 速度向量 + offsetX/Y 世界分量
        val vx = c * projectile.speed + projectile.offsetX
        val vy = s * projectile.speed + projectile.offsetY

        return WeaponProjectile(
            id = tick.toInt(),
            ownerId = ownerId,
            ownerTeam = ownerTeam,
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
            delayTimer = projectile.delayedStartTimer,
            targetZ = 0f,
            unguidedX = projectile.offsetX,
            unguidedY = projectile.offsetY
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
    var ownerTeam: Int = 0,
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
    var delayTimer: Float = 0f,
    var targetZ: Float = 0f,
    /** 未制导初速世界分量（模板 initialUnguidedSpeedX/Y，CPT:117-118；CustomUnit.java:1499-1500 写入 velocityX/Y）。 */
    var unguidedX: Float = 0f,
    var unguidedY: Float = 0f,
    /** 父投射物：被拦截时指向来袭目标（Projectile.java:55,874-881,1248-1255）。 */
    var parentProjectile: WeaponProjectile? = null,
    /** 已命中单位 id 集合（Projectile.java:155,1575,1631-1634）。 */
    val hitUnits: MutableSet<String> = mutableSetOf(),
    /** 派生深度（Projectile.java:180,800 depth+1）。 */
    var depth: Int = 0,
    /** 弹道是否已过顶点（Projectile.java:194,981-988）。 */
    var reachedApex: Boolean = false,
    /** 已被其他拦截者锁定（ProjectileInterceptorHook.java:59,72-82 hasInterceptor）。 */
    var intercepted: Boolean = false,
    /** onCreate 派生是否已生成过（Projectile.java:797-801 仅首次进入主流程触发）。 */
    var onCreateSpawned: Boolean = false,
    /** 派生自哪条模板引用（上层注册表解析用；源码 CustomUnitProjectileReference.projectileName）。 */
    var spawnReference: String? = null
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
    val delayedActive: Boolean = false,
    /** 本 tick 生成的派生投射物（onCreate/onExplode/onEndOfLife）。 */
    val spawned: List<WeaponProjectile> = emptyList(),
    /** 是否撞地形/掩体停止（Projectile.java:1109-1114 z8）。 */
    val hitTerrain: Boolean = false,
    /** 本投射物作为拦截者命中时，被销毁的父（来袭）投射物 id。 */
    val interceptedParentId: String? = null
)

/** 投射物碰撞半径（源码 `Projectile.update` 命中判定默认 f34=6.0f，Projectile.java:1068）。 */
const val PROJECTILE_HIT_RADIUS = 6f

/**
 * 投射物步进器：延迟启动 / 追踪转向 / 速度收敛 / 位移（扫掠命中）/ 高度弹道 / 命中过滤 /
 * 命中去重 / 地形阻挡 / 派生投射物 / 拦截链接 / 范围伤害 / 寿命结束。
 * 依据：`Projectile.update`（Projectile.java:766-1127）、`applySplashDamageToUnit`（1568-1616）、
 * `damageUnitWithSplash`（1619-1636）、`ProjectileInterceptorHook`（46-69）。
 *
 * 实现要点：
 * - 高度弹道：gravity/trueGravity 竖向积分（955-962）；ballistic 先升至 maxHeight 顶点再俯冲到目标 Z（974-995）；
 *   非弹道竖向朝目标 Z 收敛（996-1006）。minHeight 仅作参数保留（源码 983-985 据此调整俯仰角，本 2D 模拟器不建模俯仰）。
 * - 高低空过滤：水下/空中/同层判定（1591-1600）；直接命中高度差容差 fAbs（1078-1082）。
 * - 命中去重：trackHitUnits 记录 hitUnits，同一目标不重复结算（153,1575,1630-1634）。
 * - 地形阻挡：collidesWithTerrain 时按传入的 `terrainPassable` 回调判定不可通行格（1109-1114）。
 * - 派生投射物：onCreate/onExplode/onEndOfLife 三个触发点（ProjectileTemplate.java:80-84；CPT:167-169）。
 * - 源码命中判定本身是「当前点 → 目标圆」判定（1082）；本模拟器额外用「上一位置→新位置」线段扫掠防穿透。
 * - 范围伤害衰减 `(1 - dist/explosionRadius) + 0.1` 封顶 1；`fullSplashDamage` 全额。
 */
object ProjectileStepper {

    fun stepProjectile(
        p: WeaponProjectile,
        dt: Float = 1f,
        targets: List<TargetCandidate>,
        terrainPassable: ((Float, Float) -> Boolean)? = null
    ): WeaponProjectileStep {
        if (p.dead) {
            return WeaponProjectileStep(p, expired = true)
        }

        val spawned = mutableListOf<WeaponProjectile>()

        // 延迟启动（Projectile.java:787-792）：倒计时期间提前返回，不移动/不转向/不扣寿命。
        if (p.delayTimer > 0f) {
            p.delayTimer = max(0f, moveTowards(0f, p.delayTimer, dt))
            if (p.delayTimer > 0f) {
                return WeaponProjectileStep(p, delayedActive = true)
            }
        }

        // onCreate 派生（Projectile.java:797-801）：延迟结束后首次进入主流程触发一次。
        if (!p.onCreateSpawned) {
            p.onCreateSpawned = true
            spawned += spawnDerived(p, p.params.spawnOnCreate)
        }

        // 寿命递减（Projectile.java:803）
        p.lifeTicks = max(0f, moveTowards(0f, p.lifeTicks, dt))

        // 追踪目标定位：活动目标 > 父（来袭）投射物 > 固定落点（Projectile.java:873-907）
        val activeTarget = targets.firstOrNull {
            it.id == p.targetId && it.hp > 0f && isAcceptable(p, it)
        }
        val parent = p.parentProjectile
        val aimX: Float
        val aimY: Float
        val aimZ: Float
        when {
            activeTarget != null -> {
                aimX = activeTarget.x
                aimY = activeTarget.y
                aimZ = activeTarget.posZ
            }
            parent != null -> {
                // 拦截者：持续瞄准父（来袭）投射物（Projectile.java:874-881）
                aimX = parent.x
                aimY = parent.y
                aimZ = parent.posZ
            }
            p.fliesToPosition -> {
                aimX = p.targetX
                aimY = p.targetY
                aimZ = p.targetZ
            }
            else -> {
                aimX = p.x
                aimY = p.y
                aimZ = p.posZ
            }
        }

        // 转向（Projectile.java:910-919）：turnSpeed>=0 限速追踪，<0 直接对准
        val targetAngle = if (activeTarget != null || parent != null || p.fliesToPosition) {
            angleBetweenPoints(p.x, p.y, aimX, aimY)
        } else {
            p.rotationDeg
        }
        // 距目标 <15px（距离²<225）时切换 turnSpeedWhenNear（Projectile.java:910-913）
        val nearSq = distanceSq(p.x, p.y, aimX, aimY)
        val effectiveTurn = if (p.params.turnSpeedWhenNear >= 0f && nearSq < 225f) {
            p.params.turnSpeedWhenNear
        } else {
            p.params.turnSpeed
        }
        if (effectiveTurn >= 0f) {
            p.rotationDeg = normalizeAngleDeg(
                p.rotationDeg + rotateTowardsAngle(p.rotationDeg, targetAngle, effectiveTurn * dt)
            )
        } else {
            p.rotationDeg = targetAngle
        }

        // 速度向 targetSpeed 收敛（Projectile.java:1009-1010）；guided 速度剔除未制导分量后再收敛
        var speed = hypot(p.vx - p.unguidedX, p.vy - p.unguidedY)
        if (p.params.targetSpeed > 0f) {
            speed = moveTowards(p.params.targetSpeed, speed, p.params.acceleration * dt)
        }
        val c = cos(Math.toRadians(p.rotationDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(p.rotationDeg.toDouble())).toFloat()
        p.vx = c * speed + p.unguidedX
        p.vy = s * speed + p.unguidedY

        val prevX = p.x
        val prevY = p.y
        val stepLen = speed * dt

        var hitTerrain = false
        // 瞬发（Projectile.java:948, 1086-1089, 1133-1143）：不做水平位移；命中在当前位置结算。
        if (!p.params.instant) {
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.traveled += stepLen
            integrateVertical(p, aimZ, speed, dt)

            // 地形/不可通行格阻挡（Projectile.java:1109-1114，z8）
            if (p.params.collidesWithTerrain && terrainPassable != null && !terrainPassable(p.x, p.y)) {
                hitTerrain = true
                p.dead = true
            }
        }

        // 命中判定：瞬发直接命中活动目标；普通投射物按扫掠线段判定
        val directHit = when {
            hitTerrain -> null
            p.params.instant -> findInstantHit(p, targets)
            else -> findSweptHit(p, prevX, prevY, targets)
        }

        var directDamage = 0f
        val areaHits = mutableListOf<TargetCandidate>()
        var areaDamage = 0f
        var exploded = false
        var interceptedParentId: String? = null

        if (directHit != null) {
            directDamage = effectiveDirectDamage(p, directHit)
            exploded = true
            p.dead = true
            registerHit(p, directHit)
            // 范围伤害：直接命中目标之外的其他单位
            if (p.params.areaRadius > 0f && p.params.areaDamage != 0f) {
                for (c in targets) {
                    if (c.id == directHit.id) continue
                    if (c.hp <= 0f) continue
                    if (!isAcceptable(p, c)) continue
                    if (!p.params.friendlyFire && c.team == ownerTeamOf(p, targets)) continue
                    if (p.params.damageEnemiesOnly && c.team == p.ownerTeam) continue
                    val dist = sqrt(distanceSq(p.x, p.y, c.x, c.y))
                    if (inAreaRadius(p.params, dist, c)) {
                        areaHits.add(c)
                        registerHit(p, c)
                    }
                }
                areaDamage = p.params.areaDamage
            }
            spawned += spawnDerived(p, p.params.spawnOnExplode)
        } else if (hitTerrain) {
            exploded = true
            spawned += spawnDerived(p, p.params.spawnOnExplode)
        } else if (p.lifeTicks <= 0f) {
            // 寿命耗尽：仅 explodesOnTimerEnd 触发终点爆炸（Projectile.java:1090-1092）；
            // targetGround/hasFixedTarget 只决定瞄准落点，不改变爆炸条件（CustomUnit.java:1533）。
            if (p.params.areaRadius > 0f && p.params.areaDamage != 0f &&
                p.params.explodesOnTimerEnd
            ) {
                exploded = true
                for (c in targets) {
                    if (c.hp <= 0f) continue
                    if (!isAcceptable(p, c)) continue
                    if (!p.params.friendlyFire && c.team == ownerTeamOf(p, targets)) continue
                    val dist = sqrt(distanceSq(p.x, p.y, c.x, c.y))
                    if (inAreaRadius(p.params, dist, c)) {
                        areaHits.add(c)
                        registerHit(p, c)
                    }
                }
                areaDamage = p.params.areaDamage
            }
            p.dead = true
            spawned += spawnDerived(p, p.params.spawnOnEndOfLife)
        }

        // 拦截链接（Projectile.java:1248-1255）：本投射物有父（来袭）时，命中/撞地形/寿命结束后销毁父投射物。
        if (p.parentProjectile != null && (exploded || hitTerrain || p.lifeTicks <= 0f)) {
            val parent = p.parentProjectile!!
            if (p.params.killParentOnHit) {
                parent.lifeTicks = 0f
            } else {
                parent.dead = true
            }
            interceptedParentId = parent.id.toString()
            p.dead = true
        }

        return WeaponProjectileStep(
            projectile = p,
            directHit = directHit,
            directDamage = directDamage,
            areaHits = areaHits,
            areaDamage = areaDamage,
            exploded = exploded,
            expired = p.lifeTicks <= 0f,
            spawned = spawned,
            hitTerrain = hitTerrain,
            interceptedParentId = interceptedParentId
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

    /** 目标是否可被本投射物命中：类别 / 高度层过滤（Projectile.java:1591-1600）。 */
    private fun isAcceptable(p: WeaponProjectile, c: TargetCandidate): Boolean {
        // 水下目标：目标 posZ<-5 且投射物落点 posZ>=-2，未开 canHitSubmerged 则跳过（1591-1593）
        if (c.posZ < -5f && p.posZ >= -2f && !p.params.canHitSubmerged) return false
        // 1594-1600：matchesTargetAltitude 时按高度层匹配（空中 ⇔ hitZ≥5）；
        // 否则未开 excludesAir 一律排除飞行目标。两个分支互斥（对齐源码 if/else if）。
        if (p.params.matchesTargetAltitude) {
            if (c.isFlying != (p.posZ >= 5f)) return false
        } else if (!p.params.excludesAir && c.isFlying) {
            return false
        }
        return true
    }

    /** 直接命中高度差容差 fAbs（Projectile.java:1078-1081）。 */
    private fun heightTolerance(p: WeaponProjectile, dt: Float): Float =
        3f + abs(p.velocityZ * dt) + abs(p.params.gravity * dt)

    private fun withinHeight(p: WeaponProjectile, c: TargetCandidate, dt: Float): Boolean =
        abs(c.posZ - p.posZ) < heightTolerance(p, dt)

    private fun alreadyHit(p: WeaponProjectile, c: TargetCandidate): Boolean =
        p.params.trackHitUnits && p.hitUnits.contains(c.id)

    private fun registerHit(p: WeaponProjectile, c: TargetCandidate) {
        if (p.params.trackHitUnits) p.hitUnits.add(c.id)
    }

    /**
     * 扫掠命中：线段 (prevX,prevY) → (x,y) 与目标圆求最近距离，≤ 半径即命中（防高速穿透）。
     * 源码本身为当前点判定（Projectile.java:1082）；线段扫掠为本模拟器的增强实现。
     * 命中前过类别/高度/去重过滤。返回距离最近的存活目标。
     */
    private fun findSweptHit(
        p: WeaponProjectile,
        prevX: Float,
        prevY: Float,
        targets: List<TargetCandidate>,
        dt: Float = 1f
    ): TargetCandidate? {
        var best: TargetCandidate? = null
        var bestSq = Float.MAX_VALUE
        for (c in targets) {
            if (c.hp <= 0f) continue
            // 投射物不直接命中发射者自身（否则出膛即自伤）
            if (c.id == p.ownerId) continue
            if (!isAcceptable(p, c) || alreadyHit(p, c) || !withinHeight(p, c, dt)) continue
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
    private fun findInstantHit(p: WeaponProjectile, targets: List<TargetCandidate>, dt: Float = 1f): TargetCandidate? {
        if (p.targetId == null) return null
        return targets.firstOrNull {
            it.id == p.targetId && it.hp > 0f && isAcceptable(p, it) &&
            !alreadyHit(p, it) && withinHeight(p, it, dt)
        }
    }

    /**
     * 竖向弹道积分（Projectile.java:951-995）。
     * - gravity：直接递减 posZ；trueGravity：递减 velocityZ（955-962）。
     * - ballistic：未到顶点先升至 maxHeight，到达后俯冲到目标 Z（974-995）；
     *   非弹道：竖向朝目标 Z 收敛，步长 ≤ speed*dt（996-1006）。
     */
    private fun integrateVertical(p: WeaponProjectile, aimZ: Float, speed: Float, dt: Float) {
        if (p.velocityZ != 0f) p.posZ += p.velocityZ * dt
        if (p.posZ > 0f) {
            if (p.params.gravity != 0f) p.posZ -= p.params.gravity * dt
            if (p.params.trueGravity != 0f) p.velocityZ -= p.params.trueGravity * dt
        }
        if (p.params.ballistic) {
            if (!p.reachedApex) {
                p.posZ = moveTowards(p.params.maxHeight, p.posZ, speed * dt)
                if (p.posZ >= p.params.maxHeight) p.reachedApex = true
            } else {
                p.posZ = moveTowards(aimZ, p.posZ, speed * dt)
            }
        } else {
            p.posZ = moveTowards(aimZ, p.posZ, speed * dt)
        }
    }

    /**
     * 生成派生投射物（UnitSpawnEntry.java:7-33；ProjectileTemplate.java:80-84）。
     * 继承父位置/速度/队伍/目标，depth+1，parentProjectile=父；伤害乘 spec.damageMultiplier。
     * [reference] 模板名称由上层注册表解析；本模拟器无注册表，保留标识。
     */
    private fun spawnDerived(parent: WeaponProjectile, specs: List<DerivedProjectileSpec>): List<WeaponProjectile> {
        if (specs.isEmpty()) return emptyList()
        val out = mutableListOf<WeaponProjectile>()
        for (spec in specs) {
            repeat(spec.count) {
                val childParams = parent.params.copy(
                    directDamage = parent.params.directDamage * spec.damageMultiplier,
                    areaDamage = parent.params.areaDamage * spec.damageMultiplier,
                    spawnOnCreate = emptyList(),
                    spawnOnExplode = emptyList(),
                    spawnOnEndOfLife = emptyList()
                )
                val child = WeaponProjectile(
                    id = parent.id * 1000 + out.size,
                    ownerId = parent.ownerId,
                    ownerTeam = parent.ownerTeam,
                    x = parent.x + spec.offsetX,
                    y = parent.y + spec.offsetY,
                    vx = parent.vx,
                    vy = parent.vy,
                    lifeTicks = parent.lifeTicks,
                    traveled = 0f,
                    params = childParams,
                    targetId = parent.targetId,
                    sourceX = parent.sourceX,
                    sourceY = parent.sourceY,
                    rotationDeg = parent.rotationDeg + spec.offsetDir,
                    targetX = parent.targetX,
                    targetY = parent.targetY,
                    fliesToPosition = parent.fliesToPosition,
                    posZ = parent.posZ + spec.offsetHeight,
                    velocityZ = parent.velocityZ,
                    delayTimer = parent.delayTimer,
                    targetZ = parent.targetZ,
                    unguidedX = parent.unguidedX,
                    unguidedY = parent.unguidedY,
                    parentProjectile = parent,
                    depth = parent.depth + 1,
                    spawnReference = spec.reference
                )
                out.add(child)
            }
        }
        return out
    }

    /** 标签相交：任一公共标签即匹配（AnimationTag.intersects，ProjectileInterceptorHook.java:59）。 */
    internal fun tagsIntersects(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        val sa = a.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val sb = b.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        return sa.any { it in sb }
    }

    /**
     * 直接命中类别倍率（Projectile.java:324-329）：建筑/飞行类别倍率相乘，即 `dealProjectileDamage`
     * 结算链的第 1 步；护甲/护盾/血量倍率由 `WeaponUnitState.applyDamage` 完成，不在此重复乘。
     */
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
     * @param buildingMult / airMult 建筑/飞行类别倍率（Projectile.java:324-329）；仅当 `amount` 尚未含类别倍率时传入，
     *        否则会被重复相乘（步进器 `effectiveDirectDamage` 已乘类别倍率，直伤链路应传 1）。
     * @param shieldMult 护盾承伤倍率（Projectile.java:145,1612；源码实例字段 targetDamageMultiplier）。
     * @param shieldDeflectMult 护盾溢出/衰减倍率（Projectile.java:147,1614,1622；源码实例字段 splashDamageMultiplier）。
     * @param hullMult 血量(船体)倍率（Projectile.java:149,1626；源码实例字段 globalDamageMultiplier）。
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

// ---------------------------------------------------------------------------
// 未复刻项（缺宿主状态或 mod-api 注册表，保留缺口，不静默假实现）
// ---------------------------------------------------------------------------
// 1. DamageRegistry（io.github.rwx.mod.registry.DamageRegistry，逆向树内未随附）：
//    applyHitRate 命中率、类型/阵营倍率、armourIgnoreAmount 注册表、excludesAreaDamage 过滤；
//    本模拟器仅透传 damageType 与模板直连倍率。
// 2. 建造中伤害倍率：BaseUnit.java:1598-1600 buildProgress<1 → 伤害 ×1.75；本模拟器无建造进度模型。
// 3. 护盾能量门禁：源码仅 energy==0 时护盾吸收（BaseUnit.java:1611）；本模拟器无能量模型，shield>0 即吸收。
// 4. UnitFilter 变体倍率（CPT:266-321，directHitFilters/areaHitFilters 的标签倍率/资源附加）未建模。
// 5. 投射物行为未复刻：speedSpread 随机散布、pushForce/pushBase 击退（applyHitPush）、
//    deflectionPower 伤害偏转、autoRetarget/retargetingInFlight 自动索敌、moveWithParent 跟随发射者、
//    wobbleAmplitude/Frequency 摆动、预判瞄准（leadTargetingSpeedCalculation）。
// 6. 反导费用/能量：payTurretCost 与 laserDefenceEnergyUse（Hook:25-38）无费用/能量模型，未扣减。
// 7. 反导索敌候选选择：源码 Hook:59 按投射物数组顺序覆写（取最后一个匹配），本模拟器取最近目标；
//    上层接线若需逐位对齐可在报告⑤节再议。
