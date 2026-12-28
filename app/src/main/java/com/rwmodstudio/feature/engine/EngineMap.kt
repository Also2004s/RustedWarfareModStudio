package com.rwmodstudio.feature.engine

import java.io.ByteArrayInputStream
import java.io.File
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * 线路 A：TMX 地图 / tilesets / 地块属性 / 通行 / 寻路。
 *
 * 依据 RWX 逆向源码（只读参考，未改动）：
 *  - game/map/TileMap.java（地图尺寸、层装载、objectgroup、cursorTile 换算）
 *  - game/map/MapLayer.java（层名分类 initNameAndFlags、base64/gzip 解码、gid 低 29 位掩码）
 *  - game/map/MapTile.java（createTile 地块属性解析：water/water-bridge/lava/lava-cliff/
 *    cliff/cliff-soft/large-cliff/trees/res_pool/small-rock/large-rock/block-land/block-buildings）
 *  - game/map/Tileset.java（tileset 属性、tile properties、image source）
 *  - game/map/MapObject.java / MapObjectLayer.java（objectgroup 对象解析）
 *  - gameFramework/pathfinding/PathCostMap.java#buildTerrainCost（各 movementType 的水/崖/大物体/岩浆/阻挡等级规则）
 *  - gameFramework/path/PathEngine.java#isTileBlocked（出界即阻挡、AIR 全通）
 *  - gameFramework/pathfinding/PathSolver.java（8 邻域 A*、对角拐角双角检查、正交 10 / 对角 14 代价、终点受阻就近找可达格）
 *
 * 世界坐标：像素，y 向下；1 格 = tileWidth × tileHeight（原版 20px）。
 * 纯 Kotlin/JVM，不依赖 android.* / Context / Bitmap。
 */

/** 地块地表种类（语义对齐 RWX MapTile 标志位；命名按契约）。 */
enum class GroundKind {
    /** 普通陆地（含可通行的硬化地面）。 */
    LAND,
    /** 水域（water 属性，或 tileset 名/图片名含 water 的兜底判定）。 */
    WATER,
    /** 水上桥梁（water-bridge，陆地/水面单位均可通行）。 */
    BRIDGE,
    /** 崖壁/大物体（cliff/cliff-soft/large-cliff/trees）。 */
    CLIFF,
    /** 岩浆（lava/lava-cliff），任何地面单位均不可通行。 */
    LAVA,
    /** 硬性阻挡（large-rock/block-land，movementBlockLevel = -1）。 */
    BLOCKED,
}

/**
 * 内置四种纯地形地图（不加载原版 TMX/tileset，整图单一地表属性）。
 *
 * 通行语义依据 RWX 逆向源码：
 *  - UnitMovementType.java:9-17：移动类型枚举为 NONE/LAND/BUILDING/AIR/WATER/HOVER/OVER_CLIFF/OVER_CLIFF_WATER，
 *    原版无 "SEA"，海军单位对应 WATER。
 *  - PathCostMap.java:333：能走水的类型仅 WATER / HOVER / OVER_CLIFF_WATER（局部变量 z）。
 *  - PathCostMap.java:342：isWater 地块对非走水类型置阻挡 -1；即 LAND/BUILDING/AIR 之外不能下海。
 *  - PathCostMap.java:354：WATER 类型只能走水或 water-bridge 地块。
 *  - MapTile.java:209-248：水/崖/岩浆/大物体/block-land 均由地块属性决定；普通草地/沙地/荒石地
 *    不携带上述属性，movementBlockLevel=0，属于可通行陆地（LAND）。
 *
 * @param label 界面展示的中文名。
 * @param groundColor 整图底色 ARGB（纯色 + 20px 网格平铺渲染，不打包地形贴图）。
 * @param props 全图统一地块属性。
 */
enum class BuiltInTerrain(
    val label: String,
    val groundColor: Long,
    val props: TileProps,
) {
    /** 全草地：普通可通行陆地（无任何特殊阻挡属性）。 */
    GRASS("全草地", 0xFF6FA84E, TileProps()),
    /** 全沙漠（Sand/Dust 平地）：普通可通行陆地。 */
    DESERT("全沙漠", 0xFFC9B26A, TileProps()),
    /** 全荒土（Stone/裸地平地）：普通可通行陆地，不带 cliff/rock/block-land 属性。 */
    RUINS("全荒土", 0xFF8A8078, TileProps()),
    /** 全海洋：深水/浅水水域，isWater=true；LAND 不可下海，WATER/HOVER 可通行。 */
    OCEAN("全海洋", 0xFF3E7FA8, TileProps(isWater = true)),
}

/** 内置纯地形地图构造器（纯 JVM，不依赖 Context/Bitmap/资产文件）。 */
object BuiltInMaps {
    /** 默认战场尺寸：40×30 格，20px/格 = 800×600px（与原版测试场规模相近）。 */
    const val DEFAULT_WIDTH = 40
    const val DEFAULT_HEIGHT = 30

    /** 构造一张整图统一地表属性的内置地图。 */
    fun create(
        terrain: BuiltInTerrain,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
    ): EngineMap {
        val inline = List(width * height) { terrain.props }
        return EngineMap(
            widthTiles = width,
            heightTiles = height,
            tileWidth = 20,
            tileHeight = 20,
            tilesets = emptyList(),
            layers = emptyList(),
            units = emptyList(),
            objects = emptyList(),
            mapDir = null,
            tilesetDir = null,
            inlineGround = inline,
            terrainKind = terrain,
        )
    }
}

/**
 * 地块属性（对齐 MapTile.createTile 解析出的字段）。
 * movementBlockLevel：small-rock=40（软阻挡，只降低 clearance，不硬挡）；
 * large-rock/block-land=-1（硬阻挡）。
 */
data class TileProps(
    val isWater: Boolean = false,
    val isWaterBridge: Boolean = false,
    val isLava: Boolean = false,
    val isCliff: Boolean = false,
    val isResourcePool: Boolean = false,
    val movementBlockLevel: Int = 0,
    val hasLargeObject: Boolean = false,
    val blocksBuildingPlacement: Boolean = false,
)

/** tileset 位图内某 tile 的源矩形（像素，含两端）。对齐 Tileset.computeTileRect 316-325。 */
data class TileBitmapRect(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
)

/** 一个 tileset（对齐 Tileset：firstGid、尺寸、spacing/margin、columns、tileCount、image、每 tile 属性）。 */
data class TilesetInfo(
    val firstGid: Int,
    val name: String,
    val tileWidth: Int,
    val tileHeight: Int,
    val spacing: Int,
    val margin: Int,
    val columns: Int,
    val tileCount: Int,
    val imageSource: String,
    val imageWidth: Int,
    val imageHeight: Int,
    /** localId -> 地块属性。 */
    val tileProps: Map<Int, TileProps>,
    /** localId -> 原始属性表（unit/customUnit/team/type 等单位出生信息保留在此）。 */
    val rawProps: Map<Int, Map<String, String>>,
    /** 位图文件名（basename，对齐 Tileset.java:253 GameEngine.getFilename 作为 imageKey）。 */
    val imageKey: String = "",
    /** 该 tileset 是否含单位出生瓦片（Tileset.java:290-292 检测 unit/customUnit）。 */
    val containsUnits: Boolean = false,
    /** 内嵌 base64 位图（`embedded_png` 属性，Tileset.java:227-247/255-258）；外置位图为 null。 */
    val embeddedBase64: String? = null,
) {
    /**
     * 计算 localId 在位图中的源矩形（对齐 Tileset.computeTileRect 316-325）。
     * 步距 = tileWidth + spacing（源码 276-277 行 stride 仅按 spacing 计算，margin 不参与步距）。
     * columns 缺失时按位图宽度 / 步距回推（对齐 Tileset.initTextureMetrics 303 行）。
     */
    fun tileBitmapRect(localId: Int): TileBitmapRect {
        val strideX = tileWidth + spacing
        val strideY = tileHeight + spacing
        val cols = when {
            columns > 0 -> columns
            imageWidth > 0 && strideX > 0 -> (imageWidth / strideX).coerceAtLeast(1)
            else -> 1
        }
        val col = ((localId % cols) + cols) % cols
        val row = localId / cols
        val x0 = col * strideX
        val y0 = row * strideY
        return TileBitmapRect(x0, y0, x0 + tileWidth, y0 + tileHeight)
    }
}

/** 地图上某格的 gid 引用（便于渲染/调试追溯）。 */
data class MapTileRef(
    val gid: Int,
    val tilesetIndex: Int,
    val localId: Int,
    val col: Int,
    val row: Int,
)

/**
 * Tiled gid 解析结果（对齐 MapLayer.parseTileDataStream 477-485 行）。
 * 位语义（Tiled 规范）：
 *  - 0x80000000 对角线翻转（swap x/y）
 *  - 0x40000000 水平翻转（flipX）
 *  - 0x20000000 垂直翻转（flipY）
 *  - 低 29 位（0x1FFFFFFF）为清洗后 gid（cleanGid），用于 tileset 匹配。
 */
data class GidInfo(
    val rawGid: Int,
    val cleanGid: Int,
    val flipX: Boolean,
    val flipY: Boolean,
    val flipDiagonal: Boolean,
)

/** 一层 tile 数据；tiles 为行-major（row * width + col）的清洗后 gid 数组；rawTiles 保留原始 gid（含翻转位）。 */
data class MapLayerData(
    val name: String,
    val width: Int,
    val height: Int,
    val tiles: IntArray,
    val isGroundLayer: Boolean,
    val isItemsLayer: Boolean,
    val isUnitsLayer: Boolean,
    val isSetLayer: Boolean,
    /** 路径覆写层：name 大小写不敏感为 "Items" 或 "Objects"（TileMap.java:1110）。 */
    val isObjectsLayer: Boolean = false,
    /** 地表覆写层：name 大小写不敏感为 "PathingOverride"（TileMap.java:1113-1115）。 */
    val isGroundOverlayLayer: Boolean = false,
    /** 原始 gid（含翻转位）；空数组表示与 tiles 一致（旧数据兼容）。 */
    val rawTiles: IntArray = IntArray(0),
    /** 在 TMX `<layer>` 列表中的原始序号（TileMap.java:1096 layerIndex，绘制次序基准）。 */
    val layerIndex: Int = 0,
    /** 层级属性表（MapLayer.java:438-445 `<properties>`）。 */
    val properties: Map<String, String> = emptyMap(),
    /** 地表细节层 "grounddetails"（TileMap.java:1104；LayerBufferManager.java:515-520 紧跟 Ground 绘制）。 */
    val isGroundDetailsLayer: Boolean = false,
    /** 地表细节第二层 "grounddetails2"（TileMap.java:1107-1109；LayerBufferManager.java:522-527）。 */
    val isGroundDetails2Layer: Boolean = false,
    /** 地形层（Ground / Items / grounddetails，对齐 MapLayer.java:424-429 isTerrainLayer）。 */
    val isTerrainLayer: Boolean = false,
    /** "set" / "set-disabled" 层（TileMap.java:1094 源码不纳入 mapLayers；此处保留解析结果仅作标记）。 */
    val isDisabledSetLayer: Boolean = false,
)

/** 单位出生点（来自 Units 层 tile 属性或 objectgroup 单位对象）。 */
data class MapUnitSpawn(
    val unitName: String?,
    val customUnit: String?,
    /** -1 = 无队伍（team="none"）。 */
    val team: Int,
    val type: String?,
    val tileX: Int,
    val tileY: Int,
    val worldX: Float,
    val worldY: Float,
    /** 存在 randomRotate 属性即按随机朝向放置（MapTile.java:180-182 / MapObject.java:213-215）。 */
    val randomRotate: Boolean = false,
    /** 出生单位名等于 "builder"（MapTile.java:183 / MapObject.java:216）。 */
    val isBuilder: Boolean = false,
    /** 出生单位名等于 "commandCenter"（MapTile.java:184 / MapObject.java:217）。 */
    val isCommandCenter: Boolean = false,
)

/** objectgroup 中的普通对象（Triggers / map_info / team_info 等匿名结构，向后兼容保留）。 */
data class MapObject(
    val name: String,
    val type: String?,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val props: Map<String, String>,
)

/**
 * 对象类别（对齐 MissionEngine/TileMap 对 objectgroup 对象的分类，MissionEngine.java:419-439 / 320-396）。
 * - MAP_INFO：name="map_info"，地图类型/雾/胜利条件/introText 等。
 * - TEAM_INFO：type="team_info"，队伍编号/初始资金/AI 等（对象 name 可为 team_1_info 等）。
 * - UNIT：properties 含 unit/customUnit（单位出生点）。
 * - OBJECTIVE：type="objective"（TriggerType.objective，TriggerType.java:6-12）。
 * - TRIGGER：其余触发器/标记对象（point、camera_pan、camera_start、attack_point、rotate、fall、set_team 等）。
 * - OTHER：无法归类。
 */
enum class MapObjectKind { MAP_INFO, TEAM_INFO, UNIT, OBJECTIVE, TRIGGER, OTHER }

/**
 * 有类型的地图对象（对齐 MapObject.java 字段：name/normalizedName/type/x/y/width/height/rotation/properties/gid）。
 * 坐标为 TMX 原始像素坐标（源码 MapObject.java:101-111）；不执行触发器脚本，仅加载与暴露结构。
 */
data class MapObjectInfo(
    val index: Int,
    val name: String,
    val normalizedName: String,
    val type: String?,
    val layerName: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val rotation: Float,
    val properties: Map<String, String>,
    /** 对象自带 gid（Tiled tile 对象）；无 gid 为 -1。 */
    val gid: Int,
    /** gid 解析出的 tileset 下标（MapObject.java:130-137）；无 gid 或未命中为 -1。 */
    val tilesetIndex: Int = -1,
    /** gid 解析出的 tileset 内 localId；无 gid 或未命中为 -1。 */
    val tileIndex: Int = -1,
    val kind: MapObjectKind,
    /** 对象内嵌 `<image source>`（MapObject.java:112-115）；无 image 为 null。 */
    val imageSource: String? = null,
) {
    /** 大小写不敏感取属性。 */
    fun prop(key: String): String? =
        properties[key] ?: properties.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
}

/** 寻路途经点（世界坐标，像素）。 */
data class EnginePoint(val x: Float, val y: Float)

/**
 * 建筑占地矩形（格坐标，含两端），对齐 PathCostMap.buildBuildingCost 406-444 的 Rect a..c / b..d。
 * a/b 为左上角偏移格，c/d 为右下角偏移格；按单位所在格 + 偏移格范围写入阻挡。
 */
data class FootprintRect(val col0: Int, val row0: Int, val col1: Int, val row1: Int)

/**
 * 已登记建筑占地记录（供 Movement / Renderer / Simulator 查询，对齐 PathCostMap.buildBuildingCost 424-443）。
 * @param rect 占地格矩形（含两端，已裁剪到地图边界）。
 * @param label 单位/对象名（仅调试与渲染标识，可空）。
 * @param movementType 通行类型；AIR 不写入阻挡（418-419）。
 * @param isConstruction 是否为建造期占地（源码 430-434：BUILDING 类型用 getConstructionFootprint，其余用 getFootprint）。
 * @param team 所属队伍（-1 中立，可空表示未记录）。
 */
data class MapFootprintRecord(
    val rect: FootprintRect,
    val label: String,
    val movementType: String,
    val isConstruction: Boolean = false,
    val team: Int? = null,
)

/**
 * 静态邻近单位（供 buildUnitProximityCost 使用，PathCostMap.java:447-496）。
 * 仅满足“存活 / 非建筑 / 静止 / 非树 / 非空中 / 未搭载 / 非潜水”的单位才会写入邻近代价。
 */
data class ProximityUnit(
    val col: Int,
    val row: Int,
    val radius: Float,
    val isStatic: Boolean = true,
    val isBuilding: Boolean = false,
    val isAir: Boolean = false,
    val isTransported: Boolean = false,
    val isSubmerged: Boolean = false,
    val isTree: Boolean = false,
    /** 已阵亡单位不参与邻近代价（PathCostMap.java:460 `!baseUnit.isDead`）。 */
    val isDead: Boolean = false,
)

/** TMX 解析结果。 */
data class EngineMapLoadResult(
    val map: EngineMap,
    val warnings: List<String>,
)

/**
 * 装载后的内置地图。
 *
 * @param mapDir    tmx 文件所在目录（外部 tsx / 图片相对路径的兜底查找目录），可为空。
 * @param tilesetDir tilesets 根目录（外部 tsx 主查找目录），可为空。
 */
class EngineMap(
    val widthTiles: Int,
    val heightTiles: Int,
    val tileWidth: Int = 20,
    val tileHeight: Int = 20,
    val tilesets: List<TilesetInfo>,
    val layers: List<MapLayerData>,
    val units: List<MapUnitSpawn>,
    val objects: List<MapObject>,
    /** 有类型的对象（map_info / team_info / trigger / unit），对齐源码 MapObject 字段。 */
    val objectInfos: List<MapObjectInfo> = emptyList(),
    val mapDir: File?,
    val tilesetDir: File?,
    /** 内置纯地形地图：逐格地表属性；非空时绕过 gid/tileset 解析。 */
    val inlineGround: List<TileProps>? = null,
    /** 内置地形种类；普通 TMX 地图为 null。 */
    val terrainKind: BuiltInTerrain? = null,
) {
    val groundLayer: MapLayerData? = layers.firstOrNull { it.isGroundLayer }
    val itemsLayer: MapLayerData? = layers.firstOrNull { it.isItemsLayer }
    val objectsLayer: MapLayerData? = layers.firstOrNull { it.isObjectsLayer }
    val groundOverlayLayer: MapLayerData? = layers.firstOrNull { it.isGroundOverlayLayer }
    val unitsLayer: MapLayerData? = layers.firstOrNull { it.isUnitsLayer }
    /** 地表细节层 "grounddetails"（TileMap.java:1104）。 */
    val groundDetailsLayer: MapLayerData? = layers.firstOrNull { it.isGroundDetailsLayer }
    /** 地表细节第二层 "grounddetails2"（TileMap.java:1107-1109）。 */
    val groundDetails2Layer: MapLayerData? = layers.firstOrNull { it.isGroundDetails2Layer }

    /** name="map_info" 对象（MissionEngine.java:325）。 */
    val mapInfo: MapObjectInfo? get() = objectInfos.firstOrNull { it.kind == MapObjectKind.MAP_INFO }

    /** type="team_info" 对象列表（MissionEngine.java:420）。 */
    val teamInfos: List<MapObjectInfo> get() = objectInfos.filter { it.kind == MapObjectKind.TEAM_INFO }

    /** 触发器/标记对象（不含 map_info/team_info/单位出生点/objective）。 */
    val triggers: List<MapObjectInfo> get() = objectInfos.filter { it.kind == MapObjectKind.TRIGGER || it.kind == MapObjectKind.OBJECTIVE }

    /** 目标点对象（type="objective"，TriggerType.objective）。 */
    val objectives: List<MapObjectInfo> get() = objectInfos.filter { it.kind == MapObjectKind.OBJECTIVE }

    /** 大小写不敏感按名称查找对象（对齐 MapObjectLayer.findObjectByName 32-40）。 */
    fun findObject(name: String): MapObjectInfo? =
        objectInfos.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /**
     * 渲染用 tile 层有序列表（对齐 LayerBufferManager.java:514-535 绘制次序）：
     * Ground → grounddetails → grounddetails2 → Items/Objects（其余层不参与地形平铺）。
     */
    fun renderTileLayers(): List<MapLayerData> {
        val out = ArrayList<MapLayerData>()
        groundLayer?.let(out::add)
        groundDetailsLayer?.let(out::add)
        groundDetails2Layer?.let(out::add)
        layers.filter { it.isItemsLayer || it.isObjectsLayer }.forEach(out::add)
        return out
    }

    /**
     * 地图层绘制次序排名（数值小先画；供 Renderer 排序）。
     * 对齐 LayerBufferManager 514-535 的绘制顺序：Ground 0、grounddetails 1、grounddetails2 2、Items 3、Objects 4、
     * PathingOverride 5、Units 6、其他 7。
     */
    fun layerDrawRank(name: String?): Int {
        val lower = name?.lowercase() ?: return 7
        return when (lower) {
            "ground" -> 0
            "grounddetails" -> 1
            "grounddetails2" -> 2
            "items" -> 3
            "objects" -> 4
            "pathingoverride" -> 5
            "units" -> 6
            else -> 7
        }
    }

    /** tileset 顺序即 tmx 文件顺序；lastGid = 下一 tileset.firstGid - 1，末尾为 Int.MAX_VALUE（对齐 Tileset.lastGid）。 */
    private val lastGids: IntArray = IntArray(tilesets.size) { i ->
        if (i + 1 < tilesets.size) tilesets[i + 1].firstGid - 1 else Int.MAX_VALUE
    }

    /**
     * 按 movementType 惰性缓存的 clearance 图（对齐 PathCostMap.buildClearanceCost / calculateClearanceAt）。
     * 值 = 到最近硬阻挡格（或地图边界）的 Chebyshev 格距，阻挡格为 0，普通格上限 4。
     * 软阻挡（movementBlockLevel=40，small-rock）不计入阻挡（源码 PathCostMap.d/e 仅 == -1 才算阻挡，PathCostMap.java:93-98/210-235）。
     */
    private val clearanceCache = HashMap<String, IntArray>()

    /**
     * 建筑占地阻挡格（对齐 PathCostMap.buildBuildingCost 406-444，源码 e 数组）。
     * 由外部注册当前地图上的建筑 footprint；AIR 通行不查询（418-419 行）。
     */
    private var buildingBlocked: BooleanArray? = null

    /** 已登记建筑占地记录（additive，供 Renderer/Simulator 复盘占地范围；与 buildingBlocked 同步维护）。 */
    private val buildingRecords = ArrayList<MapFootprintRecord>()

    /**
     * 单位邻近代价图 f（对齐 PathCostMap.buildUnitProximityCost 447-496）。
     * 静态单位半径+5 内 +6，半径+10 内 +6*0.333≈2；A* 按 getTileCost 136 行 f*10 计入代价。
     */
    private var proximityCost: IntArray? = null

    /**
     * 邻近代价单位来源回调（对齐 PathCostMap.buildUnitProximityCost 457 行 BaseUnit.bE 全量遍历）。
     * 由 Simulator 每 tick 注入当前世界单位；refreshProximityCost() 据此重建 f 图。
     */
    private var proximitySource: (() -> List<ProximityUnit>)? = null

    /** 按 movementType 惰性缓存的孤立连通组 id 图（对齐 PathCostMap.buildIsolatedGroups/fillConnectedGroup 240-299）。 */
    private val groupCache = HashMap<String, IntArray>()

    /** 注册（或覆盖）一个建筑占地矩形为阻挡；LAND/BUILDING 通行会查询，AIR 忽略。 */
    fun registerBuildingFootprint(rect: FootprintRect, movementType: String = "LAND") {
        registerBuildingFootprint(rect, movementType, label = "", isConstruction = false, team = null)
    }

    /**
     * 注册建筑占地（additive 重载）。
     * @param label 单位/对象名，供渲染与调试。
     * @param isConstruction 建造期占地（BUILDING 移动类型对应源码 getConstructionFootprint，430-434）。
     * @param team 所属队伍，-1 中立。
     */
    fun registerBuildingFootprint(
        rect: FootprintRect,
        movementType: String = "LAND",
        label: String = "",
        isConstruction: Boolean = false,
        team: Int? = null,
    ) {
        if (movementType.uppercase() == "AIR") return
        val arr = buildingBlocked ?: BooleanArray(widthTiles * heightTiles)
        for (cell in footprintCells(rect)) {
            arr[cell.second * widthTiles + cell.first] = true
        }
        buildingBlocked = arr
        buildingRecords.add(MapFootprintRecord(rect, label, movementType.uppercase(), isConstruction, team))
        invalidateDerivedCaches()
    }

    /** 清空所有已注册建筑 footprint（重新装载/重建代价图前调用，对齐 buildBuildingCost 416 行 e 数组重建）。 */
    fun clearBuildingFootprints() {
        buildingBlocked = null
        buildingRecords.clear()
        invalidateDerivedCaches()
    }

    /** 占地矩形内裁剪到地图边界的格坐标列表（对齐源码 437 行 isInBounds 判定）。 */
    fun footprintCells(rect: FootprintRect): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (row in rect.row0..rect.row1) {
            for (col in rect.col0..rect.col1) {
                if (inBounds(col, row)) out.add(col to row)
            }
        }
        return out
    }

    /** 当前已登记的建筑占地记录（只读快照，供 Renderer/Simulator 使用）。 */
    fun recordedFootprints(): List<MapFootprintRecord> = buildingRecords.toList()

    /** 该格是否被任一已登记占地覆盖（不区分通行类型；渲染/放置校验用）。 */
    fun occupiesFootprint(col: Int, row: Int): Boolean {
        if (!inBounds(col, row)) return false
        val arr = buildingBlocked ?: return false
        return arr[row * widthTiles + col]
    }

    /** footprint 变更后使依赖阻挡格的派生缓存（clearance 图、连通组图）失效重建。 */
    private fun invalidateDerivedCaches() {
        clearanceCache.clear()
        groupCache.clear()
    }

    /**
     * 批量注册建筑 footprint（对齐 PathCostMap.buildBuildingCost 422-443：遍历全量存活建筑，按 Rect a..c/b..d 写入阻挡）。
     * 先清空旧图再写入本次列表；AIR 跳过（418-419）。
     */
    fun registerBuildingFootprints(rects: List<FootprintRect>, movementType: String = "LAND") {
        clearBuildingFootprints()
        for (r in rects) registerBuildingFootprint(r, movementType)
    }

    /** 注入邻近代价单位来源；传 null 表示清空来源（refreshProximityCost 重建为空图）。 */
    fun setProximitySource(provider: (() -> List<ProximityUnit>)?) {
        proximitySource = provider
    }

    /** 用当前注入的来源回调重建邻近代价图（对齐 PathCostMap.buildUnitProximityCost 447-496）。 */
    fun refreshProximityCost() {
        val units = proximitySource?.invoke() ?: emptyList()
        buildProximityCost(units)
    }

    /** 某格所属连通组 id；阻挡格为 -1（对齐 fillConnectedGroup 272-274 行 sArr=-1）。出界返回 -1。 */
    fun groupAt(col: Int, row: Int, movementType: String = "LAND"): Int {
        if (!inBounds(col, row)) return -1
        val type = movementType.uppercase()
        if (type == "AIR") return 0
        return groupMapFor(type)[row * widthTiles + col]
    }

    /** 惰性构建连通组图（BFS 四邻域，对齐 fillConnectedGroup 286-295）。 */
    private fun groupMapFor(type: String): IntArray {
        groupCache[type]?.let { return it }
        val n = widthTiles * heightTiles
        val groups = IntArray(n)
        var next = 1
        for (row in 0 until heightTiles) {
            for (col in 0 until widthTiles) {
                val idx = row * widthTiles + col
                if (groups[idx] != 0) continue
                if (isHardBlockedTile(col, row, type)) {
                    groups[idx] = -1
                    continue
                }
                // BFS 填充连通组
                val queue = ArrayDeque<Int>()
                queue.add(idx)
                groups[idx] = next
                var size = 0
                val neighbors = arrayOf(intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1))
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    val cc = cur % widthTiles
                    val cr = cur / widthTiles
                    size++
                    for (d in neighbors) {
                        val nc = cc + d[0]
                        val nr = cr + d[1]
                        if (!inBounds(nc, nr)) continue
                        val ni = nr * widthTiles + nc
                        if (groups[ni] != 0 || isHardBlockedTile(nc, nr, type)) continue
                        groups[ni] = next
                        queue.add(ni)
                    }
                }
                if (size > 0) next++
            }
        }
        groupCache[type] = groups
        return groups
    }

    /** 某格是否被已注册建筑 footprint 占据；AIR/NONE 不视为阻挡。 */
    fun buildingFootprintBlockedAt(col: Int, row: Int, movementType: String = "LAND"): Boolean {
        if (!inBounds(col, row)) return true
        if (movementType.uppercase() == "AIR" || movementType.uppercase() == "NONE") return false
        val arr = buildingBlocked ?: return false
        return arr[row * widthTiles + col]
    }

    /** 某格邻近代代价（PathCostMap.f 数组；无可用时返回 0）。 */
    fun proximityCostAt(col: Int, row: Int): Int {
        val f = proximityCost ?: return 0
        if (!inBounds(col, row)) return 0
        return f[row * widthTiles + col]
    }

    /**
     * 重建单位邻近代价图（对齐 PathCostMap.buildUnitProximityCost 447-496）。
     * 过滤条件：存活、非建筑、静止、非树、非空中、未搭载、非潜水（460 行）。
     * 影响范围窗口 n：radius+10 < 10 → n=0；<20 → n=1；否则 n=2（467-471 行）。
     */
    fun buildProximityCost(units: List<ProximityUnit>) {
        val n = widthTiles * heightTiles
        val f = IntArray(n)
        for (u in units) {
            if (u.isBuilding || u.isAir || u.isTransported || u.isSubmerged || u.isTree || !u.isStatic || u.isDead) continue
            val inner = u.radius + 5f
            val outer = u.radius + 10f
            val window = when {
                outer < 10f -> 0
                outer < 20f -> 1
                else -> 2
            }
            for (dc in -window..window) {
                for (dr in -window..window) {
                    val nc = u.col + dc
                    val nr = u.row + dr
                    if (!inBounds(nc, nr)) continue
                    // 格中心到单位所在格中心的距离平方（476 行；单位位置按格中心近似）
                    val ux = u.col * tileWidth + tileWidth / 2f
                    val uy = u.row * tileHeight + tileHeight / 2f
                    val cc = nc * tileWidth + tileWidth / 2f
                    val cr = nr * tileHeight + tileHeight / 2f
                    val dx = cc - ux
                    val dy = cr - uy
                    val dsq = dx * dx + dy * dy
                    val idx = nr * widthTiles + nc
                    if (dsq < inner * inner) {
                        f[idx] += 6
                    } else if (dsq < outer * outer) {
                        f[idx] += 2
                    }
                }
            }
        }
        proximityCost = f
    }

    /**
     * 地图签名（对齐 PathCostMap.calculateMapSignature 307-319）。
     * 同一签名的地图可复用已构建代价图（PathEngine.setupMapCosts 180-187 的 checksum 复用判定）。
     */
    fun mapSignature(): Int {
        var sig = 0
        for (row in 0 until heightTiles) {
            for (col in 0 until widthTiles) {
                val p = groundPropsAt(col, row) ?: continue
                val flags = (if (p.isWater) 1 else 0) + (if (p.isCliff) 2 else 0) +
                    (if (p.hasLargeObject) 4 else 0) + (if (p.isLava) 8 else 0) +
                    (if (p.isWaterBridge) 16 else 0)
                sig += flags * (col + row)
            }
        }
        return sig
    }

    /**
     * 预热指定 movementType 的 clearance/代价图（对齐 PathEngine.setupMapCosts 197-209：
     * 装载时按类型批量构建，而非首次查询时惰性构建）。重复调用复用缓存。
     */
    fun warmupCostMaps(types: List<String> = listOf("LAND", "BUILDING", "AIR", "HOVER")) {
        for (type in types) {
            val t = type.uppercase()
            clearanceMapFor(t)
            // 地形/邻近代价图随注册数据惰性重建；此处触发邻近图默认空构建以固定缓存。
            if (proximityCost == null) buildProximityCost(emptyList())
        }
    }

    fun inBounds(col: Int, row: Int): Boolean = col >= 0 && row >= 0 && col < widthTiles && row < heightTiles

    /** gid 解析到 tileset 下标与 localId；gid==0 或未命中返回 null。入参应为清洗后 gid（低 29 位）。 */
    fun resolveGid(gid: Int): Pair<Int, Int>? {
        if (gid == 0) return null
        for (i in tilesets.indices) {
            if (gid >= tilesets[i].firstGid && gid <= lastGids[i]) {
                return i to (gid - tilesets[i].firstGid)
            }
        }
        return null
    }

    /** 从原始 gid（含翻转位）提取翻转标志与清洗后 gid（MapLayer.java:482-485）。 */
    fun resolveGidInfo(rawGid: Int): GidInfo? {
        if (rawGid == 0) return null
        val flipDiagonal = (rawGid and Int.MIN_VALUE) != 0
        val flipX = (rawGid and 0x40000000) != 0
        val flipY = (rawGid and 0x20000000) != 0
        val clean = rawGid and 0x1FFFFFFF
        if (clean == 0) return null
        return GidInfo(rawGid, clean, flipX, flipY, flipDiagonal)
    }

    /** 某格原始 gid（含翻转位）；无图层/出界返回 0。 */
    fun rawGidAt(layer: MapLayerData?, col: Int, row: Int): Int {
        if (layer == null || !inBounds(col, row)) return 0
        val idx = row * layer.width + col
        if (layer.rawTiles.isNotEmpty() && idx in layer.rawTiles.indices) return layer.rawTiles[idx]
        return layer.tiles.getOrElse(idx) { 0 }
    }

    /** 某格 gid 解析信息（含翻转标志）；无 tileset 命中返回 null。 */
    fun gidInfoAt(layer: MapLayerData?, col: Int, row: Int): GidInfo? =
        resolveGidInfo(rawGidAt(layer, col, row))

    private fun layerGid(layer: MapLayerData?, col: Int, row: Int): Int {
        if (layer == null || !inBounds(col, row)) return 0
        return layer.tiles[row * layer.width + col]
    }

    /** Ground 层某格的属性；内置地图直接返回逐格属性，TMX 地图按 gid 查 tileset。 */
    fun groundPropsAt(col: Int, row: Int): TileProps? {
        inlineGround?.let { if (inBounds(col, row)) return it[row * widthTiles + col] }
        return propsForGid(layerGid(groundLayer, col, row))
    }

    /** Items/Objects 层（pathing override）某格的属性（TileMap.java:1110：Items 或 Objects）。 */
    fun overridePropsAt(col: Int, row: Int): TileProps? {
        val layer = itemsLayer ?: objectsLayer
        return propsForGid(layerGid(layer, col, row))
    }

    /** PathingOverride 层某格属性（TileMap.java:1113-1115 groundOverlayLayer；PathCostMap.java:375-402 全覆盖地表代价）。 */
    fun groundOverlayPropsAt(col: Int, row: Int): TileProps? = propsForGid(layerGid(groundOverlayLayer, col, row))

    /**
     * 参与地形阻挡判定的有效地表属性：PathingOverride 层存在瓦片时覆盖 Ground 层（对齐 PathCostMap.java:375-402）；
     * 否则返回 Ground 层属性。内置地图返回逐格属性。
     */
    fun effectiveGroundPropsAt(col: Int, row: Int): TileProps? {
        if (inlineGround != null) {
            return if (inBounds(col, row)) inlineGround[row * widthTiles + col] else null
        }
        val overlay = groundOverlayPropsAt(col, row)
        if (overlay != null) return overlay
        return groundPropsAt(col, row)
    }

    /** 内置地形整图底色 ARGB；普通 TMX 地图返回 null（渲染器走贴图/默认网格分支）。 */
    fun terrainColorArgb(): Long? = terrainKind?.groundColor

    private fun propsForGid(gid: Int): TileProps? {
        val (ts, local) = resolveGid(gid) ?: return null
        return tilesets[ts].tileProps[local]
    }

    /** 世界坐标 -> 格坐标（对齐 TileMap.setCursorTileIndexFromWorldPoint：先乘 tileScale 再取整）。 */
    fun worldToTile(x: Float, y: Float): Pair<Int, Int> {
        val col = (x / tileWidth).toInt()
        val row = (y / tileHeight).toInt()
        return col.coerceIn(0, widthTiles - 1) to row.coerceIn(0, heightTiles - 1)
    }

    fun tileCenter(col: Int, row: Int): EnginePoint =
        EnginePoint(col * tileWidth + tileWidth / 2f, row * tileHeight + tileHeight / 2f)

    // region 通行判定（规则对齐 PathCostMap.buildTerrainCost / PathEngine.isTileBlocked）

    /** 该 movementType 能否走水。对应 buildTerrainCost 局部变量 z。 */
    private fun canWater(type: String): Boolean =
        type == "WATER" || type == "HOVER" || type == "OVER_CLIFF_WATER"

    /** 该 movementType 能否走崖。对应局部变量 z2。 */
    private fun canCliff(type: String): Boolean =
        type == "HOVER" || type == "OVER_CLIFF" || type == "OVER_CLIFF_WATER"

    /** 该 movementType 能否跨越树/大 Cliff 等大物体。对应局部变量 z3。 */
    private fun canLargeObject(type: String): Boolean =
        type == "OVER_CLIFF" || type == "OVER_CLIFF_WATER"

    /**
     * 地面通行判定（不含半径 clearance）。
     * movementType 取值：LAND / BUILDING / WATER / HOVER / AIR / OVER_CLIFF / OVER_CLIFF_WATER / NONE。
     * BUILDING 按陆地规则处理（建筑 placement 另有规则，不在本线路）。
     */
    fun isPassableAt(worldX: Float, worldY: Float, movementType: String, radius: Float = 0f): Boolean {
        val (col, row) = worldToTile(worldX, worldY)
        return isTilePassable(col, row, movementType.uppercase(), radius)
    }

    /** 圆形 footprint 通行判定（契约别名）：中心格地形可通行且 clearance 满足半径外延。语义同 isPassableAt。 */
    fun isCirclePassable(worldX: Float, worldY: Float, movementType: String, radius: Float): Boolean =
        isPassableAt(worldX, worldY, movementType, radius)

    /**
     * clearance 图查询（对齐 PathEngine.getClearanceAt，PathEngine.java:140-151）。
     * 出界返回 -1；AIR 恒返回 4；普通格返回到最近硬阻挡/边界的 Chebyshev 格距（上限 4）。
     */
    fun clearanceAt(col: Int, row: Int, movementType: String = "LAND"): Int {
        if (!inBounds(col, row)) return -1
        val type = movementType.uppercase()
        if (type == "AIR") return 4
        val map = clearanceMapFor(type)
        return map[row * widthTiles + col]
    }

    private fun isTilePassable(col: Int, row: Int, type: String, radius: Float): Boolean {
        if (!inBounds(col, row)) return false
        if (type == "AIR") return true
        if (type == "NONE") return false

        val ground = effectiveGroundPropsAt(col, row) ?: TileProps()
        val override = overridePropsAt(col, row)
        if (terrainBlocked(type, ground, override)) return false
        if (buildingFootprintBlockedAt(col, row, type)) return false

        // 半径 clearance 判定（对齐源码 clearance 图，而非旧版 Chebyshev 环扫描）：
        // 源码运行时位移阻挡只查目标格（OrderableUnit.applyPositionChange 992 行），
        // clearance 图用于寻路/目标点可到达性判定（PathfindingUtils.findPathObstacle 45 行）。
        // 这里按像素半径换算成格距（Chebyshev 口径与 clearance 图一致），要求中心格 clearance 达标。
        if (radius > 0f) {
            val tileRadius = kotlin.math.ceil(radius / minOf(tileWidth, tileHeight).toFloat()).toInt()
            if (tileRadius > 0 && clearanceAt(col, row, type) < tileRadius) return false
        }
        return true
    }

    /** 该格是否为硬阻挡（clearance 图用）：地形硬阻挡 + 已注册建筑 footprint；软阻挡 40 不算（PathCostMap.buildTerrainCost 366-372）。 */
    private fun isHardBlockedTile(col: Int, row: Int, type: String): Boolean {
        if (!inBounds(col, row)) return true
        if (type == "AIR" || type == "NONE") return false
        val ground = effectiveGroundPropsAt(col, row) ?: TileProps()
        val override = overridePropsAt(col, row)
        return terrainBlocked(type, ground, override) || buildingFootprintBlockedAt(col, row, type)
    }

    /** 惰性构建 clearance 图（8 邻域 Chebyshev 多源 BFS，上限 4；边界按阻挡处理，PathCostMap.java:106-120/208-236）。 */
    private fun clearanceMapFor(type: String): IntArray {
        clearanceCache[type]?.let { return it }
        val n = widthTiles * heightTiles
        val blocked = BooleanArray(n)
        for (row in 0 until heightTiles) {
            for (col in 0 until widthTiles) {
                blocked[row * widthTiles + col] = isHardBlockedTile(col, row, type)
            }
        }
        val clear = IntArray(n) { i -> if (blocked[i]) 0 else 4 }
        val queue = ArrayDeque<Int>()
        for (i in 0 until n) if (blocked[i]) queue.add(i)
        val dirs = arrayOf(-1, 0, 1)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val c = cur % widthTiles
            val r = cur / widthTiles
            val nd = clear[cur] + 1
            for (dc in dirs) {
                for (dr in dirs) {
                    if (dc == 0 && dr == 0) continue
                    val nc = c + dc
                    val nr = r + dr
                    if (!inBounds(nc, nr)) continue
                    val ni = nr * widthTiles + nc
                    if (blocked[ni]) continue
                    if (nd < clear[ni]) {
                        clear[ni] = nd
                        queue.add(ni)
                    }
                }
            }
        }
        // 地图外按阻挡处理（PathCostMap.java:113-120 在 -1 / w+1 处 fillClearanceAround；
        // 出界格距 = col+1 / row+1 / w-col / h-row，对齐 calculateClearanceAt 217-233 的出界判定）。
        for (row in 0 until heightTiles) {
            for (col in 0 until widthTiles) {
                val boundaryDist = minOf(col + 1, row + 1, widthTiles - col, heightTiles - row)
                val i = row * widthTiles + col
                if (boundaryDist < clear[i]) clear[i] = boundaryDist
            }
        }
        clearanceCache[type] = clear
        return clear
    }

    /** 软阻挡通行代价（0 或 small-rock=40）；硬阻挡返回 -1（PathCostMap.buildTerrainCost 366-372）。 */
    private fun tileCost(type: String, col: Int, row: Int): Float {
        if (!inBounds(col, row)) return -1f
        val ground = effectiveGroundPropsAt(col, row) ?: TileProps()
        val override = overridePropsAt(col, row)
        // 源码 366-372：override 阻挡等级优先于 ground（override 非 0 时覆盖 ground 等级）。
        val overrideLevel = override?.movementBlockLevel?.coerceAtLeast(0) ?: 0
        val cost = if (overrideLevel != 0) overrideLevel else ground.movementBlockLevel.coerceAtLeast(0)
        return cost.toFloat()
    }

    /** 纯地形阻挡规则（对齐 PathCostMap.buildTerrainCost 336-372 行）。 */
    private fun terrainBlocked(type: String, p: TileProps, o: TileProps?): Boolean {
        if (p.isLava) return true                                   // 岩浆任何地面单位不可过
        if (p.isWater && !canWater(type)) return true              // 水：非水/悬浮/跨崖水单位不可过
        if (p.isCliff && !canCliff(type)) return true              // 崖：非悬浮/跨崖单位不可过
        if (p.hasLargeObject && !canLargeObject(type)) return true  // 树/大Cliff：仅 OVER_CLIFF 类可过
        if (type == "WATER" && !p.isWater && !p.isWaterBridge) return true // 水单位只能走水/桥
        if (o != null) {
            if (type == "LAND" && o.isResourcePool) return true    // 资源点陆地单位不可踏入
            if (o.hasLargeObject && !canLargeObject(type)) return true
            if (o.movementBlockLevel == -1) return true
        }
        if (p.movementBlockLevel == -1) return true                 // large-rock/block-land 全挡
        return false
    }

    /** 地表种类判定（按 Ground 层属性；属性缺失时用 tileset 名/图片名兜底判水/岩浆）。 */
    fun groundKindAt(worldX: Float, worldY: Float): GroundKind {
        val (col, row) = worldToTile(worldX, worldY)
        if (!inBounds(col, row)) return GroundKind.BLOCKED
        val props = groundPropsAt(col, row) ?: return GroundKind.LAND
        return kindOf(props)
    }

    private fun kindOf(p: TileProps): GroundKind = when {
        p.isLava -> GroundKind.LAVA
        p.movementBlockLevel == -1 -> GroundKind.BLOCKED
        p.isWaterBridge -> GroundKind.BRIDGE
        p.isWater -> GroundKind.WATER
        p.isCliff || p.hasLargeObject -> GroundKind.CLIFF
        else -> GroundKind.LAND
    }

    /** 静态硬阻挡（不区分 movementType）：岩浆、崖、大物体、水、-1 阻挡等级。 */
    fun isBlockingAt(worldX: Float, worldY: Float): Boolean {
        val (col, row) = worldToTile(worldX, worldY)
        if (!inBounds(col, row)) return true
        val p = groundPropsAt(col, row) ?: return false
        val o = overridePropsAt(col, row)
        return p.isLava || p.isCliff || p.hasLargeObject || p.isWater ||
            p.movementBlockLevel == -1 || (o != null && o.movementBlockLevel == -1)
    }

    /** 阻挡等级（对齐 MapTile movementBlockLevel）：0 可通行；40 软阻挡（small-rock，降 clearance）；-1 硬阻挡。 */
    fun blockLevelAt(worldX: Float, worldY: Float): Int {
        val (col, row) = worldToTile(worldX, worldY)
        if (!inBounds(col, row)) return -1
        val o = overridePropsAt(col, row)
        if (o != null && o.movementBlockLevel != 0) return o.movementBlockLevel
        return groundPropsAt(col, row)?.movementBlockLevel ?: 0
    }

    // endregion

    // region 寻路（8 邻域 A*，对齐 PathSolver：对角拐角双角检查、正交 10 / 对角 14）

    /**
     * 网格 A* 寻路（对齐 PathSolver.solvePath 267-605）：双邻接前端（start/goal 两侧 open list 语义）、
     * 每侧 visited/closed 世代标记、孤立连通组门禁、8 邻域方向切换代价、邻近代价惩罚、路径平滑。
     * 返回世界坐标途经点（起点格中心 → 终点格中心，含两端）；到不了返回空列表。
     * 起点/终点在不可通行格时：在周边 25 格环内就近找可达格（对齐 PathSolver fakeEnd 策略）；
     * 全局没有任何可达格时返回空列表。
     */
    fun findPath(
        startX: Float,
        startY: Float,
        goalX: Float,
        goalY: Float,
        movementType: String,
        radius: Float = 0f,
    ): List<EnginePoint> {
        val type = movementType.uppercase()
        if (type == "AIR") {
            // 飞行单位全通：直线两点直达（原版 AIR 不做网格寻路）。
            return listOf(EnginePoint(startX, startY), EnginePoint(goalX, goalY))
        }
        val (sc, sr) = worldToTile(startX, startY)
        val (gc, gr) = worldToTile(goalX, goalY)

        val startTile = nearestPassableTile(sc, sr, type, radius, maxRing = 25) ?: return emptyList()
        val goalTile = nearestPassableTile(gc, gr, type, radius, maxRing = 25)
            ?: nearestPassableTile(gc, gr, type, radius, maxRing = widthTiles.coerceAtMost(heightTiles))
            ?: return emptyList()

        // 孤立连通组门禁：起终点不在同一连通组则不可达（PathSolver 316-372 行 e 数组组号比对）。
        if (groupAt(startTile.first, startTile.second, type) != groupAt(goalTile.first, goalTile.second, type)) {
            return emptyList()
        }

        val openStart = java.util.PriorityQueue<PathNode>(compareBy { it.f })
        val openGoal = java.util.PriorityQueue<PathNode>(compareBy { it.f })
        val cameFromStart = HashMap<Long, Long>()
        val cameFromGoal = HashMap<Long, Long>()
        val gStart = HashMap<Long, Float>()
        val gGoal = HashMap<Long, Float>()
        val closedStart = HashSet<Long>()
        val closedGoal = HashSet<Long>()
        val startKey = key(startTile.first, startTile.second)
        val goalKey = key(goalTile.first, goalTile.second)
        openStart.add(PathNode(startTile.first, startTile.second, 0f, heuristic(startTile.first, startTile.second, goalTile.first, goalTile.second)))
        gStart[startKey] = 0f
        openGoal.add(PathNode(goalTile.first, goalTile.second, 0f, heuristic(goalTile.first, goalTile.second, startTile.first, startTile.second)))
        gGoal[goalKey] = 0f

        // 方向编码 0..7，与 dirs 顺序一致（PathPoint.getDirection 8 向）。
        val dirs = arrayOf(
            intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(0, 1), intArrayOf(-1, 1),
            intArrayOf(-1, 0), intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1),
        )

        var meetKey: Long? = null
        var bestMeet = Float.MAX_VALUE

        fun expand(
            open: java.util.PriorityQueue<PathNode>,
            gScore: HashMap<Long, Float>,
            cameFrom: HashMap<Long, Long>,
            closed: HashSet<Long>,
            otherG: HashMap<Long, Float>,
            otherOpen: java.util.PriorityQueue<PathNode>,
            towardGoal: Pair<Int, Int>,
            otherSide: String,
        ): Long? {
            val cur = open.poll() ?: return null
            val curKey = key(cur.col, cur.row)
            if (closed.contains(curKey)) return null
            closed.add(curKey)
            val curG = gScore[curKey] ?: return null
            if (otherG.containsKey(curKey)) {
                val total = curG + (otherG[curKey] ?: 0f)
                if (total < bestMeet) {
                    bestMeet = total
                    meetKey = curKey
                }
            }
            val parentDir = cameFrom[curKey]?.let {
                val pc = (it shr 32).toInt(); val pr = it.toInt()
                directionOf(pc, pr, cur.col, cur.row)
            } ?: -1
            for (dir in dirs.indices) {
                val d = dirs[dir]
                val nc = cur.col + d[0]
                val nr = cur.row + d[1]
                if (!inBounds(nc, nr)) continue
                val diagonal = d[0] != 0 && d[1] != 0
                if (diagonal) {
                    // 对角移动要求两个正交拐角格均可通行（PathSolver 579-581 行）。
                    if (!isTilePassable(cur.col, nr, type, radius) || !isTilePassable(nc, cur.row, type, radius)) continue
                }
                if (!isTilePassable(nc, nr, type, radius)) continue
                // 步代价（PathSolver 582/584：正交 10 / 对角 14 + 地形 +1 基础；586-591 方向切换代价；
                // 593-595 邻近代价惩罚 (4-f)*n6；596-598 低 clearance 惩罚 100）。
                var step = (if (diagonal) 14f else 10f) + 1f + tileCost(type, nc, nr)
                if (parentDir >= 0 && parentDir != dir) step += directionChangeCost(parentDir, dir).toFloat()
                val fVal = proximityCostAt(nc, nr)
                step += (4 - fVal) * 10f
                val ng = curG + step
                val nKey = key(nc, nr)
                if (ng < (gScore[nKey] ?: Float.MAX_VALUE)) {
                    gScore[nKey] = ng
                    cameFrom[nKey] = curKey
                    val h = heuristic(nc, nr, towardGoal.first, towardGoal.second)
                    open.add(PathNode(nc, nr, ng, ng + h))
                }
            }
            return null
        }

        // 交替扩展两端 open list（对齐 PathSolver o/p 双列表）；任一侧耗尽即停。
        var safety = widthTiles * heightTiles
        while ((openStart.isNotEmpty() || openGoal.isNotEmpty()) && safety-- > 0) {
            if (openStart.isNotEmpty()) {
                expand(openStart, gStart, cameFromStart, closedStart, gGoal, openGoal, goalTile, "goal")
            }
            if (openGoal.isNotEmpty()) {
                expand(openGoal, gGoal, cameFromGoal, closedGoal, gStart, openStart, startTile, "start")
            }
            if (meetKey != null && bestMeet < Float.MAX_VALUE) break
        }

        val meeting = meetKey ?: run {
            // 未在两侧交汇（目标恰在起点侧连通图内）：回退单端回溯到目标格。
            if (gStart.containsKey(goalKey)) goalKey else return emptyList()
        }

        // 拼接 start → meeting + meeting → goal 两段路径。
        val pathTile = ArrayList<Pair<Int, Int>>()
        var cur: Long? = meeting
        while (cur != null) {
            val c = (cur shr 32).toInt(); val r = cur.toInt()
            pathTile.add(c to r)
            cur = cameFromStart[cur]
        }
        pathTile.reverse()
        cur = cameFromGoal[meeting]
        val tail = ArrayList<Pair<Int, Int>>()
        while (cur != null) {
            val c = (cur shr 32).toInt(); val r = cur.toInt()
            tail.add(c to r)
            cur = cameFromGoal[cur]
        }
        pathTile.addAll(tail)

        val smoothed = smoothPath(pathTile, type, radius)
        return smoothed.map { tileCenter(it.first, it.second) }
    }

    /** 方向编码：从父格到当前格的 8 向索引。 */
    private fun directionOf(pc: Int, pr: Int, cc: Int, cr: Int): Int {
        val dc = cc - pc
        val dr = cr - pr
        return when {
            dc == 1 && dr == 0 -> 0
            dc == 1 && dr == 1 -> 1
            dc == 0 && dr == 1 -> 2
            dc == -1 && dr == 1 -> 3
            dc == -1 && dr == 0 -> 4
            dc == -1 && dr == -1 -> 5
            dc == 0 && dr == -1 -> 6
            dc == 1 && dr == -1 -> 7
            else -> 0
        }
    }

    /** 方向切换代价（PathSolver.directionChangeCost 228-243）：转向 1 位 4，2 位 21，≥3 位 25。 */
    private fun directionChangeCost(a: Int, b: Int): Int {
        if (a == b) return 0
        var diff = kotlin.math.abs(a - b)
        if (diff > 4) diff = 8 - diff
        return when (diff) { 1 -> 4; 2 -> 21; else -> 25 }
    }

    /** 路径平滑：贪心拉直可直线通行的段（waypoint 简化，对齐 PathEngine 路径后处理语义）。 */
    private fun smoothPath(path: List<Pair<Int, Int>>, type: String, radius: Float): List<Pair<Int, Int>> {
        if (path.size <= 2) return path
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        out.add(path[0])
        while (i < path.size - 1) {
            var j = path.size - 1
            while (j > i + 1 && !lineOfSight(path[i], path[j], type, radius)) j--
            out.add(path[j])
            i = j
        }
        return out
    }

    /** 两格之间 Bresenham 采样，中间格全部可通行则视为直线可达。 */
    private fun lineOfSight(a: Pair<Int, Int>, b: Pair<Int, Int>, type: String, radius: Float): Boolean {
        var c0 = a.first; var r0 = a.second
        val c1 = b.first; val r1 = b.second
        val dc = kotlin.math.abs(c1 - c0); val dr = kotlin.math.abs(r1 - r0)
        val stepC = if (c1 > c0) 1 else -1
        val stepR = if (r1 > r0) 1 else -1
        var err = dc - dr
        while (true) {
            if (!isTilePassable(c0, r0, type, radius)) return false
            if (c0 == c1 && r0 == r1) break
            val e2 = 2 * err
            if (e2 > -dr) { err -= dr; c0 += stepC }
            if (e2 < dc) { err += dc; r0 += stepR }
        }
        return true
    }

    private fun heuristic(c: Int, r: Int, g: Int, h: Int): Float {
        val dx = kotlin.math.abs(c - g)
        val dy = kotlin.math.abs(r - h)
        return 14f * kotlin.math.max(dx, dy) + 4f * kotlin.math.min(dx, dy)
    }

    private fun key(col: Int, row: Int): Long = (col.toLong() shl 32) or (row.toLong() and 0xFFFFFFFFL)

    private fun nearestPassableTile(col: Int, row: Int, type: String, radius: Float, maxRing: Int): Pair<Int, Int>? {
        if (inBounds(col, row) && isTilePassable(col, row, type, radius)) return col to row
        for (ring in 1..maxRing) {
            var found: Pair<Int, Int>? = null
            var bestDist = Float.MAX_VALUE
            for (dc in -ring..ring) {
                for (dr in -ring..ring) {
                    if (kotlin.math.max(kotlin.math.abs(dc), kotlin.math.abs(dr)) != ring) continue
                    val nc = col + dc
                    val nr = row + dr
                    if (!inBounds(nc, nr)) continue
                    if (!isTilePassable(nc, nr, type, radius)) continue
                    val dist = (dc * dc + dr * dr).toFloat()
                    if (dist < bestDist) {
                        bestDist = dist
                        found = nc to nr
                    }
                }
            }
            if (found != null) return found
        }
        return null
    }

    private data class PathNode(val col: Int, val row: Int, val g: Float, val f: Float)

    // endregion
}

/** TMX/TSX 装载器。 */
object EngineMapLoader {

    /**
     * 解析 tmx 文本。
     * @param tmxText   tmx 文件内容。
     * @param mapDir    tmx 所在目录（外部 tsx 兜底查找），可为空。
     * @param tilesetDir tilesets 根目录（外部 tsx 主查找目录），可为空。
     */
    fun parse(tmxText: String, mapDir: File?, tilesetDir: File?): EngineMapLoadResult {
        val warnings = mutableListOf<String>()
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val builder = factory.newDocumentBuilder()
        // 去掉 BOM / 前导空白与 XML 声明，避免声明前存在空白时 Xerces 报「处理指令目标 xml 不允许」。
        val xml = tmxText.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .replaceFirst(Regex("^<\\?xml[^>]*\\?>\\s*"), "")
        val doc = builder.parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        val mapEl = doc.documentElement

        val width = mapEl.intAttr("width", 0)
        val height = mapEl.intAttr("height", 0)
        val tileWidth = mapEl.intAttr("tilewidth", 20)
        val tileHeight = mapEl.intAttr("tileheight", 20)

        // 1) tilesets
        val tilesetEls = mapEl.getElementsByTagName("tileset")
        val tilesets = ArrayList<TilesetInfo>()
        for (i in 0 until tilesetEls.length) {
            val tsEl = tilesetEls.item(i) as Element
            try {
                tilesets.add(parseTileset(tsEl, mapDir, tilesetDir, warnings))
            } catch (e: Exception) {
                warnings.add("tileset 装载失败 firstgid=${tsEl.getAttribute("firstgid")}: ${e.message}")
            }
        }

        // 2) layers
        val layers = ArrayList<MapLayerData>()
        val units = ArrayList<MapUnitSpawn>()
        val layerEls = mapEl.getElementsByTagName("layer")
        for (i in 0 until layerEls.length) {
            val el = layerEls.item(i) as Element
            val layer = parseLayer(el, i, warnings)
            layers.add(layer)
            if (layer.isUnitsLayer) {
                extractUnitsFromLayer(layer, tilesets, tileWidth, tileHeight, units, warnings)
            }
        }
        // 源码 TileMap.java:1117-1119：缺少 Ground 层时抛 MapLoadException；这里降级为警告（引擎仍可解析其余结构）。
        if (layers.none { it.isGroundLayer }) {
            warnings.add("地图缺少 Ground 层")
        }

        // 3) objectgroups（对齐 TileMap 1135-1140 / MapObjectLayer 44-68）
        val objects = ArrayList<MapObject>()
        val objectInfos = ArrayList<MapObjectInfo>()
        val objGroupEls = mapEl.getElementsByTagName("objectgroup")
        for (i in 0 until objGroupEls.length) {
            val groupEl = objGroupEls.item(i) as Element
            val layerName = groupEl.getAttribute("name")
            val objEls = groupEl.getElementsByTagName("object")
            for (j in 0 until objEls.length) {
                val info = parseObject(objEls.item(j) as Element, layerName, j, tilesets)
                objectInfos.add(info)
                objects.add(
                    MapObject(info.name, info.type, info.x, info.y, info.width, info.height, info.properties)
                )
            }
        }
        // objectgroup 里的单位对象（带 unit/customUnit + team）也记入出生列表（MapObject.java:155-225）。
        for (obj in objectInfos) {
            val unit = obj.prop("unit")
            val custom = obj.prop("customUnit")
            if (unit == null && custom == null) continue
            val team = parseTeam(obj.prop("team"))
            if (team == TeamMissing) {
                warnings.add("单位对象缺少 team: ${obj.name}")
                continue
            }
            val tileX = (obj.x / tileWidth).toInt()
            val tileY = (obj.y / tileHeight).toInt()
            units.add(
                MapUnitSpawn(
                    unitName = unit,
                    customUnit = custom,
                    team = team,
                    type = obj.prop("type"),
                    tileX = tileX,
                    tileY = tileY,
                    worldX = obj.x,
                    worldY = obj.y,
                    randomRotate = obj.prop("randomRotate") != null,
                    isBuilder = "builder".equals(unit, ignoreCase = true) || "builder".equals(custom, ignoreCase = true),
                    isCommandCenter = "commandCenter".equals(unit, ignoreCase = true) || "commandCenter".equals(custom, ignoreCase = true),
                )
            )
        }

        val map = EngineMap(
            widthTiles = width,
            heightTiles = height,
            tileWidth = tileWidth,
            tileHeight = tileHeight,
            tilesets = tilesets,
            layers = layers,
            units = units,
            objects = objects,
            objectInfos = objectInfos,
            mapDir = mapDir,
            tilesetDir = tilesetDir,
        )
        return EngineMapLoadResult(map, warnings)
    }

    // region tileset 解析

    private fun parseTileset(
        tsEl: Element,
        mapDir: File?,
        tilesetDir: File?,
        warnings: MutableList<String>,
    ): TilesetInfo {
        val firstGid = tsEl.intAttr("firstgid", 0)
        var name = tsEl.getAttribute("name")
        var imageSource = ""
        var imageWidth = 0
        var imageHeight = 0
        var tileWidth = tsEl.intAttr("tilewidth", 20)
        var tileHeight = tsEl.intAttr("tileheight", 20)
        val spacing = tsEl.intAttr("spacing", 0)
        val margin = tsEl.intAttr("margin", 0)
        var columns = tsEl.intAttr("columns", 0)
        var tileCount = tsEl.intAttr("tilecount", 0)
        val tileProps = HashMap<Int, TileProps>()
        val rawProps = HashMap<Int, Map<String, String>>()

        // 外部 tsx：source 指向 .tsx，内部 image / tile 属性以 tsx 文件为准（Tileset 构造器行为）。
        val source = tsEl.getAttribute("source")
        var tsxEl: Element? = null
        if (!source.isNullOrEmpty()) {
            val tsxFile = resolveTsx(source, mapDir, tilesetDir)
            if (tsxFile != null && tsxFile.isFile) {
                try {
                    val factory = DocumentBuilderFactory.newInstance()
                    val b = factory.newDocumentBuilder()
                    // 注意：DocumentBuilder.parse(String) 会把字符串当 URI，这里必须传字节流
                    tsxEl = b.parse(ByteArrayInputStream(tsxFile.readText(Charsets.UTF_8).toByteArray(Charsets.UTF_8))).documentElement
                } catch (e: Exception) {
                    warnings.add("外部 tsx 解析失败 $source: ${e.message}")
                }
            } else {
                warnings.add("外部 tsx 未找到: $source")
            }
        }
        val effective = tsxEl ?: tsEl

        if (name.isEmpty()) name = effective.getAttribute("name")
        if (effective.hasAttribute("tilewidth")) tileWidth = effective.intAttr("tilewidth", tileWidth)
        if (effective.hasAttribute("tileheight")) tileHeight = effective.intAttr("tileheight", tileHeight)
        if (effective.hasAttribute("columns")) columns = effective.intAttr("columns", columns)
        if (effective.hasAttribute("tilecount")) tileCount = effective.intAttr("tilecount", tileCount)

        val imageEls = effective.getElementsByTagName("image")
        if (imageEls.length > 0) {
            val img = imageEls.item(0) as Element
            imageSource = img.getAttribute("source")
            imageWidth = img.intAttr("width", 0)
            imageHeight = img.intAttr("height", 0)
        }

        val tileEls = effective.getElementsByTagName("tile")
        for (i in 0 until tileEls.length) {
            val tileEl = tileEls.item(i) as Element
            val localId = tileEl.intAttr("id", -1)
            if (localId < 0) continue
            val props = parseProperties(tileEl)
            rawProps[localId] = props
            tileProps[localId] = props.toTileProps(name, imageSource)
        }

        // Tileset 级属性（Tileset.java:227-247 embedded_png）；只取 tileset 自身 <properties> 子节点，不含 per-tile 瓦片属性。
        val tsPropsEl = effective.getElementsByTagName("properties").item(0) as? Element
        val tsProps = tsPropsEl?.let { parseProperties(it) } ?: emptyMap()
        val embeddedPng = tsProps.entries.firstOrNull { it.key.equals("embedded_png", ignoreCase = true) }?.value
        val imageKey = File(imageSource).name
        // Tileset.java:290-292：含 unit/customUnit 的 tileset 标记 containsUnits。
        val containsUnits = rawProps.values.any {
            it.containsKey("unit") || it.containsKey("customUnit")
        }

        return TilesetInfo(
            firstGid = firstGid,
            name = name,
            tileWidth = tileWidth,
            tileHeight = tileHeight,
            spacing = spacing,
            margin = margin,
            columns = columns,
            tileCount = tileCount,
            imageSource = imageSource,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            tileProps = tileProps,
            rawProps = rawProps,
            imageKey = imageKey,
            containsUnits = containsUnits,
            embeddedBase64 = embeddedPng,
        )
    }

    /** 外部 tsx 查找顺序：tilesetDir/source -> mapDir/source -> tilesetDir 下按文件名在 terrain/ridges 子目录兜底。 */
    private fun resolveTsx(source: String, mapDir: File?, tilesetDir: File?): File? {
        val candidates = ArrayList<File>()
        if (tilesetDir != null) candidates.add(File(tilesetDir, source))
        if (mapDir != null) candidates.add(File(mapDir, source))
        val fileName = File(source).name
        if (tilesetDir != null) {
            candidates.add(File(tilesetDir, fileName))
            candidates.add(File(tilesetDir, "terrain" + File.separator + fileName))
            candidates.add(File(tilesetDir, "ridges" + File.separator + fileName))
        }
        return candidates.firstOrNull { it.isFile }
    }

    // endregion

    // region layer 解析

    private fun parseLayer(
        layerEl: Element,
        layerIndex: Int,
        warnings: MutableList<String>,
    ): MapLayerData {
        val name = layerEl.getAttribute("name")
        val lower = name.lowercase()
        val width = layerEl.intAttr("width", 0)
        val height = layerEl.intAttr("height", 0)
        val opacity = layerEl.floatAttr("opacity", 1f)

        val isGround = lower == "ground"
        val isItems = lower.contains("items")
        val isObjects = lower == "objects"
        val isGroundOverlay = lower == "pathingoverride"
        val isUnits = lower == "units"
        val isSet = lower == "set" || lower == "set-disabled" || opacity == 0f
        val isGroundDetails = lower == "grounddetails"
        val isGroundDetails2 = lower == "grounddetails2"
        val isDisabledSet = lower == "set" || lower == "set-disabled"
        // MapLayer.java:424-429：Ground / Items / grounddetails 为地形层。
        val isTerrain = isGround || isItems || isGroundDetails
        val layerProps = parseProperties(layerEl)

        val tiles = IntArray(width * height)
        val rawTiles = IntArray(width * height)
        val dataEl = layerEl.getElementsByTagName("data").item(0) as? Element
        if (dataEl != null) {
            try {
                decodeLayerData(dataEl, width, height, tiles, rawTiles)
            } catch (e: Exception) {
                warnings.add("层 [$name] 数据解码失败: ${e.message}")
            }
        } else {
            warnings.add("层 [$name] 缺少 <data> 元素")
        }

        return MapLayerData(
            name = name,
            width = width,
            height = height,
            tiles = tiles,
            isGroundLayer = isGround,
            isItemsLayer = isItems,
            isUnitsLayer = isUnits,
            isSetLayer = isSet,
            isObjectsLayer = isObjects,
            isGroundOverlayLayer = isGroundOverlay,
            rawTiles = rawTiles,
            layerIndex = layerIndex,
            properties = layerProps,
            isGroundDetailsLayer = isGroundDetails,
            isGroundDetails2Layer = isGroundDetails2,
            isTerrainLayer = isTerrain,
            isDisabledSetLayer = isDisabledSet,
        )
    }

    /** 解码层数据：base64(+gzip/zlib/无压缩)、CSV、XML tile 节点（对齐 MapLayer.decodeCompressedBase64Stream）。 */
    private fun decodeLayerData(dataEl: Element, width: Int, height: Int, tiles: IntArray, rawTiles: IntArray) {
        val encoding = dataEl.getAttribute("encoding").lowercase()
        val compression = dataEl.getAttribute("compression").lowercase()
        val text = dataEl.textContent.trim()

        when {
            encoding == "base64" -> {
                val raw = Base64.getDecoder().decode(text.replace(Regex("\\s"), ""))
                val stream = when (compression) {
                    "gzip" -> GZIPInputStream(ByteArrayInputStream(raw))
                    "zlib" -> InflaterInputStream(ByteArrayInputStream(raw))
                    else -> ByteArrayInputStream(raw)
                }
                val bytes = stream.readBytes()
                val count = width * height
                for (i in 0 until count) {
                    val o = i * 4
                    // Tiled gid 为小端 4 字节（对齐 MapLayer.parseTileDataStream 477-480 行）。
                    val gid = if (o + 3 < bytes.size) {
                        (bytes[o].toInt() and 255) or
                            ((bytes[o + 1].toInt() and 255) shl 8) or
                            ((bytes[o + 2].toInt() and 255) shl 16) or
                            ((bytes[o + 3].toInt() and 255) shl 24)
                    } else 0
                    rawTiles[i] = gid
                    tiles[i] = gid and 0x1FFFFFFF // 去翻转标志位（MapLayer.parseTileDataStream 485 行）
                }
            }
            encoding == "csv" || encoding.isEmpty() -> {
                if (encoding == "csv") {
                    val parts = text.split(",")
                    for (i in tiles.indices) {
                        val gid = parts.getOrNull(i)?.trim()?.toIntOrNull() ?: 0
                        rawTiles[i] = gid
                        tiles[i] = gid and 0x1FFFFFFF
                    }
                } else {
                    // XML tile 节点：<tile x=".." y=".." gid=".."/>
                    val tileEls = dataEl.getElementsByTagName("tile")
                    for (j in 0 until tileEls.length) {
                        val t = tileEls.item(j) as Element
                        val x = t.intAttr("x", 0)
                        val y = t.intAttr("y", 0)
                        val gid = t.intAttr("gid", 0)
                        if (x in 0 until width && y in 0 until height) {
                            rawTiles[y * width + x] = gid
                            tiles[y * width + x] = gid and 0x1FFFFFFF
                        }
                    }
                }
            }
            else -> throw IllegalArgumentException("不支持的层编码: $encoding")
        }
    }

    private fun extractUnitsFromLayer(
        layer: MapLayerData,
        tilesets: List<TilesetInfo>,
        tileWidth: Int,
        tileHeight: Int,
        out: ArrayList<MapUnitSpawn>,
        warnings: MutableList<String>,
    ) {
        for (row in 0 until layer.height) {
            for (col in 0 until layer.width) {
                val gid = layer.tiles[row * layer.width + col]
                if (gid == 0) continue
                val info = resolveGidLocal(tilesets, gid) ?: continue
                val props = tilesets[info.first].rawProps[info.second] ?: continue
                val unit = props["unit"]
                val custom = props["customUnit"]
                if (unit == null && custom == null) continue
                val team = parseTeam(props["team"])
                if (team == TeamMissing) {
                    warnings.add("Units 层 $col,$row 单位缺少 team: ${unit ?: custom}")
                    continue
                }
                // 对齐 MapTile.createTile：posX = cursorTileX + getTileOffsetX()，默认 offset = 半格（BaseUnit.getTileOffsetX）。
                out.add(
                    MapUnitSpawn(
                        unitName = unit,
                        customUnit = custom,
                        team = team,
                        type = props["type"],
                        tileX = col,
                        tileY = row,
                        worldX = col * tileWidth + tileWidth / 2f,
                        worldY = row * tileHeight + tileHeight / 2f,
                        randomRotate = props["randomRotate"] != null,
                        isBuilder = "builder".equals(unit, ignoreCase = true) || "builder".equals(custom, ignoreCase = true),
                        isCommandCenter = "commandCenter".equals(unit, ignoreCase = true) || "commandCenter".equals(custom, ignoreCase = true),
                    )
                )
            }
        }
    }

    private fun resolveGidLocal(tilesets: List<TilesetInfo>, gid: Int): Pair<Int, Int>? {
        if (gid == 0) return null
        for (i in tilesets.indices) {
            val nextFirst = if (i + 1 < tilesets.size) tilesets[i + 1].firstGid else Int.MAX_VALUE
            if (gid >= tilesets[i].firstGid && gid < nextFirst) return i to (gid - tilesets[i].firstGid)
        }
        return null
    }

    /** 解析单个 TMX 对象（对齐 MapObject.java:89-140），并按源码分类为 MapObjectKind。 */
    private fun parseObject(
        objEl: Element,
        layerName: String,
        index: Int,
        tilesets: List<TilesetInfo>,
    ): MapObjectInfo {
        val name = objEl.getAttribute("name")
        val type = objEl.getAttribute("type").ifEmpty { null }
        val x = objEl.floatAttr("x", 0f)
        val y = objEl.floatAttr("y", 0f)
        val width = objEl.floatAttr("width", 0f)
        val height = objEl.floatAttr("height", 0f)
        // 源码 103-105 行：rotation 属性读入后减 90°；这里保留原始角度供调用方换算。
        val rotation = objEl.floatAttr("rotation", 0f)
        val props = parseProperties(objEl)
        // MapObject.java:112-115：对象内嵌 <image source>。
        val imageEl = objEl.getElementsByTagName("image").item(0) as? Element
        val imageSource = imageEl?.getAttribute("source")?.ifEmpty { null }
        val rawGid = if (objEl.hasAttribute("gid")) objEl.intAttr("gid", -1) else -1
        val cleanGid = if (rawGid > 0) rawGid and 0x1FFFFFFF else -1
        val (tilesetIndex, tileIndex) = if (cleanGid > 0) {
            val hit = resolveGidLocal(tilesets, cleanGid)
            (hit?.first ?: -1) to (hit?.second ?: -1)
        } else -1 to -1

        val kind = when {
            name.equals("map_info", ignoreCase = true) -> MapObjectKind.MAP_INFO
            type != null && type.equals("team_info", ignoreCase = true) -> MapObjectKind.TEAM_INFO
            props.containsKey("unit") || props.containsKey("customUnit") -> MapObjectKind.UNIT
            type != null && type.equals("objective", ignoreCase = true) -> MapObjectKind.OBJECTIVE
            else -> MapObjectKind.TRIGGER
        }
        return MapObjectInfo(
            index = index,
            name = name,
            normalizedName = name.trim().lowercase(),
            type = type,
            layerName = layerName,
            x = x,
            y = y,
            width = width,
            height = height,
            rotation = rotation,
            properties = props,
            gid = rawGid,
            tilesetIndex = tilesetIndex,
            tileIndex = tileIndex,
            kind = kind,
            imageSource = imageSource,
        )
    }

    // endregion

    // region 属性解析

    private fun parseProperties(el: Element): Map<String, String> {
        val props = HashMap<String, String>()
        val propEls = el.getElementsByTagName("property")
        for (i in 0 until propEls.length) {
            val p = propEls.item(i) as Element
            val key = p.getAttribute("name")
            if (key.isEmpty()) continue
            val value = if (p.hasAttribute("value")) p.getAttribute("value") else p.textContent.trim()
            props[key] = value
        }
        return props
    }

    /** 属性表 -> TileProps。
     * 兜底（原版 MapTile.createTile 本身只认属性；此处仅对纯水面/纯岩浆 tileset 按名/图片名补标志位，
     * 混合 ridge tileset 名（如 "Ice ShallowWater - Ridge"）不参与兜底，避免整集误判为水域）。 */
    private fun Map<String, String>.toTileProps(tsName: String, imageSource: String): TileProps {
        val has: (String) -> Boolean = { containsKey(it) }
        val nameLower = tsName.trim().lowercase()
        val imgName = File(imageSource).name.lowercase()
        val pureWaterName = nameLower in setOf("water", "shallow water", "deep water")
        val pureWaterImg = imgName in setOf("water.png", "shallowwater.png", "deepwater.png")
        val pureLavaName = nameLower == "lava"
        val pureLavaImg = imgName == "lava.png"
        val nameOrImgWater = pureWaterName || pureWaterImg
        val nameOrImgLava = pureLavaName || pureLavaImg

        var blockLevel = 0
        if (has("small-rock")) blockLevel = 40
        if (has("large-rock") || has("block-land")) blockLevel = -1

        return TileProps(
            isWater = has("water") || nameOrImgWater,
            isWaterBridge = has("water-bridge"),
            isLava = has("lava") || has("lava-cliff") || nameOrImgLava,
            isCliff = has("cliff") || has("cliff-soft") || has("lava-cliff"),
            isResourcePool = has("res_pool"),
            movementBlockLevel = blockLevel,
            hasLargeObject = has("large-cliff") || has("trees"),
            blocksBuildingPlacement = has("block-buildings"),
        )
    }

    private const val TeamMissing = Int.MIN_VALUE

    /** team="none" -> -1；缺失/非法 -> TeamMissing（调用方记警告并跳过）。 */
    private fun parseTeam(raw: String?): Int {
        if (raw == null) return TeamMissing
        if (raw.equals("none", ignoreCase = true)) return -1
        return raw.trim().toIntOrNull() ?: TeamMissing
    }

    // endregion
}

/** Element 数值属性辅助。 */
private fun Element.intAttr(name: String, default: Int): Int =
    if (hasAttribute(name)) getAttribute(name).trim().toIntOrNull() ?: default else default

private fun Element.floatAttr(name: String, default: Float): Float =
    if (hasAttribute(name)) getAttribute(name).trim().toFloatOrNull() ?: default else default
