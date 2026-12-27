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
 * 线路 A 测试：EngineMap / EngineMapLoader 解析、通行判定、A* 寻路。
 * 原版文件缺失时用 `if (!f.isFile) return` 跳过（契约通用约定）。
 */
class EngineMapTest {

    private val vanillaMapsRoot = File("D:/ALSO2004/Rusted Warfare/assets/maps")
    private val vanillaTilesetDir = File("D:/ALSO2004/Rusted Warfare/assets/tilesets")

    // region 原版 1v3 Island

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

    // endregion

    // region 合成 TMX（内嵌 tileset + base64 gzip + tile 属性 + units 层）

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

    // endregion

    // region 寻路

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

    // endregion

    // region 全原版 maps 遍历解析不抛异常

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
}
