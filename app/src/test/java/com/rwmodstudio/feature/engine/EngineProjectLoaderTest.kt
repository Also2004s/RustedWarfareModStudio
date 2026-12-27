package com.rwmodstudio.feature.engine

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 线路 L：模组加载链路单元测试。
 *
 * 覆盖优先序对齐原版：当前模组 > 额外模组（次要能力）> 原版。
 * 前缀语义依据 RWX `CustomUnitConfigParser.java`：
 *  ROOT: 模组自身（348-355 / 3069-3075 / 3144-3150 行）、CORE: 原版 units/（356-357 / 3065-3067 / 3140-3142 行）、
 *  SHARED: 原版 units/shared/（3061-3063 / 3136-3138 行）、SHADOW: 仅图片前缀（3132-3135 / 3152-3155 行）。
 *
 * 原版打包资产使用绝对路径（仅本机测试）；目录缺失时用例自动跳过，不影响 CI 环境。
 */
class EngineProjectLoaderTest {

    private val vanillaUnitsDir = File("D:/ALSO2004/android-tool/RustedWarfareModStudio/app/src/main/assets/engine/vanilla/units")
    private val vanillaRootDir = vanillaUnitsDir.parentFile

    private fun newTempDir(): File =
        File.createTempFile("engine_loader", "").let { f -> f.delete(); f.mkdirs(); f }

    private fun hasVanillaAssets(): Boolean = vanillaUnitsDir.isDirectory

    private fun vanillaInis(): Map<String, String> =
        EngineProjectLoader.readVanillaInisFromDir(vanillaUnitsDir)

    // ---------------------------------------------------------------------
    // 1. copyFrom 回退打包原版单位/模板（tank），继承合并生效
    // ---------------------------------------------------------------------

    @Test
    fun copyFromResolvesToVanillaTankAndMerges() {
        if (!hasVanillaAssets()) return
        val dir = newTempDir()
        try {
            val childText = """
                [core]
                copyFrom: tank
                name: child_tank
                [graphics]
                total_frames: 3
            """.trimIndent()
            val child = File(dir, "child_tank.ini")
            child.writeText(childText)

            val index = EngineProjectLoader.load(
                filePath = child.absolutePath,
                currentText = childText,
                providedRoot = dir.absolutePath,
                vanillaInis = vanillaInis()
            )

            val parent = index.resolveUnitRef("tank")
            assertNotNull(parent, "裸名 copyFrom: tank 应回退到原版 tank 模板")
            assertEquals(DocOrigin.VANILLA, index.originOf(parent!!), "命中的应是原版文档")

            val merged = BuiltInValidator.mergeInherited(
                index, index.currentDoc, mutableSetOf<String>(), mutableListOf<ValidationIssue>()
            )
            assertEquals("210", merged["core"]?.get("maxhp"), "应继承原版 tank 的 maxHp")
            assertEquals("11", merged["core"]?.get("radius"), "应继承原版 tank 的 radius")
            assertEquals("tank.png", merged["graphics"]?.get("image"), "应继承原版 tank 的贴图")
            assertEquals("3", merged["graphics"]?.get("totalframes"), "子级覆盖 total_frames")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 2. 当前模组同名单位优先于原版（同名覆盖）
    // ---------------------------------------------------------------------

    @Test
    fun projectSameNameOverridesVanilla() {
        if (!hasVanillaAssets()) return
        val dir = newTempDir()
        try {
            val localText = """
                [core]
                name: local_tank
                maxHp: 999
                radius: 20
            """.trimIndent()
            File(dir, "tank.ini").writeText(localText)

            val index = EngineProjectLoader.load(
                filePath = File(dir, "tank.ini").absolutePath,
                currentText = localText,
                providedRoot = dir.absolutePath,
                vanillaInis = vanillaInis()
            )

            val hit = index.resolveUnitRef("tank")
            assertNotNull(hit)
            assertEquals(DocOrigin.CURRENT, index.originOf(hit!!), "同名引用应命中当前模组而非原版")
            assertEquals("local_tank", hit.section("core")?.value("name"))
            assertEquals("999", hit.section("core")?.value("maxHp"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 3. resolveUnitRef：相对路径 / 带 units/ 前缀 / 大小写 / 带不带扩展名
    // ---------------------------------------------------------------------

    @Test
    fun resolveUnitRef_prefixesAndCase() {
        if (!hasVanillaAssets()) return
        val dir = newTempDir()
        try {
            val childText = "[core]\nname: resolver_case\n"
            val child = File(dir, "resolver_case.ini")
            child.writeText(childText)

            val index = EngineProjectLoader.load(
                filePath = child.absolutePath,
                currentText = childText,
                providedRoot = dir.absolutePath,
                vanillaInis = vanillaInis()
            )

            assertNotNull(index.resolveUnitRef("tanks/tank.ini"), "相对 units/ 路径应命中原版")
            assertNotNull(index.resolveUnitRef("units/tanks/tank.ini"), "带 units/ 前缀应命中原版")
            assertNotNull(index.resolveUnitRef("tank.ini"), "带 .ini 扩展名应命中原版")
            assertNotNull(index.resolveUnitRef("tank"), "裸名 stem 应命中原版")
            assertNotNull(index.resolveUnitRef("TANK"), "大小写不敏感 stem 匹配")
            assertNotNull(index.resolveUnitRef("TANKS/TANK.INI"), "大小写不敏感路径匹配")
            assertNull(index.resolveUnitRef("does_not_exist_unit_xyz"), "不存在的单位引用返回 null")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 4. hasProjectAsset：原版清单可用时按路径/basename 判定，缺失图片返回 false
    // ---------------------------------------------------------------------

    @Test
    fun hasProjectAsset_existingAndMissing() {
        val root = vanillaRootDir ?: return
        if (!hasVanillaAssets()) return
        val assetPaths = EngineProjectLoader.readVanillaAssetPathsFromDir(root)
        assertTrue(assetPaths.isNotEmpty(), "原版资源清单不应为空")

        val dir = newTempDir()
        try {
            val childText = "[core]\nname: asset_check\n"
            val child = File(dir, "asset_check.ini")
            child.writeText(childText)

            val index = EngineProjectLoader.load(
                filePath = child.absolutePath,
                currentText = childText,
                providedRoot = dir.absolutePath,
                vanillaAssetPaths = assetPaths
            )

            // 存在：全路径、CORE: 前缀、SHARED: 前缀、裸名 basename
            assertTrue(index.hasProjectAsset("units/tanks/tank.png"), "原版全路径图片应命中")
            assertTrue(index.hasProjectAsset("CORE:tanks/tank.png"), "CORE: 前缀应映射到原版 units/")
            assertTrue(index.hasProjectAsset("units/shared/beam1.png"), "原版 shared 全路径图片应命中")
            assertTrue(index.hasProjectAsset("SHARED:beam1.png"), "SHARED: 前缀应映射到原版 units/shared/")
            assertTrue(index.hasProjectAsset("tank.png"), "裸名按 basename 命中原版")

            // 缺失：清单非空时不再放水
            assertFalse(index.hasProjectAsset("definitely_missing_xyz.png"), "本地与原版都不存在的图片应为 false")
            assertFalse(index.hasProjectAsset("CORE:definitely_missing_xyz.png"), "CORE: 缺失图片应为 false")
            assertFalse(index.hasProjectAsset("SHARED:definitely_missing_xyz.png"), "SHARED: 缺失图片应为 false")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 5. 未提供原版清单时：原版前缀引用不误报缺失，普通裸路径不放水
    // ---------------------------------------------------------------------

    @Test
    fun hasProjectAsset_emptyVanillaList_doesNotFalseReportVanillaPrefix() {
        val dir = newTempDir()
        try {
            val childText = "[core]\nname: asset_no_list\n"
            val child = File(dir, "asset_no_list.ini")
            child.writeText(childText)

            val index = EngineProjectLoader.load(
                filePath = child.absolutePath,
                currentText = childText,
                providedRoot = dir.absolutePath
            )

            assertTrue(index.hasProjectAsset("CORE:anything.png"), "无原版清单时 CORE: 无法核实，不误报")
            assertTrue(index.hasProjectAsset("SHARED:anything.png"), "无原版清单时 SHARED: 无法核实，不误报")
            assertTrue(index.hasProjectAsset("SHADOW:anything.png"), "无原版清单时 SHADOW: 无法核实，不误报")
            assertFalse(index.hasProjectAsset("definitely_missing_xyz.png"), "普通裸路径本地不存在仍应为 false")

            // 本地真实文件可命中
            File(dir, "local_pic.png").writeBytes(ByteArray(8))
            assertTrue(index.hasProjectAsset("local_pic.png"), "项目内真实图片应命中")
            assertTrue(index.hasProjectAsset("auto"), "auto 占位返回 true")
            assertTrue(index.hasProjectAsset("none"), "none 占位返回 true")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 6. 额外模组（zip）：zip 内 ini 可被 copyFrom 解析（次要能力）
    // ---------------------------------------------------------------------

    @Test
    fun zipIniCanBeCopyFromExtraMod() {
        val dir = newTempDir()
        try {
            val zipFile = File(dir, "extra_mod.zip")
            ZipOutputStream(zipFile.outputStream()).use { zo ->
                val entry = ZipEntry("units/mod/extra_template.ini")
                zo.putNextEntry(entry)
                zo.write("[core]\nname: extra_template\nmaxHp: 333\n".toByteArray())
                zo.closeEntry()
            }
            assertTrue(EngineProjectLoader.readZipInis(zipFile).isNotEmpty(), "zip 应能读出 ini 文本")

            val childText = """
                [core]
                copyFrom: extra_template
                name: child_of_extra
            """.trimIndent()
            val child = File(dir, "child_of_extra.ini")
            child.writeText(childText)

            val index = EngineProjectLoader.load(
                filePath = child.absolutePath,
                currentText = childText,
                providedRoot = dir.absolutePath,
                extraModRoots = listOf(zipFile.absolutePath)
            )

            val hit = index.resolveUnitRef("extra_template")
            assertNotNull(hit, "zip 内模板应作为额外模组被解析")
            assertEquals(DocOrigin.EXTRA, index.originOf(hit!!), "额外模组文档来源标记为 EXTRA")

            val merged = BuiltInValidator.mergeInherited(
                index, index.currentDoc, mutableSetOf<String>(), mutableListOf<ValidationIssue>()
            )
            assertEquals("333", merged["core"]?.get("maxhp"), "应继承 zip 模板的 maxHp")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 7. 原版目录读取辅助：解析出的 ini 数量与相对路径约定
    // ---------------------------------------------------------------------

    @Test
    fun readVanillaInisFromDir_returnsRelativeKeys() {
        if (!hasVanillaAssets()) return
        val inis = vanillaInis()
        assertTrue(inis.size > 100, "应扫描到大量原版 ini，实际 ${inis.size}")
        assertTrue(inis.containsKey("tanks/tank.ini"), "key 应为相对 units/ 的路径 tanks/tank.ini")
    }
}
