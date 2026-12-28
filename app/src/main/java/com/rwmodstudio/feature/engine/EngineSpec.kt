package com.rwmodstudio.feature.engine

import java.util.Locale
import kotlin.math.max

/**
 * 内置引擎 v3：从合并后的 ini 配置（已走 copyFrom 继承链）解析出完整的单位规格。
 *
 * 字段与默认值逐条对照原版逆向源码：
 *  - 图形配置：`CustomUnitConfigParser.java`（下称 Parser）、`AnimationConfig.java`
 *  - 炮塔：`TurretConfig.java`；投射物：`CustomProjectileTemplate.java` / `ProjectileTemplate.java`
 *  - 核心数值：Parser core 段（maxShield/shieldRegen/armour/armourMinDamageToKeep/energyMax/energyRegen/tags）
 *
 * 时间字段（shootDelay / warmup / recoilReturnTime / delayedStartTimer 等）走 getTime：
 * 带 "s" 后缀 ×60 换算成 tick，否则本身就是 tick。
 *
 * 解析不到的复杂键（fog / ai / transport / 效果模板链）不强制全部落地；已有能力不删除。
 */

/** 单个动作动画配置（对应原版 `AnimationConfig`，AnimationConfig.java:122-164）。 */
data class EngineAnimationCfg(
    val action: String,
    val start: Int,
    val end: Int,
    /** 每关键帧时间基数，缺省 40（AnimationConfig.java:133-140）。 */
    val speed: Float,
    val pingPong: Boolean = false,
    val scaleStart: Float = 1f,
    val scaleEnd: Float = 1f,
    val keyframeTimeScale: Float = 1f,
    /** blendIn / blendOut 进入/退出混合时间（tick，getInvertedTime 解析）；-1 = 未设置（AnimationConfig.java:128-129）。 */
    val blendIn: Float = -1f,
    val blendOut: Float = -1f,
    /** playbackRate 速率表达式（LogicBoolean number 返回类型）；null = 未设置（AnimationConfig.java:130）。 */
    val playbackRate: String? = null,
    /** onActions 逗号分隔动作名（AnimationConfig.java:104-119）。 */
    val onActions: List<String> = emptyList(),
    /** onActionsQueuedUnitPlayAt：队列动作播放时刻（tick，getFloat，缺省 0；AnimationConfig.java:121）。 */
    val onActionsQueuedUnitPlayAt: Float = 0f,
) {
    /** 是否存在帧动画（end=-1 表示无帧动画 keyframe，AnimationConfig.java:123-126）。 */
    val hasFrameAnimation: Boolean get() = end >= 0 && end >= start

    /**
     * 关键帧总时长（tick）：`speed * (end-start+1) * KeyframeTimeScale`（AnimationConfig.java:142-164）。
     */
    val maxTime: Float
        get() = speed * (end - start + 1).coerceAtLeast(1) * keyframeTimeScale
}

data class EngineGraphicsCfg(
    val image: String?,
    val imageTurret: String?,
    val imageShadow: String?,
    val imageWreak: String?,
    /** image_shadow: AUTO（按每帧轮廓自动生成阴影） */
    val shadowIsAuto: Boolean,
    val shadowIsAutoAnimated: Boolean,
    val shadowHasFrames: Boolean,
    val totalFrames: Int,
    /** graphics.frame_width，-1 表示未指定（按 图片宽/total_frames 计算） */
    val frameWidth: Int,
    val frameHeight: Int,
    /** 多列帧图每行列数；0 = 由渲染层按贴图宽/frameWidth 计算（EffectTemplate.java:500-505）。 */
    val frameColumns: Int = 0,
    val defaultFrame: Int,
    val imageScale: Float,
    val turretImageScale: Float,
    val shadowOffsetX: Float,
    val shadowOffsetY: Float,
    val imageOffsetX: Float,
    val imageOffsetY: Float,
    val imageOffsetH: Float,
    /** 背部贴图（Parser:1367）。 */
    val imageBack: String?,
    val imageBackAlwaysFullImage: Boolean,
    /** 护盾贴图（Parser:1429-1434；缺省由引擎内置 ExperimentalHoverTank.e）。 */
    val imageShield: String?,
    /** 建造图标贴图（Parser:1435）。 */
    val iconBuild: String?,
    /** scaleImagesTo 绝对目标像素边长（Parser:1409-1412）；<=0 表示未设置。 */
    val scaleImagesTo: Float,
    /** scaleTurretImagesTo 绝对目标像素边长（Parser:1417-1424）；<=0 表示未设置。 */
    val scaleTurretImagesTo: Float,
    /** 绘制层枚举名（Parser:1559-1577）：underwater/bottom/ground/ground2/experimentals/air/top/wreaks；null = 默认 ground。 */
    val drawLayer: String?,
    // ---- 队伍染色（CustomUnitConfigParser.java:1317-1335,1404-1407） ----
    /** pureGreen / hueAdd / hueShift / disabled。 */
    val teamColoringMode: String = "pureGreen",
    val teamColorsOnTurret: Boolean = false,
    val teamColorsUseHue: Boolean = false,
    /** rotate_with_direction（Parser:1581）：本体是否随朝向旋转，默认 true。 */
    val rotateWithDirection: Boolean,
    val lockBodyRotationWithMainTurret: Boolean,
    val lockShadowRotationWithMainTurret: Boolean,
    // ---- 移动 / 扬尘特效（Parser:1606-1626） ----
    val dustEffect: Boolean,
    val dustEffectReverse: Boolean,
    val splastEffect: Boolean,
    val movementEffect: String?,
    val movementEffectReverse: String?,
    val movementEffectRate: Float,
    val movementEffectReverseFlipEffects: Boolean,
    /** 动作动画表：key 为动作名（moving/idle/attack/created/underConstruction/queuedUnits/repair/reclaim）。 */
    val animations: Map<String, EngineAnimationCfg>,
    // ---- 旧版单动作字段（保留兼容，由 moving/idle 动作派生） ----
    val animMoveStart: Int,
    val animMoveEnd: Int,
    /** 每帧持续 tick 数（原版 AnimationConfig.speed：keyframe 时间 = speed * (end-start+1)，默认 40） */
    val animMoveSpeed: Float,
    val animIdleStart: Int,
    val animIdleEnd: Int,
    val animIdleSpeed: Float,
    // ---- 阴影判别补齐（Parser:1372-1403） ----
    /** image_shadow 显式为 NONE（或留空）：无阴影贴图，与 AUTO/AUTO_ANIMATED/贴图名四态区分。 */
    val shadowIsNone: Boolean = false,
    /** image_shadow_frames 独立布尔：true 时阴影按帧条切帧（Parser:1401-1403），与 AUTO_ANIMATED 相互独立。 */
    val imageShadowFrames: Boolean = false,
    // ---- 溅落 / 维修 / 回收特效（Parser:1606-1655） ----
    val splastEffectReverse: Boolean = true,
    val repairEffect: String? = null,
    val repairEffectAtTarget: String? = null,
    val repairEffectRate: Float = 5f,
    val reclaimEffect: String? = null,
    val reclaimEffectAtTarget: String? = null,
    val reclaimEffectRate: Float = 5f,
    // ---- 炮塔腿部旋转锁定 / 建造透明度 / 贴图加载（Parser:1584,1585,1338,1349） ----
    val lockLegRotationWithMainTurret: Boolean = false,
    val whenBeingBuiltMakeTransparentTill: Float = 1f,
    val imageSmoothing: Boolean = false,
    val imageFloatingPointSize: Boolean = false
) {
    val hasMoveAnimation: Boolean get() = animations["moving"]?.hasFrameAnimation == true
    val hasIdleAnimation: Boolean get() = animations["idle"]?.hasFrameAnimation == true
}

data class EngineMovementCfg(
    val movementType: String,
    val moveSpeed: Float,
    val moveAccelerationSpeed: Float,
    val moveDecelerationSpeed: Float,
    val maxTurnSpeed: Float,
    val turnAcceleration: Float,
    val moveSlidingMode: Boolean,
    val moveIgnoringBody: Boolean,
    val moveYAxisScaling: Float,
    val reverseSpeedPercentage: Float,
    val isFixedFiring: Boolean,
    /** 攻击移动行为（normal/strafing/moveaway/bomber），Parser:2016-2026。 */
    val attackMovementType: String = "normal",
    val attackMovementSpeed: Float = 1f,
    val attackMovementSpread: Float = 1f,
    /** 软碰撞分组（BaseUnit.updateCollisionGroup 959-973：1 陆地 / 2 水下 / 3 空中 / -1 运输或死亡）。 */
    val collisionGroup: Int = 1
)

data class EngineTurretCfg(
    val sectionName: String,
    val index: Int,
    /** 原版 TurretConfig.offsetX/offsetY（局部像素偏移，y 轴方向见 CustomUnit.getTurretBasePosition） */
    val x: Float,
    val y: Float,
    /** [turret_x] projectile: 的值（字符串，可为数字或名字），null 表示无投射物 */
    val projectileRef: String?,
    /** 解析后的投射物键：projectileRef 匹配到的 [projectile_*] 节名（小写），null 为未找到 */
    val projectileSection: String?,
    val altProjectileRef: String?,
    val altProjectileSection: String?,
    val turnSpeed: Float,
    val turnSpeedAcceleration: Float,
    val turnSpeedDeceleration: Float,
    val canShoot: Boolean,
    val recoilOffset: Float,
    val recoilOutTime: Float,
    val recoilReturnTime: Float,
    val shootFlame: String?,
    val shootLight: String?,
    val shootSound: String?,
    val idleDir: Float,
    val idleSpin: Float,
    val canAttackMaxAngle: Float,
    val limitingRange: Float,
    val limitingMinRange: Float,
    /** 车体朝向 + idleDir 的单侧扇区限制；null = 关闭（TurretConfig.java:233,516）。 */
    val limitingAngle: Float?,
    // ---- W2 补齐：拦截/反导配置（ProjectileInterceptorHook.java:39-69；TurretConfig.java:235-239） ----
    val interceptTags: String? = null,
    val interceptUnderDistance: Float = 2000f,
    val interceptOverHeight: Float = -999f,
    val interceptTargetingGroundUnderDistance: Float = -1f,
    val size: Float,
    val barrelX: Float,
    val barrelY: Float,
    val image: String?,
    val imageDrawOffsetX: Float,
    val imageDrawOffsetY: Float,
    val shootDelayOverride: Float,
    // ---- 从属 / 链接炮塔（TurretConfig.java:369-419,457,548,594） ----
    val attachedTo: String?,
    val slave: Boolean,
    val linkedTurretRef: String?,
    val copyFrom: String?,
    val invisible: Boolean,
    val warmupTicks: Float,
    val chargeEffectImage: String?,
    val yAxisScaling: Float,
    val height: Float,
    val linkDelayWithTurret: String?,
    // ---- W 线路补齐：声音/光色/充能附属字段（TurretConfig.java:449-456,388-399,428-437,163,592） ----
    val shootSoundVol: Float? = null,
    /** shoot_light 解析后的颜色 ARGB Int；null = 未配置（TurretConfig.java:455）。 */
    val shootLightColor: Int? = null,
    val idleDirReversing: Float? = null,
    val warmupCallDownRate: Float? = null,
    val warmupNoReset: Boolean? = null,
    val warmupShootDelayTransfer: Float? = null,
    val warmupStartEffect: String? = null,
    val onShootPlayAnimation: String? = null,
    val barrelHeight: Float? = null,
    /** attachedTo 解析到的目标炮塔节名（小写），null = 未找到；对应 parentTurret（TurretConfig.java:413-423）。 */
    val attachedToSection: String? = null,
    /** linkDelayWithTurret 解析到的链接炮塔节名（小写），null = 未找到；对应 linkedTurret（TurretConfig.java:369-376）。 */
    val linkedTurretSection: String? = null,
    /** copyFrom 解析到的父炮塔节名（小写），null = 未找到；TurretConfig.java:348-360 按名/数字索引查找父炮塔。 */
    val parentTurretSection: String? = null,
    /** 炮塔 copyFrom 链是否形成循环（TurretConfig.java:354-356 infinite loop detected）。 */
    val turretCopyFromCycle: Boolean = false
)

/**
 * 腿/臂节配置（LegConfig.java:105-160）。`leg_1..leg_20` / `arm_1..arm_20`；
 * copyFrom 为 1-based 同类腿/臂索引，越界抛错（LegConfig.java:155-160）。
 */
data class EngineLegCfg(
    val sectionName: String,
    /** 原始序号（节名后缀）；腿/臂合并后的 legIndex。 */
    val index: Int,
    /** true=腿（leg_），false=臂（arm_）。 */
    val isLeg: Boolean,
    /** copyFrom 1-based 索引原始值；0/缺省 = 无父。 */
    val copyFrom: Int? = null,
    /** 解析到的父腿/臂节名（同类型）；null = 未找到。 */
    val parentLegSection: String? = null,
    /** copyFrom 索引越界（LegConfig.java:157-158）。 */
    val copyFromOutOfRange: Boolean = false,
    val offsetX: Float,
    val offsetY: Float,
    val attachX: Float?,
    val attachY: Float?,
    /** 腿贴图（image / legTexture）。 */
    val image: String?,
    val footImage: String?,
    val shadowImage: String?,
    val moveSpeed: Float,
    val rotateSpeed: Float,
    val spinRate: Float,
    val hiddenStatic: Boolean
)

data class EngineProjectileCfg(
    val sectionName: String,
    val index: Int,
    val directDamage: Float,
    val areaDamage: Float,
    val areaRadius: Float,
    val speed: Float,
    val lifeTicks: Float,
    val frame: Int,
    val drawSize: Float,
    val image: String?,
    val shadowImage: String?,
    val shadowFrame: Int,
    val acceleration: Float,
    val turnSpeed: Float,
    val targetSpeed: Float,
    val instant: Boolean,
    val targetGround: Boolean,
    val delayedStartTimer: Float,
    val fullSplashDamage: Boolean,
    val splashRadiusBonus: Boolean,
    val areaIgnoreUnitsCloserThan: Float,
    val friendlyFire: Boolean,
    // ---- W 线路补齐的模板字段（CPT:116-235） ----
    val gravity: Float = 0f,
    val trueGravity: Float = 0f,
    val ballistic: Boolean = false,
    val explodesOnTimerEnd: Boolean = false,
    val startZ: Float = 0f,
    val velocityZ: Float = 0f,
    val damageToBuildings: Float = 1f,
    val damageToAir: Float = 1f,
    val shieldDamageMultiplier: Float = 1f,
    /** 注意 ini 拼写为 `shieldDefectionMultiplier`（CPT:233），源码历史拼写。 */
    val shieldDeflectionMultiplier: Float = 1f,
    val hullDamageMultiplier: Float = 1f,
    val armourIgnore: Float = 0f,
    val tags: String? = null,
    // ---- W2 补齐：高低空/阵营/去重/地形/拦截链接（Projectile.java:125-161,1591-1600） ----
    val excludesAir: Boolean = false,
    val canHitSubmerged: Boolean = false,
    val matchesTargetAltitude: Boolean = false,
    val damageEnemiesOnly: Boolean = false,
    val trackHitUnits: Boolean = false,
    val collidesWithTerrain: Boolean = false,
    val killParentOnHit: Boolean = false,
    val minHeight: Float = 40f,
    val maxHeight: Float = 60f,
    val damageType: String? = null,
    // ---- 视觉 / 特效字段（CPT:81-220） ----
    val trailEffect: String? = null,
    val trailEffectRate: Float = 3f,
    val lightColor: Int? = null,
    val lightSize: Float = 0f,
    val color: Int? = null,
    val teamColorRatio: Float = 0f,
    /** teamColorRatio_sourceRatio 源贴图染色比例（CPT:214）；缺省 = 1 - teamColorRatio。 */
    val teamColorRatioSourceRatio: Float = 1f,
    val laserEffect: Boolean = false,
    val lightingEffect: Boolean = false,
    val drawUnderUnits: Boolean = false,
    val instantReuseLast: Boolean = false,
    val beamImage: String? = null,
    val beamImageStart: String? = null,
    val beamImageEnd: String? = null,
    val beamImageStartRotated: Boolean = false,
    val beamImageEndRotated: Boolean = false,
    val beamImageOffsetRate: Float = 0f,
    val glowScale: Float = 0f,
    val textureType: Int = 0,
    val frameWidth: Int = -1,
    val frameHeight: Int = -1,
    val frameColumns: Int = 0,
    // ---- W 线路补齐：拖尾布尔/命中/摆动/光效/创建与爆炸特效（CPT:143-172,173,162-163,154,237-241,115,80） ----
    /** trailEffect: true → hasTrail（内置默认拖尾）；false/未配置 = false；自定义效果走 trailEffect（CPT:143-152）。 */
    val hasTrail: Boolean = false,
    val targetGroundIncludeTargetHeight: Boolean = false,
    val lightCastOnGround: Boolean = false,
    val largeHitEffect: Boolean = false,
    val wobbleAmplitude: Float = 0f,
    /** wobbleFrequency 走 getTime（带 s 后缀 ×60），CPT:163。 */
    val wobbleFrequency: Float = 0f,
    val effectOnCreate: String? = null,
    val explodeEffect: String? = null,
    val explodeEffectOnShield: String? = null,
    val invisible: Boolean = false,
    /** 源码 ini 键为 `drawType`（CPT:80），映射到 Projectile.textureType；与旧字段 textureType 并存待下游切换。 */
    val drawType: Int = 0,
    val initialUnguidedSpeedX: Float = 0f,
    val initialUnguidedSpeedY: Float = 0f,
    val instantReuseLastAlsoChangeTurretAim: Boolean = false,
    val moveWithParent: Boolean = false
)

/**
 * 特效模板配置（对应原版 `EffectTemplate`，EffectTemplate.java:21-103,375-535）。
 * builtin 非空时为内置特效（small/medium/large/smoke/shockwave/largeExplosion/
 * smallExplosion/resourcePoolSmoke/noneExplosion）；否则为 `[effect_<name>]` 自定义模板。
 */
data class EngineEffectCfg(
    val name: String,
    val builtin: String? = null,
    val image: String? = null,
    val imageShadow: String? = null,
    val frameIndex: Int = 0,
    val frameIndexRandom: Int = 0,
    val totalFrames: Int = 1,
    val frameWidth: Int = -1,
    val frameHeight: Int = -1,
    val frameColumns: Int = 0,
    val scaleFrom: Float = 1f,
    val scaleTo: Float = 1f,
    val alpha: Float = 1f,
    val color: Int? = null,
    val teamColorRatio: Float = 0f,
    val imageAnchorY: Float = 0.5f,
    val drawLayer: String = "ground",
    val lifeTicks: Float = 200f,
    val lifeRandom: Float = 0f,
    val xOffsetRelative: Float = 0f,
    val yOffsetRelative: Float = 0f,
    val hOffset: Float = 0f,
    val xOffsetAbsolute: Float = 0f,
    val yOffsetAbsolute: Float = 0f,
    val animateFrameStart: Int = 0,
    val animateFrameEnd: Int = 0,
    val animateFrameSpeed: Float = 0.5f,
    val animateFramePingPong: Boolean = false,
    val animateFrameLooping: Boolean = false,
    val fadeInTime: Float = 0f,
    val fadeOut: Boolean = true,
    val attachedToUnit: Boolean = true,
    val shadow: Boolean = false,
    val trailEffect: String? = null,
    val trailEffectRate: Float = 6f,
    val spawnChance: Float = 1f,
    // ---- EffectTemplate 补齐（EffectTemplate.java:388-420,417-420,431-451,464-475,529-533,468） ----
    val scaleXFrom: Float = 1f,
    val scaleXTo: Float = 1f,
    val scaleYFrom: Float = 1f,
    val scaleYTo: Float = 1f,
    val xSpeedRelative: Float = 0f,
    val ySpeedRelative: Float = 0f,
    val hSpeed: Float = 0f,
    val dirSpeed: Float = 0f,
    val pivotOffset: Float = 0f,
    val dirOffset: Float = 0f,
    val xOffsetRelativeRandom: Float = 0f,
    val yOffsetRelativeRandom: Float = 0f,
    val hOffsetRandom: Float = 0f,
    val dirOffsetRandom: Float = 0f,
    val xOffsetAbsoluteRandom: Float = 0f,
    val yOffsetAbsoluteRandom: Float = 0f,
    val blendMode: String = "alpha",
    val drawUnderUnits: Boolean = false,
    val delayedStartTimer: Float = 0f,
    val delayedStartTimerRandom: Float = 0f,
    val liveAfterAttachedDies: Boolean = true,
    val frameStartRandomAdd: Int = 0,
    val animateFrameSpeedRandom: Float = 0f,
    val alsoEmitEffects: String? = null,
    val alsoEmitEffectsOnDeath: String? = null,
    val ifSpawnFailsEmitEffects: String? = null,
    val stripIndex: String? = null
)

/** 生成列表中的单条单位引用（对应 `UnitSpawner` 解析后的 `CustomUnitSpawnList` 条目，UnitSpawner.java:31-120）。 */
data class EngineSpawnEntry(
    val unitType: String,
    val count: Int = 1,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val offsetZ: Float = 0f,
    val angle: Float? = null,
    val teamMode: String? = null,
    val inheritSpeed: Boolean = false
)

/** 一个带 autoTrigger / autoTriggerOnEvent 的节（或 [action_*]/[hiddenAction_*] 节）的原始键值集合，交给 EngineLogic 解析执行 */
data class EngineActionSectionCfg(
    val sectionName: String,
    val hidden: Boolean,
    /** 归一化键 -> 值（键为 IniParser 归一化形式：小写去下划线） */
    val props: Map<String, String>,
    /** 原始键 -> 值，保留大小写/下划线（动作名如 setUnitMemory / addWaypoint 需要原样识别） */
    val rawProps: List<Pair<String, String>>
)

data class EngineUnitSpec(
    val title: String,
    val displayName: String,
    /** 合并后的全部配置：节名小写 -> (归一化键 -> 值) */
    val merged: Map<String, Map<String, String>>,
    val core: Map<String, String>,
    val graphics: EngineGraphicsCfg,
    val movement: EngineMovementCfg,
    val maxHp: Float,
    val maxShield: Float,
    val shieldRegen: Float,
    val armour: Float,
    val armourMinDamageToKeep: Float,
    val energyMax: Float,
    val energyRegen: Float,
    val radius: Float,
    val displayRadius: Float,
    val mass: Float,
    val softCollisionOnAll: Int,
    /** 单位标签（core.tags，Parser:1239），供事件 withTag 匹配。 */
    val tags: List<String>,
    val maxAttackRange: Float,
    val shootDelayTicks: Int,
    val turretSize: Float,
    val turretTurnSpeed: Float,
    val canAttack: Boolean,
    val canAttackLandUnits: Boolean,
    val canAttackFlyingUnits: Boolean,
    val canAttackUnderwaterUnits: Boolean,
    val turrets: List<EngineTurretCfg>,
    val projectiles: Map<String, EngineProjectileCfg>,
    /** 腿/臂节（leg_ 与 arm_ 前缀，LegConfig.java:150-160）。 */
    val legs: List<EngineLegCfg> = emptyList(),
    /** 可自动触发/动作节（含 autoTrigger / autoTriggerOnEvent 的任意节 + [action_*] + [hiddenAction_*]） */
    val actionSections: List<EngineActionSectionCfg>,
    /** `[effect_<name>]` 自定义特效模板（键小写），内置特效名走 EngineEffectCfg.builtin。 */
    val customEffects: Map<String, EngineEffectCfg> = emptyMap(),
    /** 动作节内 spawnUnit/produceUnits/spawnUnits 生成列表：节名 -> 条目列表。 */
    val actionSpawnLists: Map<String, List<EngineSpawnEntry>> = emptyMap(),
    /** @memory 声明：名字 -> 类型（number/boolean/string/unit 等） */
    val memories: Map<String, String>,
    val unsupportedKeys: Set<String>,
    val notes: List<String>
) {
    val hasTurret: Boolean get() = turrets.isNotEmpty()
    /** [attack] turretTurnSpeedAcceleration：未配置时 -1（原版 TurretConfig.turnSpeedAcceleration 默认 -1 = 无加速度） */
    val turretTurnSpeedAcceleration: Float
        get() = merged["attack"]?.get("turretturnspeedacceleration")?.let { parseEngineNumber(it)?.toFloat() } ?: -1f
    val turretTurnSpeedDeceleration: Float
        get() = merged["attack"]?.get("turretturnspeeddeceleration")?.let { parseEngineNumber(it)?.toFloat() } ?: -1f

    companion object {
        fun from(index: ProjectIndex): EngineUnitSpec {
            val merged = BuiltInValidator.mergeInherited(index, index.currentDoc, mutableSetOf(), mutableListOf())
            return fromMerged(index, merged)
        }

        fun fromMerged(index: ProjectIndex, mergedInput: Map<String, Map<String, String>>): EngineUnitSpec {
            // 炮塔/腿父链缺则补需要可变副本；不得修改调用方传入的合并表。
            val merged: MutableMap<String, MutableMap<String, String>> =
                mergedInput.mapValues { it.value.toMutableMap() }.toMutableMap()
            val notes = mutableListOf<String>()
            val core = merged["core"].orEmpty()
            val graphicsRaw = merged["graphics"].orEmpty()
            val movementRaw = merged["movement"].orEmpty()
            val attackRaw = merged["attack"].orEmpty()

            // ---------- core ----------
            val maxHp = core.f("maxhp", 100f)
            val maxShield = core.f("maxshield", 0f)
            val shieldRegen = core.f("shieldregen", 0.25f)
            val armour = core.f("armour", 0f)
            val armourMinDamageToKeep = core.f("armourmindamagetokeep", 1f)
            val energyMax = core.f("energymax", 0f)
            val energyRegen = core.f("energyregen", 0f)
            val radius = core.f("radius", 10f)
            val displayRadius = core.f("displayradius", radius)
            val mass = core.f("mass", 0f)
            val softCollisionOnAll = core.f("softcollisiononall", 0f).toInt()
            val tags = core["tags"].splitTagList()

            // ---------- graphics ----------
            val totalFrames = graphicsRaw.f("totalframes", 1f).toInt().coerceAtLeast(1)
            val frameW = graphicsRaw.f("framewidth", -1f).toInt()
            val frameH = graphicsRaw.f("frameheight", -1f).toInt()
            val defaultFrame = graphicsRaw.f("defaultframe", 0f).toInt().coerceIn(0, totalFrames - 1)
            val shadowRaw = graphicsRaw["imageshadow"]?.trim()
            val shadowAuto = shadowRaw.equals("AUTO", ignoreCase = true)
            val shadowAutoAnim = shadowRaw.equals("AUTO_ANIMATED", ignoreCase = true)
            // Parser:1372 默认 NONE；NONE/留空 = 无阴影贴图，单独成态以便渲染区分（Parser:1399 loadTexture 对 NONE 返回 null）。
            val shadowNone = shadowRaw == null || shadowRaw.isEmpty() || shadowRaw.equals("NONE", ignoreCase = true)
            // image_shadow_frames 独立布尔（Parser:1401-1403）；AUTO_ANIMATED 自带 hasShadowFrames=true（Parser:1397）。
            val imageShadowFrames = graphicsRaw["imageshadowframes"].equals("true", true)
            val shadowHasFrames = shadowAutoAnim || imageShadowFrames

            // 动作动画表：优先独立 [animation_<action>] 节；回退 graphics 段内 `animation_<action>_<key>` 旧写法。
            val animations = parseAnimations(merged, graphicsRaw)
            val moveAnim = animations["moving"]
            val idleAnim = animations["idle"]

            val drawLayerRaw = graphicsRaw["drawlayer"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) }
            val teamColorsUseHue = graphicsRaw["teamcolorsusehue"]?.equals("true", true) ?: false
            val teamColoringMode = when (graphicsRaw["teamcoloringmode"]?.trim()?.lowercase(Locale.ROOT)) {
                "hueadd" -> "hueAdd"; "hueshift" -> "hueShift"; "disabled" -> "disabled"; else -> if (teamColorsUseHue) "hueAdd" else "pureGreen"
            }
            val teamColorsOnTurret = graphicsRaw["teamcolorsonturret"]?.equals("true", true) ?: false

            val g = EngineGraphicsCfg(
                image = graphicsRaw["image"]?.trim()?.takeIf { it.isNotEmpty() },
                imageTurret = graphicsRaw["imageturret"]?.trim()?.takeIf { it.isNotEmpty() },
                imageShadow = if (shadowAuto || shadowAutoAnim) null else shadowRaw?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                imageWreak = graphicsRaw["imagewreak"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                shadowIsAuto = shadowAuto,
                shadowIsAutoAnimated = shadowAutoAnim,
                shadowHasFrames = shadowHasFrames,
                totalFrames = totalFrames,
                frameWidth = frameW,
                frameHeight = frameH,
                frameColumns = graphicsRaw.f("framecolumns", 0f).toInt(),
                defaultFrame = defaultFrame,
                imageScale = graphicsRaw.f("imagescale", 1f),
                turretImageScale = graphicsRaw.f("turretimagescale", 1f),
                shadowOffsetX = graphicsRaw.f("shadowoffsetx", 0f),
                shadowOffsetY = graphicsRaw.f("shadowoffsety", 0f),
                imageOffsetX = graphicsRaw.f("imageoffsetx", 0f),
                imageOffsetY = graphicsRaw.f("imageoffsety", 0f),
                imageOffsetH = graphicsRaw.f("imageoffseth", 0f),
                imageBack = graphicsRaw["imageback"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                imageBackAlwaysFullImage = graphicsRaw["imagebackalwaysusefullimage"].equals("true", true),
                imageShield = graphicsRaw["imageshield"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                iconBuild = graphicsRaw["iconbuild"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                scaleImagesTo = graphicsRaw.f("scaleimagesto", -1f),
                scaleTurretImagesTo = graphicsRaw.f("scaleturretimagesto", -1f),
                drawLayer = drawLayerRaw,
                teamColoringMode = teamColoringMode,
                teamColorsOnTurret = teamColorsOnTurret,
                teamColorsUseHue = teamColorsUseHue,
                rotateWithDirection = graphicsRaw["rotatewithdirection"]?.equals("false", true) != true,
                lockBodyRotationWithMainTurret = graphicsRaw["lockbodyrotationwithmainturret"].equals("true", true),
                lockShadowRotationWithMainTurret = graphicsRaw["lockshadowrotationwithmainturret"]?.equals(
                    "true", true
                ) ?: graphicsRaw["lockbodyrotationwithmainturret"].equals("true", true),
                dustEffect = graphicsRaw["dusteffect"].equals("true", true),
                dustEffectReverse = graphicsRaw["dusteffectreverse"]?.equals("false", true) != true,
                splastEffect = graphicsRaw["splasteffect"].equals("true", true),
                movementEffect = graphicsRaw["movementeffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                movementEffectReverse = graphicsRaw["movementeffectreverse"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                movementEffectRate = graphicsRaw.f("movementeffectrate", 11f),
                movementEffectReverseFlipEffects = graphicsRaw["movementeffectreverseflipeffects"].equals("true", true),
                animations = animations,
                animMoveStart = moveAnim?.start ?: 0,
                animMoveEnd = moveAnim?.end ?: -1,
                animMoveSpeed = moveAnim?.speed ?: 40f,
                animIdleStart = idleAnim?.start ?: 0,
                animIdleEnd = idleAnim?.end ?: -1,
                animIdleSpeed = idleAnim?.speed ?: 40f,
                shadowIsNone = shadowNone,
                imageShadowFrames = imageShadowFrames,
                splastEffectReverse = graphicsRaw["splasteffectreverse"]?.equals("false", true) != true,
                repairEffect = graphicsRaw["repaireffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                repairEffectAtTarget = graphicsRaw["repaireffectattarget"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                repairEffectRate = graphicsRaw.f("repaireffectrate", 5f),
                reclaimEffect = graphicsRaw["reclaimeffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                reclaimEffectAtTarget = graphicsRaw["reclaimeffectattarget"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                reclaimEffectRate = graphicsRaw.f("reclaimeffectrate", 5f),
                lockLegRotationWithMainTurret = graphicsRaw["locklegrotationwithmainturret"].equals("true", true),
                whenBeingBuiltMakeTransparentTill = graphicsRaw.f("whenbeingbuiltmaketransparenttill", 1f),
                imageSmoothing = graphicsRaw["imagesmoothing"].equals("true", true),
                imageFloatingPointSize = graphicsRaw["imagefloatingpointsize"].equals("true", true)
            )

            // ---------- movement ----------
            val movementType = (movementRaw["movementtype"] ?: "LAND").trim().uppercase(Locale.ROOT)
            val m = EngineMovementCfg(
                movementType = movementType,
                moveSpeed = movementRaw.f("movespeed", 1f),
                moveAccelerationSpeed = movementRaw.f("moveaccelerationspeed", 1f),
                moveDecelerationSpeed = movementRaw.f("movedecelerationspeed", 1f),
                maxTurnSpeed = movementRaw.f("maxturnspeed", 1f),
                turnAcceleration = movementRaw.f("turnacceleration", 1f),
                moveSlidingMode = movementRaw["moveslidingmode"].equals("true", true),
                moveIgnoringBody = movementRaw["moveignoringbody"].equals("true", true),
                moveYAxisScaling = movementRaw.f("moveyaxisscaling", 1f),
                reverseSpeedPercentage = movementRaw.f("reversespeedpercentage", 0.6f),
                isFixedFiring = attackRaw["isfixedfiring"].equals("true", true),
                attackMovementType = (movementRaw["attackmovement"] ?: "normal").trim().lowercase(Locale.ROOT),
                attackMovementSpeed = movementRaw.f("attackmovementspeed", 1f),
                attackMovementSpread = movementRaw.f("attackmovementspread", 1f),
                collisionGroup = movementRaw.f("collisiongroup", when (movementType) {
                    "WATER" -> 2f
                    "AIR" -> 3f
                    else -> 1f
                }).toInt()
            )

            // ---------- attack ----------
            val maxAttackRange = attackRaw.f("maxattackrange", 100f)
            val shootDelayTicks = attackRaw.timeF("shootdelay", 50f).let { if (it <= 0f) 1f else it }.toInt()
            val turretSize = attackRaw.f("turretsize", 1f)
            val turretTurnSpeed = attackRaw.f("turretturnspeed", 8f)
            val canAttack = attackRaw["canattack"].let { it == null || it.equals("true", true) }
            val canAttackLand = attackRaw["canattacklandunits"]?.equals("true", true) ?: canAttack
            val canAttackFlying = attackRaw["canattackflyingunits"]?.equals("true", true) ?: false
            val canAttackUnderwater = attackRaw["canattackunderwaterunits"]?.equals("true", true) ?: false

            // ---------- projectiles ----------
            val projectileSections = merged.keys.filter { it.startsWith("projectile_") }
            val projectiles = linkedMapOf<String, EngineProjectileCfg>()
            for ((i, sec) in projectileSections.withIndex()) {
                val p = merged[sec].orEmpty()
                projectiles[sec] = EngineProjectileCfg(
                    sectionName = sec,
                    // 原版 [projectile_1] 的数字后缀就是投射物索引（TurretConfig 用 projectile: 1 引用）
                    index = sec.removePrefix("projectile_").toIntOrNull() ?: (i + 1),
                    directDamage = p.f("directdamage", 0f),
                    areaDamage = p.f("areadamage", 0f),
                    areaRadius = p.f("arearadius", 35f),
                    speed = p.f("speed", 5f),
                    lifeTicks = p.f("life", 60f),
                    frame = p.f("frame", -1f).toInt(),
                    drawSize = p.f("drawsize", 1f),
                    image = p["image"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    shadowImage = p["shadowimage"]?.trim()?.takeIf { it.isNotEmpty() },
                    shadowFrame = p.f("shadowframe", -1f).toInt(),
                    // 原版 ProjectileTemplate：targetSpeed 默认 -1（不收敛），targetSpeedAcceleration 默认 0.1
                    acceleration = p.f("targetspeedacceleration", 0.1f),
                    turnSpeed = p.f("turnspeed", -1f),
                    targetSpeed = p.f("targetspeed", -1f),
                    instant = p["instant"].equals("true", true),
                    targetGround = p["targetground"].equals("true", true),
                    delayedStartTimer = p.timeF("delayedstarttimer", 0f),
                    fullSplashDamage = p["areadamagenofalloff"].equals("true", true),
                    splashRadiusBonus = p["arearadiusfromedge"].equals("true", true),
                    areaIgnoreUnitsCloserThan = p.f("areaignoreunitscloserthan", -1f),
                    friendlyFire = p["friendlyfire"].equals("true", true),
                    gravity = p.f("gravity", 0f),
                    trueGravity = p.f("truegravity", 0f),
                    ballistic = p["ballistic"].equals("true", true),
                    explodesOnTimerEnd = p["explodeonendoflife"].equals("true", true),
                    startZ = p.f("startz", p.f("initialunguidedspeedheight", 0f)),
                    velocityZ = p.f("velocityz", 0f),
                    damageToBuildings = p.f("buildingdamagemultiplier", 1f),
                    damageToAir = p.f("airdamagemultiplier", 1f),
                    shieldDamageMultiplier = p.f("shielddamagemultiplier", 1f),
                    shieldDeflectionMultiplier = p.f("shielddefectionmultiplier", 1f),
                    hullDamageMultiplier = p.f("hulldamagemultiplier", 1f),
                    armourIgnore = p.f("armourignoreamount", 0f),
                    tags = p["tags"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    excludesAir = p["excludesair"].equals("true", true),
                    canHitSubmerged = p["canhitsubmerged"].equals("true", true),
                    matchesTargetAltitude = p["matchestargetaltitude"].equals("true", true),
                    damageEnemiesOnly = p["damageenemiesonly"].equals("true", true),
                    trackHitUnits = p["trackhitsunits"].equals("true", true),
                    collidesWithTerrain = p["collideswithterrain"].equals("true", true),
                    killParentOnHit = p["killparentonhit"].equals("true", true),
                    minHeight = p.f("minheight", 40f),
                    maxHeight = p.f("maxheight", 60f),
                    damageType = p["damagetype"]?.trim()?.takeIf { it.isNotEmpty() },
                    trailEffect = p["traileffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) && !it.equals("true", true) && !it.equals("false", true) },
                    trailEffectRate = p.f("traileffectrate", 3f),
                    lightColor = p.colorOrNull("lightcolor"),
                    lightSize = p.f("lightsize", 0f),
                    color = p.colorOrNull("color"),
                    teamColorRatio = p.f("teamcolorratio", 0f),
                    teamColorRatioSourceRatio = p.f("teamcolorratiosourceratio", 1f - p.f("teamcolorratio", 0f)),
                    laserEffect = p["lasereffect"].equals("true", true),
                    lightingEffect = p["lightingeffect"].equals("true", true),
                    drawUnderUnits = p["drawunderunits"].equals("true", true),
                    instantReuseLast = p["instantreuselast"].equals("true", true),
                    beamImage = p["beamimage"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    beamImageStart = p["beamimagestart"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    beamImageEnd = p["beamimageend"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    beamImageStartRotated = p["beamimagestartrotated"].equals("true", true),
                    beamImageEndRotated = p["beamimageendrotated"].equals("true", true),
                    beamImageOffsetRate = p.f("beamimageoffsetrate", 0f),
                    glowScale = p.f("glowscale", 0f),
                    textureType = p.f("texturetype", 0f).toInt(),
                    frameWidth = p.f("framewidth", -1f).toInt(),
                    frameHeight = p.f("frameheight", -1f).toInt(),
                    frameColumns = p.f("framecolumns", 0f).toInt(),
                    hasTrail = p["traileffect"].equals("true", true),
                    targetGroundIncludeTargetHeight = p["targetgroundincludetargetheight"].equals("true", true),
                    lightCastOnGround = p["lightcastonground"].equals("true", true),
                    largeHitEffect = p["largehiteffect"].equals("true", true),
                    wobbleAmplitude = p.f("wobbleamplitude", 0f),
                    wobbleFrequency = p.timeF("wobblefrequency", 0f),
                    effectOnCreate = p["effectoncreate"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    explodeEffect = p["explodeeffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    explodeEffectOnShield = p["explodeeffectonshield"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    invisible = p["invisible"].equals("true", true),
                    drawType = p.f("drawtype", 0f).toInt(),
                    initialUnguidedSpeedX = p.f("initialunguidedspeedx", 0f),
                    initialUnguidedSpeedY = p.f("initialunguidedspeedy", 0f),
                    instantReuseLastAlsoChangeTurretAim = p["instantreuselastalsochangeturretaim"].equals("true", true),
                    moveWithParent = p["movewithparent"].equals("true", true)
                )
            }

            // ---------- turrets ----------
            val turretSections = merged.keys.filter { it.startsWith("turret_") }

            // 炮塔 copyFrom 父链解析（TurretConfig.java:348-360）：按名/数字索引查父炮塔；
            // 循环检测：沿父链回访到已见节即记循环（:354-356）。
            val turretParent: Map<String, String?> = turretSections.associateWith { sec ->
                val ref = merged[sec]?.get("copyfrom")?.trim()
                resolveSectionRef(ref, turretSections, "turret_")
            }
            val turretCycle = mutableSetOf<String>()
            fun turretCycleOf(sec: String): Boolean {
                val seen = linkedSetOf<String>()
                var cur = sec
                while (true) {
                    val p = turretParent[cur] ?: return false
                    if (!seen.add(p)) { turretCycle += sec; return true }
                    cur = p
                }
            }
            // 缺则补：父炮塔已有键不覆盖子级（IniFile.merge:864-876），父链自身继承结果已在 merged 父节内。
            for (sec in turretSections) {
                val parent = turretParent[sec] ?: continue
                val parentProps = merged[parent] ?: continue
                val childMap = merged[sec] ?: continue
                parentProps.forEach { (k, v) ->
                    if (k != "copyfrom" && !childMap.containsKey(k)) childMap[k] = v
                }
            }

            val turrets = mutableListOf<EngineTurretCfg>()
            if (turretSections.isEmpty()) {
                // CustomUnitConfigParser 2107-2114：没有 turret_ 节时补一个默认炮塔 (0,0)，shootDelay 用 attack 的
                turrets.add(
                    EngineTurretCfg(
                        sectionName = "turret_1(default)", index = 0, x = 0f, y = 0f,
                        projectileRef = null, projectileSection = null,
                        altProjectileRef = null, altProjectileSection = null,
                        turnSpeed = turretTurnSpeed, turnSpeedAcceleration = -1f, turnSpeedDeceleration = -1f,
                        canShoot = false, recoilOffset = 0f, recoilOutTime = 4f, recoilReturnTime = 7f,
                        shootFlame = null, shootLight = null, shootSound = null, idleDir = 0f, idleSpin = 0f,
                        canAttackMaxAngle = 5f, limitingRange = 99999f, limitingMinRange = -1f,
                        limitingAngle = null,
                        size = turretSize, barrelX = 0f, barrelY = 0f, image = null,
                        imageDrawOffsetX = 0f, imageDrawOffsetY = 0f, shootDelayOverride = -1f,
                        attachedTo = null, slave = false, linkedTurretRef = null, copyFrom = null,
                        invisible = false, warmupTicks = 0f, chargeEffectImage = null,
                        yAxisScaling = 1f, height = 0f, linkDelayWithTurret = null
                    )
                )
            } else {
                for ((i, sec) in turretSections.withIndex()) {
                    val t = merged[sec].orEmpty()
                    val ref = t["projectile"]?.trim()?.takeIf { it.isNotEmpty() }
                    val resolved = resolveProjectileSection(ref, projectileSections)
                    val altRef = t["altprojectile"]?.trim()?.takeIf { it.isNotEmpty() }
                    val altResolved = resolveProjectileSection(altRef, projectileSections)
                    if (ref != null && resolved == null) {
                        notes.add("[${sec}] projectile: $ref 未找到对应的 [projectile_*] 节")
                    }
                    val turnAccel = t.f("turnspeedacceleration", -1f)
                    var turnDecel = t.f("turnspeeddeceleration", -1f)
                    if (turnDecel < 0f) turnDecel = turnAccel // 源码 2132-2134：未设置时等于加速度
                    val limitingAngleRaw = t.f("limitingangle", Float.NaN)
                    turrets.add(
                        EngineTurretCfg(
                            sectionName = sec,
                            index = sec.removePrefix("turret_").toIntOrNull() ?: (i + 1),
                            x = t.f("x", 0f),
                            y = t.f("y", 0f),
                            projectileRef = ref,
                            projectileSection = resolved,
                            altProjectileRef = altRef,
                            altProjectileSection = altResolved,
                            turnSpeed = t.f("turnspeed", turretTurnSpeed),
                            turnSpeedAcceleration = turnAccel,
                            turnSpeedDeceleration = turnDecel,
                            canShoot = t["canshoot"]?.equals("false", true) != true,
                            recoilOffset = t.f("recoiloffset", 0f),
                            recoilOutTime = t.f("recoilouttime", 4f),
                            recoilReturnTime = t.timeF("recoilreturntime", 7f),
                            shootFlame = t["shootflame"]?.trim()?.takeIf { it.isNotEmpty() },
                            shootLight = t["shootlight"]?.trim()?.takeIf { it.isNotEmpty() },
                            shootSound = t["shootsound"]?.trim()?.takeIf { it.isNotEmpty() },
                            idleDir = t.f("idledir", 0f),
                            idleSpin = t.f("idlespin", 0f),
                            canAttackMaxAngle = t.f("canattackmaxangle", 5f),
                            limitingRange = t.f("limitingrange", 99999f),
                            limitingMinRange = t.f("limitingminrange", -1f),
                            limitingAngle = if (limitingAngleRaw.isNaN()) null else limitingAngleRaw,
                            interceptTags = t["interceptprojectileswithtags"]?.trim()?.takeIf { it.isNotEmpty() },
                            interceptUnderDistance = t.f("interceptprojectilesandunderdistance", 2000f),
                            interceptOverHeight = t.f("interceptprojectilesandoverheight", -999f),
                            interceptTargetingGroundUnderDistance = t.f("interceptprojectilesandtargetinggroundunderdistance", -1f),
                            size = t.f("size", turretSize),
                            barrelX = t.f("barrelx", 0f),
                            barrelY = t.f("barrely", t.f("size", 0f)),
                            image = t["image"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                            imageDrawOffsetX = t.f("imagedrawoffsetx", 0f),
                            imageDrawOffsetY = t.f("imagedrawoffsety", 0f),
                            shootDelayOverride = t.timeF("delay", t.timeF("shootdelay", -1f)),
                            attachedTo = t["attachedto"]?.trim()?.takeIf { it.isNotEmpty() },
                            slave = t["slave"].equals("true", true),
                            linkedTurretRef = t["linkedturret"]?.trim()?.takeIf { it.isNotEmpty() },
                            copyFrom = (t["copyfrom"] ?: index.currentDoc.section(sec)?.prop("copyFrom")?.value)?.trim()?.takeIf { it.isNotEmpty() },
                            invisible = t["invisible"].equals("true", true),
                            warmupTicks = t.timeF("warmup", 0f),
                            chargeEffectImage = t["chargeeffectimage"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                            yAxisScaling = t.f("yaxisscaling", 1f),
                            height = t.f("height", 0f),
                            linkDelayWithTurret = t["linkdelaywithturret"]?.trim()?.takeIf { it.isNotEmpty() },
                            shootSoundVol = t.f("shootsoundvol", Float.NaN).takeIf { !it.isNaN() },
                            shootLightColor = t.colorOrNull("shootlight"),
                            idleDirReversing = t.f("idledirreversing", Float.NaN).takeIf { !it.isNaN() },
                            warmupCallDownRate = t.f("warmupcalldownrate", Float.NaN).takeIf { !it.isNaN() },
                            warmupNoReset = t["warmupnoreset"]?.let { it.equals("true", true) },
                            warmupShootDelayTransfer = t.f("warmupshootdelaytransfer", Float.NaN).takeIf { !it.isNaN() },
                            warmupStartEffect = t["warmupstarteffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                            onShootPlayAnimation = t["onshootplayanimation"]?.trim()?.takeIf { it.isNotEmpty() },
                            barrelHeight = t.f("barrelheight", Float.NaN).takeIf { !it.isNaN() },
                            attachedToSection = resolveSectionRef(t["attachedto"]?.trim(), turretSections, "turret_"),
                            linkedTurretSection = resolveSectionRef(t["linkdelaywithturret"]?.trim(), turretSections, "turret_"),
                            parentTurretSection = turretParent[sec],
                            turretCopyFromCycle = turretCycleOf(sec)
                        )
                    )
                }
            }

            // ---------- leg / arm 节（LegConfig.java:150-160, 220-227；CPT:2228-2245） ----------
            val legSections = merged.keys.filter { it.matches(Regex("leg_\\d+")) }
                .sortedBy { it.removePrefix("leg_").toIntOrNull() ?: 999 }
            val armSections = merged.keys.filter { it.matches(Regex("arm_\\d+")) }
                .sortedBy { it.removePrefix("arm_").toIntOrNull() ?: 999 }
            val legs = mutableListOf<EngineLegCfg>()
            fun buildLeg(sec: String, isLeg: Boolean, prefix: String): EngineLegCfg {
                val p = merged[sec] ?: emptyMap()
                val copyIdx = p["copyfrom"]?.trim()?.toIntOrNull()
                var parentSec: String? = null
                var oob = false
                if (copyIdx != null && copyIdx != 0) {
                    val parentName = "$prefix$copyIdx"
                    if (copyIdx in 1..20 && merged.containsKey(parentName)) parentSec = parentName
                    else oob = true // LegConfig.java:157-158 越界抛错
                }
                val legImage = p["imageleg"] ?: p["imagemiddle"]
                val footImage = p["imagefoot"] ?: p["imageend"]
                val shadowImage = p["imagefootshadow"] ?: p["imageendshadow"]
                return EngineLegCfg(
                    sectionName = sec,
                    index = sec.removePrefix(prefix).toIntOrNull() ?: 1,
                    isLeg = isLeg,
                    copyFrom = copyIdx,
                    parentLegSection = parentSec,
                    copyFromOutOfRange = oob,
                    offsetX = p.f("x", 0f),
                    offsetY = p.f("y", 0f),
                    attachX = p.f("attachx", Float.NaN).takeIf { !it.isNaN() },
                    attachY = p.f("attachy", Float.NaN).takeIf { !it.isNaN() },
                    image = legImage?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    footImage = footImage?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    shadowImage = shadowImage?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    moveSpeed = p.f("movespeed", 1f),
                    rotateSpeed = p.f("rotatespeed", 3f),
                    spinRate = p.f("spinrate", 0f),
                    hiddenStatic = p["hidden"].equals("true", true)
                )
            }
            legSections.forEach { legs += buildLeg(it, true, "leg_") }
            armSections.forEach { legs += buildLeg(it, false, "arm_") }

            // ---------- action / autoTrigger 节 ----------
            val lineMap = index.currentDoc.sections.associateBy { it.name }
            val actionSections = mutableListOf<EngineActionSectionCfg>()
            for ((secName, props) in merged) {
                val isActionDef = secName.startsWith("action_") || secName.startsWith("hiddenaction_")
                val hasTrigger = props.containsKey("autotrigger") || props.containsKey("autotriggeronevent")
                if (!isActionDef && !hasTrigger) continue
                val rawSection = lineMap[secName]
                val rawProps = rawSection?.props?.map { it.rawKey to it.value } ?: emptyList()
                actionSections.add(
                    EngineActionSectionCfg(
                        sectionName = secName,
                        hidden = secName.startsWith("hiddenaction_"),
                        props = props,
                        rawProps = rawProps
                    )
                )
            }

            // ---------- @memory 声明 ----------
            val memories = linkedMapOf<String, String>()
            for (s in index.currentDoc.sections) {
                for (p in s.props) {
                    if (p.rawKey.startsWith("@memory", ignoreCase = true)) {
                        val decl = p.rawKey.substring("@memory".length).trim()
                        val parts = decl.split(':', limit = 2)
                        if (parts.size == 2 && parts[0].trim().isNotEmpty()) {
                            memories[parts[0].trim()] = parts[1].trim().substringBefore(' ')
                        }
                    }
                }
            }

            // ---------- 未模拟键 ----------
            val unsupported = mutableSetOf<String>()
            val supportedRaw = setOf("autotrigger", "autotriggeronevent") // handled by logic
            for ((sec, props) in merged) {
                for (k in props.keys) {
                    if (k in unsupportedKeySet) unsupported.add(k)
                }
            }
            // 旧版遗留：统计无法执行的单位级键
            unsupported.removeAll(emptySet())

            // ---------- 特效模板 [effect_*] ----------
            val customEffects = linkedMapOf<String, EngineEffectCfg>()
            for ((sec, props) in merged) {
                if (!sec.startsWith("effect_")) continue
                val name = sec.removePrefix("effect_")
                customEffects[name.lowercase(Locale.ROOT)] = parseEffectCfg(name, props)
            }

            // ---------- 动作节生成列表 spawnUnit/produceUnits/spawnUnits ----------
            val actionSpawnLists = linkedMapOf<String, List<EngineSpawnEntry>>()
            for (sec in actionSections) {
                val raw = sec.props["spawnunit"] ?: sec.props["produceunits"] ?: sec.props["spawnunits"] ?: continue
                actionSpawnLists[sec.sectionName] = parseSpawnList(raw)
            }

            return EngineUnitSpec(
                title = index.currentDoc.file.nameWithoutExtension,
                displayName = core["name"]?.takeIf { it.isNotBlank() } ?: index.currentDoc.file.nameWithoutExtension,
                merged = merged,
                core = core,
                graphics = g,
                movement = m,
                maxHp = maxHp,
                maxShield = maxShield,
                shieldRegen = shieldRegen,
                armour = armour,
                armourMinDamageToKeep = armourMinDamageToKeep,
                energyMax = energyMax,
                energyRegen = energyRegen,
                radius = radius,
                displayRadius = displayRadius,
                mass = mass,
                softCollisionOnAll = softCollisionOnAll,
                tags = tags,
                maxAttackRange = maxAttackRange,
                shootDelayTicks = shootDelayTicks,
                turretSize = turretSize,
                turretTurnSpeed = turretTurnSpeed,
                canAttack = canAttack,
                canAttackLandUnits = canAttackLand,
                canAttackFlyingUnits = canAttackFlying,
                canAttackUnderwaterUnits = canAttackUnderwater,
                turrets = turrets,
                projectiles = projectiles,
                legs = legs,
                actionSections = actionSections,
                customEffects = customEffects,
                actionSpawnLists = actionSpawnLists,
                memories = memories,
                unsupportedKeys = unsupported - supportedRaw,
                notes = notes
            )
        }

        private val unsupportedKeySet = setOf(
            "spawnunit", "spawnunits", "addwaypoint", "setunitmemory", "updateunitmemory",
            "setunitstats", "teleport", "convertto", "addglobalresource", "setglobalresource",
            "setteam", "setunittarget", "fireturretxatground", "alsotriggeraction"
        )

        /** 动作名 → [animation_<action>] 节后缀（Parser:1665-1679）。 */
        private val ANIMATION_ACTIONS = listOf(
            "moving", "idle", "attack", "created", "underConstruction",
            "underConstructionWithLinkedBuiltTime", "queuedUnits", "repair", "reclaim"
        )

        private fun parseAnimations(
            merged: Map<String, Map<String, String>>,
            graphicsRaw: Map<String, String>
        ): Map<String, EngineAnimationCfg> {
            val out = LinkedHashMap<String, EngineAnimationCfg>()
            for (action in ANIMATION_ACTIONS) {
                val secName = "animation_$action"
                // merged 的节名键统一小写（IniParser 归一化），这里必须按小写查，输出键仍保留原版动作名 camelCase。
                val sec = merged[secName.lowercase(Locale.ROOT)]
                val cfg = if (sec != null) {
                    val onActions = sec["onactions"]?.split(',', '，')?.map { it.trim() }
                        ?.filter { it.isNotEmpty() } ?: emptyList()
                    EngineAnimationCfg(
                        action = action,
                        start = sec.f("start", 0f).toInt(),
                        end = sec.f("end", -1f).toInt(),
                        speed = sec.f("speed", 40f),
                        pingPong = sec["pingpong"].equals("true", true),
                        scaleStart = sec.f("scalestart", 1f),
                        scaleEnd = sec.f("scaleend", 1f),
                        keyframeTimeScale = sec.f("keyframetimescale", 1f),
                        blendIn = sec.f("blendin", -1f),
                        blendOut = sec.f("blendout", -1f),
                        playbackRate = sec["playbackrate"]?.trim()?.takeIf { it.isNotEmpty() },
                        onActions = onActions,
                        onActionsQueuedUnitPlayAt = sec.f("onactionsqueuedunitplayat", 0f)
                    )
                } else {
                    // 回退旧写法：graphics 段内 animation_moving_start / animation_idle_end 等
                    val prefix = "animation${action.lowercase(Locale.ROOT)}"
                    val start = graphicsRaw.f("${prefix}start", 0f).toInt()
                    val end = graphicsRaw.f("${prefix}end", -1f).toInt()
                    val speed = graphicsRaw.f("${prefix}speed", 40f)
                    EngineAnimationCfg(action, start, end, speed)
                }
                out[action] = cfg
            }
            return out
        }

        private fun parseEffectCfg(name: String, p: Map<String, String>): EngineEffectCfg {
            val builtin = when (name.lowercase(Locale.ROOT)) {
                "small", "medium", "large", "smoke", "shockwave", "largeexplosion",
                "smallexplosion", "resourcepoolsmoke", "none" -> name
                else -> null
            }
            val anchor = p["imageanchor"]?.lowercase(Locale.ROOT)
            return EngineEffectCfg(
                name = name,
                builtin = builtin,
                image = p["image"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                imageShadow = p["imageshadow"]?.trim()?.takeIf { it.isNotEmpty() },
                frameIndex = p.f("frameindex", 0f).toInt(),
                frameIndexRandom = p.f("frameindexrandom", 0f).toInt(),
                totalFrames = p.f("totalframes", 1f).toInt().coerceAtLeast(1),
                frameWidth = p.f("framewidth", -1f).toInt(),
                frameHeight = p.f("frameheight", -1f).toInt(),
                frameColumns = p.f("framecolumns", 0f).toInt(),
                scaleFrom = p.f("scalefrom", 1f),
                scaleTo = p.f("scaleto", 1f),
                alpha = p.f("alpha", 1f),
                color = p.colorOrNull("color"),
                teamColorRatio = p.f("teamcolorratio", 0f),
                imageAnchorY = when (anchor) { "top" -> 0f; "bottom" -> 1f; else -> 0.5f },
                drawLayer = p["drawlayer"] ?: "ground",
                lifeTicks = p.timeF("life", 200f),
                lifeRandom = p.f("liferandom", 0f),
                xOffsetRelative = p.f("xoffsetrelative", 0f),
                yOffsetRelative = p.f("yoffsetrelative", 0f),
                hOffset = p.f("hoffset", 0f),
                xOffsetAbsolute = p.f("xoffsetabsolute", 0f),
                yOffsetAbsolute = p.f("yoffsetabsolute", 0f),
                animateFrameStart = p.f("animateframestart", 0f).toInt(),
                animateFrameEnd = p.f("animateframeend", 0f).toInt(),
                animateFrameSpeed = p.timeF("animateframespeed", 0.5f),
                animateFramePingPong = p["animateframepingpong"].equals("true", true),
                animateFrameLooping = p["animateframelooping"].equals("true", true),
                fadeInTime = p.timeF("fadeintime", 0f),
                fadeOut = p["fadeout"]?.equals("false", true) != true,
                attachedToUnit = p["attachedtounit"]?.equals("false", true) != true,
                shadow = p["shadow"].equals("true", true),
                trailEffect = p["traileffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("true", true) && !it.equals("false", true) },
                trailEffectRate = p.timeF("traileffectrate", 6f),
                spawnChance = p.f("spawnchance", 1f),
                scaleXFrom = p.f("scalexfrom", p.f("scalefrom", 1f)),
                scaleXTo = p.f("scalexto", p.f("scaleto", 1f)),
                scaleYFrom = p.f("scaleyfrom", p.f("scalefrom", 1f)),
                scaleYTo = p.f("scaleyto", p.f("scaleto", 1f)),
                xSpeedRelative = p.f("xspeedrelative", 0f),
                ySpeedRelative = p.f("yspeedrelative", 0f),
                hSpeed = p.f("hspeed", 0f),
                dirSpeed = p.f("dirspeed", 0f),
                pivotOffset = p.f("pivotoffset", 0f),
                dirOffset = p.f("diroffset", 0f),
                xOffsetRelativeRandom = p.f("xoffsetrelativerandom", 0f),
                yOffsetRelativeRandom = p.f("yoffsetrelativerandom", 0f),
                hOffsetRandom = p.f("hoffsetrandom", 0f),
                dirOffsetRandom = p.f("diroffsetrandom", 0f),
                xOffsetAbsoluteRandom = p.f("xoffsetabsoluterandom", 0f),
                yOffsetAbsoluteRandom = p.f("yoffsetabsoluterandom", 0f),
                blendMode = p["blendmode"]?.trim()?.takeIf { it.isNotEmpty() } ?: "alpha",
                drawUnderUnits = p["drawunderunits"].equals("true", true),
                delayedStartTimer = p.timeF("delayedstarttimer", 0f),
                delayedStartTimerRandom = p.f("delayedstarttimerrandom", 0f),
                liveAfterAttachedDies = p["liveafterattacheddies"]?.equals("false", true) != true,
                frameStartRandomAdd = p.f("animateframestartrandomadd", 0f).toInt(),
                animateFrameSpeedRandom = p.timeF("animateframespeedrandom", 0f),
                alsoEmitEffects = p["alsoemiteffects"]?.trim()?.takeIf { it.isNotEmpty() },
                alsoEmitEffectsOnDeath = p["alsoemiteffectsondeath"]?.trim()?.takeIf { it.isNotEmpty() },
                ifSpawnFailsEmitEffects = p["ifspawnfailsemiteffects"]?.trim()?.takeIf { it.isNotEmpty() },
                stripIndex = p["stripindex"]?.trim()?.takeIf { it.isNotEmpty() }
            )
        }

        private fun parseSpawnList(raw: String): List<EngineSpawnEntry> {
            val out = mutableListOf<EngineSpawnEntry>()
            for (entry in splitOutsideComma(raw)) {
                val paren = entry.indexOf('(')
                val head = if (paren > 0) entry.substring(0, paren) else entry
                val params = if (paren > 0) entry.substring(paren + 1, entry.lastIndexOf(')').coerceAtLeast(paren)) else ""
                val star = head.indexOf('*')
                val type = (if (star > 0) head.substring(0, star) else head).trim().trim('"', '\'')
                if (type.isEmpty()) continue
                val count = if (star > 0) head.substring(star + 1).trim().toIntOrNull() ?: 1 else 1
                val kv = params.split(',').mapNotNull { kv ->
                    val e = kv.indexOf('=')
                    if (e < 0) null else kv.substring(0, e).trim() to kv.substring(e + 1).trim()
                }.toMap()
                val neutral = kv["neutralteam"].equals("true", true)
                out.add(
                    EngineSpawnEntry(
                        unitType = type,
                        count = count,
                        offsetX = kv["offsetx"]?.toFloatOrNull() ?: 0f,
                        offsetY = kv["offsety"]?.toFloatOrNull() ?: 0f,
                        offsetZ = kv["offsetz"]?.toFloatOrNull() ?: 0f,
                        angle = kv["angle"]?.toFloatOrNull(),
                        teamMode = kv["team"]?.lowercase(Locale.ROOT) ?: if (neutral) "neutral" else null,
                        inheritSpeed = kv["inheritspeed"].equals("true", true)
                    )
                )
            }
            return out
        }

        private fun splitOutsideComma(raw: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var depth = 0
            for (ch in raw) {
                when (ch) {
                    '(' -> depth++
                    ')' -> depth = maxOf(0, depth - 1)
                    ',' -> if (depth == 0) { out.add(sb.toString().trim()); sb.clear() } else sb.append(ch)
                    else -> sb.append(ch)
                }
            }
            if (sb.isNotEmpty()) out.add(sb.toString().trim())
            return out
        }

        private fun resolveProjectileSection(ref: String?, projectileSections: List<String>): String? =
            resolveSectionRef(ref, projectileSections, prefix = "projectile_")

        /**
         * 通用节引用解析：先按 `<prefix><name>` 全名匹配，再按数字 id 匹配后缀，最后按后缀名近似匹配。
         * 供投射物（prefix=projectile_）与炮塔链接（prefix=turret_）共用，语义对齐
         * CustomUnitConfig.findProjectileTemplateByName / findProjectileConfigByName。
         */
        private fun resolveSectionRef(ref: String?, sections: List<String>, prefix: String): String? {
            val r = ref?.trim() ?: return null
            if (r.isEmpty()) return null
            val lower = r.lowercase(Locale.ROOT)
            // 先按完整节名精确匹配（attachedTo: turret_2 这类已带前缀的写法，原版 findProjectileConfigByName）。
            sections.firstOrNull { it.equals(lower, ignoreCase = true) }?.let { return it }
            sections.firstOrNull { it == "$prefix$lower" }?.let { return it }
            val asInt = lower.toIntOrNull()
            if (asInt != null) {
                sections.firstOrNull {
                    it.removePrefix(prefix).toIntOrNull() == asInt
                }?.let { return it }
            }
            sections.firstOrNull { it.removePrefix(prefix).equals(lower, ignoreCase = true) }?.let { return it }
            return null
        }

        /** 逗号分隔标签列表（core.tags，Parser:1239）。 */
        private fun String?.splitTagList(): List<String> {
            if (this == null) return emptyList()
            return split(',', '，').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        }

        private fun Map<String, String>.f(key: String, def: Float): Float {
            val raw = this[key]?.trim() ?: return def
            return parseEngineNumber(raw)?.toFloat()?.takeIf { it.isFinite() } ?: def
        }

        /** 时间字段：带 "s" 后缀 ×60 tick；裸数字按 tick（IniFile.parseUnitValue 761-779）。 */
        private fun Map<String, String>.timeF(key: String, def: Float): Float {
            val raw = this[key]?.trim() ?: return def
            if (raw.endsWith("s", ignoreCase = true)) {
                return parseEngineNumber(raw.removeSuffix("s"))?.toFloat()?.let { it * 60f } ?: def
            }
            return parseEngineNumber(raw)?.toFloat()?.takeIf { it.isFinite() } ?: def
        }

        /** 颜色解析为 ARGB Int；非法/缺省返回 null（CPT:170,209）。 */
        private fun Map<String, String>.colorOrNull(key: String): Int? {
            val raw = this[key]?.trim() ?: return null
            val v = parseColorInt(raw) ?: return null
            return v
        }

        private fun parseColorInt(raw: String): Int? {
            var s = raw.trim().trim('#')
            if (s.startsWith("0x", ignoreCase = true)) s = s.substring(2)
            return try {
                when (s.length) {
                    6 -> packArgb(255, parseRgb(s, 0), parseRgb(s, 2), parseRgb(s, 4))
                    8 -> packArgb(
                        parseRgb(s, 0), parseRgb(s, 2), parseRgb(s, 4), parseRgb(s, 6)
                    )
                    else -> null
                }
            } catch (_: Throwable) {
                null
            }
        }

        private fun parseRgb(s: String, off: Int): Int = s.substring(off, off + 2).toInt(16)

        /** 打包 ARGB 32 位整数（不依赖 android.graphics.Color，纯 JVM 可单测）。 */
        private fun packArgb(a: Int, r: Int, g: Int, b: Int): Int =
            ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }
}
