package com.rwmodstudio.feature.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.atan2
import kotlin.math.sqrt
import java.util.PriorityQueue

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
 * 已对齐（见对应函数注释与行号）：
 * - 软碰撞：分组/互指目标门控、onCollision 跳过/回调、nearbyUnits 10 槽最近选取、除数减速、1.7/5.0 质量倍率、
 *   运输/挂载/静止倍率、非可移动按无限质量、质量拆分；卡住恢复计时 blockedRecoveryTime/misses；
 *   查询半径动态 radius+7（移动）/radius+5（静止）（OrderableUnit.java:495/502）；同组 waypointSyncGroupId 联动推进。
 * - 路径重试 pathRetryTimer 阈值决策（3019-3038）通过 PathRetryHook 接出；bomber 俯冲/撤退航线（navigateToPosition 2594-2611）。
 * - 流场路径（DynamicUnitPath/FlowField，PathSolver.buildFlowFieldPath 691-1022）：目标点距离/方向场、Dijkstra 代价、
 *   缓存与多单位共享、方向场跟随取路径点；与现有 A* 的切换由 flowFieldActiveProvider 门控（OrderableUnit 3025/3031）。
 * 未复刻（详见回报清单，附源码证据）：编队槽位、运输事件回调（在 EngineTransport）、流场线程化异步求解/孤立组 fake-end 回退。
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
    /** 攻击移动行为（UnitBehaviorType：normal/strafing/moveaway/bomber），CustomUnitConfigParser:2016-2026。 */
    val attackMovementType: String = "normal",
    /** 攻击移动速度倍率（attackMovementSpeed，CustomUnitConfigParser:2030，默认 1.0）。 */
    val attackMovementSpeed: Float = 1f,
    /** 环绕/保持距离的散布幅度（attackMovementSpread，CustomUnitConfigParser:2031，默认 1.0）。 */
    val attackMovementSpread: Float = 1f,
    /** 软碰撞分组（BaseUnit.updateCollisionGroup 959-973：1 陆地 / 2 水下 / 3 空中 / -1 运输或死亡）。 */
    val collisionGroup: Int = 1,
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

    /**
     * 忽略建筑占地后的阻挡判定（对应 `PathEngine.isTileBlockedIgnoringBuildings`，PathEngine.java:100-102）。
     * 返回 true 表示该格在忽略建筑 footprint 后可通行。
     * 仅用于 `applyPositionChange` 1020-1029 的 z3 分支：出生格被建筑占地覆盖、而目标格在忽略建筑后可通行时，
     * 不沿墙边钳制（z3=true）。默认 false：接入方未提供建筑忽略判定时按原行为处理。
     */
    fun isBlockedIgnoringBuildings(x: Float, y: Float, movementType: String): Boolean = false

    /**
     * 显式忽略建筑的阻挡查询（additive overload，PathEngine.java:100-102）。
     * @param ignoreBuildings true 时忽略已注册建筑 footprint，仅按地形判定；false 走旧单参逻辑。
     */
    fun isBlockedIgnoringBuildings(
        x: Float, y: Float, movementType: String, ignoreBuildings: Boolean,
    ): Boolean = isBlockedIgnoringBuildings(x, y, movementType)

    /**
     * 格坐标是否被已注册建筑 footprint 占据（对齐 PathCostMap.buildBuildingCost 435-439 写入 e 数组）。
     * 默认 false：旧接入方未提供多格占地数据时按单格/无建筑占地处理。AIR/NONE 由调用方过滤。
     */
    fun buildingFootprintBlockedAt(col: Int, row: Int, movementType: String): Boolean = false

    /**
     * 该格寻路软代价增量（对齐 PathCostMap.f 单位邻近代价，PathCostMap.java:447-496；getTileCost 136 行 f*10 计入）。
     * 硬阻挡走 isPassableAt/blockLevelAt；这里只返回可通行格上的软代价（0..127）。默认 0。
     */
    fun softCostAt(x: Float, y: Float, movementType: String): Float = 0f

    /** 地形格子宽度（像素），默认 20（原版 tileWorldSizeX）。 */
    fun tileWidth(): Float = 20f

    /** 地形格子高度（像素），默认 20。 */
    fun tileHeight(): Float = 20f
}

/**
 * 软碰撞 onCollision 回调（对齐 OrderableUnit.resolveSoftCollisionWithUnit 1144：
 * `!baseUnit.onCollision(this, f) && !onCollision(baseUnit, f)`）。
 * 返回 true 表示该单位被遮挡/不参与推开（如 Tree/装饰），与 SoftCollisionUnit.onCollision 布尔叠加。
 */
interface SoftCollisionCallback {
    /** 两单位候选配对；返回 true 跳过推开。 */
    fun onCollision(a: SoftCollisionUnit, b: SoftCollisionUnit): Boolean
}

/**
 * 路径重试钩子（对齐 OrderableUnit.applyMovementToward 3019-3038 的 pathRetryTimer 阈值决策）。
 * Simulator 接入：advanceWaypoint = 推进到下一路径点；clearPath = 清当前路径触发重寻路。
 */
interface PathRetryHook {
    /** 路径重试达到阈值：前进到下一路径点（advancePathPosition，3022/3035）。 */
    fun onAdvanceWaypoint()

    /** 路径重试/卡住达到阈值：清除当前路径，触发重寻路（clearPathData，3026/3029）。 */
    fun onClearPath()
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
    /** 卡住恢复计时（OrderableUnit.blockedRecoveryTime；1031-1039 累计/清零）。 */
    var blockedRecoveryTime: Float = 0f,
    /** 连续未被阻挡的 tick 计数（blockedRecoveryMisses；连续 3 次后清零 blockedRecoveryTime，1034-1038）。 */
    var blockedRecoveryMisses: Int = 0,
    /** 路径重试计时（pathRetryTimer；>200 影响软碰撞质量倍率，1185-1187）。 */
    var pathRetryTimer: Float = 0f,
    /** bomber 导航角（navigateToPosition 2595-2596；< -900 表示未记录）。 */
    var navigationAngle: Float = -999f,
    /** bomber 副武器/炸弹装填中（isSecondaryRecharging，OrderableUnit:188/2032/2599）。 */
    var isSecondaryRecharging: Boolean = false,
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
        blockedRecoveryTime = 0f
        blockedRecoveryMisses = 0
        pathRetryTimer = 0f
        navigationAngle = -999f
        isSecondaryRecharging = false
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

// ------------------------------------------------------------------
// 流场路径（对齐 RWX DynamicUnitPath / FlowField / FlowFieldPathPositionProvider）
// 参考源码：
// - DynamicUnitPath.java:26-81（positionProvider/flowField/getDirectionAt）
// - FlowField.java:22-57（direction/flag 数组）
// - FlowFieldPathPositionProvider.java:89-106（getCellPositionAt：方向场跟随取路径点）
// - PathSolver.java:691-1022（buildFlowFieldPath：目标点向外 Dijkstra 距离/方向场）
// ------------------------------------------------------------------

/**
 * 流场方向编码（对齐 `DynamicUnitPath.directionToDelta`，DynamicUnitPath.java:84-118）。
 * 0 = 无方向（目标格/阻挡/不可达）；1..8 对应 8 邻域方向，存储的方向向量为「前驱格 → 当前格」，
 * 跟随取点时取反得到前驱格（Provider 101-104 行 `i3 = i - c.worldX`）。
 */
private val FLOW_DX = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1)
private val FLOW_DY = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)

/** 流场路径缓存键（对齐 DynamicUnitPath.isSamePath 54-66：终点格 + movementType 一致即同一路径）。 */
data class FlowFieldTarget(
    val col: Int,
    val row: Int,
    val movementType: String,
)

/**
 * 单张目标点流场（距离场 + 方向场）。
 *
 * @param widthTiles 地图格宽（列数）
 * @param heightTiles 地图格高（行数）
 * @param endCol 流场目标格列
 * @param endRow 流场目标格行
 * @param movementType 该流场对应的运动类型（LAND/WATER/HOVER/AIR…）
 * @param directions 方向场（索引 col*heightTiles+row；0=无方向，1..8=方向编码）
 * @param distances 距离场（目标格 0；不可达 Int.MAX_VALUE；代价口径见 FlowFieldPathBuilder）
 */
data class FlowFieldPath(
    val widthTiles: Int,
    val heightTiles: Int,
    val endCol: Int,
    val endRow: Int,
    val movementType: String,
    val directions: ByteArray,
    val distances: IntArray,
) {
    /** 方向编码是否合法（FlowField.hasNoDirection 40-42：<=0 视为无方向）。 */
    fun hasDirectionAt(col: Int, row: Int): Boolean = directionAt(col, row) > 0

    /** 取某格方向编码（0=无方向；越界返回 0）。 */
    fun directionAt(col: Int, row: Int): Int {
        if (col < 0 || col >= widthTiles || row < 0 || row >= heightTiles) return 0
        return directions[col * heightTiles + row].toInt() and 0xFF
    }

    /** 距离场查询（越界/不可达返回 Int.MAX_VALUE）。 */
    fun distanceAt(col: Int, row: Int): Int {
        if (col < 0 || col >= widthTiles || row < 0 || row >= heightTiles) return Int.MAX_VALUE
        val d = distances[col * heightTiles + row]
        return if (d < 0) Int.MAX_VALUE else d
    }

    /**
     * 沿方向场取下一路径点（对齐 FlowFieldPathPositionProvider.getCellPositionAt 89-106）。
     * 当前格无方向/越界/方向格不可达时返回 null。返回值为前驱格中心像素坐标。
     */
    fun nextWaypoint(x: Float, y: Float, tileWidth: Float, tileHeight: Float): EnginePoint? {
        val col = (x / tileWidth).toInt()
        val row = (y / tileHeight).toInt()
        val dir = directionAt(col, row)
        if (dir <= 0) return null
        val dx = FLOW_DX[dir - 1]
        val dy = FLOW_DY[dir - 1]
        val prevCol = col - dx
        val prevRow = row - dy
        if (prevCol < 0 || prevCol >= widthTiles || prevRow < 0 || prevRow >= heightTiles) return null
        if (distances[prevCol * heightTiles + prevRow] < 0) return null
        return EnginePoint(
            prevCol * tileWidth + tileWidth * 0.5f,
            prevRow * tileHeight + tileHeight * 0.5f,
        )
    }

    /** 是否与另一流场指向同一目标（DynamicUnitPath.isSamePath 54-66）。 */
    fun isSamePath(other: FlowFieldPath): Boolean =
        endCol == other.endCol && endRow == other.endRow &&
            movementType.equals(other.movementType, ignoreCase = true)

    override fun equals(other: Any?): Boolean = this === other ||
        (other is FlowFieldPath && endCol == other.endCol && endRow == other.endRow &&
            movementType.equals(other.movementType, ignoreCase = true))

    override fun hashCode(): Int =
        31 * (31 * endCol + endRow) + movementType.lowercase().hashCode()
}

/**
 * 流场构建器（对齐 PathSolver.buildFlowFieldPath 691-1022）。
 *
 * 代价口径（PathSolver 977-989）：
 * - 正交邻域 10、对角邻域 14 + 1；
 * - 方向转折代价 directionChangeCost（PathSolver.java:228-243）：相邻 4、转向 21、反向 25；
 * - 邻近代价 softCostAt 累加（对齐 f 数组 4-第 j 项 *7，985 行；此处简化为软代价原值累加）。
 * 阻挡格跳过；对角移动要求两个正交格均可通行（971-976 行）。
 */
object FlowFieldPathBuilder {

    /** 8 邻域偏移（与 FLOW_DX/DY 同序）。 */
    private val NEIGHBORS = IntArray(16).let { arr ->
        for (i in 0..7) {
            arr[i * 2] = FLOW_DX[i]
            arr[i * 2 + 1] = FLOW_DY[i]
        }
        arr
    }

    /** 方向转折代价（PathSolver.directionChangeCost 228-243；不含反向放宽）。 */
    private fun turnCost(a: Int, b: Int): Int {
        if (a == b) return 0
        var d = abs(a - b)
        if (d > 4) d = 8 - d
        return when (d) {
            1 -> 4
            2 -> 21
            else -> 25
        }
    }

    /**
     * 从目标格向外构建流场。目标格不可通行时仍以其为种子（调用方负责 fake-end 回退，对齐 716-866）。
     * @param radius 通行判定半径（中心格判定用 0；寻路目标外延由调用方在 isPassableAt 内处理）
     * @return 流场；地图宽高非法或目标格越界返回 null。
     */
    fun build(
        world: MovementWorld,
        endCol: Int,
        endRow: Int,
        movementType: String,
        widthTiles: Int,
        heightTiles: Int,
        radius: Float = 0f,
        tileWidth: Float = world.tileWidth(),
        tileHeight: Float = world.tileHeight(),
    ): FlowFieldPath? {
        if (widthTiles <= 0 || heightTiles <= 0) return null
        if (endCol < 0 || endCol >= widthTiles || endRow < 0 || endRow >= heightTiles) return null

        val n = widthTiles * heightTiles
        val dist = IntArray(n) { Int.MAX_VALUE }
        val dir = ByteArray(n)
        val visited = BooleanArray(n)

        fun centerX(col: Int) = col * tileWidth + tileWidth * 0.5f
        fun centerY(row: Int) = row * tileHeight + tileHeight * 0.5f
        fun passable(col: Int, row: Int) =
            world.isPassableAt(centerX(col), centerY(row), movementType, radius)

        val startIdx = endCol * heightTiles + endRow
        dist[startIdx] = 0
        // 开放表：(distance, index)，按距离升序（PathSolver FastNodeQueue 503-506 行优先队列语义）。
        val open = PriorityQueue(compareBy<Int> { dist[it] })
        open.add(startIdx)

        while (open.isNotEmpty()) {
            val cur = open.poll()
            if (visited[cur]) continue
            visited[cur] = true
            val cCol = cur / heightTiles
            val cRow = cur % heightTiles
            val curDir = dir[cur].toInt() and 0xFF

            for (k in 0..7) {
                val dc = NEIGHBORS[k * 2]
                val dr = NEIGHBORS[k * 2 + 1]
                val nCol = cCol + dc
                val nRow = cRow + dr
                if (nCol < 0 || nCol >= widthTiles || nRow < 0 || nRow >= heightTiles) continue
                if (!passable(nCol, nRow)) continue
                // 对角移动：两个正交格必须可通行（PathSolver 971-976）。
                if (dc != 0 && dr != 0) {
                    if (!passable(cCol, nRow) || !passable(nCol, cRow)) continue
                }
                val nIdx = nCol * heightTiles + nRow
                if (visited[nIdx]) continue

                var stepCost = if (dc == 0 || dr == 0) 10 else 14
                if (curDir != 0) stepCost += turnCost(curDir - 1, k)
                stepCost += world.softCostAt(centerX(nCol), centerY(nRow), movementType).toInt().coerceAtLeast(0)
                val newCost = dist[cur] + stepCost
                if (newCost < dist[nIdx]) {
                    dist[nIdx] = newCost
                    // 存储方向：前驱(cur) → 当前(nIdx) 的偏移 k+1（Provider 跟随取反得到前驱格）。
                    dir[nIdx] = (k + 1).toByte()
                    open.add(nIdx)
                }
            }
        }

        return FlowFieldPath(
            widthTiles = widthTiles,
            heightTiles = heightTiles,
            endCol = endCol,
            endRow = endRow,
            movementType = movementType,
            directions = dir,
            distances = dist,
        )
    }
}

/**
 * 流场缓存（多单位共享同一张目标点流场，对齐 PathEngine.e 静态缓存 DynamicUnitPath，PathEngine.java:29/194/1013）。
 * 同一（终点格 + movementType）的流场复用；目标点/地形变化后由调用方 invalidate 重建。
 */
class FlowFieldCache(private val world: MovementWorld) {
    private val entries = HashMap<FlowFieldTarget, FlowFieldPath>()

    /** 取已有流场；缺失或目标/类型不匹配时重建（对齐 PathEngine.requestPath 379-428 的同路径复用判断）。 */
    fun getOrBuild(
        target: FlowFieldTarget,
        widthTiles: Int,
        heightTiles: Int,
        radius: Float = 0f,
        tileWidth: Float = world.tileWidth(),
        tileHeight: Float = world.tileHeight(),
    ): FlowFieldPath? {
        val existing = entries[target]
        if (existing != null && existing.isSamePath(FlowFieldPath(
                widthTiles, heightTiles, target.col, target.row, target.movementType,
                ByteArray(0), IntArray(0),
            ))
        ) return existing

        val built = FlowFieldPathBuilder.build(
            world, target.col, target.row, target.movementType,
            widthTiles, heightTiles, radius, tileWidth, tileHeight,
        )
        if (built != null) entries[target] = built
        return built
    }

    /** 使指定目标的流场失效（地形/阻挡变化后重建）。 */
    fun invalidate(target: FlowFieldTarget) {
        entries.remove(target)
    }

    /** 清空全部缓存（地图重建/卸载时调用，对齐 PathEngine.setupMapCosts 194 行 e=null）。 */
    fun clear() {
        entries.clear()
    }
}

/**
 * 软碰撞参与单位（对齐 OrderableUnit.updateAllUnitCollisions 476-535 与 resolveSoftCollisionWithUnit 1080-1241）。
 *
 * @param state 单位位置/油门状态
 * @param params 运动参数（radius/mass/softCollisionOnAll/collisionGroup 等）
 * @param collisionGroup 软碰撞分组；仅同组单位互相推开（OrderableUnit.java:1085）
 * @param sameTeam 是否同队；同队才应用静止/运输/卡住质量倍率（1180-1207）
 * @param isTargetPair 互为攻击目标时不互相推开（OrderableUnit.java:1085 targetUnit 互指）
 * @param pathRetryTimer 路径重试计时（>200 时同队质量倍率从 1.7 升到 5.0，1185-1187）
 * @param moveThrottle 覆盖油门读数；null 取 state.throttle（静止判定 1201-1205）
 * @param isTransported 是否被搭载（transportContainer != null；1188-1200 运输挂载重质量）
 * @param isAttached 是否运输挂载（isTransportAttached；1197-1200）
 * @param isMovable 是否可移动（MovableUnit 实例；否则按无限质量处理，1209-1211）
 * @param onCollision onCollision 回调返回 true 时跳过推开（1144；Tree.java:300 遮挡不推）
 * @param isMovingUnit 是否当前处于移动状态（查询半径门控：移动单位 radius+7，静止单位 radius+5，OrderableUnit.java:495/502）
 * @param waypointSyncGroupId 编队/编队同步组 id（OrderableUnit.java:1230-1239；非 0 且同组配对时触发联动推进路径点）
 */
data class SoftCollisionUnit(
    val state: MovementState,
    val params: MovementParams,
    val collisionGroup: Int = params.collisionGroup,
    val sameTeam: Boolean = true,
    val isTargetPair: Boolean = false,
    val pathRetryTimer: Float = 0f,
    val moveThrottle: Float? = null,
    val isTransported: Boolean = false,
    val isAttached: Boolean = false,
    val isMovable: Boolean = true,
    val onCollision: Boolean = false,
    val isMovingUnit: Boolean = true,
    val waypointSyncGroupId: Int = 0,
)

/**
 * 同组软碰撞联动推进路径点回调（对齐 OrderableUnit.resolveSoftCollisionWithUnit 1230-1239：
 * 同 waypointSyncGroupId 且一方路径已空、另一方有 move/attackMove 路径点时，互相推进路径点）。
 * 本模型不持有路径点状态，仅把配对事件交给模拟核心决策。
 */
interface WaypointSyncHook {
    /** 配对双方同属一个同步组；unit 为需要尝试推进路径点的一方。 */
    fun onAdvanceWaypoint(unit: SoftCollisionUnit)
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

    /** 路径重试决策钩子（可选；null 时阈值决策只更新计时，不触发路径动作）。 */
    var pathRetryHook: PathRetryHook? = null

    /** 当前能量/最大能量比值（0..1）；bomber 撤退判定用（navigateToPosition 2602）。缺省按 1.0（满能量）。 */
    var energyRatioProvider: (() -> Float)? = null

    /** 副武器/炸弹是否装填中（isSecondaryBarRecharging，CustomUnit.isSecondaryBarRecharging）；bomber 近距进入装填后撤（2598）。 */
    var secondaryBarRechargingProvider: (() -> Boolean)? = null

    private fun energyRatio(): Float = energyRatioProvider?.invoke() ?: 1f
    private fun secondaryRecharging(): Boolean = secondaryBarRechargingProvider?.invoke() ?: false

    /** 是否存在第二条及以上路径点（activePathCount>=2，PathSolver/OrderableUnit 3020/3025/3031）。缺省 true。 */
    var hasSecondaryWaypointProvider: (() -> Boolean)? = null
    private fun hasSecondaryWaypoint(): Boolean = hasSecondaryWaypointProvider?.invoke() ?: true

    /**
     * 是否存在流场路径提供者（pathPositionProvider != null，OrderableUnit 3025/3031）。
     * 流场激活时，「清路径重寻 / 推进到下一路径点」两类决策被源码跳过（3025/3031 的 `pathPositionProvider == null` 条件）。
     * 缺省 null = 无流场（等价 provider == null）。
     */
    var flowFieldActiveProvider: (() -> Boolean)? = null

    /**
     * 当前激活的流场路径（对齐 DynamicUnitPath.positionProvider 绑定的 flowField，DynamicUnitPath.java:19-28）。
     * 由模拟核心在重建寻路后注入；null 表示走 A* 路径点。flowFieldActiveProvider 未覆盖时，本字段非空即视为流场激活。
     */
    var flowFieldPath: FlowFieldPath? = null

    /** 当前流场指向的目标点（无流场返回 null）。 */
    fun currentFlowFieldTarget(): FlowFieldTarget? = flowFieldPath?.let {
        FlowFieldTarget(it.endCol, it.endRow, it.movementType)
    }

    /** 流场是否激活（门控：provider 显式判定优先；否则以 flowFieldPath 是否非空为准）。 */
    fun isFlowFieldActive(): Boolean = flowFieldActiveProvider?.invoke() ?: (flowFieldPath != null)

    /**
     * 沿当前流场方向场取下一路径点（对齐 FlowFieldPathPositionProvider.getCurrentPathPosition 22-36：
     * 逐级跟随方向场，最多跟随 3 格取目标路径点；此处单次跟随，多格跟随由模拟核心逐 tick 推进）。
     * 无流场/当前格无方向时返回 null。
     */
    fun flowFieldWaypoint(x: Float, y: Float): EnginePoint? {
        val field = flowFieldPath ?: return null
        val worldRef = world ?: return field.nextWaypoint(x, y, 20f, 20f)
        return field.nextWaypoint(x, y, worldRef.tileWidth(), worldRef.tileHeight())
    }

    private fun hasFlowField(): Boolean = flowFieldActiveProvider?.invoke() ?: (flowFieldPath != null)

    /**
     * 路径重试计时与阈值决策（对齐 OrderableUnit.applyMovementToward 3018-3038）。
     * 油门有效时累计 pathRetryTimer；达到阈值经 PathRetryHook 接出“推进路径点 / 清路径重寻”。
     * activePathCount>=2 条件由 hasSecondaryWaypointProvider 提供；无钩子时仅更新计时。
     */
    private fun updatePathRetry(state: MovementState, throttle: Float, dt: Float, distSq: Float) {
        val hook = pathRetryHook ?: return
        if (throttle > 0f) {
            state.pathRetryTimer += dt
            // 3020：>200 && distSq<3600 && activePathCount>=2 → advancePathPosition（无流场门控）
            if (state.pathRetryTimer > 200f && distSq < 3600f && hasSecondaryWaypoint()) {
                hook.onAdvanceWaypoint()
            }
            // 3025：>600 && activePathCount>=2 && pathPositionProvider==null → clearPathData
            if (state.pathRetryTimer > 600f && hasSecondaryWaypoint() && !hasFlowField()) {
                hook.onClearPath()
            }
            // 3028：>80 && blockedRecoveryTime>30 → clearPathData（无流场门控）
            if (state.pathRetryTimer > 80f && state.blockedRecoveryTime > 30f) {
                hook.onClearPath()
            }
            // 3031：>40 && activePathCount>=2 && pathPositionProvider==null → 下一路径点更近则 advancePathPosition
            if (state.pathRetryTimer > 40f && hasSecondaryWaypoint() && !hasFlowField()) {
                hook.onAdvanceWaypoint()
            }
        }
    }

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
        val desiredThrottle = computeThrottleTarget(state, distSq, remaining, goal.singleWaypoint, goal.arriveRadius)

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
        updatePathRetry(state, throttleTarget, dt, distSq)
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

    /**
     * 阻挡查询（additive overload；对齐 PathEngine.isTileBlockedForMovement / isTileBlockedIgnoringBuildings 95-102）。
     * @param ignoreBuildings true 时忽略已注册建筑 footprint，仅按地形判定（走 isBlockedIgnoringBuildings 重载）；
     * false 走通行接口完整判定。
     */
    fun isBlockedAt(x: Float, y: Float, ignoreBuildings: Boolean = false): Boolean {
        val w = world ?: return false
        if (ignoreBuildings) {
            return w.isBlockedIgnoringBuildings(x, y, params.movementType, true)
        }
        return w.blockLevelAt(x, y) == -1 || !w.isPassableAt(x, y, params.movementType, 0f)
    }

    /** 某格是否被建筑多格 footprint 占据（对齐 PathCostMap.buildBuildingCost 435-439；AIR 由 world 实现过滤）。 */
    fun buildingFootprintBlocked(col: Int, row: Int): Boolean =
        world?.buildingFootprintBlockedAt(col, row, params.movementType) ?: false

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
        arrivalRadius: Float = 4f,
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

        // fBc（2965-2990）：末点（activePathCount==1）距离不足到达半径、或非末点未对准，均不给油门（3012：4*4）
        var fBc = 0f
        if ((!singleWaypoint || distSq >= arrivalRadius * arrivalRadius) && abs(remaining) <= f4) {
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

        applyPositionChange(state, stepX, stepY, dt)
    }

    /**
     * 墙体阻挡（对齐 `OrderableUnit.applyPositionChange` 978-1049 + `PathfindingUtils.findBlockingEdgePoint` 103-148）。
     * 流程：目标格阻挡时，先按对角移动检查两个正交替代格；两正交格均阻挡则原地不动；
     * 否则按阻挡矩形与位移线段的相交边求边缘点并钳制到墙边（±0.01 格）。
     * 已接入：blockedRecoveryTime/blockedRecoveryMisses 计时（1031-1039）；
     * z3 建筑忽略分支（1020-1029）：出生格被建筑占地覆盖、目标格忽略建筑后可通行时不沿墙边钳制。
     * 未复刻：运输单位 spawnExitLockTimer 在运动位移内的锁定（992，锁定在 EngineTransport 处理）。
     */
    private fun applyPositionChange(state: MovementState, stepX: Float, stepY: Float, dt: Float) {
        val worldRef = world
        if (worldRef == null) {
            state.x += stepX
            state.y += stepY
            return
        }
        val tw = worldRef.tileWidth()
        val th = worldRef.tileHeight()
        val fromX = state.x
        val fromY = state.y
        var targetX = fromX + stepX
        var targetY = fromY + stepY

        if (worldRef.isPassableAt(targetX, targetY, params.movementType, params.radius)) {
            state.x = targetX
            state.y = targetY
            updateRecoveryTimer(state, blocked = false, dt)
            return
        }

        val cx = (fromX / tw).toInt()
        val cy = (fromY / th).toInt()
        val nx = (targetX / tw).toInt()
        val ny = (targetY / th).toInt()

        if (cx != nx && cy != ny) {
            // 对角移动：先查两个正交替代格（applyPositionChange 993-1006）
            val orthoAX = fromX
            val orthoAY = targetY
            val orthoBX = targetX
            val orthoBY = fromY
            val aBlocked = !worldRef.isPassableAt(orthoAX, orthoAY, params.movementType, params.radius)
            val bBlocked = !worldRef.isPassableAt(orthoBX, orthoBY, params.movementType, params.radius)
            if (aBlocked && bBlocked) {
                // 两侧都堵：原地不动（z=true，1012-1015）
                updateRecoveryTimer(state, blocked = true, dt)
                return
            }
            if (!aBlocked) {
                targetX = orthoAX
                targetY = orthoAY
            } else {
                targetX = orthoBX
                targetY = orthoBY
            }
        }

        // 1020-1029 z3 分支：出生格被阻挡、而目标格忽略建筑占地后可通行 → 不沿墙边钳制。
        val startBlocked = !worldRef.isPassableAt(fromX, fromY, params.movementType, 0f)
        val z3 = startBlocked && !worldRef.isBlockedIgnoringBuildings(targetX, targetY, params.movementType)

        // 边缘点钳制（findBlockingEdgePoint）；求不到则保持正交滑动后的坐标，仍不可通行就原地不动。
        val edge = if (z3) null else
            findBlockingEdgePoint(worldRef, fromX, fromY, targetX, targetY, nx, ny, tw, th)
        if (edge != null) {
            targetX = edge.first
            targetY = edge.second
        }
        if (!worldRef.isPassableAt(targetX, targetY, params.movementType, params.radius)) {
            updateRecoveryTimer(state, blocked = true, dt)
            return
        }
        state.x = targetX
        state.y = targetY
        // 沿墙滑动到边缘点：z2=true（1018-1026），计入卡住计时；z3 分支不计入卡住。
        updateRecoveryTimer(state, blocked = edge != null && !z3, dt)
    }

    /**
     * 卡住恢复计时（对齐 applyPositionChange 1031-1039）：
     * 被阻挡时 blockedRecoveryTime += dt、misses 清零；未被阻挡且计时非零则 misses++，连续 3 次后清零。
     */
    private fun updateRecoveryTimer(state: MovementState, blocked: Boolean, dt: Float) {
        if (blocked) {
            state.blockedRecoveryTime += dt
            state.blockedRecoveryMisses = 0
        } else if (state.blockedRecoveryTime != 0f && dt > 0f) {
            state.blockedRecoveryMisses++
            if (state.blockedRecoveryMisses >= 3) {
                state.blockedRecoveryTime = 0f
                state.blockedRecoveryMisses = 0
            }
        }
    }

    /**
     * 端口 `PathfindingUtils.findBlockingEdgePoint`（103-148）：返回阻挡格矩形与位移线段相交边上的钳制点（世界坐标）。
     * 线段/矩形坐标先换算到格坐标；邻居格阻挡则该边不可作为滑动边（115/119/124/128 行的 z 判定）。
     */
    private fun findBlockingEdgePoint(
        worldRef: MovementWorld,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        tileX: Int,
        tileY: Int,
        tw: Float,
        th: Float,
    ): Pair<Float, Float>? {
        val fx = fromX / tw
        val fy = fromY / th
        val ex = toX / tw
        val ey = toY / th
        // 矩形四边（格坐标）
        val topA = floatArrayOf(tileX.toFloat(), tileY.toFloat())
        val topB = floatArrayOf(tileX + 1f, tileY.toFloat())
        val botA = floatArrayOf(tileX.toFloat(), tileY + 1f)
        val botB = floatArrayOf(tileX + 1f, tileY + 1f)
        val leftA = floatArrayOf(tileX.toFloat(), tileY.toFloat())
        val leftB = floatArrayOf(tileX.toFloat(), tileY + 1f)
        val rightA = floatArrayOf(tileX + 1f, tileY.toFloat())
        val rightB = floatArrayOf(tileX + 1f, tileY + 1f)

        fun neighborBlocked(col: Int, row: Int): Boolean {
            val wx = col * tw + tw / 2f
            val wy = row * th + th / 2f
            return !worldRef.isPassableAt(wx, wy, params.movementType, params.radius)
        }

        var side = -1
        if (fy < ey) {
            if (!neighborBlocked(tileX, tileY - 1) && segIntersect(fx, fy, ex, ey, topA[0], topA[1], topB[0], topB[1])) side = 3
        } else {
            if (!neighborBlocked(tileX, tileY + 1) && segIntersect(fx, fy, ex, ey, botA[0], botA[1], botB[0], botB[1])) side = 1
        }
        if (fx < ex) {
            if (!neighborBlocked(tileX - 1, tileY) && segIntersect(fx, fy, ex, ey, leftA[0], leftA[1], leftB[0], leftB[1])) side = 2
        } else {
            if (!neighborBlocked(tileX + 1, tileY) && segIntersect(fx, fy, ex, ey, rightA[0], rightA[1], rightB[0], rightB[1])) side = 0
        }
        if (side == -1) return null

        var cx = ex
        var cy = ey
        when (side) {
            0 -> cx = tileX + 1f + 0.01f
            2 -> cx = tileX - 0.01f
            1 -> cy = tileY + 1f + 0.01f
            3 -> cy = tileY - 0.01f
        }
        return cx * tw to cy * th
    }

    /** 线段 p1-p2 与 p3-p4 是否相交（含共线触边判定，Orient 叉积方向法）。 */
    private fun segIntersect(
        p1x: Float, p1y: Float, p2x: Float, p2y: Float,
        p3x: Float, p3y: Float, p4x: Float, p4y: Float,
    ): Boolean {
        fun orient(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Float =
            (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        val d1 = orient(p3x, p3y, p4x, p4y, p1x, p1y)
        val d2 = orient(p3x, p3y, p4x, p4y, p2x, p2y)
        val d3 = orient(p1x, p1y, p2x, p2y, p3x, p3y)
        val d4 = orient(p1x, p1y, p2x, p2y, p4x, p4y)
        if ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) {
            if ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0)) return true
        }
        // 共线/端点触边：退化到包围盒包含判定
        fun onSegment(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Boolean =
            cx in minOf(ax, bx)..maxOf(ax, bx) && cy in minOf(ay, by)..maxOf(ay, by)
        if (d1 == 0f && onSegment(p3x, p3y, p4x, p4y, p1x, p1y)) return true
        if (d2 == 0f && onSegment(p3x, p3y, p4x, p4y, p2x, p2y)) return true
        if (d3 == 0f && onSegment(p1x, p1y, p2x, p2y, p3x, p3y)) return true
        if (d4 == 0f && onSegment(p1x, p1y, p2x, p2y, p4x, p4y)) return true
        return false
    }

    /**
     * 攻击移动单步（对齐 UnitBehaviorType：normal/strafing/moveaway/bomber；UnitBehaviorType.java:5-10）。
     * 在保持既有转向/油门/位移管线的前提下，按行为计算本 tick 的期望朝向与油门：
     * - normal：进入交战距离即停车（OrderableUnit.updateAttackTargetState 1980-1991）。
     * - strafing：交战距离内切向环绕，过远接近、过近外扩（切线方向 ±90°）。
     * - moveaway：进入交战距离后直接后撤，否则接近。
     * - bomber：俯冲接近目标；投弹/脱离航线逻辑未复刻（updateAttackCommand 2020-2038）。
     *
     * @param engagementRange 交战距离（像素）
     * @param behavior 行为名；缺省取 params.attackMovementType
     * @param clockwise strafing 环绕方向（true 顺时针）
     */
    fun stepAttackMovement(
        state: MovementState,
        targetX: Float,
        targetY: Float,
        engagementRange: Float,
        behavior: String = params.attackMovementType,
        dt: Float = 1f,
        clockwise: Boolean = true,
    ) {
        val dx = targetX - state.x
        val dy = targetY - state.y
        val dist = sqrt(dx * dx + dy * dy)
        val dsq = dx * dx + dy * dy
        val toTarget = headingTo(state.x, state.y, targetX, targetY)
        val spread = params.attackMovementSpread * 10f
        val desiredHeading: Float
        var throttle = 1f
        when (behavior.lowercase()) {
            "strafing" -> {
                val tangent = toTarget + (if (clockwise) 90f else -90f)
                desiredHeading = when {
                    dist > engagementRange + spread -> toTarget
                    dist < engagementRange - spread -> toTarget + 180f
                    else -> tangent
                }
            }
            "moveaway" -> {
                desiredHeading = if (dist < engagementRange) toTarget + 180f else toTarget
            }
            "bomber" -> {
                // 对齐 OrderableUnit.navigateToPosition 2594-2611：
                // 记录导航角；近距且副武器装填中 → 进入装填撤退；能量不足时沿导航角反向 600px 脱离，
                // 能量回满则清装填、复位导航角、清路径重新接敌。
                if (state.navigationAngle < -900f) state.navigationAngle = toTarget
                if (dsq < 10000f && secondaryRecharging()) state.isSecondaryRecharging = true
                if (state.isSecondaryRecharging) {
                    val er = energyRatio()
                    if (er < 0.6f || (dsq < 40000f && er < 1f)) {
                        desiredHeading = state.navigationAngle + 180f
                    } else {
                        state.isSecondaryRecharging = false
                        state.navigationAngle = -999f
                        pathRetryHook?.onClearPath()
                        desiredHeading = toTarget
                    }
                } else {
                    // 俯冲接近目标；bomber 不在交战距离停车（1980 行排除 bomber）。
                    desiredHeading = toTarget
                }
            }
            else -> {
                desiredHeading = toTarget
                if (dist <= engagementRange) throttle = 0f
            }
        }
        if (throttle != 0f) throttle *= params.attackMovementSpeed.coerceAtLeast(0f)
        val remaining = rotateToward(state, desiredHeading, dt)
        // 对齐 applyMovementToward 2965-2990 的对准门槛：未在角度阈值内先不给油门，原地转向，
        // 避免边转边冲导致环绕漂移（阈值 f4 随距离平方分档 20/46/89，与 computeThrottleTarget 一致）。
        if (throttle != 0f) {
            val distSq = dx * dx + dy * dy
            var align = 20f
            if (distSq > 361f) align = 46f
            if (distSq > 3600f) align = 89f
            if (abs(remaining) > align) throttle = 0f
        }
        applyThrottle(state, throttle, dt)
        state.isMoving = throttle != 0f
        state.isRotating = false
        integrateVelocity(state, dt)
    }

    companion object {
        /** nearbyUnits 槽位上限（对齐 OrderableUnit.nearbyUnits = new BaseUnit[10]，1109）。 */
        private const val NEARBY_SLOTS = 10

        /**
         * 邻近空间查询半径外延（对齐 OrderableUnit.updateAllUnitCollisions 495/502：
         * 移动单位 radius+7、静止单位 radius+5；由 isMovingUnit 门控）。
         */
        private fun queryPad(u: SoftCollisionUnit): Float = if (u.isMovingUnit) 7f else 5f

        /**
         * 多单位软碰撞（对齐 OrderableUnit.updateAllUnitCollisions 476-535 两阶段：邻近登记 → 实际推开）。
         * 先按 nearbyUnits 10 槽最近单位选取（1101-1142 排序插入），再对选中配对推开。
         * 分组过滤（collisionGroup 相同，1085）、互为攻击目标不推（1085）、onCollision 布尔/回调跳过（1144）、
         * 同队 1.7/5.0 质量倍率（1180-1207）、运输/挂载/静止倍率（1188-1205）按源码。
         *
         * @param callback onCollision 回调；返回 true 跳过该配对（可空，兼容旧调用）。
         * @param waypointSyncHook 同组联动推进路径点回调（1230-1239；可空，兼容旧调用）。
         */
        fun resolveSoftCollisions(
            units: List<SoftCollisionUnit>,
            dt: Float = 1f,
            callback: SoftCollisionCallback? = null,
            waypointSyncHook: WaypointSyncHook? = null,
        ) {
            val pairs = selectNearbyPairs(units, callback)
            for ((a, b) in pairs) {
                // 1174-1175：基础推重质量
                var massA = a.params.mass
                var massB = b.params.mass
                if (a.sameTeam && b.sameTeam) {
                    // 1182-1187：卡住（pathRetryTimer>200）时倍率 5.0，否则 1.7
                    val f11 = if (a.pathRetryTimer > 200f || b.pathRetryTimer > 200f) 5.0f else 1.7f
                    val throttleA = a.moveThrottle ?: a.state.throttle
                    val throttleB = b.moveThrottle ?: b.state.throttle
                    when {
                        // 1188-1191：a 被 b 搭载 → b 是承载方，b 质量 ×f11
                        a.isTransported && !b.isTransported -> massB *= f11
                        // 1192-1195：b 被 a 搭载 → a 质量 ×f11
                        b.isTransported && !a.isTransported -> massA *= f11
                        // 1197-1200：挂载状态
                        a.isAttached && b.isTransported -> massA *= f11
                        b.isAttached && a.isTransported -> massB *= f11
                        // 1201-1205：静止一方被推时质量 ×f11
                        throttleA == 0f && throttleB != 0f -> massA *= f11
                        throttleB == 0f && throttleA != 0f -> massB *= f11
                    }
                }
                resolvePair(
                    a.state, b.state, a.params, b.params, dt,
                    massA, massB,
                    a.isMovable, b.isMovable,
                )
                // 1230-1239：同 waypointSyncGroupId 配对 → 联动推进路径点（本模型不持有路径点状态，交核心决策）。
                if (waypointSyncHook != null && a.sameTeam && b.sameTeam &&
                    a.waypointSyncGroupId != 0 && a.waypointSyncGroupId == b.waypointSyncGroupId
                ) {
                    waypointSyncHook.onAdvanceWaypoint(a)
                    waypointSyncHook.onAdvanceWaypoint(b)
                }
            }
        }

        /**
         * 选取参与软碰撞的配对（对齐 nearbyUnits 10 槽按距离排序登记，1101-1142）。
         * 每个单位只与最近的至多 10 个同组、非互指目标、未被 onCollision 拦截的单位配对。
         */
        fun selectNearbyPairs(
            units: List<SoftCollisionUnit>,
            callback: SoftCollisionCallback? = null,
        ): List<Pair<SoftCollisionUnit, SoftCollisionUnit>> {
            val pairs = LinkedHashSet<Long>()
            for (i in units.indices) {
                val a = units[i]
                val candidates = ArrayList<Pair<Float, Int>>()
                for (j in units.indices) {
                    if (i == j) continue
                    val b = units[j]
                    // 1085：分组 -1（运输搭载/死亡单位）不参与软碰撞；分组不同不互推
                    if (a.collisionGroup == -1 || b.collisionGroup == -1) continue
                    if (a.collisionGroup != b.collisionGroup) continue
                    if (a.isTargetPair || b.isTargetPair) continue
                    if (a.onCollision || b.onCollision) continue
                    if (callback != null && (callback.onCollision(a, b) || callback.onCollision(b, a))) continue
                    val dsq = distSq(a.state.x, a.state.y, b.state.x, b.state.y)
                    // 495/502：仅登记自身半径 + 查询外延内的单位（两侧任一查询圆覆盖即纳入候选）
                    val ra = a.params.radius + queryPad(a)
                    val rb = b.params.radius + queryPad(b)
                    if (dsq > ra * ra && dsq > rb * rb) continue
                    candidates.add(dsq to j)
                }
                // 按距排序，取前 NEARBY_SLOTS（1117-1141 有序插入语义）
                candidates.sortBy { it.first }
                for ((_, j) in candidates.take(NEARBY_SLOTS)) {
                    val lo = minOf(i, j)
                    val hi = maxOf(i, j)
                    pairs.add(lo.toLong() shl 32 or hi.toLong())
                }
            }
            return pairs.map {
                val lo = (it shr 32).toInt()
                val hi = it.toInt()
                units[lo] to units[hi]
            }
        }

        /**
         * 软碰撞推开：对齐 `OrderableUnit.resolveSoftCollisionWithUnit`（1080-1241）。
         *
         * 重叠量 = (radiusA + radiusB) - 距离；按 softCollisionOnAll 较大值作除数减速；
         * 推开距离 f9 经过 0.95 与 1/3/6/10 档位的衰减；按质量比 f10 = massA/(massA+massB)
         * 把 b 沿连线推 f9*f10、把 a 反方向推 f9*(1-f10)。非可移动单位按无限质量处理。
         */
        fun resolveSoftCollision(
            a: MovementState,
            b: MovementState,
            paramsA: MovementParams,
            paramsB: MovementParams,
            dt: Float = 1f,
        ) {
            resolvePair(a, b, paramsA, paramsB, dt, paramsA.mass, paramsB.mass, true, true)
        }

        /** 两两推开的内部实现（质量由调用方按源码倍率换算后传入）。 */
        private fun resolvePair(
            a: MovementState,
            b: MovementState,
            paramsA: MovementParams,
            paramsB: MovementParams,
            dt: Float,
            massA: Float,
            massB: Float,
            movableA: Boolean = true,
            movableB: Boolean = true,
        ) {
            if (!movableA && !movableB) return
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

            // 1209-1212：质量分配（仅 MovableUnit 按质量比；非可移动单位按无限质量）
            val f10 = when {
                !movableB -> 0f
                !movableA -> 1f
                else -> massA / (massA + massB)
            }
            val f12 = 1f - f10

            val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
            val cosA = cosDeg(angle)
            val sinA = sinDeg(angle)

            if (movableB) {
                b.x += cosA * f9 * f10
                b.y += sinA * f9 * f10
            }
            if (movableA) {
                a.x -= cosA * f9 * f12
                a.y -= sinA * f9 * f12
            }
        }
    }
}
