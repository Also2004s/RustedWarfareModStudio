package com.rwmodstudio.feature.engine

import java.util.Locale

/**
 * 内置引擎 v2：从合并后的 ini 配置（已走 copyFrom 继承链）解析出完整的单位规格。
 *
 * 字段与默认值逐条对照原版逆向源码 CustomUnitConfigParser.java / TurretConfig.java /
 * CustomProjectileTemplate.java / ProjectileTemplate.java / IniFile.parseUnitValue：
 *  - 时间字段（shootDelay 等）用 getTime：带 "s" 后缀 ×60 换算成 tick，否则本身就是 tick
 *  - moveSpeed / moveAccelerationSpeed / moveDecelerationSpeed / maxTurnSpeed 默认 1.0f
 *  - turnAcceleration 默认 1.0f，reverseSpeedPercentage 默认 0.6f，moveYAxisScaling 默认 1.0f
 *  - turretSize 默认 1.0f，turretTurnSpeed 默认 8.0f，shootDelay 默认 50 tick，maxAttackRange 默认 100
 *  - turret 缺省时原版会生成一个 (0,0) 的默认炮塔（CustomUnitConfigParser 2107-2114 行）
 */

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
    /** 移动动画（animation_moving_*）：end=-1 表示没有帧动画 keyframe（原版 AnimationConfig 默认 end=-1） */
    val animMoveStart: Int,
    val animMoveEnd: Int,
    /** 每帧持续 tick 数（原版 AnimationConfig.speed：keyframe 时间 = speed * (end-start+1)，默认 40） */
    val animMoveSpeed: Float,
    val animIdleStart: Int,
    val animIdleEnd: Int,
    val animIdleSpeed: Float,
    val dustEffect: Boolean
) {
    val hasMoveAnimation: Boolean get() = animMoveEnd >= 0 && animMoveEnd >= animMoveStart
    val hasIdleAnimation: Boolean get() = animIdleEnd >= 0 && animIdleEnd >= animIdleStart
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
    val isFixedFiring: Boolean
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
    val canAttackMaxAngle: Float,
    val limitingRange: Float,
    val limitingMinRange: Float,
    val size: Float,
    val barrelX: Float,
    val barrelY: Float,
    val image: String?,
    val imageDrawOffsetX: Float,
    val imageDrawOffsetY: Float,
    val shootDelayOverride: Float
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
    val acceleration: Float,
    val turnSpeed: Float,
    val targetSpeed: Float,
    val instant: Boolean,
    val targetGround: Boolean,
    val delayedStartTimer: Float,
    val fullSplashDamage: Boolean,
    val splashRadiusBonus: Boolean,
    val areaIgnoreUnitsCloserThan: Float,
    val friendlyFire: Boolean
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
    val radius: Float,
    val displayRadius: Float,
    val mass: Float,
    val softCollisionOnAll: Int,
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
            val radius = core.f("radius", 10f)
            val displayRadius = core.f("displayradius", radius)
            val mass = core.f("mass", 0f)
            val softCollisionOnAll = core.f("softcollisiononall", 0f).toInt()

            // ---------- graphics ----------
            val totalFrames = graphicsRaw.f("totalframes", 1f).toInt().coerceAtLeast(1)
            val frameW = graphicsRaw.f("framewidth", -1f).toInt()
            val frameH = graphicsRaw.f("frameheight", -1f).toInt()
            val defaultFrame = graphicsRaw.f("defaultframe", 0f).toInt().coerceIn(0, totalFrames - 1)
            val shadowRaw = graphicsRaw["imageshadow"]?.trim()
            val shadowAuto = shadowRaw.equals("AUTO", ignoreCase = true)
            val shadowAutoAnim = shadowRaw.equals("AUTO_ANIMATED", ignoreCase = true)
            val shadowHasFrames = shadowAutoAnim || graphicsRaw["imageshadowframes"].equals("true", true)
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
                animMoveStart = graphicsRaw.f("animationmovingstart", 0f).toInt(),
                animMoveEnd = graphicsRaw.f("animationmovingend", -1f).toInt(),
                animMoveSpeed = graphicsRaw.f("animationmovingspeed", 40f),
                animIdleStart = graphicsRaw.f("animationidlestart", 0f).toInt(),
                animIdleEnd = graphicsRaw.f("animationidleend", -1f).toInt(),
                animIdleSpeed = graphicsRaw.f("animationidlespeed", 40f),
                dustEffect = graphicsRaw["dusteffect"].equals("true", true)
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
                isFixedFiring = attackRaw["isfixedfiring"].equals("true", true)
            )

            // ---------- attack ----------
            val maxAttackRange = attackRaw.f("maxattackrange", 100f)
            val shootDelayTicks = attackRaw.f("shootdelay", 50f).let { if (it <= 0f) 1f else it }.toInt()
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
                    // 原版 ProjectileTemplate：targetSpeed 默认 -1（不收敛），targetSpeedAcceleration 默认 0.1
                    acceleration = p.f("targetspeedacceleration", 0.1f),
                    turnSpeed = p.f("turnspeed", -1f),
                    targetSpeed = p.f("targetspeed", -1f),
                    instant = p["instant"].equals("true", true),
                    targetGround = p["targetground"].equals("true", true),
                    delayedStartTimer = p.f("delayedstarttimer", 0f),
                    fullSplashDamage = p["areadamagenofalloff"].equals("true", true),
                    splashRadiusBonus = p["arearadiusfromedge"].equals("true", true),
                    areaIgnoreUnitsCloserThan = p.f("areaignoreunitscloserthan", -1f),
                    friendlyFire = p["friendlyfire"].equals("true", true)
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
                        turnSpeed = turretTurnSpeed, turnSpeedAcceleration = -1f, turnSpeedDeceleration = -1f,
                        canShoot = false, recoilOffset = 0f, recoilOutTime = 4f, recoilReturnTime = 7f,
                        shootFlame = null, shootLight = null, shootSound = null, idleDir = 0f,
                        canAttackMaxAngle = 5f, limitingRange = 99999f, limitingMinRange = -1f,
                        size = turretSize, barrelX = 0f, barrelY = 0f, image = null,
                        imageDrawOffsetX = 0f, imageDrawOffsetY = 0f, shootDelayOverride = -1f
                    )
                )
            } else {
                for ((i, sec) in turretSections.withIndex()) {
                    val t = merged[sec].orEmpty()
                    val ref = t["projectile"]?.trim()?.takeIf { it.isNotEmpty() }
                    val resolved = resolveProjectileSection(ref, projectileSections)
                    if (ref != null && resolved == null) {
                        notes.add("[${sec}] projectile: $ref 未找到对应的 [projectile_*] 节")
                    }
                    val turnAccel = t.f("turnspeedacceleration", -1f)
                    var turnDecel = t.f("turnspeeddeceleration", -1f)
                    if (turnDecel < 0f) turnDecel = turnAccel // 源码 2132-2134：未设置时等于加速度
                    turrets.add(
                        EngineTurretCfg(
                            sectionName = sec,
                            index = sec.removePrefix("turret_").toIntOrNull() ?: (i + 1),
                            x = t.f("x", 0f),
                            y = t.f("y", 0f),
                            projectileRef = ref,
                            projectileSection = resolved,
                            turnSpeed = t.f("turnspeed", turretTurnSpeed),
                            turnSpeedAcceleration = turnAccel,
                            turnSpeedDeceleration = turnDecel,
                            canShoot = t["canshoot"]?.equals("false", true) != true,
                            recoilOffset = t.f("recoiloffset", 0f),
                            recoilOutTime = t.f("recoilouttime", 4f),
                            recoilReturnTime = t.f("recoilreturntime", 7f),
                            shootFlame = t["shootflame"]?.trim()?.takeIf { it.isNotEmpty() },
                            shootLight = t["shootlight"]?.trim()?.takeIf { it.isNotEmpty() },
                            shootSound = t["shootsound"]?.trim()?.takeIf { it.isNotEmpty() },
                            idleDir = t.f("idledir", 0f),
                            canAttackMaxAngle = t.f("canattackmaxangle", 5f),
                            limitingRange = t.f("limitingrange", 99999f),
                            limitingMinRange = t.f("limitingminrange", -1f),
                            size = t.f("size", turretSize),
                            barrelX = t.f("barrelx", 0f),
                            barrelY = t.f("barrely", 0f),
                            image = t["image"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", true) },
                            imageDrawOffsetX = t.f("imagedrawoffsetx", 0f),
                            imageDrawOffsetY = t.f("imagedrawoffsety", 0f),
                            shootDelayOverride = t.f("shootdelay", -1f)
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
                radius = radius,
                displayRadius = displayRadius,
                mass = mass,
                softCollisionOnAll = softCollisionOnAll,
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

        private fun Map<String, String>.f(key: String, def: Float): Float {
            val raw = this[key]?.trim() ?: return def
            return parseEngineNumber(raw)?.toFloat()?.takeIf { it.isFinite() } ?: def
        }
    }
}