package com.rwmodstudio.feature.engine

import java.util.Locale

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
    val animIdleSpeed: Float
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
    val linkDelayWithTurret: String?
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
    // ---- 视觉 / 特效字段（CPT:81-220） ----
    val trailEffect: String? = null,
    val trailEffectRate: Float = 3f,
    val lightColor: Int? = null,
    val lightSize: Float = 0f,
    val color: Int? = null,
    val teamColorRatio: Float = 0f,
    val laserEffect: Boolean = false,
    val lightingEffect: Boolean = false,
    val drawUnderUnits: Boolean = false,
    val instantReuseLast: Boolean = false,
    val beamImage: String? = null,
    val beamImageStart: String? = null,
    val beamImageEnd: String? = null,
    val beamImageStartRotated: Boolean = false,
    val beamImageEndRotated: Boolean = false,
    val beamImageOffsetRate: Float = 0f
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
    /** 可自动触发/动作节（含 autoTrigger / autoTriggerOnEvent 的任意节 + [action_*] + [hiddenAction_*]） */
    val actionSections: List<EngineActionSectionCfg>,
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

        fun fromMerged(index: ProjectIndex, merged: Map<String, Map<String, String>>): EngineUnitSpec {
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
            val shadowHasFrames = shadowAutoAnim || graphicsRaw["imageshadowframes"].equals("true", true)

            // 动作动画表：优先独立 [animation_<action>] 节；回退 graphics 段内 `animation_<action>_<key>` 旧写法。
            val animations = parseAnimations(merged, graphicsRaw)
            val moveAnim = animations["moving"]
            val idleAnim = animations["idle"]

            val drawLayerRaw = graphicsRaw["drawlayer"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) }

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
                animIdleSpeed = idleAnim?.speed ?: 40f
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
                    trailEffect = p["traileffect"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) && !it.equals("true", true) && !it.equals("false", true) },
                    trailEffectRate = p.f("traileffectrate", 3f),
                    lightColor = p.colorOrNull("lightcolor"),
                    lightSize = p.f("lightsize", 0f),
                    color = p.colorOrNull("color"),
                    teamColorRatio = p.f("teamcolorratio", 0f),
                    laserEffect = p["lasereffect"].equals("true", true),
                    lightingEffect = p["lightingeffect"].equals("true", true),
                    drawUnderUnits = p["drawunderunits"].equals("true", true),
                    instantReuseLast = p["instantreuselast"].equals("true", true),
                    beamImage = p["beamimage"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    beamImageStart = p["beamimagestart"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    beamImageEnd = p["beamimageend"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                    beamImageStartRotated = p["beamimagestartrotated"].equals("true", true),
                    beamImageEndRotated = p["beamimageendrotated"].equals("true", true),
                    beamImageOffsetRate = p.f("beamimageoffsetrate", 0f)
                )
            }

            // ---------- turrets ----------
            val turretSections = merged.keys.filter { it.startsWith("turret_") }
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
                            copyFrom = t["copyfrom"]?.trim()?.takeIf { it.isNotEmpty() },
                            invisible = t["invisible"].equals("true", true),
                            warmupTicks = t.timeF("warmup", 0f),
                            chargeEffectImage = t["chargeeffectimage"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                            yAxisScaling = t.f("yaxisscaling", 1f),
                            height = t.f("height", 0f),
                            linkDelayWithTurret = t["linkdelaywithturret"]?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    )
                }
            }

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
                actionSections = actionSections,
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
            "queuedUnits", "repair", "reclaim"
        )

        private fun parseAnimations(
            merged: Map<String, Map<String, String>>,
            graphicsRaw: Map<String, String>
        ): Map<String, EngineAnimationCfg> {
            val out = LinkedHashMap<String, EngineAnimationCfg>()
            for (action in ANIMATION_ACTIONS) {
                val secName = "animation_$action"
                val sec = merged[secName]
                val cfg = if (sec != null) {
                    EngineAnimationCfg(
                        action = action,
                        start = sec.f("start", 0f).toInt(),
                        end = sec.f("end", -1f).toInt(),
                        speed = sec.f("speed", 40f),
                        pingPong = sec["pingpong"].equals("true", true),
                        scaleStart = sec.f("scalestart", 1f),
                        scaleEnd = sec.f("scaleend", 1f),
                        keyframeTimeScale = sec.f("keyframetimescale", 1f)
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

        private fun resolveProjectileSection(ref: String?, projectileSections: List<String>): String? {
            val r = ref?.trim() ?: return null
            if (r.isEmpty()) return null
            val lower = r.lowercase(Locale.ROOT)
            // 先按节名后缀匹配（projectile_<name>）
            projectileSections.firstOrNull { it == "projectile_$lower" }?.let { return it }
            // 再按数字 id 匹配（projectile: 1 → projectile_1；也允许 projectile_01 之类）
            val asInt = lower.toIntOrNull()
            if (asInt != null) {
                projectileSections.firstOrNull {
                    it.removePrefix("projectile_").toIntOrNull() == asInt
                }?.let { return it }
            }
            // 最后按节内 projectileName / 名称近似
            projectileSections.firstOrNull { it.removePrefix("projectile_").equals(lower, ignoreCase = true) }?.let { return it }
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
