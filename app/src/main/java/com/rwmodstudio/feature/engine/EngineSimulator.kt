package com.rwmodstudio.feature.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

// ===========================================================================
// 贴图资源解析（项目内置资源 / APK 打包的原版资源）
// ===========================================================================

sealed class EngineAssetSource {
    data class Local(val file: File) : EngineAssetSource()
    data class Bundled(val assetPath: String) : EngineAssetSource()
}

object EngineAssetResolver {
    fun resolve(context: Context, projectRoot: String, unitFile: File, rawRef: String?): EngineAssetSource? {
        var raw = rawRef?.trim()?.trim('"', '\'') ?: return null
        if (raw.isEmpty()) return null
        if (raw.startsWith("SHADOW:", true)) raw = raw.substring(7).trim()
        val lower = raw.lowercase(Locale.ROOT)
        if (lower == "auto" || lower == "none" || lower == "auto_animated" || raw.startsWith("#")) return null

        val root = File(projectRoot)
        val unitDir = unitFile.parentFile
        val isCoreOrShared = raw.startsWith("CORE:", true) || raw.startsWith("SHARED:", true)
        val rest = when {
            raw.startsWith("CORE:", true) -> raw.substring(5)
            raw.startsWith("SHARED:", true) -> raw.substring(7)
            raw.startsWith("ROOT:", true) -> raw.substring(5)
            else -> raw
        }.replace('\\', '/').trimStart('/')

        // 项目内文件优先：项目根、单位所在目录、项目 units 目录
        if (!isCoreOrShared) {
            val localCandidates = mutableListOf<File>()
            unitDir?.let { localCandidates.add(File(it, rest)) }
            localCandidates.add(File(root, rest))
            localCandidates.add(File(root, "units/$rest"))
            localCandidates.firstOrNull { it.isFile }?.let { return EngineAssetSource.Local(it) }
        }

        // 内置原版资源兜底
        val bundledCandidates = mutableListOf<String>()
        if (isCoreOrShared) {
            bundledCandidates.add("engine/vanilla/units/shared/$rest")
            bundledCandidates.add("engine/vanilla/units/$rest")
            bundledCandidates.add("engine/vanilla/$rest")
        }
        if (raw.startsWith("ROOT:", true)) {
            bundledCandidates.add("engine/vanilla/units/$rest")
        }
        bundledCandidates.add("engine/vanilla/units/shared/$rest")
        bundledCandidates.add("engine/vanilla/units/$rest")
        // 局部图片名（如 tank.png）在原版单位目录里按文件名兜底查找
        val leaf = rest.substringAfterLast('/')
        if (leaf != rest) bundledCandidates.add("engine/vanilla/units/$leaf")
        for (p in bundledCandidates.distinct()) {
            if (assetExists(context, p)) return EngineAssetSource.Bundled(p)
        }
        return null
    }

    fun existsInProject(projectRoot: String, unitFile: File, rawRef: String?): Boolean {
        val raw = rawRef?.trim()?.trim('"', '\'') ?: return false
        if (raw.isEmpty()) return false
        val lower = raw.lowercase(Locale.ROOT)
        if (lower == "auto" || lower == "none" || raw.startsWith("#")) return true
        if (raw.startsWith("CORE:", true) || raw.startsWith("SHARED:", true)) return true
        val rest = if (raw.startsWith("ROOT:", true)) raw.substring(5) else raw
        val s = rest.replace('\\', '/').trimStart('/')
        val candidates = listOfNotNull(
            unitFile.parentFile?.let { File(it, s) },
            File(projectRoot, s),
            File(projectRoot, "units/$s")
        )
        return candidates.any { it.isFile }
    }

    fun decode(context: Context, source: EngineAssetSource?): Bitmap? {
        if (source == null) return null
        return try {
            when (source) {
                is EngineAssetSource.Local -> BitmapFactory.decodeFile(source.file.absolutePath)
                is EngineAssetSource.Bundled -> context.assets.open(source.assetPath).use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun decodeAsset(context: Context, assetPath: String): Bitmap? {
        return try {
            context.assets.open(assetPath).use { BitmapFactory.decodeStream(it) }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun assetExists(context: Context, path: String): Boolean {
        return try {
            context.assets.open(path).use { true }
        } catch (_: Throwable) {
            false
        }
    }
}

// ===========================================================================
// 原版地图资源（打包在 assets/engine/vanilla/maps 与 tilesets）
// ===========================================================================

data class EngineMapEntry(
    val label: String,
    val assetPath: String? = null,
    val file: File? = null
)

object EngineMapAssets {
    const val VANILLA_ROOT = "engine/vanilla"

    /** 读取打包的原版地图索引（assets/engine/vanilla/map_index.txt，格式：category/map.tmx 每行一个）。 */
    fun listVanillaMaps(context: Context): List<EngineMapEntry> {
        val out = mutableListOf<EngineMapEntry>()
        try {
            context.assets.open("$VANILLA_ROOT/map_index.txt").bufferedReader().useLines { lines ->
                for (raw in lines) {
                    val rel = raw.trim().trim('\uFEFF')
                    if (rel.isEmpty()) continue
                    val label = rel.removeSuffix(".tmx")
                    out.add(EngineMapEntry(label = label, assetPath = "$VANILLA_ROOT/maps/$rel"))
                }
            }
        } catch (_: Throwable) {
            // 索引不存在时尝试直接列出 maps 目录
            try {
                val names = context.assets.list("$VANILLA_ROOT/maps") ?: emptyArray()
                for (n in names.filter { it.endsWith(".tmx") }) {
                    out.add(EngineMapEntry(label = n.removeSuffix(".tmx"), assetPath = "$VANILLA_ROOT/maps/$n"))
                }
            } catch (_: Throwable) {
            }
        }
        return out
    }

    /** 项目里的地图（root 目录下 maps 子目录中的 tmx 文件）。 */
    fun listProjectMaps(root: String): List<EngineMapEntry> {
        val out = mutableListOf<EngineMapEntry>()
        if (root.isBlank()) return out
        val dir = File(root, "maps")
        if (!dir.isDirectory) return out
        try {
            dir.walkTopDown().maxDepth(3).filter { it.isFile && it.extension.equals("tmx", true) }.take(200).forEach {
                out.add(EngineMapEntry(label = "项目/${it.name.removeSuffix(".tmx")}", file = it))
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun load(context: Context, root: String, entry: EngineMapEntry): EngineMapLoadResult? {
        return try {
            if (entry.file != null) {
                val text = entry.file.readText()
                val tilesetDir = listOf(
                    File(root, "tilesets"),
                    File(entry.file.parentFile, "tilesets"),
                    File(entry.file.parentFile, "..")
                ).firstOrNull { it.isDirectory }
                EngineMapLoader.parse(text, entry.file.parentFile, tilesetDir)
            } else if (entry.assetPath != null) {
                val text = context.assets.open(entry.assetPath).bufferedReader().use { it.readText() }
                EngineMapLoader.parse(text, null, null)
            } else null
        } catch (_: Throwable) {
            null
        }
    }

    /** 读取打包 tilesets/bitmaps 下的图片（地图贴图渲染用）。 */
    fun decodeTilesetBitmap(context: Context, imageSource: String, cache: MutableMap<String, Bitmap?>): Bitmap? {
        val leaf = imageSource.replace('\\', '/').substringAfterLast('/')
        val key = "bitmaps/$leaf"
        if (cache.containsKey(key)) return cache[key]
        val path = "$VANILLA_ROOT/tilesets/$key"
        val bmp = EngineAssetResolver.decodeAsset(context, path)
        cache[key] = bmp
        return bmp
    }
}

// ===========================================================================
// 打包原版资产读取（供 EngineProjectLoader.load(..., vanillaInis, extraModRoots, vanillaAssetPaths)）
// ===========================================================================

object EngineVanillaAssets {
    @Volatile
    private var iniCache: Map<String, String>? = null

    @Volatile
    private var pathCache: Set<String>? = null

    /** 遍历 assets/engine/vanilla/units 下的全部 .ini / .template，返回 相对路径 -> 文本（结果缓存）。 */
    fun readVanillaInis(context: Context): Map<String, String> {
        iniCache?.let { return it }
        val out = LinkedHashMap<String, String>()
        walk(context, "engine/vanilla/units") { rel, text ->
            val l = rel.lowercase(Locale.ROOT)
            if (l.endsWith(".ini") || l.endsWith(".template")) out[rel] = text
        }
        iniCache = out
        return out
    }

    /** 遍历 assets/engine/vanilla 下全部文件，返回相对路径（小写）集合（结果缓存）。 */
    fun readAssetPaths(context: Context): Set<String> {
        pathCache?.let { return it }
        val out = LinkedHashSet<String>()
        walk(context, "engine/vanilla") { rel, _ -> out.add(rel.lowercase(Locale.ROOT)) }
        pathCache = out
        return out
    }

    private fun walk(context: Context, dir: String, cb: (String, String) -> Unit) {
        try {
            val children = context.assets.list(dir) ?: return
            for (child in children) {
                val full = if (dir.isEmpty()) child else "$dir/$child"
                val rel = full.removePrefix("engine/vanilla/")
                val sub = try { context.assets.list(full) } catch (_: Throwable) { null }
                if (sub != null) {
                    walk(context, full, cb)
                } else {
                    val text = try {
                        context.assets.open(full).bufferedReader().use { it.readText() }
                    } catch (_: Throwable) {
                        ""
                    }
                    cb(rel, text)
                }
            }
        } catch (_: Throwable) {
        }
    }
}

// ===========================================================================
// 模拟快照（UI 与测试共用）
// ===========================================================================

data class SimLog(val tick: Long, val text: String)

/** 单位贴图引用集合（全部为原始 ini 字符串；UI 用 EngineAssetResolver 解析）。 */
data class SimImageRefs(
    val image: String?,
    val imageTurret: String?,
    val imageBack: String?,
    val imageShadow: String?,
    val imageShield: String?,
    val imageWreak: String?,
    val iconBuild: String?,
    val imageOffsetX: Float,
    val imageOffsetY: Float,
    val imageOffsetH: Float,
    val shadowOffsetX: Float,
    val shadowOffsetY: Float
)

data class SimTurretRender(
    val index: Int,
    val angleDeg: Float,
    val worldX: Float,
    val worldY: Float,
    val barrelWorldX: Float,
    val barrelWorldY: Float,
    val recoil: Float,
    val cooldownTicks: Float,
    val canShoot: Boolean,
    val image: String?,
    val shotCount: Int,
    // —— 新增（后坐力两段曲线 / 炮塔从属 / 限制）——
    val recoilX: Float = 0f,
    val recoilY: Float = 0f,
    val recoilValue: Float = 0f,
    val recoilT: Float = 0f,
    val recoilStage: String = "idle", // idle / out / return
    val attachedTo: String? = null,
    val slave: Boolean = false,
    val linkedTurretRef: String? = null,
    val invisible: Boolean = false,
    val warmupTicks: Float = 0f,
    val chargeEffectImage: String? = null,
    val idleSpin: Float = 0f,
    val idleDir: Float = 0f,
    val limitingAngle: Float? = null,
    val canAttackMaxAngle: Float = 5f,
    val limitingRange: Float = 99999f,
    val limitingMinRange: Float = -1f
)

data class SimUnitRender(
    val id: Int,
    val team: Int,
    val isPrimary: Boolean,
    val x: Float,
    val y: Float,
    val headingDeg: Float,
    val throttle: Float,
    val hp: Float,
    val maxHp: Float,
    val shield: Float,
    val alive: Boolean,
    val displayFrame: Int,
    val isMoving: Boolean,
    val isAttacking: Boolean,
    val turrets: List<SimTurretRender>,
    val radius: Float,
    val displayRadius: Float,
    val mass: Float,
    val movementType: String,
    // —— 新增（动画 / 防御 / 层级 / 贴图引用）——
    val actionName: String = "idle",
    val armour: Float = 0f,
    val maxShield: Float = 0f,
    val tags: List<String> = emptyList(),
    val imageRefs: SimImageRefs? = null,
    val drawLayer: String = "ground",
    val drawOrder: Int = 2,
    val isDead: Boolean = false
)

data class SimProjectileRender(
    val id: Int,
    val x: Float,
    val y: Float,
    val rotationDeg: Float,
    val image: String?,
    val frame: Int,
    val drawSize: Float,
    val remainingTicks: Float,
    val team: Int,
    // —— 新增（帧规则 / 高度 / 层级 / 外观）——
    val frameIndex: Int = 0,
    val scale: Float = 1f,
    val z: Float = 0f,
    val drawLayer: String = "projectiles",
    val shadowImage: String? = null,
    val shadowFrame: Int = -1,
    val color: Int? = null,
    val teamColorRatio: Float = 0f,
    val tags: List<String> = emptyList(),
    val instant: Boolean = false
)

/** 统一特效渲染：kind = flame / light / dust。 */
data class SimEffectRender(
    val id: Int,
    val kind: String,
    val x: Float,
    val y: Float,
    val rotationDeg: Float,
    val ageTicks: Int,
    val totalTicks: Int,
    val ref: String?,
    val color: Int?,
    val size: Float
)

/** 兼容旧快照：炮口火焰（= effects 中 kind=flame 的条目）。 */
data class SimFlameRender(
    val id: Int,
    val x: Float,
    val y: Float,
    val rotationDeg: Float,
    val ageTicks: Int,
    val totalTicks: Int,
    val shootFlame: String?
)

data class SimWreckRender(
    val id: Int,
    val team: Int,
    val x: Float,
    val y: Float,
    val headingDeg: Float,
    val ageTicks: Int,
    val frame: Int,
    // —— 新增 ——
    val imageRef: String? = null,
    val drawLayer: String = "wreaks",
    val drawOrder: Int = 0
)

data class SimTriggerInfo(
    val sectionName: String,
    val event: String?,
    val condition: String?,
    val status: String
)

data class SimSnapshot(
    val tick: Long,
    val units: List<SimUnitRender>,
    val projectiles: List<SimProjectileRender>,
    val flames: List<SimFlameRender>,
    val wrecks: List<SimWreckRender>,
    val path: List<EnginePoint>,
    val pathIndex: Int,
    val targetPoint: EnginePoint?,
    val patrolEnabled: Boolean,
    val logs: List<SimLog>,
    val memory: Map<String, String>,
    val triggers: List<SimTriggerInfo>,
    val mapLabel: String,
    val unitSpec: EngineUnitSpec,
    val unitFile: File?,
    val unitKey: String,
    // —— 新增 ——
    val lights: List<SimEffectRender> = emptyList(),
    val dusts: List<SimEffectRender> = emptyList(),
    val effects: List<SimEffectRender> = emptyList(),
    val resources: Map<String, String> = emptyMap(),
    val primaryTeam: Int = 0
)

// ===========================================================================
// 模拟器（60Hz，一个玩家单位 + 一个静止敌方靶标，跑在地图 / 平地网格上）
// 场景固定单单位，不做混战 / 经济 / 生产；视觉 / 动画 / 特效 / 事件 / 动作 hook 按原版源码对齐。
// ===========================================================================

class EngineSimulator(
    val spec: EngineUnitSpec,
    val unitFile: File? = null,
    val unitKey: String = spec.title
) {
    companion object {
        const val TEAM_PLAYER = 0
        const val TEAM_ENEMY = 1
        const val TICKS_PER_SECOND = 60
        const val ARRIVE_RADIUS = 4f
        private const val MAX_LOGS = 260
        private const val MAX_FLAME_TICKS = 8
        private const val MAX_LIGHT_TICKS = 40
        private const val MAX_DUST_TICKS = 12
        private const val DEFAULT_DUST_RATE = 11f
    }

    var map: EngineMap? = null
        private set
    var mapLabel: String = "平地测试场"
        private set

    private val movementParams = MovementParams(
        moveSpeed = spec.movement.moveSpeed,
        maxTurnSpeed = spec.movement.maxTurnSpeed,
        moveAccelerationSpeed = spec.movement.moveAccelerationSpeed,
        moveDecelerationSpeed = spec.movement.moveDecelerationSpeed,
        turnAcceleration = spec.movement.turnAcceleration,
        movementType = spec.movement.movementType,
        moveSlidingMode = spec.movement.moveSlidingMode,
        moveIgnoringBody = spec.movement.moveIgnoringBody,
        moveYAxisScaling = spec.movement.moveYAxisScaling,
        reverseSpeedPercentage = spec.movement.reverseSpeedPercentage,
        isFixedFiring = spec.movement.isFixedFiring,
        radius = spec.radius,
        displayRadius = spec.displayRadius,
        mass = if (spec.mass > 0f) spec.mass else 3000f,
        softCollisionOnAll = spec.softCollisionOnAll
    )

    private val movementWorld = object : MovementWorld {
        override fun isPassableAt(x: Float, y: Float, movementType: String, radius: Float): Boolean {
            val m = map ?: return true
            return m.isPassableAt(x, y, movementType, radius)
        }

        override fun blockLevelAt(x: Float, y: Float): Int {
            val m = map ?: return 0
            return m.blockLevelAt(x, y)
        }
    }

    private val movementModel = MovementModel(movementParams, movementWorld)

    private val weaponParams: WeaponParams = buildWeaponParams()
    private val weaponSystem = WeaponSystem(weaponParams)
    private val turretStates: MutableList<TurretState> = MutableList(weaponParams.turrets.size) { TurretState(angleDeg = 0f) }
    private val turretShotCounts = IntArray(weaponParams.turrets.size)
    private val recoilTicks = FloatArray(weaponParams.turrets.size) { -1f }

    private val primaryMove = MovementState(x = 0f, y = 0f, headingDeg = 0f)
    private var primaryTeam = TEAM_PLAYER
    private var primaryAlive = true
    private var primaryPositionZ = 0f
    private var primaryEnergy = 0.0

    private val primaryState = WeaponUnitState(
        turrets = turretStates,
        hp = spec.maxHp,
        maxShield = spec.maxShield,
        shield = spec.maxShield,
        armour = spec.armour,
        armourMinDamageToKeep = spec.armourMinDamageToKeep
    )

    private var dummyX = 0f
    private var dummyY = 0f
    private var dummyHeading = 180f
    private val dummyState = WeaponUnitState(
        turrets = emptyList(),
        hp = spec.maxHp,
        maxShield = spec.maxShield,
        shield = spec.maxShield,
        armour = spec.armour,
        armourMinDamageToKeep = spec.armourMinDamageToKeep
    )

    // 动画状态（主单位）
    private var primaryAction = "idle"
    private var primaryAnimTime = 0f
    private var primaryPingPongDir = 1f
    private var cachedDisplayFrame = 0

    private var tick = 0L
    private var nextProjectileId = 1
    private var nextEffectId = 1
    private val projectiles = mutableListOf<WeaponProjectile>()
    private val effects = mutableListOf<SimEffect>()
    private val wrecks = mutableListOf<SimWreck>()
    private val logList = ArrayDeque<SimLog>()
    private val resources = linkedMapOf<String, String>()
    private val cooldownFrames = linkedMapOf<String, Int>()
    private var dustCounter = 0

    // 巡逻 / 移动
    private var autoPatrol = true
    private var patrolA: EnginePoint? = null
    private var patrolB: EnginePoint? = null
    private var patrolAtB = false
    private var manualGoal: EnginePoint? = null
    private var currentPath: List<EnginePoint> = emptyList()
    private var pathIndex = 0
    private var targetPoint: EnginePoint? = null

    // 逻辑触发器：主单位与靶标各自一个 Runner，谁受伤谁触发自己的 tookDamage
    private val triggerSpecs: List<TriggerSpec> = try {
        TriggerParser.parse(spec.merged)
    } catch (_: Throwable) {
        emptyList()
    }
    private val primaryMemory = linkedMapOf<String, String>()
    private val dummyMemory = linkedMapOf<String, String>()
    private val primaryHost = SimLogicHost("unit_0")
    private val dummyHost = SimLogicHost("unit_1")
    private val primaryRunner = TriggerRunner(triggerSpecs, LogicEvaluator(primaryHost), primaryHost)
    private val dummyRunner = TriggerRunner(triggerSpecs, LogicEvaluator(dummyHost), dummyHost)
    private var drainedPrimaryLogs = 0
    private var drainedDummyLogs = 0
    private var completeAndActiveFired = false

    private class SimEffect(
        val id: Int,
        val kind: String, // flame / light / dust
        val x: Float,
        val y: Float,
        val rotationDeg: Float,
        var ageTicks: Int,
        val totalTicks: Int,
        val ref: String?,
        val color: Int?,
        val size: Float
    )

    private class SimWreck(
        val id: Int,
        val team: Int,
        val x: Float,
        val y: Float,
        val headingDeg: Float,
        var ageTicks: Int
    )

    // ------------------------------------------------------------------
    // 逻辑宿主
    // ------------------------------------------------------------------

    private inner class SimLogicHost(private val ownerId: String) : LogicHost {
        private val isPrimary: Boolean get() = ownerId == "unit_0"
        private val memory: MutableMap<String, String> get() = if (isPrimary) primaryMemory else dummyMemory
        private val state: WeaponUnitState get() = if (isPrimary) primaryState else dummyState
        private val px: Float get() = if (isPrimary) primaryMove.x else dummyX
        private val py: Float get() = if (isPrimary) primaryMove.y else dummyY
        private val prow: Float get() = if (isPrimary) primaryMove.headingDeg else dummyHeading

        override fun getMemoryNumber(name: String): Double? = memory[name]?.toDoubleOrNull()
        override fun getMemoryString(name: String): String? = memory[name]
        override fun setMemory(name: String, value: String) {
            memory[name] = value
        }

        override fun getHp(): Double = state.hp.toDouble()
        override fun getMaxHp(): Double = spec.maxHp.toDouble()
        override fun getX(): Double = px.toDouble()
        override fun getY(): Double = py.toDouble()
        override fun getRotationDeg(): Double = prow.toDouble()
        override fun getTeamId(): Int = if (isPrimary) primaryTeam else TEAM_ENEMY
        override fun getTimeAliveTicks(): Int = tick.toInt()
        override fun isAlive(): Boolean = !state.dead
        override fun isCompleted(): Boolean = true
        override fun isMoving(): Boolean = isPrimary && currentPath.isNotEmpty() && primaryMove.isMoving
        override fun isAttacking(): Boolean = isPrimary && currentTarget() != null
        override fun isOverWater(): Boolean = map?.groundKindAt(px, py) == GroundKind.WATER
        override fun getEnergy(): Double = if (isPrimary) primaryEnergy else 0.0
        override fun getMaxEnergy(): Double = spec.energyMax.toDouble()
        override fun getShield(): Double = state.shield.toDouble()

        override fun addActionCooldown(frames: Int, applyTo: String?): Boolean {
            cooldownFrames[applyTo ?: "default"] = frames
            return true
        }

        override fun hostAction(actionKey: String, rawValue: String, params: Map<String, String>): Boolean {
            // 靶标在单单位场景内不挂真实动作（无独立宿主行为）；动作只作用于主单位。
            if (!isPrimary) return false
            return handleHostAction(actionKey, rawValue, params)
        }

        override fun onUnsupported(reason: String) {
            if (unsupportedOnce.add(reason)) log("逻辑条件/动作未支持：$reason")
        }
    }

    private val unsupportedOnce = mutableSetOf<String>()

    // ------------------------------------------------------------------
    // 武器参数映射（对齐 EngineWeapon 新 API 字段）
    // ------------------------------------------------------------------

    private fun buildWeaponParams(): WeaponParams {
        val projMap = LinkedHashMap<Int, ProjectileParams>()
        for ((_, p) in spec.projectiles) {
            projMap[p.index] = ProjectileParams(
                index = p.index,
                directDamage = p.directDamage,
                areaDamage = p.areaDamage,
                areaRadius = p.areaRadius,
                speed = p.speed,
                lifeTicks = p.lifeTicks.toInt(),
                frame = p.frame,
                drawSize = p.drawSize,
                image = p.image,
                offsetX = 0f,
                offsetY = 0f,
                acceleration = p.acceleration,
                turnSpeed = p.turnSpeed,
                targetSpeed = p.targetSpeed,
                isHoming = p.turnSpeed >= 0f,
                targetGround = p.targetGround,
                fullSplashDamage = p.fullSplashDamage,
                splashRadiusBonus = p.splashRadiusBonus,
                areaIgnoreUnitsCloserThan = p.areaIgnoreUnitsCloserThan,
                friendlyFire = p.friendlyFire,
                instant = p.instant,
                delayedStartTimer = p.delayedStartTimer,
                gravity = p.gravity,
                trueGravity = p.trueGravity,
                ballistic = p.ballistic,
                explodesOnTimerEnd = p.explodesOnTimerEnd,
                startZ = p.startZ,
                velocityZ = p.velocityZ,
                damageToBuildings = p.damageToBuildings,
                damageToAir = p.damageToAir,
                shieldDamageMultiplier = p.shieldDamageMultiplier,
                shieldDeflectionMultiplier = p.shieldDeflectionMultiplier,
                hullDamageMultiplier = p.hullDamageMultiplier,
                armourIgnore = p.armourIgnore,
                tags = p.tags,
                shadowImage = p.shadowImage,
                shadowFrame = p.shadowFrame,
                color = p.color,
                teamColorRatio = p.teamColorRatio,
                lightSize = p.lightSize,
                lightColor = p.lightColor,
                trailEffect = p.trailEffect
            )
        }
        val turrets = spec.turrets.map { t ->
            TurretParams(
                index = t.index,
                x = t.x,
                y = t.y,
                projectileIndex = spec.projectiles[t.projectileSection]?.index ?: -1,
                turnSpeed = t.turnSpeed,
                turnSpeedAcceleration = t.turnSpeedAcceleration,
                turnSpeedDeceleration = t.turnSpeedDeceleration,
                canShoot = t.canShoot,
                recoilOffset = t.recoilOffset,
                shootFlame = t.shootFlame,
                shootLight = t.shootLight,
                shootSound = t.shootSound,
                idleDir = t.idleDir,
                idleDirReversing = 0f,
                limitingAngle = t.limitingAngle,
                barrelX = t.barrelX,
                barrelY = t.barrelY,
                shootDelayTicks = if (t.shootDelayOverride > 0f) t.shootDelayOverride else -1f,
                canAttackMaxAngle = t.canAttackMaxAngle,
                limitingRange = t.limitingRange,
                limitingMinRange = t.limitingMinRange
            )
        }
        val hasWeapon = turrets.any { it.canShoot && spec.projectiles.isNotEmpty() && projMap.containsKey(it.projectileIndex) }
        return WeaponParams(
            maxAttackRange = spec.maxAttackRange,
            shootDelayTicks = spec.shootDelayTicks,
            turretSize = spec.turretSize,
            turretTurnSpeed = spec.turretTurnSpeed,
            turretTurnSpeedAcceleration = spec.turretTurnSpeedAcceleration,
            turretTurnSpeedDeceleration = spec.turretTurnSpeedDeceleration,
            canAttack = spec.canAttack && hasWeapon,
            canAttackLandUnits = spec.canAttackLandUnits,
            canAttackFlyingUnits = spec.canAttackFlyingUnits,
            canAttackUnderwaterUnits = spec.canAttackUnderwaterUnits,
            isFixedFiring = spec.movement.isFixedFiring,
            turrets = turrets,
            projectiles = projMap
        )
    }

    // ------------------------------------------------------------------
    // 对外控制（旧 API 保持兼容）
    // ------------------------------------------------------------------

    fun setMap(newMap: EngineMap?, label: String = "平地测试场") {
        map = newMap
        mapLabel = if (newMap == null) "平地测试场" else label
        log(if (newMap == null) "使用平地测试场（无地图）" else "加载地图：$label（${newMap.widthTiles}×${newMap.heightTiles} 地块）")
    }

    fun reset(autoPatrolOn: Boolean = true) {
        autoPatrol = autoPatrolOn
        tick = 0L
        nextProjectileId = 1
        nextEffectId = 1
        projectiles.clear()
        effects.clear()
        wrecks.clear()
        logList.clear()
        resources.clear()
        cooldownFrames.clear()
        unsupportedOnce.clear()
        dustCounter = 0
        primaryMemory.clear()
        dummyMemory.clear()
        primaryRunner.logs.clear()
        dummyRunner.logs.clear()
        drainedPrimaryLogs = 0
        drainedDummyLogs = 0
        completeAndActiveFired = false
        primaryTeam = TEAM_PLAYER
        primaryPositionZ = 0f
        primaryEnergy = 0.0
        for (i in turretStates.indices) {
            turretStates[i] = TurretState(angleDeg = 0f)
            turretShotCounts[i] = 0
            recoilTicks[i] = -1f
        }
        primaryState.hp = spec.maxHp
        primaryState.dead = false
        primaryState.wreckReady = false
        primaryState.shield = spec.maxShield
        primaryAlive = true
        primaryAction = "idle"
        primaryAnimTime = 0f
        primaryPingPongDir = 1f
        cachedDisplayFrame = spec.graphics.defaultFrame.coerceIn(0, (spec.graphics.totalFrames - 1).coerceAtLeast(0))
        dummyState.hp = spec.maxHp
        dummyState.dead = false
        dummyState.wreckReady = false
        dummyState.shield = spec.maxShield
        manualGoal = null
        currentPath = emptyList()
        pathIndex = 0
        targetPoint = null
        patrolA = null
        patrolB = null
        patrolAtB = false

        placeUnits()
        log(
            "初始化 ${spec.displayName}：HP ${"%.0f".format(spec.maxHp)}，半径 ${"%.1f".format(spec.radius)}，" +
                "速度 ${"%.2f".format(spec.movement.moveSpeed)} px/tick，${
                    if (spec.hasTurret) "炮塔 ${spec.turrets.size} 个" else "无炮塔"
                }"
        )
        if (spec.unsupportedKeys.isNotEmpty()) log("未模拟行为：${spec.unsupportedKeys.joinToString("、")}")
        spec.notes.forEach { log(it) }

        // created 事件：原版单位创建时触发一次（CustomUnit.java:1742）
        dispatchEvent(primaryRunner, LogicEvent(eventName = "created", unitId = "unit_0", unitName = spec.title), 0)
        // completeAndActive：建成可攻击后触发一次（CustomUnit 完成事件）
        dispatchEvent(primaryRunner, LogicEvent(eventName = "completeandactive", unitId = "unit_0", unitName = spec.title), 0)
        completeAndActiveFired = true

        if (autoPatrol) startPatrol()
    }

    fun setAutoPatrol(enabled: Boolean) {
        autoPatrol = enabled
        if (enabled) {
            if (currentPath.isEmpty() || targetPoint == null) startPatrol()
        } else {
            manualGoal = null
            currentPath = emptyList()
            pathIndex = 0
            targetPoint = null
            movementModel.step(primaryMove, null, 1f)
            log("切换为原地待命")
        }
    }

    /** 玩家手动移动指令：按地图寻路（不可通行则原地不动并报错，不猜测路线）。 */
    fun setTarget(wx: Float, wy: Float) {
        autoPatrol = false
        manualGoal = EnginePoint(wx, wy)
        val path = computePath(primaryMove.x, primaryMove.y, wx, wy, radius = spec.radius)
        if (path.isEmpty()) {
            currentPath = emptyList()
            pathIndex = 0
            targetPoint = null
            log("无法到达 (${"%.0f".format(wx)}, ${"%.0f".format(wy)})：${unreachableReason(wx, wy)}")
            return
        }
        currentPath = path
        pathIndex = 0
        targetPoint = EnginePoint(wx, wy)
        log("移动指令 → (${"%.0f".format(wx)}, ${"%.0f".format(wy)})，路径点 ${path.size} 个")
        // newWaypointGivenByPlayer：玩家下达移动指令时触发
        dispatchEvent(
            primaryRunner,
            LogicEvent(
                eventName = "newwaypointgivenbyplayer",
                unitId = "unit_0",
                unitName = spec.title,
                args = mapOf("x" to wx.toString(), "y" to wy.toString())
            ),
            tick.toInt()
        )
    }

    /** 放置敌方靶标（用于索敌/开火/命中/残骸演示）。 */
    fun setEnemyAt(wx: Float, wy: Float) {
        dummyX = wx
        dummyY = wy
        dummyState.hp = spec.maxHp
        dummyState.dead = false
        dummyState.wreckReady = false
        dummyState.shield = spec.maxShield
        log("敌方目标位置 → (${"%.0f".format(wx)}, ${"%.0f".format(wy)})")
    }

    /**
     * 手动开火（调试/冒烟测试）：与自动开火走同一瞄准校验（canFireAt/checkAim），
     * 未通过 maxAttackAngle / limitingRange / limitingAngle / 阵营 / 类别校验则不开火、不重置冷却。
     */
    fun fire() {
        val turretIdx = weaponParams.turrets.indexOfFirst {
            it.canShoot && weaponParams.projectiles.containsKey(it.projectileIndex)
        }
        if (turretIdx < 0) {
            log("该单位没有可开火的炮塔/投射物")
            return
        }
        if (!primaryAlive) {
            log("主单位已死亡，无法开火")
            return
        }
        val t = weaponParams.turrets[turretIdx]
        val st = turretStates[turretIdx]
        val candidate = currentTarget()
        val tx = candidate?.x ?: targetPoint?.x
            ?: (primaryMove.x + cos(Math.toRadians(primaryMove.headingDeg.toDouble())).toFloat() * 120f)
        val ty = candidate?.y ?: targetPoint?.y
            ?: (primaryMove.y + sin(Math.toRadians(primaryMove.headingDeg.toDouble())).toFloat() * 120f)

        val (baseX, baseY) = turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y)
        val aim = headingTo(baseX, baseY, tx, ty)
        val check = weaponSystem.checkAim(st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, tx, ty)
        if (!check.ok) {
            log("手动开火被瞄准校验拦截：${check.reason}（距离 ${"%.1f".format(check.distance)}，夹角 ${"%.1f".format(check.angleDiff)}）")
            return
        }
        st.angleDeg = aim
        val p = weaponSystem.fire(
            st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, tx, ty,
            "unit_0", tick, aimTarget = candidate, ownerTeam = primaryTeam
        )
        if (p == null) {
            log("开火失败：炮塔 #${t.index} 校验未通过或未关联投射物")
            return
        }
        if (candidate != null) p.targetId = candidate.id
        projectiles.add(p)
        recoilTicks[turretIdx] = 0f
        turretShotCounts[turretIdx]++
        spawnMuzzleEffects(t, st.angleDeg, p)
        log("开火（手动）：炮塔 #${t.index} 投射物 idx=${p.params.index}，速度 ${"%.1f".format(p.params.speed)} px/tick，寿命 ${p.params.lifeTicks} tick")
    }

    /** 测试/调试注入：直接给主单位造成伤害（不代表真实战斗；真实伤害由投射物链路产生）。 */
    fun applyDamageToPrimary(amount: Float) {
        log("测试注入：主单位受到 ${"%.1f".format(amount)} 伤害（非真实战斗链路）")
        applyDamageTo("unit_0", amount, null)
    }

    // ------------------------------------------------------------------
    // 步进
    // ------------------------------------------------------------------

    fun step(): SimSnapshot {
        tick++
        try {
            primaryRunner.onTick(tick.toInt(), LogicContext(tick = tick.toInt()))
            drainPrimaryLogs()
            dummyRunner.onTick(tick.toInt(), LogicContext(tick = tick.toInt()))
            drainDummyLogs()
        } catch (t: Throwable) {
            if (unsupportedOnce.add("trigger-ex:${t.javaClass.simpleName}")) {
                log("触发器异常：${t.javaClass.simpleName}: ${t.message}")
            }
        }
        stepMovement()
        val moving = primaryAlive && currentPath.isNotEmpty() && primaryMove.isMoving
        val attacking = currentTarget() != null
        cachedDisplayFrame = computeAnimationFrame(primaryAlive, moving, attacking)
        stepWeapons()
        stepProjectiles()
        stepEffects()
        return snapshot()
    }

    private fun stepMovement() {
        if (!primaryAlive) {
            movementModel.step(primaryMove, null, 1f)
            return
        }
        if (currentPath.isEmpty() || pathIndex >= currentPath.size) {
            movementModel.step(primaryMove, null, 1f)
            return
        }
        val wp = currentPath[pathIndex]
        val isLast = pathIndex == currentPath.lastIndex
        if (movementModel.isArrived(primaryMove, wp.x, wp.y, ARRIVE_RADIUS)) {
            onWaypointReached(isLast)
            return
        }
        movementModel.step(primaryMove, MoveTarget.Point(wp.x, wp.y, singleWaypoint = isLast, arriveRadius = ARRIVE_RADIUS), 1f)
        if (movementModel.isArrived(primaryMove, wp.x, wp.y, ARRIVE_RADIUS)) {
            onWaypointReached(isLast)
        }
        // 软碰撞：与敌方单位重叠时按原版公式推开（MovementModel.resolveSoftCollision）
        if (!dummyState.dead) {
            val overlap = hypot(primaryMove.x - dummyX, primaryMove.y - dummyY)
            val minDist = (spec.displayRadius + spec.displayRadius) * 0.5f
            if (overlap < minDist) {
                val dummyState = MovementState(dummyX, dummyY, dummyHeading)
                MovementModel.resolveSoftCollision(primaryMove, dummyState, movementParams, movementParams, 1f)
                dummyX = dummyState.x
                dummyY = dummyState.y
            }
        }
        spawnDustIfNeeded()
    }

    private fun onWaypointReached(isLast: Boolean) {
        if (!isLast) {
            pathIndex++
            return
        }
        if (manualGoal != null) {
            log("到达目标 (${"%.0f".format(primaryMove.x)}, ${"%.0f".format(primaryMove.y)})，用时 ${"%.2f".format(tick / 60.0)}s")
            manualGoal = null
            currentPath = emptyList()
            pathIndex = 0
            targetPoint = null
            return
        }
        if (autoPatrol && patrolA != null && patrolB != null) {
            patrolAtB = !patrolAtB
            val goal = if (patrolAtB) patrolB!! else patrolA!!
            val path = computePath(primaryMove.x, primaryMove.y, goal.x, goal.y, radius = spec.radius)
            if (path.isNotEmpty()) {
                currentPath = path
                pathIndex = 0
                targetPoint = goal
                log("巡逻：前往 ${if (patrolAtB) "B" else "A"} 点 (${"%.0f".format(goal.x)}, ${"%.0f".format(goal.y)})，路径点 ${path.size} 个")
            } else {
                currentPath = emptyList()
                pathIndex = 0
                targetPoint = null
                log("巡逻失败：无法到达 (${"%.0f".format(goal.x)}, ${"%.0f".format(goal.y)})（${unreachableReason(goal.x, goal.y)}）")
            }
        }
    }

    private fun currentTarget(): TargetCandidate? {
        if (!primaryAlive) return null
        return try {
            val candidates = buildCandidates().filter { it.id != "unit_0" }
            weaponSystem.pickTarget(primaryMove.x, primaryMove.y, primaryTeam, candidates)
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildCandidates(): List<TargetCandidate> {
        val list = ArrayList<TargetCandidate>(2)
        list.add(
            TargetCandidate(
                id = "unit_0", x = primaryMove.x, y = primaryMove.y, team = primaryTeam,
                isFlying = spec.movement.movementType == "AIR", isUnderwater = false,
                radius = spec.radius, hp = if (primaryAlive) primaryState.hp else 0f,
                isBuilding = false, hasShield = primaryState.shield > 0f
            )
        )
        if (!dummyState.dead) {
            list.add(
                TargetCandidate(
                    id = "unit_1", x = dummyX, y = dummyY, team = TEAM_ENEMY,
                    isFlying = spec.movement.movementType == "AIR", isUnderwater = false,
                    radius = spec.radius, hp = dummyState.hp,
                    isBuilding = false, hasShield = dummyState.shield > 0f
                )
            )
        }
        return list
    }

    private fun stepWeapons() {
        if (!primaryAlive) return
        weaponSystem.stepCooldowns(turretStates, 1f)
        val target = currentTarget()
        for (i in weaponParams.turrets.indices) {
            val t = weaponParams.turrets[i]
            val st = turretStates[i]
            val targetX = if (target != null && t.canShoot) target.x else null
            val targetY = if (target != null && t.canShoot) target.y else null
            stepTurret(st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, targetX, targetY, 1f)
            advanceRecoil(i)

            if (target == null || !weaponSystem.canFire(st, t)) continue
            if (!weaponParams.projectiles.containsKey(t.projectileIndex)) continue

            val check = weaponSystem.checkAim(
                st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, target.x, target.y
            )
            if (!check.ok) continue

            val p = weaponSystem.fire(
                st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, target.x, target.y,
                "unit_0", tick, aimTarget = target, ownerTeam = primaryTeam
            )
            if (p == null) continue
            p.targetId = target.id
            projectiles.add(p)
            recoilTicks[i] = 0f
            turretShotCounts[i]++
            spawnMuzzleEffects(t, st.angleDeg, p)
            log("开火：炮塔 #${t.index} → 目标 ${target.id}，投射物 idx=${p.params.index}，冷却 ${st.cooldownTicks.toInt()} tick")
        }
    }

    private fun stepProjectiles() {
        if (projectiles.isEmpty()) return
        val candidates = buildCandidates()
        val it = projectiles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val res = try {
                ProjectileStepper.stepProjectile(p, 1f, candidates)
            } catch (t: Throwable) {
                if (unsupportedOnce.add("proj-ex:${t.javaClass.simpleName}")) log("投射物异常：${t.javaClass.simpleName}: ${t.message}")
                it.remove()
                continue
            }
            val hit = res.directHit
            if (hit != null) {
                applyDamageTo(hit.id, res.directDamage, p)
                for (a in res.areaHits) {
                    applyDamageTo(
                        a.id,
                        res.areaDamage * ProjectileStepper.splashDamageFactor(p.params, hypot(p.x - a.x, p.y - a.y)),
                        p
                    )
                }
                log("命中：${hit.id} 受到 ${"%.0f".format(res.directDamage)} 伤害（HP ${"%.0f".format(if (hit.id == "unit_1") dummyState.hp else primaryState.hp)}）")
            }
            if (p.dead) it.remove()
        }
        drainPrimaryLogs()
        drainDummyLogs()
    }

    private fun applyDamageTo(targetId: String, dmg: Float, projectile: WeaponProjectile?) {
        if (dmg <= 0f) return
        val state = if (targetId == "unit_0") primaryState else dummyState
        if (state.dead) return
        val p = projectile?.params
        val applied = state.applyDamage(
            amount = dmg,
            damageType = null,
            armourIgnore = p?.armourIgnore ?: 0f,
            buildingMult = p?.damageToBuildings ?: 1f,
            airMult = p?.damageToAir ?: 1f,
            shieldMult = p?.shieldDamageMultiplier ?: 1f,
            shieldDeflectMult = p?.shieldDeflectionMultiplier ?: 1f,
            hullMult = p?.hullDamageMultiplier ?: 1f
        )
        val victimTags = spec.tags + (p?.tags.splitTagListLocal())
        val runner = if (targetId == "unit_0") primaryRunner else dummyRunner
        dispatchEvent(
            runner,
            LogicEvent(
                eventName = "tookdamage",
                unitId = targetId,
                unitName = spec.title,
                tags = victimTags,
                args = mapOf(
                    "damage" to applied.toString(),
                    "sourceId" to (projectile?.ownerId ?: ""),
                    "sourceName" to spec.title
                )
            ),
            tick.toInt()
        )
        if (state.dead) {
            val heading = if (targetId == "unit_0") primaryMove.headingDeg else dummyHeading
            val wx = if (targetId == "unit_0") primaryMove.x else dummyX
            val wy = if (targetId == "unit_0") primaryMove.y else dummyY
            if (targetId == "unit_0") primaryAlive = false
            wrecks.add(SimWreck(wrecks.size + 1, if (targetId == "unit_0") primaryTeam else TEAM_ENEMY, wx, wy, heading, 0))
            log(
                if (targetId == "unit_0") "主单位被摧毁"
                else "击毁：敌方单位被摧毁，生成残骸（${spec.graphics.imageWreak ?: "无 image_wreak"}）"
            )
            // destroyed：被摧毁单位自己触发
            dispatchEvent(
                runner,
                LogicEvent(eventName = "destroyed", unitId = targetId, unitName = spec.title, tags = victimTags),
                tick.toInt()
            )
            if (targetId == "unit_1") {
                // killedAnyUnit：击杀者（主单位）触发，带受害者 tags
                dispatchEvent(
                    primaryRunner,
                    LogicEvent(
                        eventName = "killedanyunit",
                        unitId = "unit_0",
                        unitName = spec.title,
                        tags = victimTags,
                        args = mapOf("victim" to "unit_1")
                    ),
                    tick.toInt()
                )
            } else {
                movementModel.stop(primaryMove)
                currentPath = emptyList()
                pathIndex = 0
                targetPoint = null
            }
        }
    }

    private fun stepEffects() {
        val it = effects.iterator()
        while (it.hasNext()) {
            val e = it.next()
            e.ageTicks++
            if (e.ageTicks >= e.totalTicks) it.remove()
        }
        for (w in wrecks) w.ageTicks++
    }

    // ------------------------------------------------------------------
    // 特效 / 后坐力
    // ------------------------------------------------------------------

    private fun spawnMuzzleEffects(t: TurretParams, angleDeg: Float, p: WeaponProjectile?) {
        val (baseX, baseY) = turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y)
        val barrel = if (t.barrelY != 0f) t.barrelY else weaponParams.turretSize
        val c = cos(Math.toRadians(angleDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(angleDeg.toDouble())).toFloat()
        val mx = baseX + c * barrel - s * t.barrelX
        val my = baseY + s * barrel + c * t.barrelX
        if (!t.shootFlame.isNullOrBlank()) {
            effects.add(SimEffect(nextEffectId++, "flame", mx, my, angleDeg, 0, MAX_FLAME_TICKS, t.shootFlame, null, 1f))
        }
        if (!t.shootLight.isNullOrBlank()) {
            val color = parseHexColor(t.shootLight)
            val lightSize = p?.params?.lightSize ?: 0f
            effects.add(SimEffect(nextEffectId++, "light", mx, my, angleDeg, 0, MAX_LIGHT_TICKS, null, color, lightSize))
        }
    }

    private fun spawnDustIfNeeded() {
        val g = spec.graphics
        if (!g.dustEffect) return
        if (map?.groundKindAt(primaryMove.x, primaryMove.y) == GroundKind.WATER) return
        val moving = primaryMove.isMoving || primaryMove.isRotating
        if (!moving) return
        val rate = g.movementEffectRate.coerceAtLeast(DEFAULT_DUST_RATE)
        dustCounter++
        if (dustCounter < rate.toInt()) return
        dustCounter = 0
        val rear = normalizeAngle(primaryMove.headingDeg + 180f)
        val c = cos(Math.toRadians(rear.toDouble())).toFloat()
        val s = sin(Math.toRadians(rear.toDouble())).toFloat()
        val dx = primaryMove.x + c * spec.radius * 0.5f
        val dy = primaryMove.y + s * spec.radius * 0.5f
        effects.add(SimEffect(nextEffectId++, "dust", dx, dy, rear, 0, MAX_DUST_TICKS, g.movementEffect ?: "dust", null, 1f))
    }

    /** 两段式后坐力曲线：OrderableUnit.java:4857-4878。符号由 recoilOffset 配置携带，渲染层不取反。 */
    private fun advanceRecoil(i: Int) {
        val t = recoilTicks[i]
        if (t < 0f) return
        val cfg = spec.turrets.getOrNull(i) ?: return
        val outTime = cfg.recoilOutTime.coerceAtLeast(1f)
        val returnTime = cfg.recoilReturnTime.coerceAtLeast(0f)
        val next = t + 1f
        recoilTicks[i] = next
        if (next >= outTime + returnTime) recoilTicks[i] = -1f
    }

    private fun recoilValue(i: Int): Float {
        val t = recoilTicks[i]
        if (t < 0f) return 0f
        val cfg = spec.turrets.getOrNull(i) ?: return 0f
        val offset = cfg.recoilOffset
        if (offset == 0f) return 0f
        val outTime = cfg.recoilOutTime.coerceAtLeast(1f)
        val returnTime = cfg.recoilReturnTime.coerceAtLeast(1f)
        return when {
            t < outTime -> (t / outTime) * offset
            t < outTime + returnTime -> offset - ((t - outTime) / returnTime) * offset
            else -> 0f
        }
    }

    private fun recoilStage(i: Int): String {
        val t = recoilTicks[i]
        if (t < 0f) return "idle"
        val cfg = spec.turrets.getOrNull(i) ?: return "idle"
        val outTime = cfg.recoilOutTime.coerceAtLeast(1f)
        val returnTime = cfg.recoilReturnTime.coerceAtLeast(1f)
        return when {
            t < outTime -> "out"
            t < outTime + returnTime -> "return"
            else -> "idle"
        }
    }

    // ------------------------------------------------------------------
    // 动画帧（AnimationConfig / CustomUnitAnimationController 简化实现）
    // ------------------------------------------------------------------

    private fun computeAnimationFrame(alive: Boolean, moving: Boolean, attacking: Boolean): Int {
        val g = spec.graphics
        val action = when {
            !alive -> "created"
            attacking && g.animations["attack"]?.hasFrameAnimation == true -> "attack"
            moving && g.hasMoveAnimation -> "moving"
            g.hasIdleAnimation -> "idle"
            else -> "created"
        }
        val cfg = g.animations[action]
        if (cfg == null || !cfg.hasFrameAnimation) {
            primaryAction = action
            primaryAnimTime = 0f
            return g.defaultFrame.coerceIn(0, g.totalFrames - 1)
        }
        if (action != primaryAction) {
            primaryAction = action
            primaryAnimTime = 0f
            primaryPingPongDir = 1f
        }
        primaryAnimTime += 1f
        val total = cfg.maxTime
        var t = primaryAnimTime
        if (cfg.pingPong) {
            if (t > total) {
                primaryPingPongDir = -1f
                t = total
            }
            if (t < 0f) {
                primaryPingPongDir = 1f
                t = 0f
            }
            primaryAnimTime = t
        } else {
            if (t >= total) t %= total
            if (t < 0f) t += total
        }
        val raw = cfg.start + (t / cfg.speed)
        val frameIdx = floor(raw.toDouble()).toInt()
        return frameIdx.coerceIn(minOf(cfg.start, cfg.end), maxOf(cfg.start, cfg.end)).coerceIn(0, g.totalFrames - 1)
    }

    // ------------------------------------------------------------------
    // hostAction 落地（键名按 EngineLogic.KNOWN_ACTION_KEYS 归一化）
    // ------------------------------------------------------------------

    private fun handleHostAction(actionKey: String, rawValue: String, params: Map<String, String>): Boolean {
        when (actionKey) {
            "setunitstats" -> return applyUnitStats(rawValue)
            "deleteself", "removeself" -> {
                applyDamageTo("unit_0", primaryState.hp, null)
                return true
            }
            "switchtoteam" -> {
                primaryTeam = rawValue.trim().toIntOrNull() ?: 0
                dispatchTeamChanged()
                return true
            }
            "switchtoneutralteam" -> {
                primaryTeam = -1
                dispatchTeamChanged()
                return true
            }
            "switchtoagressiveteam" -> {
                primaryTeam = TEAM_ENEMY
                dispatchTeamChanged()
                return true
            }
            "teleportto" -> {
                val xy = parsePair(rawValue) ?: return false
                primaryMove.reset(xy.first, xy.second, primaryMove.headingDeg)
                dispatchEvent(
                    primaryRunner,
                    LogicEvent(eventName = "teleported", unitId = "unit_0", unitName = spec.title),
                    tick.toInt()
                )
                return true
            }
            "teleporttoactiontarget" -> {
                val tgtUnit = currentTarget()
                val tgtPoint = targetPoint
                val px = tgtUnit?.x ?: tgtPoint?.x ?: primaryMove.x
                val py = tgtUnit?.y ?: tgtPoint?.y ?: primaryMove.y
                primaryMove.reset(px, py, primaryMove.headingDeg)
                dispatchEvent(
                    primaryRunner,
                    LogicEvent(eventName = "teleported", unitId = "unit_0", unitName = spec.title),
                    tick.toInt()
                )
                return true
            }
            "setbodyrotation" -> {
                val v = rawValue.trim().toDoubleOrNull() ?: return false
                primaryMove.headingDeg = v.toFloat()
                return true
            }
            "setheight" -> {
                val v = rawValue.trim().toDoubleOrNull() ?: return false
                primaryPositionZ = v.toFloat()
                return true
            }
            "fireturretxatground" -> {
                val xy = parsePair(rawValue) ?: return false
                fireAtGroundPoint(xy.first, xy.second)
                return true
            }
            "playsound" -> {
                log("播放音效（模拟环境无音频）：${rawValue.trim()}")
                return true
            }
            "showmessagetoplayer", "showmessagetoallplayers", "showquickwarlogtoplayer", "debugmessage",
            "sendmessageto", "sendmessagewithdata", "sendmessagewithtags" -> {
                val tags = (params["tags"]?.splitTagListLocal() ?: params["__tags__"]?.splitTagListLocal()) ?: spec.tags
                dispatchEvent(
                    primaryRunner,
                    LogicEvent(
                        eventName = "newmessage",
                        unitId = "unit_0",
                        unitName = spec.title,
                        tags = tags,
                        message = rawValue.trim()
                    ),
                    tick.toInt()
                )
                log("消息：${rawValue.trim()}")
                return true
            }
            "addglobalresource", "addresources" -> {
                val (name, amount) = parseNameValue(rawValue) ?: return false
                resources[name] = ((resources[name]?.toDoubleOrNull() ?: 0.0) + amount).toString()
                return true
            }
            "setglobalresource" -> {
                val (name, amount) = parseNameValue(rawValue) ?: return false
                resources[name] = amount.toString()
                return true
            }
            "addenergy" -> {
                primaryEnergy += (rawValue.trim().toDoubleOrNull() ?: 0.0)
                return true
            }
            "setenergy" -> {
                primaryEnergy = rawValue.trim().toDoubleOrNull() ?: 0.0
                return true
            }
            "addshield" -> {
                primaryState.shield = (primaryState.shield + (rawValue.trim().toFloatOrNull() ?: 0f)).coerceAtLeast(0f)
                return true
            }
            "setshield" -> {
                primaryState.shield = (rawValue.trim().toFloatOrNull() ?: 0f).coerceAtLeast(0f)
                return true
            }
            "addactioncooldowntime", "addactioncooldownfor", "addactioncooldownapplytoactions",
            "addallactioncooldowntime", "addallactioncooldownsfor" -> {
                val frames = rawValue.trim().toIntOrNull() ?: 0
                val applyTo = params["applyto"] ?: params["action"]
                cooldownFrames[applyTo ?: "default"] = frames
                return true
            }
            "clearallactioncooldowns" -> {
                cooldownFrames.clear()
                return true
            }
            "setbuilt" -> return true
            "setunittarget" -> {
                val xy = parsePair(rawValue) ?: return false
                setTarget(xy.first, xy.second)
                return true
            }
            // 单单位场景未落地：spawnUnit/produceUnits/spawnUnits/convertTo/setAnimation/addWaypoint/Attachment 等
            else -> return false
        }
    }

    private fun dispatchTeamChanged() {
        dispatchEvent(
            primaryRunner,
            LogicEvent(eventName = "teamchanged", unitId = "unit_0", unitName = spec.title, args = mapOf("team" to primaryTeam.toString())),
            tick.toInt()
        )
    }

    private fun applyUnitStats(rawValue: String): Boolean {
        val pairs = splitOutsideComma(rawValue)
        if (pairs.isEmpty()) return false
        var ok = false
        for (pair in pairs) {
            val eq = pair.indexOf('=')
            if (eq < 0) continue
            val key = pair.substring(0, eq).trim().lowercase(Locale.ROOT)
            val rawExpr = pair.substring(eq + 1).trim()
            val op = when {
                rawExpr.startsWith("+=") -> "+="
                rawExpr.startsWith("-=") -> "-="
                else -> "="
            }
            val expr = if (op == "=") rawExpr else rawExpr.substring(2).trim()
            val num = expr.toDoubleOrNull() ?: continue
            when (key) {
                "hp", "currenthp" -> {
                    primaryState.hp = applyStatOp(primaryState.hp, num, op).coerceIn(0f, spec.maxHp)
                    ok = true
                }
                "maxhp" -> {
                    primaryState.hp = applyStatOp(primaryState.hp, num, op).coerceAtLeast(0f)
                    ok = true
                }
                "shield" -> {
                    primaryState.shield = applyStatOp(primaryState.shield, num, op).coerceAtLeast(0f)
                    ok = true
                }
                "maxshield" -> ok = true
                "energy" -> {
                    primaryEnergy = applyStatOp(primaryEnergy, num, op)
                    ok = true
                }
                "armour" -> ok = true
                else -> continue
            }
        }
        return ok
    }

    private fun applyStatOp(current: Float, amount: Double, op: String): Float = when (op) {
        "+=" -> current + amount.toFloat()
        "-=" -> current - amount.toFloat()
        else -> amount.toFloat()
    }

    private fun applyStatOp(current: Double, amount: Double, op: String): Double = when (op) {
        "+=" -> current + amount
        "-=" -> current - amount
        else -> amount
    }

    private fun fireAtGroundPoint(wx: Float, wy: Float) {
        val idx = weaponParams.turrets.indexOfFirst { it.canShoot && weaponParams.projectiles.containsKey(it.projectileIndex) }
        if (idx < 0) {
            log("fireTurretXAtGround：无可开火炮塔/投射物")
            return
        }
        val t = weaponParams.turrets[idx]
        val st = turretStates[idx]
        val aim = headingTo(
            turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y).first,
            turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y).second,
            wx, wy
        )
        val check = weaponSystem.checkAim(st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, wx, wy)
        if (!check.ok) {
            log("fireTurretXAtGround 被瞄准校验拦截：${check.reason}（距离 ${"%.1f".format(check.distance)}，夹角 ${"%.1f".format(check.angleDiff)}）")
            return
        }
        st.angleDeg = aim
        val p = weaponSystem.fire(
            st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, wx, wy, "unit_0", tick,
            aimTarget = null, ownerTeam = primaryTeam
        )
        if (p == null) {
            log("fireTurretXAtGround：开火失败")
            return
        }
        projectiles.add(p)
        recoilTicks[idx] = 0f
        turretShotCounts[idx]++
        spawnMuzzleEffects(t, st.angleDeg, p)
        log("fireTurretXAtGround → (${"%.0f".format(wx)}, ${"%.0f".format(wy)})")
    }

    // ------------------------------------------------------------------
    // 事件 / 日志
    // ------------------------------------------------------------------

    private fun dispatchEvent(runner: TriggerRunner, event: LogicEvent, tick: Int) {
        try {
            runner.onEvent(event, tick)
            if (runner === primaryRunner) drainPrimaryLogs() else drainDummyLogs()
        } catch (t: Throwable) {
            if (unsupportedOnce.add("event-ex:${t.javaClass.simpleName}")) {
                log("事件触发异常：${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun drainPrimaryLogs() {
        while (drainedPrimaryLogs < primaryRunner.logs.size) {
            val l = primaryRunner.logs[drainedPrimaryLogs++]
            if (!l.unsupported || unsupportedOnce.add("trg:${l.sectionName}:${l.message}")) {
                log("[${l.sectionName}] ${l.message}")
            }
        }
    }

    private fun drainDummyLogs() {
        while (drainedDummyLogs < dummyRunner.logs.size) {
            val l = dummyRunner.logs[drainedDummyLogs++]
            if (!l.unsupported || unsupportedOnce.add("trg:${l.sectionName}:${l.message}")) {
                log("[${l.sectionName}] ${l.message}")
            }
        }
    }

    private fun log(text: String) {
        logList.addLast(SimLog(tick, text))
        while (logList.size > MAX_LOGS) logList.removeFirst()
    }

    // ------------------------------------------------------------------
    // 地图上的出生点 / 巡逻点 / 寻路
    // ------------------------------------------------------------------

    private fun placeUnits() {
        val m = map
        if (m == null) {
            primaryMove.reset(200f, 200f, 0f)
            dummyX = 340f
            dummyY = 200f
            dummyHeading = 180f
            return
        }
        var spawn: EnginePoint? = null
        // 1) 原版地图 Units 层的友方出生点
        val teamSpawns = m.units.filter { it.team == 0 || it.team == -1 }.map { EnginePoint(it.worldX, it.worldY) }
        spawn = teamSpawns.firstOrNull { isSpawnUsable(m, it) }
        // 2) 没有可用出生点：从地图中心向外螺旋找可通行格
        if (spawn == null) spawn = findPassablePoint(m, m.widthTiles * m.tileWidth / 2f, m.heightTiles * m.tileHeight / 2f)
        // 3) 整张图都不可通行（例如纯水域地图 + 陆地单位）：退回原点
        val sp = spawn ?: EnginePoint(m.tileWidth * 1.5f, m.tileHeight * 1.5f)
        primaryMove.reset(sp.x, sp.y, 0f)

        // 敌方靶标：在主单位同类型可通行格上、朝右距离 min(maxAttackRange*0.6, 110) 附近
        val prefer = if (spec.maxAttackRange > 20f) (spec.maxAttackRange * 0.6f).coerceAtMost(110f) else 60f
        val enemy = findPassableNear(m, sp.x + prefer, sp.y, maxDist = prefer + 80f)
            ?: findPassableNear(m, sp.x, sp.y + prefer, maxDist = prefer + 80f)
        if (enemy != null) {
            dummyX = enemy.x
            dummyY = enemy.y
        } else {
            dummyX = sp.x + 40f
            dummyY = sp.y
        }
        dummyHeading = 180f
    }

    private fun isSpawnUsable(m: EngineMap, p: EnginePoint): Boolean {
        return m.isPassableAt(p.x, p.y, spec.movement.movementType, 0f)
    }

    private fun findPassablePoint(m: EngineMap, cx: Float, cy: Float): EnginePoint? {
        val (cCol, cRow) = m.worldToTile(cx, cy)
        val maxRing = maxOf(m.widthTiles, m.heightTiles)
        for (ring in 0..maxRing) {
            for (dr in -ring..ring) {
                for (dc in -ring..ring) {
                    if (maxOf(abs(dc), abs(dr)) != ring) continue
                    val col = cCol + dc
                    val row = cRow + dr
                    if (!m.inBounds(col, row)) continue
                    val center = m.tileCenter(col, row)
                    if (m.isPassableAt(center.x, center.y, spec.movement.movementType, 0f)) return center
                }
            }
        }
        return null
    }

    private fun findPassableNear(m: EngineMap, targetX: Float, targetY: Float, maxDist: Float): EnginePoint? {
        val (cCol, cRow) = m.worldToTile(targetX, targetY)
        val ring = kotlin.math.ceil(maxDist / m.tileWidth).toInt().coerceAtLeast(2)
        var best: EnginePoint? = null
        var bestSq = Float.MAX_VALUE
        for (dr in -ring..ring) {
            for (dc in -ring..ring) {
                val col = cCol + dc
                val row = cRow + dr
                if (!m.inBounds(col, row)) continue
                val center = m.tileCenter(col, row)
                if (!m.isPassableAt(center.x, center.y, spec.movement.movementType, 0f)) continue
                val sq = (center.x - targetX) * (center.x - targetX) + (center.y - targetY) * (center.y - targetY)
                if (sq < bestSq && sq <= maxDist * maxDist) {
                    bestSq = sq
                    best = center
                }
            }
        }
        return best
    }

    private fun computePath(fromX: Float, fromY: Float, toX: Float, toY: Float, radius: Float): List<EnginePoint> {
        val m = map ?: return listOf(EnginePoint(toX, toY))
        return try {
            m.findPath(fromX, fromY, toX, toY, spec.movement.movementType, radius)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun unreachableReason(wx: Float, wy: Float): String {
        val m = map
        if (m != null) {
            val (col, row) = m.worldToTile(wx, wy)
            if (!m.inBounds(col, row)) return "目标越出地图边界"
            if (!m.isPassableAt(wx, wy, spec.movement.movementType, 0f)) {
                return "目标所在格不可通行（ground=${m.groundKindAt(wx, wy)}, movementType=${spec.movement.movementType}）"
            }
        }
        return "寻路无结果（被不可通行地形隔断）"
    }

    private fun startPatrol() {
        val m = map
        val a = EnginePoint(primaryMove.x, primaryMove.y)
        patrolA = a
        var b: EnginePoint? = null
        if (m == null) {
            b = EnginePoint(a.x + 180f, a.y)
        } else {
            val candidates = ArrayList<EnginePoint>()
            val (cCol, cRow) = m.worldToTile(a.x, a.y)
            for (distTiles in intArrayOf(10, 8, 12, 6, 14, 5, 16)) {
                val dirs = listOf(1 to 0, 0 to 1, -1 to 0, 0 to -1, 1 to 1, -1 to 1, 1 to -1, -1 to -1)
                for ((dc, dr) in dirs) {
                    val col = cCol + dc * distTiles
                    val row = cRow + dr * distTiles
                    if (!m.inBounds(col, row)) continue
                    val center = m.tileCenter(col, row)
                    if (m.isPassableAt(center.x, center.y, spec.movement.movementType, 0f)) {
                        val path = computePath(a.x, a.y, center.x, center.y, radius = spec.radius)
                        if (path.isNotEmpty()) {
                            candidates.add(center)
                            break
                        }
                    }
                }
                if (candidates.isNotEmpty()) break
            }
            b = candidates.firstOrNull()
        }
        if (b == null) {
            log("自动巡逻：找不到可到达的巡逻点（movementType=${spec.movement.movementType}）")
            currentPath = emptyList()
            pathIndex = 0
            targetPoint = null
            return
        }
        patrolB = b
        patrolAtB = true
        val path = computePath(a.x, a.y, b.x, b.y, radius = spec.radius)
        if (path.isEmpty()) {
            log("自动巡逻：无法到达巡逻点 (${"%.0f".format(b.x)}, ${"%.0f".format(b.y)})")
            currentPath = emptyList()
            pathIndex = 0
            targetPoint = null
            return
        }
        currentPath = path
        pathIndex = 0
        targetPoint = b
        log("自动巡逻：A (${"%.0f".format(a.x)}, ${"%.0f".format(a.y)}) ⇄ B (${"%.0f".format(b.x)}, ${"%.0f".format(b.y)})，路径点 ${path.size} 个")
    }

    // ------------------------------------------------------------------
    // 快照
    // ------------------------------------------------------------------

    fun snapshot(): SimSnapshot {
        val isMoving = primaryAlive && currentPath.isNotEmpty() && primaryMove.isMoving
        val frame = cachedDisplayFrame
        val attacking = currentTarget() != null
        val primaryTurrets = buildTurretsRender(primaryMove.x, primaryMove.y, primaryMove.headingDeg, primaryState)
        val dummyTurrets = if (spec.hasTurret && !dummyState.dead) buildDummyTurrets() else emptyList()

        val primaryRender = SimUnitRender(
            id = 0, team = primaryTeam, isPrimary = true,
            x = primaryMove.x, y = primaryMove.y, headingDeg = primaryMove.headingDeg,
            throttle = primaryMove.throttle,
            hp = primaryState.hp, maxHp = spec.maxHp, shield = primaryState.shield,
            alive = primaryAlive, displayFrame = frame,
            isMoving = isMoving, isAttacking = attacking,
            turrets = primaryTurrets,
            radius = spec.radius, displayRadius = spec.displayRadius, mass = movementParams.mass,
            movementType = spec.movement.movementType,
            actionName = primaryAction,
            armour = primaryState.armour,
            maxShield = primaryState.maxShield,
            tags = spec.tags,
            imageRefs = buildImageRefs(),
            drawLayer = spec.graphics.drawLayer ?: "ground",
            drawOrder = 2,
            isDead = !primaryAlive
        )
        val enemyRender = SimUnitRender(
            id = 1, team = TEAM_ENEMY, isPrimary = false,
            x = dummyX, y = dummyY, headingDeg = dummyHeading,
            throttle = 0f,
            hp = dummyState.hp, maxHp = spec.maxHp, shield = dummyState.shield,
            alive = !dummyState.dead, displayFrame = spec.graphics.defaultFrame,
            isMoving = false, isAttacking = false,
            turrets = dummyTurrets,
            radius = spec.radius, displayRadius = spec.displayRadius, mass = movementParams.mass,
            movementType = spec.movement.movementType,
            actionName = "idle",
            armour = dummyState.armour,
            maxShield = dummyState.maxShield,
            tags = spec.tags,
            imageRefs = buildImageRefs(),
            drawLayer = spec.graphics.drawLayer ?: "ground",
            drawOrder = 2,
            isDead = dummyState.dead
        )

        val projRender = projectiles.map { p ->
            val frameIndex = if (p.params.image != null) 0 else p.params.frame
            SimProjectileRender(
                id = p.id, x = p.x, y = p.y, rotationDeg = p.rotationDeg,
                image = p.params.image, frame = p.params.frame, drawSize = p.params.drawSize,
                remainingTicks = p.lifeTicks,
                team = primaryTeam,
                frameIndex = frameIndex,
                scale = p.params.drawSize,
                z = p.posZ,
                drawLayer = "projectiles",
                shadowImage = p.params.shadowImage,
                shadowFrame = p.params.shadowFrame,
                color = p.params.color,
                teamColorRatio = p.params.teamColorRatio,
                tags = p.params.tags.splitTagListLocal(),
                instant = p.params.instant
            )
        }
        val flameRender = effects.filter { it.kind == "flame" }.map {
            SimFlameRender(it.id, it.x, it.y, it.rotationDeg, it.ageTicks, it.totalTicks, it.ref)
        }
        val effectRender = effects.map {
            SimEffectRender(it.id, it.kind, it.x, it.y, it.rotationDeg, it.ageTicks, it.totalTicks, it.ref, it.color, it.size)
        }
        val lightRender = effects.filter { it.kind == "light" }.map {
            SimEffectRender(it.id, it.kind, it.x, it.y, it.rotationDeg, it.ageTicks, it.totalTicks, it.ref, it.color, it.size)
        }
        val dustRender = effects.filter { it.kind == "dust" }.map {
            SimEffectRender(it.id, it.kind, it.x, it.y, it.rotationDeg, it.ageTicks, it.totalTicks, it.ref, it.color, it.size)
        }
        val wreckRender = wrecks.map {
            SimWreckRender(
                it.id, it.team, it.x, it.y, it.headingDeg, it.ageTicks,
                spec.graphics.defaultFrame,
                imageRef = spec.graphics.imageWreak,
                drawLayer = "wreaks",
                drawOrder = 0
            )
        }
        val triggerInfos = triggerSpecs.map { ts ->
            SimTriggerInfo(
                sectionName = ts.sectionName,
                event = ts.eventTriggers.firstOrNull()?.raw,
                condition = ts.condition,
                status = when {
                    ts.condition == null && ts.eventTriggers.isEmpty() -> "纯动作节（仅被 alsoTriggerAction 联动）"
                    ts.eventTriggers.isNotEmpty() -> "事件触发"
                    else -> "条件触发"
                }
            )
        }

        return SimSnapshot(
            tick = tick,
            units = listOf(primaryRender, enemyRender),
            projectiles = projRender,
            flames = flameRender,
            wrecks = wreckRender,
            path = currentPath,
            pathIndex = pathIndex,
            targetPoint = targetPoint,
            patrolEnabled = autoPatrol,
            logs = logList.toList(),
            memory = primaryMemory.toMap(),
            triggers = triggerInfos,
            mapLabel = mapLabel,
            unitSpec = spec,
            unitFile = unitFile,
            unitKey = unitKey,
            lights = lightRender,
            dusts = dustRender,
            effects = effectRender,
            resources = resources.toMap(),
            primaryTeam = primaryTeam
        )
    }

    private fun buildImageRefs(): SimImageRefs {
        val g = spec.graphics
        return SimImageRefs(
            image = g.image,
            imageTurret = g.imageTurret,
            imageBack = g.imageBack,
            imageShadow = g.imageShadow,
            imageShield = g.imageShield,
            imageWreak = g.imageWreak,
            iconBuild = g.iconBuild,
            imageOffsetX = g.imageOffsetX,
            imageOffsetY = g.imageOffsetY,
            imageOffsetH = g.imageOffsetH,
            shadowOffsetX = g.shadowOffsetX,
            shadowOffsetY = g.shadowOffsetY
        )
    }

    private fun buildTurretsRender(ux: Float, uy: Float, headingDeg: Float, state: WeaponUnitState): List<SimTurretRender> {
        val out = ArrayList<SimTurretRender>(turretStates.size)
        for (i in turretStates.indices) {
            val t = weaponParams.turrets[i]
            val st = turretStates[i]
            val (bx, by) = turretWorldPos(ux, uy, headingDeg, t.x, t.y)
            val barrel = if (t.barrelY != 0f) t.barrelY else weaponParams.turretSize
            val c = cos(Math.toRadians(st.angleDeg.toDouble())).toFloat()
            val s = sin(Math.toRadians(st.angleDeg.toDouble())).toFloat()
            val recoilValue = recoilValue(i)
            val recoilX = c * recoilValue
            val recoilY = s * recoilValue
            val ex = bx + c * (barrel + recoilValue) - s * t.barrelX
            val ey = by + s * (barrel + recoilValue) + c * t.barrelX
            val cfg = spec.turrets.getOrNull(i)
            out.add(
                SimTurretRender(
                    index = i, angleDeg = st.angleDeg, worldX = bx, worldY = by,
                    barrelWorldX = ex, barrelWorldY = ey,
                    recoil = recoilValue, cooldownTicks = st.cooldownTicks,
                    canShoot = t.canShoot,
                    image = cfg?.image ?: spec.graphics.imageTurret,
                    shotCount = turretShotCounts[i],
                    recoilX = recoilX,
                    recoilY = recoilY,
                    recoilValue = recoilValue,
                    recoilT = maxOf(0f, recoilTicks[i]),
                    recoilStage = recoilStage(i),
                    attachedTo = cfg?.attachedTo,
                    slave = cfg?.slave ?: false,
                    linkedTurretRef = cfg?.linkedTurretRef,
                    invisible = cfg?.invisible ?: false,
                    warmupTicks = cfg?.warmupTicks ?: 0f,
                    chargeEffectImage = cfg?.chargeEffectImage,
                    idleSpin = cfg?.idleSpin ?: 0f,
                    idleDir = t.idleDir,
                    limitingAngle = t.limitingAngle,
                    canAttackMaxAngle = t.canAttackMaxAngle,
                    limitingRange = t.limitingRange,
                    limitingMinRange = t.limitingMinRange
                )
            )
        }
        return out
    }

    private fun buildDummyTurrets(): List<SimTurretRender> {
        val out = ArrayList<SimTurretRender>(spec.turrets.size)
        for (i in spec.turrets.indices) {
            val t = spec.turrets[i]
            val (bx, by) = turretWorldPos(dummyX, dummyY, dummyHeading, t.x, t.y)
            val angle = normalizeAngle(dummyHeading + t.idleDir)
            out.add(
                SimTurretRender(
                    index = i, angleDeg = angle, worldX = bx, worldY = by,
                    barrelWorldX = bx, barrelWorldY = by,
                    recoil = 0f, cooldownTicks = 0f, canShoot = t.canShoot,
                    image = t.image ?: spec.graphics.imageTurret, shotCount = 0,
                    attachedTo = t.attachedTo,
                    slave = t.slave,
                    linkedTurretRef = t.linkedTurretRef,
                    invisible = t.invisible,
                    warmupTicks = t.warmupTicks,
                    chargeEffectImage = t.chargeEffectImage,
                    idleSpin = t.idleSpin,
                    idleDir = t.idleDir,
                    limitingAngle = t.limitingAngle,
                    canAttackMaxAngle = t.canAttackMaxAngle,
                    limitingRange = t.limitingRange,
                    limitingMinRange = t.limitingMinRange
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------
    // 数值 / 几何辅助
    // ------------------------------------------------------------------

    private fun parsePair(raw: String): Pair<Float, Float>? {
        val cleaned = raw.trim().trim('(', ')')
        val parts = cleaned.split(Regex("[,\\s]+")).filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val x = parts[0].toFloatOrNull() ?: return null
        val y = parts[1].toFloatOrNull() ?: return null
        return x to y
    }

    private fun parseNameValue(raw: String): Pair<String, Double>? {
        val cleaned = raw.trim().trim('(', ')')
        val eq = cleaned.indexOf('=')
        if (eq < 0) return null
        val name = cleaned.substring(0, eq).trim().trim('"', '\'')
        val amount = cleaned.substring(eq + 1).trim().toDoubleOrNull() ?: return null
        return name to amount
    }

    private fun splitOutsideComma(raw: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0
        for (ch in raw) {
            when (ch) {
                '(' -> depth++
                ')' -> depth = maxOf(0, depth - 1)
                ',' -> {
                    if (depth == 0) {
                        out.add(sb.toString().trim())
                        sb.clear()
                    } else sb.append(ch)
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString().trim())
        return out
    }

    private fun parseHexColor(raw: String?): Int? {
        val r = raw?.trim() ?: return null
        if (!r.startsWith("#")) return null
        return try {
            val hex = r.substring(1)
            when (hex.length) {
                6 -> ("FF$hex").toLong(16).toInt()
                8 -> hex.toLong(16).toInt()
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun String?.splitTagListLocal(): List<String> {
        if (this.isNullOrBlank()) return emptyList()
        return this.split(',').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
    }

    private fun normalizeAngle(a: Float): Float {
        var v = a % 360f
        if (v > 180f) v -= 360f
        if (v < -180f) v += 360f
        return v
    }

    private fun headingTo(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        return Math.toDegrees(kotlin.math.atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat()
    }

    private fun turretWorldPos(
        unitX: Float, unitY: Float, unitHeadingDeg: Float, turretX: Float, turretY: Float
    ): Pair<Float, Float> {
        val c = cos(Math.toRadians(unitHeadingDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(unitHeadingDeg.toDouble())).toFloat()
        val wx = unitX + c * turretY - s * turretX
        val wy = unitY + s * turretY + c * turretX
        return wx to wy
    }
}
