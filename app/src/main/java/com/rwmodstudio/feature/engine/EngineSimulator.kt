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

    // ---------- 内置纯地形（新增，与原版/项目 TMX 地图并存） ----------
    /** 可切换的四种内置地形（顺序即界面展示顺序）。 */
    fun listBuiltInMaps(): List<BuiltInTerrain> = BuiltInTerrain.entries.toList()

    /** 按地形构造内置地图；label 使用 [BuiltInTerrain.label] 中文名。 */
    fun buildMap(terrain: BuiltInTerrain): EngineMap = BuiltInMaps.create(terrain)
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
    val shadowOffsetY: Float,
    // —— 帧条 / 阴影独立帧（供渲染层切帧；源码 OrderableUnit.drawShadow 4496-4505） ——
    val shadowHasFrames: Boolean = false,
    val shadowIsAutoAnimated: Boolean = false,
    val totalFrames: Int = 1,
    val frameWidth: Int = -1,
    val frameHeight: Int = -1,
    val frameColumns: Int = 0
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
    val limitingMinRange: Float = -1f,
    /** idleSpin 累计漂移角（deg；CustomUnit.java:4197-4203），随 tick 累加。 */
    val idleSpinAngle: Float = 0f,
    /** 预热/充能进度（0..warmup；TurretConfig.java:195,384-386）。 */
    val warmupProgress: Float = 0f,
    /** attachedTo 解析到的父炮塔下标（-1 = 无；TurretConfig.java:413-423）。 */
    val parentTurretIndex: Int = -1,
    /** linkDelayWithTurret 解析到的链接炮塔下标（-1 = 无；TurretConfig.java:369-376）。 */
    val linkedTurretIndex: Int = -1,
    val teamColorsOnTurret: Boolean = false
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
    val isDead: Boolean = false,
    val runtimeTags: List<String> = emptyList(),
    val attachments: List<SimAttachmentRender> = emptyList(),
    val unresolved: Boolean = false,
    val teamColoringMode: String = "pureGreen",
    val teamColorsOnTurret: Boolean = false,
    val teamColorsUseHue: Boolean = false,
    /** 当前动画 scale 关键帧插值（scaleStart→scaleEnd，AnimationConfig.java:131-132）。 */
    val animScale: Float = 1f,
    /** 当前动画进入混合权重（blendIn 配置；-1 视为未设置→0，AnimationConfig.java:128）。 */
    val blendInWeight: Float = 0f,
    /** 当前动画退出混合权重（blendOut 配置；-1 视为未设置→0，AnimationConfig.java:129）。 */
    val blendOutWeight: Float = 0f,
    /** 当前动画 onActions 关联的动作名（AnimationConfig.java:104-119）。 */
    val activeActions: List<String> = emptyList(),
    /** 运行状态标签：idle / created / moving / attack / underConstruction / queuedUnits / repair / reclaim。 */
    val runtimeState: String = "idle"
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
    val instant: Boolean = false,
    // —— 光束 / 拖尾 / 光效（CPT:90-171, Projectile.java:1693-1733,1831-1833） ——
    val drawOffsetX: Float = 0f,
    val drawOffsetY: Float = 0f,
    val beamImage: String? = null,
    val beamImageStart: String? = null,
    val beamImageEnd: String? = null,
    val beamImageOffsetRate: Float = 0f,
    val beamImageStartRotated: Boolean = false,
    val beamImageEndRotated: Boolean = false,
    val trailEffect: String? = null,
    val trailEffectRate: Float = 3f,
    val lightColor: Int? = null,
    val lightSize: Float = 0f,
    val glowScale: Float = 0f,
    val frameWidth: Int = -1,
    val frameHeight: Int = -1,
    val frameColumns: Int = 0,
    val textureType: Int = 0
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
    val size: Float,
    // —— 特效模板字段（EffectTemplate.java:32-103） ——
    val image: String? = null,
    val frameIndex: Int = 0,
    val frameIndexRandom: Int = 0,
    val totalFrames: Int = 1,
    val frameWidth: Int = -1,
    val frameHeight: Int = -1,
    val frameColumns: Int = 0,
    val scale: Float = 1f,
    val scaleFrom: Float = 1f,
    val scaleTo: Float = 1f,
    val alpha: Float = 1f,
    val randomSeed: Int = 0,
    val drawLayer: String = "ground",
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
    val spawnChance: Float = 1f
)

/** 挂件渲染条目（AttachmentAction.java:23-40；AttachmentSlotDefinition.java:10-66）。 */
data class SimAttachmentRender(
    val type: String,
    val refId: String?,
    val label: String,
    val alive: Boolean,
    val worldX: Float = 0f,
    val worldY: Float = 0f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val anchorName: String? = null,
    val idleDir: Float = 0f,
    val rotateWithParent: Boolean = true,
    val imageRef: String? = null,
    val inheritImage: Boolean = true
)

/** 生产队列条目渲染（queueItemAdded/Finished/Cancelled 事件对应实体）。 */
data class SimQueueRender(
    val typeName: String,
    val remainingTicks: Int,
    val totalTicks: Int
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
    val drawOrder: Int = 0,
    val lifeTicks: Int = 1800,
    val remainingTicks: Int = 1800,
    val alpha: Float = 1f,
    val shadowImage: String? = null,
    val shadowFrame: Int = 0
)

data class SimTriggerInfo(
    val sectionName: String,
    val event: String?,
    val condition: String?,
    val status: String
)

/** 任务播报条目（MissionEvent.Message / Briefing / ObjectiveStateChange / Victory / Defeat 归一化）。
 * 契约最小字段：tick、text；其余为 additive 诊断字段并带默认值。 */
data class SimAnnouncement(
    val tick: Long,
    val text: String,
    val id: Int = 0,
    /** message / briefing / objective / victory / defeat / triggerError。 */
    val kind: String = "message",
    val textColor: Int? = null,
    val delayPerCharMs: Int? = null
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
    val primaryTeam: Int = 0,
    val spawnedUnits: List<SimUnitRender> = emptyList(),
    val queueItems: List<SimQueueRender> = emptyList(),
    val transport: List<String> = emptyList(),
    val convertedType: String? = null,
    /** 任务播报（Message/Briefing/Objective/Victory/Defeat/TriggerError）。 */
    val announcements: List<SimAnnouncement> = emptyList(),
    /** 相机中心 X（世界坐标；未被相机移动事件驱动时为 null，沿用 UI 默认）。 */
    val cameraX: Float? = null,
    /** 相机中心 Y（世界坐标；未被相机移动事件驱动时为 null，沿用 UI 默认）。 */
    val cameraY: Float? = null,
    /** 相机缩放倍率（null = 未设置，沿用 UI 默认）。 */
    val cameraZoom: Int? = null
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
        private const val MAX_WRECKS = 70
        private const val DEFAULT_QUEUE_TICKS = 1
        private const val MAX_FLAME_TICKS = 8
        private const val MAX_LIGHT_TICKS = 40
        private const val MAX_DUST_TICKS = 12
        private const val DEFAULT_DUST_RATE = 11f
        /** 特效 spawnChance 判定随机种子（固定种子保证可复现；重置时不换种子）。 */
        private const val SPAWN_RANDOM_SEED = 20261228L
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
    private val turretIdleSpin = FloatArray(weaponParams.turrets.size)

    private lateinit var turretParentIndex: IntArray
    private lateinit var turretLinkedIndex: IntArray

    init {
        val n = spec.turrets.size
        turretParentIndex = IntArray(n) { -1 }
        turretLinkedIndex = IntArray(n) { -1 }
        for (i in 0 until n) {
            val cfg = spec.turrets[i]
            turretParentIndex[i] = resolveTurretRef(cfg.attachedToSection, cfg.attachedTo)
            turretLinkedIndex[i] = resolveTurretRef(cfg.linkedTurretSection, cfg.linkDelayWithTurret ?: cfg.linkedTurretRef)
        }
    }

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
    /** created 动画已播放 tick 数（出生动画只播一遍，CustomUnit.java:1968-1971）。 */
    private var primaryCreatedAnimTicks = 0
    /** setAnimation / playAnimation 动作显式指定的动作键（AnimationAction.play：覆盖状态机推导直到重置）。 */
    private var primaryForcedAction: String? = null
    /** 当前动画 scale 关键帧插值结果（写入快照 animScale）。 */
    private var primaryAnimScale = 1f
    /** 投射物拖尾生成计数器：投射物 id -> 距下次生成拖尾效果剩余 tick。 */
    private val trailCounters = mutableMapOf<Int, Float>()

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

    // 次级单位 / 挂件 / 运输槽 / 生产队列 / 运行时标签（动作链路实体；不改变主场景“一单位 + 一靶标”）
    private val spawnedUnits = mutableListOf<SimSpawnedUnit>()
    private val attachments = mutableListOf<SimAttachment>()
    private val transportSlots = mutableListOf<String>()
    private val queueItems = mutableListOf<SimQueueItem>()
    private val runtimeTags = mutableListOf<String>()
    private var convertedType: String? = null
    private var nextSpawnId = 1

    // ---- v4 任务运行时（EngineMission + 事件消费） ----
    private var mission: EngineMission? = null
    private var missionWorld: MissionWorld? = null
    private val announcements = mutableListOf<SimAnnouncement>()
    private var nextAnnouncementId = 1
    private var cameraX: Float? = null
    private var cameraY: Float? = null
    private var cameraZoom: Int? = null
    /** 任务终态（RUNNING/VICTORY/DEFEAT；未接任务时为 RUNNING）。 */
    private var missionStatus: String = "RUNNING"

    // ---- v4 动画运行时状态（建造/修理/回收/队列） ----
    private var primaryBuilding = false
    private var primaryRepairing = false
    private var primaryReclaiming = false
    private var primaryActiveActions: List<String> = emptyList()
    private var primaryBlendIn = 0f
    private var primaryBlendOut = 0f

    // ---- v4 确定性随机（特效 spawnChance 判定，固定种子可复现） ----
    private var effectRandom = java.util.Random(SPAWN_RANDOM_SEED)

    /** 单位类型解析钩子（UI/总控接线）：按单位类型名返回 spec；未注入时次级单位以当前 spec 占位。 */
    var unitSpecResolver: ((String) -> EngineUnitSpec?)? = null

    private class SimSpawnedUnit(
        val id: Int, val typeName: String, var team: Int,
        var x: Float, var y: Float, var headingDeg: Float,
        var hp: Float, val maxHp: Float, var alive: Boolean, val tags: List<String>,
        val unresolved: Boolean = false
    )
    private class SimAttachment(
        val type: String, val refId: String?, var alive: Boolean,
        val offsetX: Float = 0f, val offsetY: Float = 0f,
        val anchorName: String? = null, val idleDir: Float = 0f,
        val rotateWithParent: Boolean = true, val imageRef: String? = null
    )
    private class SimQueueItem(
        val typeName: String, val totalTicks: Int, var remainingTicks: Int,
        val teamMode: String?, val offsetX: Float, val offsetY: Float, val offsetZ: Float,
        val angle: Float? = null
    )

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
        val kind: String, // flame / light / dust / trail
        val x: Float,
        val y: Float,
        val rotationDeg: Float,
        var ageTicks: Int,
        val totalTicks: Int,
        val ref: String?,
        val color: Int?,
        val size: Float,
        val image: String? = null,
        val frameIndex: Int = 0,
        val scaleFrom: Float = 1f,
        val scaleTo: Float = 1f,
        val alpha: Float = 1f,
        val seed: Int = 0,
        val drawLayer: String = "ground",
        val cfg: EngineEffectCfg? = null
    )

    private class SimWreck(
        val id: Int,
        val team: Int,
        val x: Float,
        val y: Float,
        val headingDeg: Float,
        var ageTicks: Int,
        /** 是否已被回收完成（回收后移除；不依赖年龄到期淘汰）。 */
        var reclaimed: Boolean = false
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

    /**
     * 任务世界回调：把 EngineMission 的查询/动作映射到模拟器实体（对齐 MissionWorld 接口）。
     * 单单位场景内次级单位/靶标/挂载/运输槽为占位实体；接口未覆盖的实体动作在回报中列为接线点。
     */
    private inner class MissionWorldImpl : MissionWorld {

    private fun toMissionUnit(u: SimSpawnedUnit): MissionUnit = MissionUnit(
        id = "unit_${u.id}", type = u.typeName, team = u.team, x = u.x, y = u.y,
        alive = u.alive, tags = u.tags.toSet(), queueCount = 0, transportingCount = 0
    )

    override fun units(): List<MissionUnit> {
        val out = mutableListOf<MissionUnit>()
        out.add(MissionUnit(
            id = "unit_0", type = spec.title, team = primaryTeam, x = primaryMove.x, y = primaryMove.y,
            alive = primaryAlive, isOrderable = true, tags = spec.tags.toSet(),
            canAttack = spec.canAttack, canAttackAir = spec.canAttackFlyingUnits,
        queueCount = queueItems.size, transportingCount = transportSlots.size,
            isIdle = !currentPath.isNotEmpty()
        ))
        if (!dummyState.dead) {
            out.add(MissionUnit(
                id = "unit_1", type = "dummy", team = TEAM_ENEMY, x = dummyX, y = dummyY,
                alive = true, isOrderable = false, tags = setOf("dummy")
            ))
        }
        out.addAll(spawnedUnits.map(::toMissionUnit))
        return out
    }

    override fun spawnUnit(type: String, team: Int, x: Float, y: Float, entry: SpawnEntry) {
        val unit = SimSpawnedUnit(
            nextSpawnId++, type, team, x, y, 0f, 100f, 100f, alive = true, tags = listOf(type)
        )
        spawnedUnits.add(unit)
    }

    override fun removeUnit(unit: MissionUnit) {
        if (unit.id == "unit_1") { dummyState.dead = true; return }
        val idx = spawnedUnits.indexOfFirst { "unit_${it.id}" == unit.id }
        if (idx >= 0) spawnedUnits.removeAt(idx)
    }

    override fun setUnitTeam(unit: MissionUnit, team: Int) {
        if (unit.id == "unit_0") { primaryTeam = team; return }
        val idx = spawnedUnits.indexOfFirst { "unit_${it.id}" == unit.id }
        if (idx >= 0) spawnedUnits[idx].team = team
    }

    override fun setUnitActive(unit: MissionUnit, active: Boolean) {
        // 单单位场景无独立激活标记；记录为占位（接线点见回报）。
    }

    override fun setUnitAiControlled(unit: MissionUnit, ai: Boolean) = Unit

    override fun setUnitRotationSpeed(unit: MissionUnit, speed: Float) = Unit

    override fun startFalling(unit: MissionUnit) = Unit

    override fun addCredits(team: Int, amount: Int) {
        val cur = resources["credits"]?.toIntOrNull() ?: 0
        resources["credits"] = (cur + amount).toString()
    }

    override fun setCredits(team: Int, amount: Int) { resources["credits"] = amount.toString() }

    override fun orderMove(unit: MissionUnit, x: Float, y: Float) {
        // 任务移动指令：次级单位寻路未接线（接线点见回报）；主单位已由巡逻/目标链路驱动。
    }

    override fun unload(unit: MissionUnit) = Unit

    override fun addTeamTag(team: Int, tag: String) { runtimeTags.add(tag) }

    override fun removeTeamTag(team: Int, tag: String) { runtimeTags.remove(tag) }

    override fun teamHasTag(team: Int, tag: String): Boolean = runtimeTags.contains(tag)

    override fun showMessage(text: String) = addAnnouncement("message", text)

    override fun showBriefing(title: String, text: String) =
        addAnnouncement("briefing", listOfNotNull(title, text).joinToString("\n"))

    override fun centerCamera(x: Float, y: Float, zoom: Int?) {
        cameraX = x; cameraY = y; cameraZoom = zoom
    }

    override fun playerTeamId(): Int = TEAM_PLAYER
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
                excludesAir = p.excludesAir,
                canHitSubmerged = p.canHitSubmerged,
                matchesTargetAltitude = p.matchesTargetAltitude,
                damageEnemiesOnly = p.damageEnemiesOnly,
                trackHitUnits = p.trackHitUnits,
                collidesWithTerrain = p.collidesWithTerrain,
                killParentOnHit = p.killParentOnHit,
                minHeight = p.minHeight,
                maxHeight = p.maxHeight,
                damageType = p.damageType,
                shadowImage = p.shadowImage,
                shadowFrame = p.shadowFrame,
                color = p.color,
                teamColorRatio = p.teamColorRatio,
                lightSize = p.lightSize,
                lightColor = p.lightColor,
                trailEffect = p.trailEffect,
                beamImage = p.beamImage,
                beamImageStart = p.beamImageStart,
                beamImageEnd = p.beamImageEnd,
                beamImageStartRotated = p.beamImageStartRotated,
                beamImageEndRotated = p.beamImageEndRotated,
                beamImageOffsetRate = p.beamImageOffsetRate,
                trailEffectRate = p.trailEffectRate,
                glowScale = p.glowScale,
                textureType = p.textureType,
                frameWidth = p.frameWidth,
                frameHeight = p.frameHeight,
                frameColumns = p.frameColumns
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
                limitingMinRange = t.limitingMinRange,
                interceptTags = t.interceptTags,
                interceptUnderDistance = t.interceptUnderDistance,
                interceptOverHeight = t.interceptOverHeight,
                interceptTargetingGroundUnderDistance = t.interceptTargetingGroundUnderDistance,
                warmup = t.warmupTicks,
                warmupNoReset = t.warmupNoReset ?: false,
                warmupCallDownRate = t.warmupCallDownRate ?: 4f,
                warmupShootDelayTransfer = t.warmupShootDelayTransfer ?: 0f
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
        if (newMap != null) {
            mission = EngineMission(newMap)
            missionWorld = MissionWorldImpl()
            log("加载地图：$label（${newMap.widthTiles}×${newMap.heightTiles} 地块；任务状态机已接线）")
        } else {
            mission = null
            missionWorld = null
            log("使用平地测试场（无地图）")
        }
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
        spawnedUnits.clear()
        attachments.clear()
        transportSlots.clear()
        queueItems.clear()
        runtimeTags.clear()
        convertedType = null
        announcements.clear()
        nextAnnouncementId = 1
        cameraX = null
        cameraY = null
        cameraZoom = null
        missionStatus = "RUNNING"
        primaryBuilding = false
        primaryRepairing = false
        primaryReclaiming = false
        primaryActiveActions = emptyList()
        primaryBlendIn = 0f
        primaryBlendOut = 0f
        effectRandom = java.util.Random(SPAWN_RANDOM_SEED)
        // 任务状态机随当前地图重建（EngineMission 内部持有 elapsedMs/激活周期，不能跨 reset 复用）
        map?.let { mission = EngineMission(it); missionWorld = MissionWorldImpl() }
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
        primaryForcedAction = null
        primaryAnimTime = 0f
        primaryPingPongDir = 1f
        primaryCreatedAnimTicks = 0
        primaryAnimScale = 1f
        // 初始动作按出生动画状态机确定（created 存在时先播 created）
        computeAnimationFrame(true, false, false)
        primaryAnimTime = 0f
        trailCounters.clear()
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
        // created 事件可能入队生成条目（queuedUnits），重算一次动画使初始快照反映队列状态机。
        computeAnimationFrame(true, false, false)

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

    /** 测试/调试注入：建造中（underConstruction）运行状态。 */
    fun setBuilding(b: Boolean) { primaryBuilding = b }

    /** 测试/调试注入：修理中（repair）运行状态。 */
    fun setRepairing(b: Boolean) { primaryRepairing = b }

    /** 测试/调试注入：回收中（reclaim）运行状态。 */
    fun setReclaiming(b: Boolean) { primaryReclaiming = b }

    /** 测试/调试注入：回收指定残骸（回收完成后移除；对齐原版残骸被回收后销毁规则）。 */
    fun reclaimWreck(wreckId: Int): Boolean {
        val w = wrecks.firstOrNull { it.id == wreckId } ?: return false
        w.reclaimed = true
        return true
    }

    /** 当前任务终态（RUNNING / VICTORY / DEFEAT；未接任务为 RUNNING）。 */
    fun currentMissionStatus(): String = missionStatus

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
        primaryCreatedAnimTicks++
        cachedDisplayFrame = computeAnimationFrame(primaryAlive, moving, attacking)
        stepWeapons()
        stepProjectiles()
        stepEffects()
        stepQueue()
        stepWrecks()
        stepMission()
        return snapshot()
    }

    /** 推进任务状态机并消费本 tick 事件（生成/移除/相机/消息/简报/胜负/触发器错误）。 */
    private fun stepMission() {
        val mission = mission ?: return
        val world = missionWorld ?: return
        try {
            mission.tick(world, 16L)
            consumeMissionEvents(mission.drainEvents())
        } catch (t: Throwable) {
            if (unsupportedOnce.add("mission-ex:${t.javaClass.simpleName}")) {
                log("任务状态机异常：${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun consumeMissionEvents(events: List<MissionEvent>) {
        for (e in events) {
            when (e) {
                is MissionEvent.TriggerActivated -> log("触发器激活：${e.name}（${e.type}，第 ${e.activationCount} 次）")
                is MissionEvent.UnitSpawned -> log("任务生成单位：${e.type}（队 ${e.team}，${"%.0f".format(e.x)}, ${"%.0f".format(e.y)}）")
                is MissionEvent.UnitRemoved -> log("任务移除单位（队 ${e.team}，${"%.0f".format(e.x)}, ${"%.0f".format(e.y)}）")
                is MissionEvent.UnitTeamChanged -> log("单位改队：${e.unitId} → 队 ${e.newTeam}")
                is MissionEvent.CreditsChanged -> {
                    if (e.absolute != null) resources["credits"] = e.absolute.toString()
                    else {
                        val cur = resources["credits"]?.toIntOrNull() ?: 0
                        resources["credits"] = (cur + e.delta).toString()
                    }
                }
                is MissionEvent.CameraMove -> {
                    cameraX = e.x
                    cameraY = e.y
                    cameraZoom = e.zoom
                }
                is MissionEvent.Message -> addAnnouncement("message", e.text, e.textColor, e.delayPerCharMs)
                is MissionEvent.Briefing -> addAnnouncement("briefing", listOfNotNull(e.title, e.text).joinToString("\n"))
                is MissionEvent.ObjectiveStateChange ->
                    addAnnouncement("objective", "${if (e.completed) "[完成] " else ""}${e.text}")
                is MissionEvent.MissionVictory -> {
                    missionStatus = "VICTORY"
                    addAnnouncement("victory", "胜利：${e.reason}")
                }
                is MissionEvent.MissionDefeat -> {
                    missionStatus = "DEFEAT"
                    addAnnouncement("defeat", "失败：${e.reason}")
                }
                is MissionEvent.MoveOrder -> log("任务移动指令：队 ${e.team} → (${"%.0f".format(e.targetX)}, ${"%.0f".format(e.targetY)})，单位 ${e.unitCount}")
                is MissionEvent.UnitFlagChanged -> log("单位标记变更：${e.unitId} ${e.flag}=${e.value}")
                is MissionEvent.TeamTagsChanged -> {
                    runtimeTags.addAll(e.added)
                    runtimeTags.removeAll(e.removed)
                }
                is MissionEvent.TriggerError -> {
            log("触发器错误：${e.triggerId}: ${e.message}")
                    addAnnouncement("triggerError", "${e.triggerId}: ${e.message}")
                }
                else -> log("未处理任务事件：${e.javaClass.simpleName}")
            }
        }
    }

    private fun addAnnouncement(kind: String, text: String, textColor: Int? = null, delayPerCharMs: Int? = null) {
        if (text.isBlank()) return
        announcements.add(SimAnnouncement(tick, text, nextAnnouncementId++, kind, textColor, delayPerCharMs))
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
        // 软碰撞：主单位 + 靶标 + 存活次级单位共同参与原版软碰撞流程（MovementModel.resolveSoftCollisions）
        stepSoftCollision()
        spawnDustIfNeeded()
    }

    /**
     * 原版软碰撞：主单位 / 靶标 / 存活次级单位（含运输/挂载占位实体）进入统一配对推开流程。
     * 次级单位复用主单位 MovementParams（半径/质量按占位近似；细粒度参数接线点见回报）。
     */
    private fun stepSoftCollision() {
        val entries = mutableListOf<SoftCollisionUnit>()
        entries.add(SoftCollisionUnit(primaryMove, movementParams, sameTeam = true))
        val dummyLocal = if (!dummyState.dead) MovementState(dummyX, dummyY, dummyHeading) else null
        dummyLocal?.let { entries.add(SoftCollisionUnit(it, movementParams, sameTeam = false, isTargetPair = true)) }
        val spawnedStates = mutableListOf<Pair<SimSpawnedUnit, MovementState>>()
        for (u in spawnedUnits) {
            if (!u.alive) continue
            val st = MovementState(u.x, u.y, u.headingDeg)
            spawnedStates.add(u to st)
            entries.add(SoftCollisionUnit(st, movementParams, sameTeam = u.team == primaryTeam))
        }
        MovementModel.resolveSoftCollisions(entries, 1f)
        dummyLocal?.let { dummyX = it.x; dummyY = it.y; dummyHeading = it.headingDeg }
        for ((u, st) in spawnedStates) {
            u.x = st.x; u.y = st.y; u.headingDeg = st.headingDeg
        }
    }

    private fun onWaypointReached(isLast: Boolean) {
        if (!isLast) {
            pathIndex++
            return
        }
        if (manualGoal != null) {
            log("到达目标 (${"%.0f".format(primaryMove.x)}, ${"%.0f".format(primaryMove.y)})，用时 ${"%.2f".format(tick / 60.0)}s")
            dispatchEvent(
                primaryRunner,
                LogicEvent(eventName = "touchtargetsuccess", unitId = "unit_0", unitName = spec.title,
                    args = mapOf("x" to primaryMove.x.toString(), "y" to primaryMove.y.toString())),
                tick.toInt()
            )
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
            // 从属/链接炮塔：先镜像父炮塔朝向/冷却，再走自身瞄准（TurretConfig.java:369-423）
            applyTurretLink(i, st)
    stepTurret(st, t, primaryMove.x, primaryMove.y, primaryMove.headingDeg, targetX, targetY, 1f)
            // 预热/充能推进（OrderableUnit.advanceMovementLevelTowardTarget:3288-3336；TurretConfig.java:195-205）
            weaponSystem.stepWarmup(st, t, engaged = target != null, dt = 1f)
            advanceRecoil(i)
            val idleSpin = spec.turrets.getOrNull(i)?.idleSpin ?: 0f
            if (target == null && idleSpin != 0f) {
                // idleSpin 连续自转，优先级高于 idleDir 静止角（CustomUnit.java:4197-4203）。
                st.angleDeg = normalizeAngle(st.angleDeg + idleSpin / 60f)
                turretIdleSpin[i] = st.angleDeg
            }
            spawnChargeEffect(i, t, st)
    stepInterceptor(i, t)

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

    /** 从属（attachedTo）/ 链接（linkDelayWithTurret）炮塔镜像父炮塔朝向与冷却。 */
    private fun applyTurretLink(i: Int, st: TurretState) {
        val parentIdx = turretParentIndex[i].takeIf { it >= 0 } ?: turretLinkedIndex[i].takeIf { it >= 0 }
        val parent = parentIdx?.let { turretStates.getOrNull(it) } ?: return
        st.angleDeg = normalizeAngle(parent.angleDeg)
        st.cooldownTicks = parent.cooldownTicks
    }

    /** 充能特效：充能进行中（0 < warmupProgress < warmup）按 chargeEffectImage 生成（TurretConfig.java:178,594-596）。 */
    private fun spawnChargeEffect(i: Int, t: TurretParams, st: TurretState) {
        val cfg = spec.turrets.getOrNull(i) ?: return
        val ref = cfg.chargeEffectImage ?: return
        if (t.warmup <= 0f || st.warmupProgress <= 0f || st.warmupProgress >= t.warmup) return
        val (wx, wy) = turretWorldPos(primaryMove.x, primaryMove.y, primaryMove.headingDeg, t.x, t.y)
        effects.add(
            SimEffect(nextEffectId++, "charge", wx, wy, st.angleDeg, 0, MAX_LIGHT_TICKS, ref, null, 1f, image = ref)
        )
    }

    /** 反导拦截索敌：选中来袭投射物即标记拦截（ProjectileInterceptorHook:39-69；来袭投射物来源见回报）。 */
    private fun stepInterceptor(i: Int, t: TurretParams) {
        if (t.interceptTags == null) return
        val incoming = weaponSystem.findInterceptTarget(primaryMove.x, primaryMove.y, primaryTeam, t, projectiles) ?: return
        weaponSystem.markIntercepted(incoming)
        log("炮塔 #${t.index} 拦截投射物 #${incoming.id}")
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
                trailCounters.remove(p.id)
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
            spawnTrailIfNeeded(p)
            if (p.dead) {
                trailCounters.remove(p.id)
                it.remove()
            }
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
            damageType = p?.damageType,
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
    }

    /** 生产队列推进：条目到期后生成次级单位并投递 queueItemFinished（UnitSpawner / 工厂队列链路）。 */
    private fun stepQueue() {
        if (queueItems.isEmpty()) return
        val due = mutableListOf<SimQueueItem>()
        val it = queueItems.iterator()
        while (it.hasNext()) {
            val q = it.next()
            q.remainingTicks--
            if (q.remainingTicks <= 0) {
                it.remove()
                due.add(q)
            }
        }
        for (q in due) {
            spawnFromQueue(q)
            dispatchEvent(
                primaryRunner,
                LogicEvent(eventName = "queuedunitfinished", unitId = "unit_0", unitName = spec.title, tags = listOf(q.typeName)),
                tick.toInt()
            )
        }
    }

    /** 残骸寿命与回收：超 30s 清理；残骸超 70 具时先回收最老的（GameLogic 残骸回收口径，摘要 §2.7）。 */
    /**
     * 残骸生命周期（对齐 CustomUnit.java / 原版残骸规则）：
     * - 残骸不按年龄到期自动回收；仅在「被回收完成」或「数量超过 70 淘汰最旧」时移除；
     * - 数量 > MAX_WRECKS 时按年龄淘汰最旧一批（先超先汰）。
     */
    private fun stepWrecks() {
        val it = wrecks.iterator()
        while (it.hasNext()) {
            val w = it.next()
            w.ageTicks++
            if (w.reclaimed) it.remove()
        }
        if (wrecks.size > MAX_WRECKS) {
            val old = wrecks.sortedBy { it.ageTicks }.take(wrecks.size - MAX_WRECKS)
            wrecks.removeAll(old)
        }
    }

    private fun spawnFromQueue(q: SimQueueItem) {
        val team = when (q.teamMode) { "neutral" -> -1; "aggressive" -> TEAM_ENEMY; else -> primaryTeam }
        val c = cos(Math.toRadians((primaryMove.headingDeg + (q.angle ?: 0f)).toDouble())).toFloat()
        val s = sin(Math.toRadians((primaryMove.headingDeg + (q.angle ?: 0f)).toDouble())).toFloat()
        val x = primaryMove.x + c * q.offsetY - s * q.offsetX
        val y = primaryMove.y + s * q.offsetY + c * q.offsetX
        val resolved = unitSpecResolver?.invoke(q.typeName)
        val unresolved = resolved == null
        val placeholderHp = resolved?.maxHp ?: 100f
        val unit = SimSpawnedUnit(
            nextSpawnId++, q.typeName, team, x, y, primaryMove.headingDeg + (q.angle ?: 0f),
            placeholderHp, placeholderHp, alive = true,
            tags = (resolved?.tags ?: spec.tags) + q.typeName, unresolved = unresolved
        )
        spawnedUnits.add(unit)
        // 次级单位不共享主单位的触发脚本，不向 primaryRunner 投递 created（否则 created→spawnUnit 会递归入队）。
        if (unresolved) {
            log("次级单位类型「${q.typeName}」未解析到 spec（无 resolver 或类型缺失），按占位实体标记 unresolved；不冒充当前单位")
        } else {
            log("生成次级单位：${q.typeName}（队 $team）")
        }
    }

    /** 解析特效名：优先 `[effect_*]` 自定义模板，其次内置特效（CustomUnitConfig.java:1214-1240）。 */
    private fun resolveEffectCfg(ref: String?): EngineEffectCfg? {
        val name = ref?.trim() ?: return null
        if (name.isEmpty() || name.equals("none", true)) return null
        spec.customEffects[name.lowercase(Locale.ROOT)]?.let { return it }
        val builtin = when (name.lowercase(Locale.ROOT)) {
            "small", "medium", "large", "smoke", "shockwave", "largeexplosion",
            "smallexplosion", "resourcepoolsmoke", "none" -> name
            else -> null
        }
        return builtin?.let { EngineEffectCfg(name = name, builtin = it) }
    }

    /**
     * 特效 spawnChance 判定（EffectTemplate.spawnChance）：固定种子 RNG，确定性可复现。
     * chance ≥1 必生成；≤0 必不生成；中间值按 nextFloat() < chance。
     */
    private fun rollSpawnChance(cfg: EngineEffectCfg?): Boolean {
        val chance = cfg?.spawnChance ?: 1f
        if (chance >= 1f) return true
        if (chance <= 0f) return false
        return effectRandom.nextFloat() < chance
    }

    /** 入队生成条目（触发 queueItemAdded；到期由 stepQueue 生成实体并触发 queueItemFinished）。 */
    private fun enqueueSpawns(raw: String) {
        val entries = parseSpawnListLocal(raw)
        for (e in entries) {
            repeat(e.count) {
                queueItems.add(SimQueueItem(e.unitType, DEFAULT_QUEUE_TICKS, DEFAULT_QUEUE_TICKS, e.teamMode, e.offsetX, e.offsetY, e.offsetZ, e.angle))
            }
            dispatchEvent(
                primaryRunner,
                LogicEvent(eventName = "queueitemadded", unitId = "unit_0", unitName = spec.title, tags = listOf(e.unitType)),
                tick.toInt()
            )
        }
    }

    /** 生成列表解析（UnitSpawner.java:31-120 条目语法：type*count(key=val,...)）。 */
    private fun parseSpawnListLocal(raw: String): List<EngineSpawnEntry> {
        val out = mutableListOf<EngineSpawnEntry>()
        for (entry in raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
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
        val flameCfg = resolveEffectCfg(t.shootFlame)
        if (!t.shootFlame.isNullOrBlank() && rollSpawnChance(flameCfg)) {
            effects.add(
                SimEffect(
                    nextEffectId++, "flame", mx, my, angleDeg, 0,
                    flameCfg?.lifeTicks?.toInt()?.coerceAtLeast(1) ?: MAX_FLAME_TICKS,
                    t.shootFlame, flameCfg?.color, flameCfg?.scaleTo ?: 1f,
                    image = flameCfg?.image, frameIndex = flameCfg?.frameIndex ?: 0,
                    scaleFrom = flameCfg?.scaleFrom ?: 1f, scaleTo = flameCfg?.scaleTo ?: 1f,
                    alpha = flameCfg?.alpha ?: 1f, seed = nextEffectId,
                    drawLayer = flameCfg?.drawLayer ?: "ground", cfg = flameCfg
                )
            )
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
        val reversing = primaryMove.isRotating
        val moving = primaryMove.isMoving || reversing
        if (!moving) return
        val rate = g.movementEffectRate.coerceAtLeast(DEFAULT_DUST_RATE)
        dustCounter++
        if (dustCounter < rate.toInt()) return
        dustCounter = 0
        // 方向：车体朝向 +180°；倒车且 dustEffectReverse 开启时再翻 180°（CustomUnit.java:2008-2017）。
        val rear = if (reversing && g.dustEffectReverse) {
            normalizeAngle(primaryMove.headingDeg)
        } else {
            normalizeAngle(primaryMove.headingDeg + 180f)
        }
        val c = cos(Math.toRadians(rear.toDouble())).toFloat()
        val s = sin(Math.toRadians(rear.toDouble())).toFloat()
        val dx = primaryMove.x + c * spec.radius * 0.5f
        val dy = primaryMove.y + s * spec.radius * 0.5f
        // 倒车时优先使用 movementEffectReverse 引用（Parser:1618-1624）。
        val dustRef = if (reversing && !g.movementEffectReverse.isNullOrBlank()) g.movementEffectReverse else g.movementEffect
        val dustCfg = resolveEffectCfg(dustRef ?: "dust")
        if (!rollSpawnChance(dustCfg)) return
        effects.add(
            SimEffect(
                nextEffectId++, "dust", dx, dy, rear, 0,
                dustCfg?.lifeTicks?.toInt()?.coerceAtLeast(1) ?: MAX_DUST_TICKS,
                dustRef ?: "dust", dustCfg?.color, dustCfg?.scaleTo ?: 1f,
                image = dustCfg?.image, frameIndex = dustCfg?.frameIndex ?: 0,
                scaleFrom = dustCfg?.scaleFrom ?: 1f, scaleTo = dustCfg?.scaleTo ?: 1f,
                alpha = dustCfg?.alpha ?: 1f, seed = nextEffectId,
                drawLayer = dustCfg?.drawLayer ?: "ground", cfg = dustCfg
            )
        )
    }

    /** 投射物拖尾：按 trailEffectRate 周期在投射物位置生成效果（CPT:143-158；Projectile 拖尾链路）。 */
    private fun spawnTrailIfNeeded(p: WeaponProjectile) {
        val ref = p.params.trailEffect?.takeIf {
            it.isNotBlank() && !it.equals("true", true) && !it.equals("none", true)
        } ?: return
        val rate = p.params.trailEffectRate.coerceAtLeast(1f)
        val counter = (trailCounters[p.id] ?: 0f) + 1f
        if (counter < rate) {
            trailCounters[p.id] = counter
            return
        }
        trailCounters[p.id] = 0f
        val cfg = resolveEffectCfg(ref)
        if (!rollSpawnChance(cfg)) return
        effects.add(
            SimEffect(
                nextEffectId++, "trail", p.x, p.y, p.rotationDeg, 0,
                cfg?.lifeTicks?.toInt()?.coerceAtLeast(1) ?: MAX_DUST_TICKS,
                ref, cfg?.color, cfg?.scaleTo ?: 1f,
                image = cfg?.image, frameIndex = cfg?.frameIndex ?: 0,
                scaleFrom = cfg?.scaleFrom ?: 1f, scaleTo = cfg?.scaleTo ?: 1f,
                alpha = cfg?.alpha ?: 1f, seed = nextEffectId,
                drawLayer = cfg?.drawLayer ?: "ground", cfg = cfg
            )
        )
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

    /** 按源码优先级选出当前动画动作键（CustomUnit.java:1968-1971 / CustomUnitAnimationController）。 */
    private fun pickAnimationAction(alive: Boolean, moving: Boolean, attacking: Boolean): String {
        val g = spec.graphics
        val has = { key: String -> g.animations[key]?.hasFrameAnimation == true }
        return when {
            !alive -> "created"
            primaryForcedAction != null -> primaryForcedAction!!
            primaryBuilding && has("underConstruction") -> "underConstruction"
            primaryRepairing && has("repair") -> "repair"
            primaryReclaiming && has("reclaim") -> "reclaim"
            queueItems.isNotEmpty() && has("queuedUnits") -> "queuedUnits"
            attacking && has("attack") -> "attack"
            g.animations["created"]?.let { it.hasFrameAnimation && primaryCreatedAnimTicks < it.maxTime } == true -> "created"
            moving && g.hasMoveAnimation -> "moving"
            g.hasIdleAnimation -> "idle"
            else -> "created"
        }
    }

    private fun computeAnimationFrame(alive: Boolean, moving: Boolean, attacking: Boolean): Int {
        val g = spec.graphics
        val action = pickAnimationAction(alive, moving, attacking)
        val cfg = g.animations[action]
        if (cfg == null || !cfg.hasFrameAnimation) {
            primaryAction = action
            primaryActiveActions = emptyList()
            primaryBlendIn = 0f
            primaryBlendOut = 0f
            primaryAnimTime = 0f
            primaryAnimScale = 1f
            return g.defaultFrame.coerceIn(0, g.totalFrames - 1)
        }
        if (action != primaryAction) {
            primaryAction = action
            primaryAnimTime = 0f
            primaryPingPongDir = 1f
            primaryActiveActions = cfg.onActions
            primaryBlendIn = if (cfg.blendIn >= 0f) cfg.blendIn else 0f
            primaryBlendOut = if (cfg.blendOut >= 0f) cfg.blendOut else 0f
        }
        // playbackRate：表达式求值后作为帧推进倍率（AnimationConfig.java:130；失败回退 1）。
        val rate = evalPlaybackRate(cfg.playbackRate)
        primaryAnimTime += rate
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
        // scale 关键帧：scaleStart → scaleEnd 按生命周期线性插值（AnimationConfig.java:131-132）
        val k = if (total > 0f) (primaryAnimTime / total).coerceIn(0f, 1f) else 1f
        primaryAnimScale = cfg.scaleStart + (cfg.scaleEnd - cfg.scaleStart) * k
        val raw = cfg.start + (t / cfg.speed)
        val frameIdx = floor(raw.toDouble()).toInt()
        return frameIdx.coerceIn(minOf(cfg.start, cfg.end), maxOf(cfg.start, cfg.end)).coerceIn(0, g.totalFrames - 1)
    }

    /** 求值 playbackRate 表达式（LogicEvaluator 数值通道）；非法/未支持回退 1。 */
    private fun evalPlaybackRate(expr: String?): Float {
        if (expr.isNullOrBlank()) return 1f
        return when (val r = LogicEvaluator(primaryHost).evaluateNumber(expr, LogicContext(tick = tick.toInt()))) {
            is NumberResult.Ok -> r.value.toFloat().coerceIn(0.01f, 10f)
            is NumberResult.Unsupported -> 1f
        }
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
            // ---- 生成次级单位（UnitSpawner.java:31-120；队列事件 queueItemAdded/Finished） ----
            "spawnunit", "produceunits", "spawnunits" -> {
                enqueueSpawns(rawValue)
                return true
            }
            // ---- 变形转换（ConvertTo 动作；类型记录到 convertedType，spec 解析由 unitSpecResolver 接线） ----
            "convertto" -> {
                convertedType = rawValue.trim().trim('"', '\'').ifEmpty { null }
                log("单位变形转换 → ${convertedType ?: "（空类型）"}")
                return true
            }
            // ---- 切换动画（AnimationAction.java:18-35） ----
            "setanimation", "playanimation" -> {
                primaryAction = rawValue.trim().lowercase(Locale.ROOT)
                primaryForcedAction = primaryAction
                primaryAnimTime = 0f
                log("切换动画：$primaryAction")
                return true
            }
            // ---- 追加路径点（WaypointAction.java:21-38） ----
            "addwaypoint" -> {
                val xy = parsePair(rawValue) ?: return false
                if (currentPath.isEmpty()) {
                    setTarget(xy.first, xy.second)
                } else {
                    currentPath = currentPath + EnginePoint(xy.first, xy.second)
                    targetPoint = EnginePoint(xy.first, xy.second)
                    dispatchEvent(
                        primaryRunner,
                        LogicEvent(eventName = "newwaypointgivenbyplayer", unitId = "unit_0", unitName = spec.title,
                            args = mapOf("x" to xy.first.toString(), "y" to xy.second.toString())),
                        tick.toInt()
                    )
                }
                return true
            }
            // ---- 标签增删（TagAction.java:33-51） ----
            "temporarilyaddtags" -> {
                runtimeTags.addAll(rawValue.splitTagListLocal())
                return true
            }
            "temporarilyremovetags" -> {
                runtimeTags.removeAll(rawValue.splitTagListLocal().toSet())
                return true
            }
            "resettodefaulttags" -> {
                runtimeTags.clear()
                return true
            }
            // ---- 运输（TransportAction.java:40-66） ----
            "addunitsintotransport" -> {
                enqueueSpawns(rawValue)
                for (e in parseSpawnListLocal(rawValue)) {
                    transportSlots.add(e.unitType)
                    dispatchEvent(primaryRunner, LogicEvent(eventName = "enteredtransport", unitId = "unit_0", unitName = spec.title, tags = listOf(e.unitType)), tick.toInt())
                    dispatchEvent(primaryRunner, LogicEvent(eventName = "transportingnewunit", unitId = "unit_0", unitName = spec.title, tags = listOf(e.unitType)), tick.toInt())
                }
                return true
            }
            "deletenumunitsfromtransport" -> {
                val n = rawValue.trim().toIntOrNull() ?: 0
                repeat(n) {
                    val removed = if (transportSlots.isNotEmpty()) transportSlots.removeAt(transportSlots.size - 1) else null
                    if (removed != null) {
                        dispatchEvent(primaryRunner, LogicEvent(eventName = "lefttransport", unitId = "unit_0", unitName = spec.title, tags = listOf(removed)), tick.toInt())
                        dispatchEvent(primaryRunner, LogicEvent(eventName = "transportunloadedorremovedunit", unitId = "unit_0", unitName = spec.title, tags = listOf(removed)), tick.toInt())
                    }
                }
                return true
            }
            "startunloadingtransport", "forceunloadtransportnow" -> {
                val carried = transportSlots.toList()
                transportSlots.clear()
                for (c in carried) {
                    dispatchEvent(primaryRunner, LogicEvent(eventName = "lefttransport", unitId = "unit_0", unitName = spec.title, tags = listOf(c)), tick.toInt())
                    dispatchEvent(primaryRunner, LogicEvent(eventName = "transportunloadedorremovedunit", unitId = "unit_0", unitName = spec.title, tags = listOf(c)), tick.toInt())
                }
                return true
            }
            // ---- 挂件（AttachmentAction.java:23-40；移除时投递 attachmentRemoved） ----
            "attachunit" -> {
                val label = rawValue.trim().trim('"', '\'')
                attachments.add(SimAttachment(label, "att_${attachments.size + 1}", alive = true))
                return true
            }
            "detachunit" -> {
                val label = rawValue.trim().trim('"', '\'')
                val removed = attachments.firstOrNull { it.type == label && it.alive }
                if (removed != null) {
                    removed.alive = false
                    dispatchEvent(primaryRunner, LogicEvent(eventName = "attachmentremoved", unitId = "unit_0", unitName = spec.title, tags = listOf(label)), tick.toInt())
                }
                return true
            }
            // ---- 生产队列取消（UnitStatsAction.java:151-155,220-225） ----
            "removeallqueueditemswithoutrefund", "refundallqueueditems" -> {
                for (q in queueItems) {
                    dispatchEvent(primaryRunner, LogicEvent(eventName = "queueitemcancelled", unitId = "unit_0", unitName = spec.title, tags = listOf(q.typeName)), tick.toInt())
                }
                queueItems.clear()
                return true
            }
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
        // 3) 整张图都不可通行（例如纯水域地图 + 陆地单位）：不伪造可通行出生点，记录明确日志并保持名义位置。
        val sp = spawn ?: EnginePoint(m.tileWidth * 1.5f, m.tileHeight * 1.5f)
        if (spawn == null) {
            log("警告：当前地形「$mapLabel」下 movementType=${spec.movement.movementType} 无可通行出生点，保持名义位置（不伪造路径/落点）")
        }
        primaryMove.reset(sp.x, sp.y, 0f)

        // 敌方靶标：在主单位同类型可通行格上、朝右距离 min(maxAttackRange*0.6, 110) 附近
        val prefer = if (spec.maxAttackRange > 20f) (spec.maxAttackRange * 0.6f).coerceAtMost(110f) else 60f
        val enemy = findPassableNear(m, sp.x + prefer, sp.y, maxDist = prefer + 80f)
            ?: findPassableNear(m, sp.x, sp.y + prefer, maxDist = prefer + 80f)
        if (enemy != null) {
            dummyX = enemy.x
            dummyY = enemy.y
        } else {
            log("警告：当前地形「$mapLabel」下 movementType=${spec.movement.movementType} 找不到邻近可通行靶标点，靶标保持名义位置")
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
            tags = spec.tags + runtimeTags,
            imageRefs = buildImageRefs(),
            drawLayer = spec.graphics.drawLayer ?: "ground",
            drawOrder = 2,
            isDead = !primaryAlive,
            runtimeTags = runtimeTags.toList(),
            attachments = attachments.map { a ->
                val c = cos(Math.toRadians(primaryMove.headingDeg.toDouble())).toFloat()
                val s = sin(Math.toRadians(primaryMove.headingDeg.toDouble())).toFloat()
                val wx = if (a.rotateWithParent) primaryMove.x + c * a.offsetX - s * a.offsetY else primaryMove.x + a.offsetX
                val wy = if (a.rotateWithParent) primaryMove.y + s * a.offsetX + c * a.offsetY else primaryMove.y + a.offsetY
                SimAttachmentRender(
                    a.type, a.refId, a.type, a.alive,
                    worldX = wx, worldY = wy, offsetX = a.offsetX, offsetY = a.offsetY,
                    anchorName = a.anchorName, idleDir = a.idleDir,
                    rotateWithParent = a.rotateWithParent, imageRef = a.imageRef
                )
            },
            teamColoringMode = spec.graphics.teamColoringMode,
            teamColorsOnTurret = spec.graphics.teamColorsOnTurret,
            teamColorsUseHue = spec.graphics.teamColorsUseHue,
            animScale = primaryAnimScale,
            blendInWeight = primaryBlendIn,
            blendOutWeight = primaryBlendOut,
            activeActions = primaryActiveActions,
            runtimeState = primaryAction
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
            // 影子帧规则（Projectile.java:1813-1816）：独立影子贴图用帧 0；否则影子复用主图 frameIndex。
            val shadowFrame = when {
                p.params.shadowImage != null -> 0
                else -> frameIndex
            }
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
                shadowFrame = shadowFrame,
                color = p.params.color,
                teamColorRatio = p.params.teamColorRatio,
                tags = p.params.tags.splitTagListLocal(),
                instant = p.params.instant,
                drawOffsetX = p.params.offsetX,
                drawOffsetY = p.params.offsetY,
                beamImage = p.params.beamImage,
                beamImageStart = p.params.beamImageStart,
                beamImageEnd = p.params.beamImageEnd,
                beamImageOffsetRate = p.params.beamImageOffsetRate,
                beamImageStartRotated = p.params.beamImageStartRotated,
                beamImageEndRotated = p.params.beamImageEndRotated,
                trailEffect = p.params.trailEffect,
                trailEffectRate = p.params.trailEffectRate,
                lightColor = p.params.lightColor,
                lightSize = p.params.lightSize,
                glowScale = p.params.glowScale,
                frameWidth = p.params.frameWidth,
                frameHeight = p.params.frameHeight,
                frameColumns = p.params.frameColumns,
                textureType = p.params.textureType
            )
        }
        val flameRender = effects.filter { it.kind == "flame" }.map {
            SimFlameRender(it.id, it.x, it.y, it.rotationDeg, it.ageTicks, it.totalTicks, it.ref)
        }
        val effectRender = effects.map { effectRenderOf(it) }
        val lightRender = effects.filter { it.kind == "light" }.map { effectRenderOf(it) }
        val dustRender = effects.filter { it.kind == "dust" }.map { effectRenderOf(it) }
        val spawnedRender = spawnedUnits.map { u ->
            SimUnitRender(
                id = u.id, team = u.team, isPrimary = false,
                x = u.x, y = u.y, headingDeg = u.headingDeg, throttle = 0f,
                hp = u.hp, maxHp = u.maxHp, shield = 0f, alive = u.alive,
                displayFrame = spec.graphics.defaultFrame, isMoving = false, isAttacking = false,
                turrets = emptyList(), radius = spec.radius, displayRadius = spec.displayRadius,
                mass = movementParams.mass, movementType = spec.movement.movementType,
                tags = u.tags, runtimeTags = emptyList(), unresolved = u.unresolved
            )
        }
        val wreckRender = wrecks.map {
            // 残骸按生命周期规则常驻（不按年龄渐隐/到期）；alpha 恒 1，remainingTicks=-1 表示持久。
            SimWreckRender(
                it.id, it.team, it.x, it.y, it.headingDeg, it.ageTicks,
                0,
                imageRef = spec.graphics.imageWreak,
                drawLayer = "wreaks",
                drawOrder = 0,
                lifeTicks = -1,
                remainingTicks = -1,
                alpha = 1f,
                shadowImage = spec.graphics.imageShadow,
                shadowFrame = 0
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
            primaryTeam = primaryTeam,
            spawnedUnits = spawnedRender,
            queueItems = queueItems.map { SimQueueRender(it.typeName, it.remainingTicks, it.totalTicks) },
            transport = transportSlots.toList(),
            convertedType = convertedType,
            announcements = announcements.toList(),
            cameraX = cameraX,
            cameraY = cameraY,
            cameraZoom = cameraZoom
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
            shadowOffsetY = g.shadowOffsetY,
            shadowHasFrames = g.shadowHasFrames,
            shadowIsAutoAnimated = g.shadowIsAutoAnimated,
            totalFrames = g.totalFrames,
            frameWidth = g.frameWidth,
            frameHeight = g.frameHeight,
            frameColumns = g.frameColumns
        )
    }

    private fun effectRenderOf(e: SimEffect): SimEffectRender {
        val t = if (e.totalTicks > 0) (e.ageTicks.toFloat() / e.totalTicks).coerceIn(0f, 1f) else 1f
        val scale = e.scaleFrom + (e.scaleTo - e.scaleFrom) * t
        val c = e.cfg
        return SimEffectRender(
            e.id, e.kind, e.x, e.y, e.rotationDeg, e.ageTicks, e.totalTicks, e.ref, e.color, e.size,
            image = e.image, frameIndex = e.frameIndex,
            frameIndexRandom = c?.frameIndexRandom ?: 0,
            totalFrames = c?.totalFrames ?: 1,
            frameWidth = c?.frameWidth ?: -1, frameHeight = c?.frameHeight ?: -1, frameColumns = c?.frameColumns ?: 0,
            scale = scale, scaleFrom = e.scaleFrom, scaleTo = e.scaleTo, alpha = e.alpha,
            randomSeed = e.seed, drawLayer = e.drawLayer,
            xOffsetRelative = c?.xOffsetRelative ?: 0f, yOffsetRelative = c?.yOffsetRelative ?: 0f,
            hOffset = c?.hOffset ?: 0f, xOffsetAbsolute = c?.xOffsetAbsolute ?: 0f, yOffsetAbsolute = c?.yOffsetAbsolute ?: 0f,
            animateFrameStart = c?.animateFrameStart ?: 0, animateFrameEnd = c?.animateFrameEnd ?: 0,
            animateFrameSpeed = c?.animateFrameSpeed ?: 0.5f, animateFramePingPong = c?.animateFramePingPong ?: false,
            animateFrameLooping = c?.animateFrameLooping ?: false, fadeInTime = c?.fadeInTime ?: 0f,
            fadeOut = c?.fadeOut ?: true, attachedToUnit = c?.attachedToUnit ?: true,
            shadow = c?.shadow ?: false, spawnChance = c?.spawnChance ?: 1f
        )
    }

    private fun buildTurretsRender(ux: Float, uy: Float, headingDeg: Float, state: WeaponUnitState): List<SimTurretRender> {
        val out = ArrayList<SimTurretRender>(turretStates.size)
        for (i in turretStates.indices) {
            val t = weaponParams.turrets[i]
            val st = turretStates[i]
            val cfg = spec.turrets.getOrNull(i)
            val parentIdx = turretParentIndex[i]
            val (bx, by) = if (parentIdx >= 0) {
                val pt = weaponParams.turrets[parentIdx]
                val pst = turretStates[parentIdx]
                val (pbx, pby) = turretWorldPos(ux, uy, headingDeg, pt.x, pt.y)
                val pa = pst.angleDeg
                val pc = cos(Math.toRadians(pa.toDouble())).toFloat()
                val ps = sin(Math.toRadians(pa.toDouble())).toFloat()
                (pbx + pc * t.y - ps * t.x) to (pby + ps * t.y + pc * t.x)
            } else {
                turretWorldPos(ux, uy, headingDeg, t.x, t.y)
            }
            val linkedAngle = if (parentIdx >= 0) turretStates[parentIdx].angleDeg else st.angleDeg
            val barrel = if (t.barrelY != 0f) t.barrelY else weaponParams.turretSize
            val c = cos(Math.toRadians(linkedAngle.toDouble())).toFloat()
            val s = sin(Math.toRadians(linkedAngle.toDouble())).toFloat()
            val recoilValue = recoilValue(i)
            val recoilX = c * recoilValue
            val recoilY = s * recoilValue
            val ex = bx + c * (barrel + recoilValue) - s * t.barrelX
            val ey = by + s * (barrel + recoilValue) + c * t.barrelX
            out.add(
                SimTurretRender(
                    index = i, angleDeg = linkedAngle, worldX = bx, worldY = by,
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
                    linkedTurretRef = cfg?.linkDelayWithTurret ?: cfg?.linkedTurretRef,
                    invisible = cfg?.invisible ?: false,
                    warmupTicks = cfg?.warmupTicks ?: 0f,
                    chargeEffectImage = cfg?.chargeEffectImage,
                    idleSpin = cfg?.idleSpin ?: 0f,
                    idleDir = t.idleDir,
                    limitingAngle = t.limitingAngle,
                    canAttackMaxAngle = t.canAttackMaxAngle,
                    limitingRange = t.limitingRange,
                    limitingMinRange = t.limitingMinRange,
                    idleSpinAngle = turretIdleSpin[i],
                    warmupProgress = st.warmupProgress,
                    parentTurretIndex = turretParentIndex[i],
                    linkedTurretIndex = turretLinkedIndex[i],
                    teamColorsOnTurret = spec.graphics.teamColorsOnTurret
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
                    linkedTurretRef = t.linkDelayWithTurret ?: t.linkedTurretRef,
                    invisible = t.invisible,
                    warmupTicks = t.warmupTicks,
                    chargeEffectImage = t.chargeEffectImage,
                    idleSpin = t.idleSpin,
                    idleDir = t.idleDir,
                    limitingAngle = t.limitingAngle,
                    canAttackMaxAngle = t.canAttackMaxAngle,
                    limitingRange = t.limitingRange,
                    limitingMinRange = t.limitingMinRange,
                    parentTurretIndex = turretParentIndex.getOrElse(i) { -1 },
                    linkedTurretIndex = turretLinkedIndex.getOrElse(i) { -1 }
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

    /** 解析 attachedTo 引用为父炮塔索引（TurretConfig.java:369-419）；-1 = 无父炮塔。 */
    /**
     * 炮塔引用 → 下标解析（TurretConfig.java:369-419）：
     * 优先 EngineSpec 已解析的节名（attachedToSection / linkedTurretSection）；
     * 回退原始引用：先数字（可带 `turret_` 前缀）匹配 index，再按名称忽略大小写匹配 sectionName；-1 = 未找到。
     */
    private fun resolveTurretRef(sectionRef: String?, raw: String?): Int {
        if (!sectionRef.isNullOrBlank()) {
            val bySection = spec.turrets.indexOfFirst { it.sectionName.equals(sectionRef, ignoreCase = true) }
            if (bySection >= 0) return bySection
        }
        if (raw.isNullOrBlank()) return -1
        val n = raw.removePrefix("turret_").trim().toIntOrNull()
        if (n != null) {
            val byIndex = spec.turrets.indexOfFirst { it.index == n }
            if (byIndex >= 0) return byIndex
        }
        return spec.turrets.indexOfFirst { it.sectionName.equals(raw.trim(), ignoreCase = true) }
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
