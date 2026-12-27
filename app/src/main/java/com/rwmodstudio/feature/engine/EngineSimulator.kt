package com.rwmodstudio.feature.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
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
// 模拟快照（UI 与测试共用）
// ===========================================================================

data class SimLog(val tick: Long, val text: String)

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
    val shotCount: Int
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
    val movementType: String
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
    val team: Int
)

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
    val frame: Int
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
    val unitKey: String
)

// ===========================================================================
// 模拟器（60Hz，一个玩家单位 + 一个敌方靶标单位，跑在地图 / 平地网格上）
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

    private val primaryMove = MovementState(x = 0f, y = 0f, headingDeg = 0f)
    private var primaryHp = spec.maxHp
    private var primaryAlive = true
    private var primaryAnimTime = 0f
    private var primaryAnimMoving = false
    /** 当前显示帧：只在 step() 内推进动画时间后更新，snapshot() 直接读缓存，避免 UI 多次 snapshot 导致动画加速 */
    private var cachedDisplayFrame = 0

    private var dummyX = 0f
    private var dummyY = 0f
    private var dummyHeading = 180f
    private var dummyHp = spec.maxHp
    private var dummyAlive = true

    private var tick = 0L
    private var nextProjectileId = 1
    private var nextFlameId = 1
    private val projectiles = mutableListOf<WeaponProjectile>()
    private val flames = mutableListOf<SimFlame>()
    private val wrecks = mutableListOf<SimWreck>()
    private val logList = ArrayDeque<SimLog>()
    private val memory = linkedMapOf<String, String>()
    private val unsupportedOnce = mutableSetOf<String>()

    // 巡逻 / 移动
    private var autoPatrol = true
    private var patrolA: EnginePoint? = null
    private var patrolB: EnginePoint? = null
    private var patrolAtB = false
    private var manualGoal: EnginePoint? = null
    private var currentPath: List<EnginePoint> = emptyList()
    private var pathIndex = 0
    private var targetPoint: EnginePoint? = null

    // 逻辑触发器
    private val triggerSpecs: List<TriggerSpec> = try {
        TriggerParser.parse(spec.merged)
    } catch (_: Throwable) {
        emptyList()
    }
    private val logicHost = SimLogicHost()
    private val logicEvaluator = LogicEvaluator(logicHost)
    private val triggerRunner = TriggerRunner(triggerSpecs, logicEvaluator, logicHost)
    private var drainedTriggerLogs = 0

    private class SimFlame(
        val id: Int,
        val x: Float,
        val y: Float,
        val rotationDeg: Float,
        var ageTicks: Int,
        val totalTicks: Int,
        val shootFlame: String?
    )

    private class SimWreck(
        val id: Int,
        val team: Int,
        val x: Float,
        val y: Float,
        val headingDeg: Float,
        var ageTicks: Int
    )

    private inner class SimLogicHost : LogicHost {
        override fun getMemoryNumber(name: String): Double? = memory[name]?.toDoubleOrNull()
        override fun getMemoryString(name: String): String? = memory[name]
        override fun setMemory(name: String, value: String) {
            memory[name] = value
        }

        override fun getHp(): Double = primaryHp.toDouble()
        override fun getMaxHp(): Double = spec.maxHp.toDouble()
        override fun getX(): Double = primaryMove.x.toDouble()
        override fun getY(): Double = primaryMove.y.toDouble()
        override fun getRotationDeg(): Double = primaryMove.headingDeg.toDouble()
        override fun getTeamId(): Int = TEAM_PLAYER
        override fun getTimeAliveTicks(): Int = tick.toInt()
        override fun isAlive(): Boolean = primaryAlive
        override fun isCompleted(): Boolean = true
        override fun isMoving(): Boolean = currentPath.isNotEmpty() && primaryMove.isMoving
        override fun isAttacking(): Boolean = currentTarget() != null
        override fun isOverWater(): Boolean = map?.groundKindAt(primaryMove.x, primaryMove.y) == GroundKind.WATER
        override fun getEnergy(): Double = 0.0
        override fun addActionCooldown(frames: Int, applyTo: String?): Boolean = false
        override fun hostAction(actionKey: String, rawValue: String, params: Map<String, String>): Boolean = false
        override fun onUnsupported(reason: String) {
            if (unsupportedOnce.add(reason)) log("逻辑条件/动作未支持：$reason")
        }
    }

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
                friendlyFire = p.friendlyFire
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
                limitingAngle = null,
                barrelX = t.barrelX,
                barrelY = t.barrelY,
                shootDelayTicks = if (t.shootDelayOverride > 0f) t.shootDelayOverride else -1f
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
    // 对外控制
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
        nextFlameId = 1
        projectiles.clear()
        flames.clear()
        wrecks.clear()
        logList.clear()
        memory.clear()
        unsupportedOnce.clear()
        triggerRunner.logs.clear()
        drainedTriggerLogs = 0
        for (i in turretStates.indices) {
            turretStates[i] = TurretState(angleDeg = 0f)
            turretShotCounts[i] = 0
        }
        primaryHp = spec.maxHp
        primaryAlive = true
        primaryAnimTime = 0f
        primaryAnimMoving = false
        cachedDisplayFrame = spec.graphics.defaultFrame.coerceIn(0, (spec.graphics.totalFrames - 1).coerceAtLeast(0))
        dummyHp = spec.maxHp
        dummyAlive = true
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

        // created 事件：原版在单位创建时触发一次（CustomUnit.java:1742）
        try {
            triggerRunner.onEvent(LogicEvent(eventName = "created", unitId = "unit_0", unitName = spec.title), 0)
            drainTriggerLogs()
        } catch (t: Throwable) {
            log("事件触发异常：${t.javaClass.simpleName}: ${t.message}")
        }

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
    }

    /** 放置敌方靶标（用于索敌/开火/命中/残骸演示）。 */
    fun setEnemyAt(wx: Float, wy: Float) {
        dummyX = wx
        dummyY = wy
        dummyHp = spec.maxHp
        dummyAlive = true
        log("敌方目标位置 → (${"%.0f".format(wx)}, ${"%.0f".format(wy)})")
    }

    /**
     * 强制开火（调试/冒烟测试）：不依赖索敌与瞄准，直接用第 0 个可用炮塔朝当前目标/朝向发射；
     * 冷却与弹药间隔语义仍由 WeaponSystem 管理。
     */
    fun fire() {
        val turretIdx = weaponParams.turrets.indexOfFirst {
            it.canShoot && weaponParams.projectiles.containsKey(it.projectileIndex)
        }
        if (turretIdx < 0) {
            log("该单位没有可开火的炮塔/投射物")
            return
        }
        val t = weaponParams.turrets[turretIdx]
        val tx = targetPoint?.x ?: (primaryMove.x + cos(Math.toRadians(primaryMove.headingDeg.toDouble())).toFloat() * 120f)
        val ty = targetPoint?.y ?: (primaryMove.y + sin(Math.toRadians(primaryMove.headingDeg.toDouble())).toFloat() * 120f)
        val state = turretStates[turretIdx]
        val aim = headingTo(
            turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y).first,
            turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y).second,
            tx, ty
        )
        state.angleDeg = aim
        val p = weaponSystem.fire(state, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, tx, ty, "unit_0", tick)
        if (p == null) {
            log("开火失败：炮塔 #${t.index} 没有关联的投射物")
            return
        }
        state.cooldownTicks = if (t.shootDelayTicks >= 0f) t.shootDelayTicks else weaponParams.shootDelayTicks.toFloat()
        if (t.recoilOffset != 0f) state.recoil = 1f
        val candidate = currentTarget()
        if (candidate != null) p.targetId = candidate.id else if (t.projectileIndex >= 0) p.targetId = null
        projectiles.add(p)
        turretShotCounts[turretIdx]++
        spawnFlame(t, state.angleDeg)
        log("开火（手动）：炮塔 #${t.index} 投射物 idx=${p.params.index}，速度 ${"%.1f".format(p.params.speed)} px/tick，寿命 ${p.params.lifeTicks} tick")
    }

    // ------------------------------------------------------------------
    // 步进
    // ------------------------------------------------------------------

    fun step(): SimSnapshot {
        tick++
        try {
            triggerRunner.onTick(tick.toInt(), LogicContext(tick = tick.toInt()))
            drainTriggerLogs()
        } catch (t: Throwable) {
            if (unsupportedOnce.add("trigger-ex:${t.javaClass.simpleName}")) {
                log("触发器异常：${t.javaClass.simpleName}: ${t.message}")
            }
        }
        stepMovement()
        cachedDisplayFrame = computeDisplayFrame(primaryAlive && currentPath.isNotEmpty() && primaryMove.isMoving)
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
        if (dummyAlive) {
            val overlap = hypot(primaryMove.x - dummyX, primaryMove.y - dummyY)
            val minDist = (spec.displayRadius + spec.displayRadius) * 0.5f
            if (overlap < minDist) {
                val dummyState = MovementState(dummyX, dummyY, dummyHeading)
                MovementModel.resolveSoftCollision(primaryMove, dummyState, movementParams, movementParams, 1f)
                dummyX = dummyState.x
                dummyY = dummyState.y
            }
        }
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
            weaponSystem.pickTarget(primaryMove.x, primaryMove.y, TEAM_PLAYER, candidates)
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildCandidates(): List<TargetCandidate> {
        val list = ArrayList<TargetCandidate>(2)
        list.add(
            TargetCandidate(
                id = "unit_0", x = primaryMove.x, y = primaryMove.y, team = TEAM_PLAYER,
                isFlying = spec.movement.movementType == "AIR", isUnderwater = false,
                radius = spec.radius, hp = if (primaryAlive) primaryHp else 0f
            )
        )
        if (dummyAlive) {
            list.add(
                TargetCandidate(
                    id = "unit_1", x = dummyX, y = dummyY, team = TEAM_ENEMY,
                    isFlying = spec.movement.movementType == "AIR", isUnderwater = false,
                    radius = spec.radius, hp = dummyHp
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
            // 后坐力回弹（recoilOutTime / recoilReturnTime 简化：按 tick 衰减）
            if (st.recoil > 0f) st.recoil = (st.recoil - 0.05f).coerceAtLeast(0f)
            if (target == null || !weaponSystem.canFire(st, t)) continue
            if (!weaponParams.projectiles.containsKey(t.projectileIndex)) continue

            // 瞄准角判定：TurretConfig.canAttackMaxAngle 默认 5°（TurretConfig.java:193）
            val (baseX, baseY) = turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y)
            val aim = headingTo(baseX, baseY, target.x, target.y)
            val maxAngle = spec.turrets.getOrNull(i)?.canAttackMaxAngle ?: 5f
            val diff = abs(normalizeAngle(aim - st.angleDeg))
            if (diff > maxAngle) continue

            // limitingRange 检查（TurretConfig.limitingRange 默认 99999）
            val limitRange = spec.turrets.getOrNull(i)?.limitingRange ?: 99999f
            if (hypot(target.x - baseX, target.y - baseY) > limitRange) continue

            val p = weaponSystem.fire(st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, target.x, target.y, "unit_0", tick)
            if (p == null) continue
            st.cooldownTicks = if (t.shootDelayTicks >= 0f) t.shootDelayTicks else weaponParams.shootDelayTicks.toFloat()
            if (t.recoilOffset != 0f) st.recoil = 1f
            p.targetId = target.id
            projectiles.add(p)
            turretShotCounts[i]++
            spawnFlame(t, st.angleDeg)
            log("开火：炮塔 #${t.index} → 目标 ${target.id}，投射物 idx=${p.params.index}，冷却 ${st.cooldownTicks.toInt()} tick")
        }
    }

    private fun spawnFlame(t: TurretParams, angleDeg: Float) {
        val flameRef = t.shootFlame ?: return
        val (baseX, baseY) = turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y)
        val barrel = if (t.barrelY != 0f) t.barrelY else weaponParams.turretSize
        val c = cos(Math.toRadians(angleDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(angleDeg.toDouble())).toFloat()
        val fx = baseX + c * barrel - s * t.barrelX
        val fy = baseY + s * barrel + c * t.barrelX
        flames.add(SimFlame(nextFlameId++, fx, fy, angleDeg, 0, MAX_FLAME_TICKS, flameRef))
    }

    private fun stepProjectiles() {
        if (projectiles.isEmpty()) return
        val candidates = buildCandidates()
        val events = mutableListOf<LogicEvent>()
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
                val dmg = res.directDamage
                applyDamageTo(hit.id, dmg)
                for (a in res.areaHits) {
                    applyDamageTo(a.id, res.areaDamage * ProjectileStepper.splashDamageFactor(p.params, hypot(p.x - a.x, p.y - a.y)))
                }
                log("命中：${hit.id} 受到 ${"%.0f".format(dmg)} 伤害（HP ${"%.0f".format(if (hit.id == "unit_1") dummyHp else primaryHp)}）")
            }
            if (p.dead) it.remove()
        }
        events.forEach { ev ->
            try {
                triggerRunner.onEvent(ev, tick.toInt())
            } catch (_: Throwable) {
            }
        }
        drainTriggerLogs()
    }

    private fun applyDamageTo(targetId: String, dmg: Float) {
        if (dmg <= 0f) return
        if (targetId == "unit_1" && dummyAlive) {
            dummyHp -= dmg
            if (dummyHp <= 0f) {
                dummyHp = 0f
                dummyAlive = false
                wrecks.add(SimWreck(wrecks.size + 1, TEAM_ENEMY, dummyX, dummyY, dummyHeading, 0))
                log("击毁：敌方单位被摧毁，生成残骸（${spec.graphics.imageWreak ?: "无 image_wreak"}）")
                try {
                    triggerRunner.onEvent(LogicEvent(eventName = "killedAnyUnit", unitId = "unit_1", unitName = spec.title), tick.toInt())
                } catch (_: Throwable) {
                }
            }
        } else if (targetId == "unit_0" && primaryAlive) {
            primaryHp -= dmg
            if (primaryHp <= 0f) {
                primaryHp = 0f
                primaryAlive = false
                currentPath = emptyList()
                pathIndex = 0
                targetPoint = null
                movementModel.stop(primaryMove)
                log("主单位被摧毁")
                try {
                    triggerRunner.onEvent(LogicEvent(eventName = "destroyed", unitId = "unit_0", unitName = spec.title), tick.toInt())
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun stepEffects() {
        val fit = flames.iterator()
        while (fit.hasNext()) {
            val f = fit.next()
            f.ageTicks++
            if (f.ageTicks >= f.totalTicks) fit.remove()
        }
        for (w in wrecks) w.ageTicks++
    }

    private fun drainTriggerLogs() {
        while (drainedTriggerLogs < triggerRunner.logs.size) {
            val l = triggerRunner.logs[drainedTriggerLogs++]
            val prefix = if (l.unsupported) "[${l.sectionName}] ${l.message}" else "[${l.sectionName}] ${l.message}"
            if (!l.unsupported || unsupportedOnce.add("trg:${l.sectionName}:${l.message}")) {
                log(prefix)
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
        val enemy = findPassableNear(m, sp.x + prefer, sp.y, maxDist = prefer + 80f) ?: findPassableNear(m, sp.x, sp.y + prefer, maxDist = prefer + 80f)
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
            // 在地图上选一个约 8~12 格远的可通行点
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
    // 动画帧（原版 AnimationConfig/Controller 简化实现）
    // ------------------------------------------------------------------

    private fun computeDisplayFrame(isMoving: Boolean): Int {
        val g = spec.graphics
        val useMove = isMoving && g.hasMoveAnimation
        val useIdle = !isMoving && g.hasIdleAnimation
        if (!useMove && !useIdle) return g.defaultFrame.coerceIn(0, g.totalFrames - 1)
        if (useMove != primaryAnimMoving) {
            primaryAnimMoving = isMoving
            primaryAnimTime = 0f
        }
        primaryAnimTime += 1f
        val start = if (useMove) g.animMoveStart else g.animIdleStart
        val end = if (useMove) g.animMoveEnd else g.animIdleEnd
        val speed = (if (useMove) g.animMoveSpeed else g.animIdleSpeed).coerceAtLeast(0.01f)
        val span = (end - start + 1).coerceAtLeast(1)
        val totalTime = speed * span
        // 原版 keyframe 时间：start@0 → end+0.99@totalTime，循环
        var t = primaryAnimTime % totalTime
        if (t < 0f) t += totalTime
        val raw = start + (t / speed)
        val frameIdx = kotlin.math.floor(raw.toDouble()).toInt()
        return frameIdx.coerceIn(minOf(start, end), maxOf(start, end)).coerceIn(0, g.totalFrames - 1)
    }

    // ------------------------------------------------------------------
    // 快照
    // ------------------------------------------------------------------

    fun snapshot(): SimSnapshot {
        val isMoving = primaryAlive && currentPath.isNotEmpty() && primaryMove.isMoving
        val frame = cachedDisplayFrame
        val attacking = currentTarget() != null
        val primaryTurrets = buildTurretsRender(primaryMove.x, primaryMove.y, primaryMove.headingDeg)
        val dummyTurrets = if (spec.hasTurret && dummyAlive) buildDummyTurrets() else emptyList()

        val primaryRender = SimUnitRender(
            id = 0, team = TEAM_PLAYER, isPrimary = true,
            x = primaryMove.x, y = primaryMove.y, headingDeg = primaryMove.headingDeg,
            throttle = primaryMove.throttle,
            hp = primaryHp, maxHp = spec.maxHp, shield = 0f,
            alive = primaryAlive, displayFrame = frame,
            isMoving = isMoving, isAttacking = attacking,
            turrets = primaryTurrets,
            radius = spec.radius, displayRadius = spec.displayRadius, mass = movementParams.mass,
            movementType = spec.movement.movementType
        )
        val enemyRender = SimUnitRender(
            id = 1, team = TEAM_ENEMY, isPrimary = false,
            x = dummyX, y = dummyY, headingDeg = dummyHeading,
            throttle = 0f,
            hp = dummyHp, maxHp = spec.maxHp, shield = 0f,
            alive = dummyAlive, displayFrame = spec.graphics.defaultFrame,
            isMoving = false, isAttacking = false,
            turrets = dummyTurrets,
            radius = spec.radius, displayRadius = spec.displayRadius, mass = movementParams.mass,
            movementType = spec.movement.movementType
        )

        val projRender = projectiles.map { p ->
            SimProjectileRender(
                id = p.id, x = p.x, y = p.y, rotationDeg = p.rotationDeg,
                image = p.params.image, frame = p.params.frame, drawSize = p.params.drawSize,
                remainingTicks = p.lifeTicks,
                team = TEAM_PLAYER
            )
        }
        val flameRender = flames.map {
            SimFlameRender(it.id, it.x, it.y, it.rotationDeg, it.ageTicks, it.totalTicks, it.shootFlame)
        }
        val wreckRender = wrecks.map {
            SimWreckRender(it.id, it.team, it.x, it.y, it.headingDeg, it.ageTicks, spec.graphics.defaultFrame)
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
            memory = memory.toMap(),
            triggers = triggerInfos,
            mapLabel = mapLabel,
            unitSpec = spec,
            unitFile = unitFile,
            unitKey = unitKey
        )
    }

    private fun buildTurretsRender(ux: Float, uy: Float, headingDeg: Float): List<SimTurretRender> {
        val out = ArrayList<SimTurretRender>(turretStates.size)
        for (i in turretStates.indices) {
            val t = weaponParams.turrets[i]
            val st = turretStates[i]
            val (bx, by) = turretWorldPos(ux, uy, headingDeg, t.x, t.y)
            val barrel = if (t.barrelY != 0f) t.barrelY else weaponParams.turretSize
            val c = cos(Math.toRadians(st.angleDeg.toDouble())).toFloat()
            val s = sin(Math.toRadians(st.angleDeg.toDouble())).toFloat()
            val recoilShift = -(if (t.recoilOffset != 0f) t.recoilOffset * st.recoil else 0f)
            val ex = bx + c * (barrel + recoilShift) - s * t.barrelX
            val ey = by + s * (barrel + recoilShift) + c * t.barrelX
            out.add(
                SimTurretRender(
                    index = i, angleDeg = st.angleDeg, worldX = bx, worldY = by,
                    barrelWorldX = ex, barrelWorldY = ey,
                    recoil = st.recoil, cooldownTicks = st.cooldownTicks,
                    canShoot = t.canShoot,
                    image = spec.turrets.getOrNull(i)?.image ?: spec.graphics.imageTurret,
                    shotCount = turretShotCounts[i]
                )
            )
        }
        return out
    }

    private fun buildDummyTurrets(): List<SimTurretRender> {
        val out = ArrayList<SimTurretRender>(turretStates.size)
        for (i in spec.turrets.indices) {
            val t = spec.turrets[i]
            val (bx, by) = turretWorldPos(dummyX, dummyY, dummyHeading, t.x, t.y)
            val angle = normalizeAngle(dummyHeading + t.idleDir)
            out.add(
                SimTurretRender(
                    index = i, angleDeg = angle, worldX = bx, worldY = by,
                    barrelWorldX = bx, barrelWorldY = by,
                    recoil = 0f, cooldownTicks = 0f, canShoot = t.canShoot,
                    image = t.image ?: spec.graphics.imageTurret, shotCount = 0
                )
            )
        }
        return out
    }
}