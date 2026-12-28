package com.rwmodstudio.feature.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 线路 A 测试：EngineMap / EngineMapLoader 解析、通行判定、clearance 图、建筑 footprint、
 * 邻近代价、连通组、A* 寻路，以及四种内置纯地形地图的属性与通行语义。
 * 原版地图文件缺失时用 `if (!f.isFile) return` 跳过（不依赖已删除的打包 maps）。
 *
 * 地形通行规则依据 RWX 逆向源码（见 EngineMap.kt BuiltInTerrain 注释）：
 *  - PathCostMap.java:333 能走水的类型仅 WATER/HOVER/OVER_CLIFF_WATER；
 *  - PathCostMap.java:342 水域对非走水类型置阻挡；
 *  - PathCostMap.java:354 WATER 类型只能走水/桥；
 *  - MapTile.java:209-248 普通草地/沙地/荒石地无特殊属性，movementBlockLevel=0，属可通行陆地。
 */
class EngineMapTest {

    private val vanillaMapsRoot = File("D:/ALSO2004/Rusted Warfare/assets/maps")
    private val vanillaTilesetDir = File("D:/ALSO2004/Rusted Warfare/assets/tilesets")

    /** 全陆地默认地块。 */
    private val landProps = TileProps()
    /** 硬阻挡地块（large-rock/block-land，movementBlockLevel=-1）。 */
    private val blockProps = TileProps(movementBlockLevel = -1)
    /** 水域地块。 */
    private val waterProps = TileProps(isWater = true)

    /** 直接构造一张逐格属性的小地图（不经过 TMX 解析）。 */
    private fun buildMap(w: Int, h: Int, ground: (col: Int, row: Int) -> TileProps): EngineMap {
        val props = List(w * h) { ground(it % w, it / w) }
        return EngineMap(
            widthTiles = w,
            heightTiles = h,
            tileWidth = 20,
            tileHeight = 20,
            tilesets = emptyList(),
            layers = emptyList(),
            units = emptyList(),
            objects = emptyList(),
            mapDir = null,
            tilesetDir = null,
            inlineGround = props,
        )
    }

    /** 全陆地 + 一整行硬阻挡的小地图（blockerRow=-1 表示无阻挡行）。 */
    private fun buildClearanceMap(w: Int, h: Int, blockerRow: Int): EngineMap =
        buildMap(w, h) { _, row -> if (row == blockerRow) blockProps else landProps }

    // region clearance 图与半径通行

    @Test
    fun clearance_chebyshevDistanceToBlockerMatchesSource() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = 5)
        // 阻挡行 clearance=0；上下相邻 1、再远 2、再远 3（对齐 PathCostMap.calculateClearanceAt 208-236）。
        assertEquals(0, map.clearanceAt(5, 5, "LAND"))
        assertEquals(1, map.clearanceAt(5, 4, "LAND"))
        assertEquals(1, map.clearanceAt(5, 6, "LAND"))
        assertEquals(2, map.clearanceAt(5, 3, "LAND"))
        assertEquals(2, map.clearanceAt(5, 7, "LAND"))
        assertEquals(3, map.clearanceAt(5, 2, "LAND"))
    }

    @Test
    fun clearance_radiusPassingUsesClearanceNotChebyshevRing() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = 5)
        // tank radius=11 → 11/20 ≈ 0.55 格，ceil=1；clearance≥1 的格可通行。
        val near = map.tileCenter(5, 4) // clearance 1
        assertTrue(map.isPassableAt(near.x, near.y, "LAND", radius = 11f), "贴阻挡格 clearance=1，半径 11 应可通行")
        val blocker = map.tileCenter(5, 5) // clearance 0
        assertFalse(map.isPassableAt(blocker.x, blocker.y, "LAND", radius = 11f))

        // 半径 25 → ceil(25/20)=2；clearance=1 的贴墙格不再可通行，clearance=2 的格可通行。
        assertFalse(map.isPassableAt(near.x, near.y, "LAND", radius = 25f), "半径 25 需要 clearance≥2，贴墙格应不可通行")
        val twoAway = map.tileCenter(5, 3) // clearance 2
        assertTrue(map.isPassableAt(twoAway.x, twoAway.y, "LAND", radius = 25f))
    }

    @Test
    fun clearance_oldChebyshevRingWouldOverBlockDiagonalCase() {
        // 对照例：中心格本身自由，仅正上方格阻挡；clearance 只看中心格到阻挡的 Chebyshev 距离（对角=1），
        // 半径 11（tileR=1）可通行。
        val map = buildMap(5, 5) { col, row -> if (row == 1 && col == 2) blockProps else landProps }
        assertEquals(1, map.clearanceAt(2, 2, "LAND"))
        val center = map.tileCenter(2, 2)
        assertTrue(map.isPassableAt(center.x, center.y, "LAND", radius = 11f))
    }

    // endregion

    // region 建筑 footprint / 邻近代价 / 预热

    @Test
    fun footprint_registeredRectBlocksTiles() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        // 注册 2×2 建筑占地（PathCostMap.buildBuildingCost 406-444 的 Rect 范围）。
        map.registerBuildingFootprint(FootprintRect(4, 4, 5, 5), "LAND")
        assertTrue(map.buildingFootprintBlockedAt(4, 5, "LAND"))
        assertTrue(map.buildingFootprintBlockedAt(5, 5, "LAND"))
        assertFalse(map.buildingFootprintBlockedAt(0, 0, "LAND"))
        // 占地中心格对 LAND 不可通行；AIR 不查询建筑占地。
        val center = map.tileCenter(5, 5)
        assertFalse(map.isPassableAt(center.x, center.y, "LAND"))
        assertTrue(map.isPassableAt(center.x, center.y, "AIR"))
    }

    @Test
    fun proximityCost_staticUnitAddsInnerAndOuterCost() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        // 半径 11 的静止单位：内层 radius+5=16，外层 radius+10=21（447-496）。
        map.buildProximityCost(
            listOf(ProximityUnit(col = 5, row = 5, radius = 11f, isStatic = true))
        )
        // 同格在内层：+6。
        assertTrue(map.proximityCostAt(5, 5) >= 6, "同格邻近代价应 ≥6，实际=${map.proximityCostAt(5, 5)}")
        // 远离格为 0。
        assertEquals(0, map.proximityCostAt(0, 0))
    }

    @Test
    fun proximityCost_filtersNonEligibleUnits() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        // 建筑/空中/搭载/潜水/树/移动单位均不计入邻近代价（460 行过滤条件）。
        map.buildProximityCost(
            listOf(
                ProximityUnit(5, 5, 11f, isBuilding = true),
                ProximityUnit(5, 5, 11f, isAir = true),
                ProximityUnit(5, 5, 11f, isTransported = true),
                ProximityUnit(5, 5, 11f, isSubmerged = true),
                ProximityUnit(5, 5, 11f, isTree = true),
                ProximityUnit(5, 5, 11f, isStatic = false),
            )
        )
        assertEquals(0, map.proximityCostAt(5, 5))
    }

    @Test
    fun mapSignature_stableAndWarmupDoesNotThrow() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        val sig1 = map.mapSignature()
        val sig2 = map.mapSignature()
        assertEquals(sig1, sig2, "同一张地图签名应稳定（PathCostMap.calculateMapSignature 307-319）")
        map.warmupCostMaps(listOf("LAND", "AIR"))
        assertEquals(0, map.proximityCostAt(0, 0))
    }

    // endregion

    // region 连通组 / 邻近代价源 / footprint 批量注册

    @Test
    fun isolatedGroups_wallSplitsReachableArea() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        // 注册一整列建筑 footprint 墙（对齐 buildBuildingCost 406-444）。
        map.registerBuildingFootprint(FootprintRect(5, 0, 5, 9))
        val left = map.groupAt(2, 5, "LAND")
        val right = map.groupAt(7, 5, "LAND")
        assertTrue(left != -1 && right != -1)
        assertTrue(left != right, "墙两侧属于不同连通组")
        // 跨组寻路不可达（PathSolver 316-372 组号比对）。
        val start = map.tileCenter(2, 5)
        val goal = map.tileCenter(7, 5)
        assertTrue(map.findPath(start.x, start.y, goal.x, goal.y, "LAND").isEmpty())
    }

    @Test
    fun proximitySource_refreshesCostMap() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        map.setProximitySource {
            listOf(ProximityUnit(col = 5, row = 5, radius = 11f))
        }
        map.refreshProximityCost()
        // 内层（半径+5）+6。
        assertEquals(6, map.proximityCostAt(5, 5))
        map.setProximitySource(null)
        map.refreshProximityCost()
        assertEquals(0, map.proximityCostAt(5, 5))
    }

    @Test
    fun registerBuildingFootprints_batchBlocksRect() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        map.registerBuildingFootprints(listOf(FootprintRect(1, 1, 2, 2)))
        assertTrue(map.buildingFootprintBlockedAt(1, 1))
        assertTrue(map.buildingFootprintBlockedAt(2, 2))
        assertFalse(map.buildingFootprintBlockedAt(3, 3))
    }

    // endregion

    // region 四种内置纯地形地图

    @Test
    fun builtInMaps_presentAndFixedSize() {
        val list = BuiltInTerrain.entries
        assertEquals(4, list.size, "内置地形应为 4 种，实际 ${list.size}")
        for (t in list) {
            val map = BuiltInMaps.create(t)
            assertEquals(BuiltInMaps.DEFAULT_WIDTH, map.widthTiles, "${t.label} 宽度")
            assertEquals(BuiltInMaps.DEFAULT_HEIGHT, map.heightTiles, "${t.label} 高度")
            assertEquals(20, map.tileWidth, "${t.label} 格宽")
            assertEquals(20, map.tileHeight, "${t.label} 格高")
            assertEquals(t, map.terrainKind)
            assertTrue(t.label.isNotBlank(), "中文名非空")
        }
    }

    @Test
    fun builtInLandTerrains_arePassableForLandUnits() {
        for (t in listOf(BuiltInTerrain.GRASS, BuiltInTerrain.DESERT, BuiltInTerrain.RUINS)) {
            val map = BuiltInMaps.create(t)
            val c = map.tileCenter(map.widthTiles / 2, map.heightTiles / 2)
            assertEquals(GroundKind.LAND, map.groundKindAt(c.x, c.y), "${t.label} 应为陆地")
            assertTrue(map.isPassableAt(c.x, c.y, "LAND"), "${t.label} 陆行单位应可通行")
            assertTrue(map.isPassableAt(c.x, c.y, "BUILDING"), "${t.label} 建筑单位应可通行")
        }
    }

    @Test
    fun builtInOcean_blocksLandAllowsWaterAndHover() {
        val map = BuiltInMaps.create(BuiltInTerrain.OCEAN)
        val c = map.tileCenter(map.widthTiles / 2, map.heightTiles / 2)
        assertEquals(GroundKind.WATER, map.groundKindAt(c.x, c.y), "海洋应为水域")
        // 陆行单位不能下海（PathCostMap.java:342）。
        assertFalse(map.isPassableAt(c.x, c.y, "LAND"), "陆地单位不能走海洋")
        assertFalse(map.isPassableAt(c.x, c.y, "BUILDING"), "建筑单位不能走海洋")
        // 水面/悬浮单位可通行（PathCostMap.java:333/354）。
        assertTrue(map.isPassableAt(c.x, c.y, "WATER"), "水面单位可走海洋")
        assertTrue(map.isPassableAt(c.x, c.y, "HOVER"), "悬浮单位可走海洋")
    }

    @Test
    fun oceanMap_landPathUnreachable_waterPathReachable() {
        val map = BuiltInMaps.create(BuiltInTerrain.OCEAN)
        val a = map.tileCenter(2, 2)
        val b = map.tileCenter(map.widthTiles - 3, map.heightTiles - 3)
        // 整图海洋：陆行单位无可通行路径（不伪造假墙，走 EngineMap 地块属性 + 连通组判定）。
        assertTrue(map.findPath(a.x, a.y, b.x, b.y, "LAND").isEmpty(), "海洋图 LAND 应不可达")
        // 水面单位在海洋图两点间应有路径。
        val waterPath = map.findPath(a.x, a.y, b.x, b.y, "WATER")
        assertTrue(waterPath.isNotEmpty(), "海洋图 WATER 两点间应有路径")
        assertEquals(b.x, waterPath.last().x, 20f)
        assertEquals(b.y, waterPath.last().y, 20f)
    }

    @Test
    fun landMap_waterUnitCannotEnterLand() {
        val map = BuiltInMaps.create(BuiltInTerrain.GRASS)
        val c = map.tileCenter(map.widthTiles / 2, map.heightTiles / 2)
        // 反向校验：水面单位在纯陆地图不能上岸（PathCostMap.java:354）。
        assertFalse(map.isPassableAt(c.x, c.y, "WATER"), "水面单位不能走纯陆地")
    }

    // endregion

    // region TMX 解析 / gid 翻转位 / 对象与触发器加载（内存 TMX 或原版文件缺失跳过）

    /** 小端 gid 序列 -> gzip 压缩 base64（与 Tiled 导出格式一致）。 */
    private fun encodeGzipBase64(gids: IntArray): String {
        val raw = ByteArrayOutputStream()
        gids.forEach { g ->
            raw.write(g and 255)
            raw.write((g shr 8) and 255)
            raw.write((g shr 16) and 255)
            raw.write((g shr 24) and 255)
        }
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(raw.toByteArray()) }
        return Base64.getEncoder().encodeToString(bos.toByteArray())
    }

    @Test
    fun parseVanilla1v3Island() {
        val f = File(vanillaMapsRoot, "challenge/1v3 Island.tmx")
        if (!f.isFile) return

        val result = EngineMapLoader.parse(f.readText(), f.parentFile, vanillaTilesetDir)
        val map = result.map

        assertEquals(135, map.widthTiles)
        assertEquals(125, map.heightTiles)
        assertEquals(20, map.tileWidth)
        assertEquals(20, map.tileHeight)

        assertTrue(map.layers.any { it.isGroundLayer }, "应有 Ground 层")
        assertTrue(map.layers.any { it.isItemsLayer }, "应有 Items 层")
        assertTrue(map.layers.any { it.isUnitsLayer }, "应有 Units 层")
        assertTrue(map.tilesets.size > 10, "tileset 数量 >10，实际 ${map.tilesets.size}")

        val ground = map.groundLayer!!
        assertTrue(ground.tiles.any { it != 0 }, "Ground 层应有非零 gid")

        // 找一个水域格和一个陆地格，校验地表判定。
        var waterTile: Pair<Int, Int>? = null
        var landTile: Pair<Int, Int>? = null
        outer@ for (row in 0 until map.heightTiles) {
            for (col in 0 until map.widthTiles) {
                val props = map.groundPropsAt(col, row)
                val center = map.tileCenter(col, row)
                val isWater = props?.isWater == true
                val isCliff = props?.isCliff == true
                val isLava = props?.isLava == true
                val hardBlock = props?.movementBlockLevel == -1
                if (isWater && waterTile == null) {
                    waterTile = col to row
                    assertEquals(GroundKind.WATER, map.groundKindAt(center.x, center.y))
                } else if (!isWater && !isCliff && !isLava && !hardBlock && landTile == null) {
                    landTile = col to row
                    assertEquals(GroundKind.LAND, map.groundKindAt(center.x, center.y))
                }
                if (waterTile != null && landTile != null) break@outer
            }
        }
        assertTrue(waterTile != null, "地图中应存在水域地块")
        assertTrue(landTile != null, "地图中应存在陆地地块")

        // Units 层出生点（软检查：部分地图单位放在 UnitObjects 对象里）。
        val unitObjects = map.objects.filter { it.props.containsKey("unit") || it.props.containsKey("customUnit") }
        assertTrue(map.units.isNotEmpty() || unitObjects.isNotEmpty(), "应存在出生单位（Units 层或 UnitObjects）")
    }

    @Test
    fun syntheticTmxParsesAndBlocksCorrectly() {
        val w = 6
        val h = 6
        // gid: 1=land 2=water 3=small-rock(40) 4=block-land(-1) 5=water-bridge
        val ground = IntArray(w * h)
        for (row in 0 until h) {
            for (col in 0 until w) {
                ground[row * w + col] = when (row) {
                    0 -> 1
                    1 -> 2
                    2 -> 4
                    3 -> 5
                    4 -> 1
                    else -> 3
                }
            }
        }
        val items = IntArray(w * h) // Items 层空
        val units = IntArray(w * h)
        units[0] = 100 // units.tsx local 0: tank, team 0

        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="$w" height="$h" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="TestLand" tilewidth="20" tileheight="20">
              <image source="bitmaps/land.png" width="60" height="60"/>
              <tile id="1"><properties><property name="water" value=""/></properties></tile>
              <tile id="2"><properties><property name="small-rock" value=""/></properties></tile>
              <tile id="3"><properties><property name="block-land" value=""/></properties></tile>
              <tile id="4"><properties><property name="water-bridge" value=""/></properties></tile>
             </tileset>
             <tileset firstgid="100" name="units" tilewidth="20" tileheight="20">
              <image source="bitmaps/units.png" width="20" height="20"/>
              <tile id="0"><properties><property name="unit" value="tank"/><property name="team" value="0"/></properties></tile>
             </tileset>
             <layer name="Ground" width="$w" height="$h">
              <data encoding="base64" compression="gzip">${encodeGzipBase64(ground)}</data>
             </layer>
             <layer name="Items" width="$w" height="$h">
              <data encoding="base64" compression="gzip">${encodeGzipBase64(items)}</data>
             </layer>
             <layer name="Units" width="$w" height="$h">
              <data encoding="base64" compression="gzip">${encodeGzipBase64(units)}</data>
             </layer>
            </map>
        """.trimIndent()

        val result = EngineMapLoader.parse(tmx, null, null)
        val map = result.map

        assertEquals(w, map.widthTiles)
        assertEquals(h, map.heightTiles)
        assertEquals(2, map.tilesets.size)
        assertTrue(map.layers.size == 3)

        fun center(col: Int, row: Int) = map.tileCenter(col, row)

        // row1 = 水域
        var p = center(2, 1)
        assertEquals(GroundKind.WATER, map.groundKindAt(p.x, p.y))
        assertFalse(map.isPassableAt(p.x, p.y, "LAND"), "陆地单位不能走水")
        assertTrue(map.isPassableAt(p.x, p.y, "WATER"), "水面单位可以走水")
        assertTrue(map.isPassableAt(p.x, p.y, "HOVER"), "悬浮单位可以走水")

        // row2 = block-land（硬阻挡）
        p = center(2, 2)
        assertEquals(GroundKind.BLOCKED, map.groundKindAt(p.x, p.y))
        assertFalse(map.isPassableAt(p.x, p.y, "LAND"), "block-land 硬阻挡")
        assertFalse(map.isPassableAt(p.x, p.y, "WATER"), "block-land 水面单位也不可过")
        assertTrue(map.isPassableAt(p.x, p.y, "AIR"), "AIR 仍应全通")

        // row3 = 桥梁：陆地/水面均可走
        p = center(2, 3)
        assertEquals(GroundKind.BRIDGE, map.groundKindAt(p.x, p.y))
        assertTrue(map.isPassableAt(p.x, p.y, "LAND"))
        assertTrue(map.isPassableAt(p.x, p.y, "WATER"))

        // row5 = small-rock（block=40，软阻挡，不硬挡网格寻路）
        p = center(2, 5)
        assertTrue(map.isPassableAt(p.x, p.y, "LAND"), "small-rock(40) 不硬挡")

        // row0 陆地
        p = center(2, 0)
        assertEquals(GroundKind.LAND, map.groundKindAt(p.x, p.y))
        assertTrue(map.isPassableAt(p.x, p.y, "LAND"))

        // Units 层出生点
        assertEquals(1, map.units.size)
        val spawn = map.units[0]
        assertEquals("tank", spawn.unitName)
        assertEquals(0, spawn.team)
        assertEquals(0, spawn.tileX)
        assertEquals(0, spawn.tileY)
        assertEquals(10f, spawn.worldX, 0.001f)
        assertEquals(10f, spawn.worldY, 0.001f)
    }

    @Test
    fun gid_flipBitsRetainedAndCleanGidResolves() {
        val w = 3
        val h = 3
        // 0x40000000 = 水平翻转；低 29 位 = 1（对齐 Tiled / MapLayer.java:482-485）。
        val flipped = 0x40000000 or 1
        val ground = IntArray(w * h) { flipped }
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="$w" height="$h" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="TestLand" tilewidth="20" tileheight="20">
              <image source="bitmaps/land.png" width="60" height="60"/>
              <tile id="1"><properties></properties></tile>
             </tileset>
             <layer name="Ground" width="$w" height="$h">
              <data encoding="base64" compression="gzip">${encodeGzipBase64(ground)}</data>
             </layer>
            </map>
        """.trimIndent()
        val map = EngineMapLoader.parse(tmx, null, null).map
        val info = map.gidInfoAt(map.groundLayer, 1, 1)
        assertTrue(info != null)
        assertEquals(flipped, info!!.rawGid)
        assertEquals(1, info.cleanGid)
        assertTrue(info.flipX)
        assertFalse(info.flipY)
        assertFalse(info.flipDiagonal)
        // 清洗后 gid 仍可解析到 tileset（通行/属性不受翻转位破坏）。
        assertTrue(map.resolveGid(info.cleanGid) != null)

        // 对角线翻转 0x80000000 + 垂直翻转 0x20000000
        val diag = Int.MIN_VALUE or 0x20000000 or 7
        val diagInfo = map.resolveGidInfo(diag)
        assertTrue(diagInfo!!.flipDiagonal)
        assertFalse(diagInfo.flipX)
        assertTrue(diagInfo.flipY)
        assertEquals(7, diagInfo.cleanGid)
    }

    @Test
    fun objects_parsedIntoTypedStructure() {
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="10" height="10" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="TestLand" tilewidth="20" tileheight="20">
              <image source="bitmaps/land.png" width="60" height="60"/>
             </tileset>
             <layer name="Ground" width="10" height="10">
              <data encoding="csv">${"1,".repeat(100).trimEnd(',')}</data>
             </layer>
             <objectgroup name="Triggers" width="10" height="10">
              <object name="map_info" x="35" y="61" width="203" height="122">
               <properties>
                <property name="type" value="challenge"/>
                <property name="winCondition" value="mainBuilings"/>
                <property name="fog" value="map"/>
               </properties>
              </object>
              <object name="team_0_info" type="team_info" x="54" y="224" width="173" height="154">
               <properties>
                <property name="allyGroup" value="0"/>
                <property name="credits" value="4000"/>
                <property name="team" value="0"/>
               </properties>
              </object>
              <object name="team_1_info" type="team_info" x="62" y="433" width="173" height="154">
               <properties>
                <property name="team" value="1"/>
                <property name="credits" value="3000"/>
               </properties>
              </object>
              <object name="obj1" type="objective" x="100" y="100" width="20" height="20">
               <properties><property name="text" value="Defend the base"/></properties>
              </object>
             </objectgroup>
            </map>
        """.trimIndent()
        val map = EngineMapLoader.parse(tmx, null, null).map

        val info = map.mapInfo
        assertTrue(info != null, "应存在 map_info")
        assertEquals("challenge", info!!.prop("type"))
        assertEquals("mainBuilings", info.prop("winCondition"))

        assertEquals(2, map.teamInfos.size)
        assertEquals("0", map.teamInfos[0].prop("team"))
        assertEquals("4000", map.teamInfos[0].prop("credits"))
        assertEquals("1", map.teamInfos[1].prop("team"))

        assertEquals(1, map.triggers.size)
        assertEquals("objective", map.triggers[0].type)
        assertEquals("Defend the base", map.triggers[0].prop("text"))

        val found = map.findObject("MAP_INFO")
        assertTrue(found != null, "大小写不敏感按名查找")
        assertEquals("Triggers", found!!.layerName)
    }

    @Test
    fun vanillaMap_objectsAndTeamsLoaded() {
        val f = File(vanillaMapsRoot, "challenge/1v3 Island.tmx")
        if (!f.isFile) return
        val map = EngineMapLoader.parse(f.readText(), f.parentFile, vanillaTilesetDir).map
        assertTrue(map.mapInfo != null, "原版地图应有 map_info")
        assertEquals("challenge", map.mapInfo!!.prop("type")?.lowercase())
        assertTrue(map.teamInfos.size >= 3, "应至少有 3 个 team_info，实际 ${map.teamInfos.size}")
        assertTrue(map.objects.size == map.objectInfos.size)
    }

    @Test
    fun pathfindingOnVanillaMap() {
        val f = File(vanillaMapsRoot, "challenge/1v3 Island.tmx")
        if (!f.isFile) return
        val map = EngineMapLoader.parse(f.readText(), f.parentFile, vanillaTilesetDir).map

        // 收集两个 LAND 可达格。
        val landTiles = ArrayList<Pair<Int, Int>>()
        outer@ for (row in 0 until map.heightTiles) {
            for (col in 0 until map.widthTiles) {
                val c = map.tileCenter(col, row)
                if (map.isPassableAt(c.x, c.y, "LAND")) {
                    landTiles.add(col to row)
                    if (landTiles.size == 2) break@outer
                }
            }
        }
        assertTrue(landTiles.size >= 2, "应至少找到两个陆地可达格")

        val a = map.tileCenter(landTiles[0].first, landTiles[0].second)
        val b = map.tileCenter(landTiles[1].first, landTiles[1].second)
        val path = map.findPath(a.x, a.y, b.x, b.y, "LAND")
        assertTrue(path.isNotEmpty(), "两个陆地格之间应有路径")
        assertEquals(b.x, path.last().x, 20f)
        assertEquals(b.y, path.last().y, 20f)

        // 纯水域起点对 LAND 不可通行。
        var waterCenter: EnginePoint? = null
        for (row in 0 until map.heightTiles) {
            for (col in 0 until map.widthTiles) {
                val props = map.groundPropsAt(col, row)
                if (props != null && props.isWater) {
                    waterCenter = map.tileCenter(col, row)
                    break
                }
            }
            if (waterCenter != null) break
        }
        if (waterCenter != null) {
            assertFalse(map.isPassableAt(waterCenter!!.x, waterCenter!!.y, "LAND"))
        }
    }

    @Test
    fun scanAllVanillaMapsParseWithoutException() {
        if (!vanillaMapsRoot.isDirectory) return
        val tmxFiles = vanillaMapsRoot.walkTopDown().filter { it.isFile && it.extension == "tmx" }.toList()
        assertTrue(tmxFiles.size > 30, "原版 maps 目录 tmx 数量应 >30，实际 ${tmxFiles.size}")
        var parsed = 0
        tmxFiles.forEach { f ->
            val result = EngineMapLoader.parse(f.readText(), f.parentFile, vanillaTilesetDir)
            assertTrue(result.map.widthTiles > 0 && result.map.heightTiles > 0, "${f.name} 尺寸非法")
            parsed++
        }
        assertEquals(tmxFiles.size, parsed)
    }

    // endregion

    // region 线路 A 补充：层名分类 / 对象 gid / 出生点标志 / 阵亡邻近过滤 / 缺 Ground 警告

    /** 构造一个带 Objects 覆写层（res_pool）的小 TMX：res_pool 格陆地单位不可踏入（PathCostMap.java:359）。 */
    @Test
    fun objectsLayer_isRecognizedAsPathingOverride() {
        val w = 4
        val h = 4
        val ground = IntArray(w * h) { 1 }
        // Objects 层第 1 格放 gid=2（res_pool 瓦片）。
        val objects = IntArray(w * h)
        objects[1 * w + 1] = 2
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="$w" height="$h" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="Land" tilewidth="20" tileheight="20">
              <image source="bitmaps/land.png" width="60" height="60"/>
              <tile id="1"><properties></properties></tile>
             </tileset>
             <tileset firstgid="2" name="ResPool" tilewidth="20" tileheight="20">
              <image source="bitmaps/pool.png" width="60" height="60"/>
              <tile id="0"><properties><property name="res_pool" value=""/></properties></tile>
             </tileset>
             <layer name="Ground" width="$w" height="$h">
              <data encoding="csv">${ground.joinToString(",")}</data>
             </layer>
             <layer name="Objects" width="$w" height="$h">
              <data encoding="csv">${objects.joinToString(",")}</data>
             </layer>
            </map>
        """.trimIndent()
        val map = EngineMapLoader.parse(tmx, null, null).map
        assertTrue(map.layers.any { it.isObjectsLayer }, "Objects 层应被识别为路径覆写层")
        assertTrue(map.layers.none { it.isGroundOverlayLayer }, "本图无 PathingOverride 层")
        // res_pool 格陆地单位不可踏入。
        val center = map.tileCenter(1, 1)
        assertFalse(map.isPassableAt(center.x, center.y, "LAND"), "资源点格 LAND 不可踏入")
    }

    @Test
    fun pathingOverrideLayer_nameIsItemsOrObjects() {
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="4" height="4" tilewidth="20" tileheight="20">
             <layer name="Ground" width="4" height="4"><data encoding="csv">1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1</data></layer>
             <layer name="PathingOverride" width="4" height="4"><data encoding="csv">1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1</data></layer>
            </map>
        """.trimIndent()
        val map = EngineMapLoader.parse(tmx, null, null).map
        assertTrue(map.groundOverlayLayer != null, "PathingOverride 层应被识别为地表覆写层")
    }

    @Test
    fun objectGid_resolvesToTilesetAndLocalId() {
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="4" height="4" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="Land" tilewidth="20" tileheight="20">
              <image source="bitmaps/land.png" width="60" height="60"/>
              <tile id="0"><properties></properties></tile>
             </tileset>
             <tileset firstgid="10" name="Markers" tilewidth="20" tileheight="20">
              <image source="bitmaps/markers.png" width="60" height="60"/>
              <tile id="2"><properties></properties></tile>
             </tileset>
             <layer name="Ground" width="4" height="4"><data encoding="csv">1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1</data></layer>
             <objectgroup name="Triggers">
              <object name="marker" gid="12" x="20" y="20" width="20" height="20"/>
             </objectgroup>
            </map>
        """.trimIndent()
        val map = EngineMapLoader.parse(tmx, null, null).map
        val obj = map.objectInfos.first()
        assertEquals(12, obj.gid)
        assertEquals(1, obj.tilesetIndex, "gid=12 应命中第二个 tileset")
        assertEquals(2, obj.tileIndex, "localId = 12 - 10")
    }

    @Test
    fun spawnFlags_builderCommandCenterAndRandomRotate() {
        val w = 3
        val h = 3
        // Units 层：gid=100 builder、gid=200 commandCenter。
        val units = IntArray(w * h)
        units[0] = 100
        units[1] = 101
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="$w" height="$h" tilewidth="20" tileheight="20">
             <tileset firstgid="100" name="Units" tilewidth="20" tileheight="20">
              <image source="bitmaps/units.png" width="20" height="20"/>
              <tile id="0"><properties><property name="unit" value="builder"/><property name="team" value="0"/></properties></tile>
              <tile id="1"><properties><property name="unit" value="commandCenter"/><property name="team" value="0"/></properties></tile>
             </tileset>
             <layer name="Ground" width="$w" height="$h"><data encoding="csv">1,1,1,1,1,1,1,1,1</data></layer>
             <layer name="Units" width="$w" height="$h">
              <data encoding="base64" compression="gzip">${encodeGzipBase64(units)}</data>
             </layer>
             <objectgroup name="Triggers">
              <object name="spawn" x="30" y="30" width="20" height="20">
               <properties>
                <property name="unit" value="tank"/>
                <property name="team" value="1"/>
                <property name="randomRotate" value=""/>
               </properties>
              </object>
             </objectgroup>
            </map>
        """.trimIndent()
        val map = EngineMapLoader.parse(tmx, null, null).map
        val layerSpawns = map.units.filter { it.tileY == 0 }
        assertEquals(2, layerSpawns.size)
        val builder = layerSpawns.first { it.unitName == "builder" }
        val cc = layerSpawns.first { it.unitName == "commandCenter" }
        assertTrue(builder.isBuilder, "builder 单位应标记 isBuilder")
        assertFalse(builder.isCommandCenter)
        assertTrue(cc.isCommandCenter, "commandCenter 单位应标记 isCommandCenter")
        assertFalse(cc.isBuilder)
        // 对象单位携带 randomRotate。
        val objSpawn = map.units.first { it.unitName == "tank" }
        assertTrue(objSpawn.randomRotate, "randomRotate 属性存在即应标记")
    }

    @Test
    fun proximity_deadUnitDoesNotAddCost() {
        val map = buildClearanceMap(w = 10, h = 10, blockerRow = -1)
        // 阵亡单位不计入邻近代价（PathCostMap.java:460）。
        map.buildProximityCost(
            listOf(
                ProximityUnit(col = 5, row = 5, radius = 11f, isDead = true),
            )
        )
        assertEquals(0, map.proximityCostAt(5, 5), "阵亡单位不应产生邻近代价")
    }

    @Test
    fun missingGroundLayer_addsWarning() {
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="4" height="4" tilewidth="20" tileheight="20">
             <layer name="Items" width="4" height="4"><data encoding="csv">1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1</data></layer>
            </map>
        """.trimIndent()
        val result = EngineMapLoader.parse(tmx, null, null)
        assertTrue(result.warnings.any { it.contains("Ground", ignoreCase = true) }, "缺 Ground 层应记警告：${result.warnings}")
    }

    @Test
    fun teamNoneResolvesMinusOne() {
        val w = 3
        val h = 3
        val units = IntArray(w * h)
        units[0] = 100 // team="none"
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="$w" height="$h" tilewidth="20" tileheight="20">
             <tileset firstgid="100" name="Units" tilewidth="20" tileheight="20">
              <image source="bitmaps/units.png" width="20" height="20"/>
              <tile id="0"><properties><property name="unit" value="tank"/><property name="team" value="none"/></properties></tile>
             </tileset>
             <layer name="Ground" width="$w" height="$h"><data encoding="csv">1,1,1,1,1,1,1,1,1</data></layer>
             <layer name="Units" width="$w" height="$h">
              <data encoding="base64" compression="gzip">${encodeGzipBase64(units)}</data>
             </layer>
            </map>
        """.trimIndent()
        val result = EngineMapLoader.parse(tmx, null, null)
        assertEquals(1, result.map.units.size, "team=\"none\" 的单位应保留为中立队伍")
        assertEquals(-1, result.map.units[0].team, "team=\"none\" 应解析为 -1")
    }

    @Test
    fun lavaAndCliffFlagsParsedFromProperties() {
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.0" orientation="orthogonal" width="3" height="3" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="Terrain" tilewidth="20" tileheight="20">
              <image source="bitmaps/terrain.png" width="60" height="60"/>
              <tile id="0"><properties><property name="lava-cliff" value=""/></properties></tile>
              <tile id="1"><properties><property name="cliff-soft" value=""/></properties></tile>
             </tileset>
             <layer name="Ground" width="3" height="3">
              <data encoding="csv">1,2,1,2,1,2,1,2,1</data>
             </layer>
            </map>
        """.trimIndent()
        val map = EngineMapLoader.parse(tmx, null, null).map
        val lavaCliff = map.groundPropsAt(0, 0)
        assertTrue(lavaCliff!!.isLava, "lava-cliff 应置 isLava")
        assertTrue(lavaCliff.isCliff, "lava-cliff 应同时置 isCliff")
        val softCliff = map.groundPropsAt(1, 0)
        assertTrue(softCliff!!.isCliff, "cliff-soft 应置 isCliff")
        assertFalse(softCliff.isLava)
    }

    // endregion
}
