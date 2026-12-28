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
 * 线路 L：模组加载链路单元测试（L2 对齐原版单模组语义）。
 *
 * 优先序对齐原版：当前模组 > 额外模组（兼容层）> 原版。
 * 前缀语义依据 RWX `CustomUnitConfigParser.java`：
 *  ROOT: 模组自身（:348-355 / :3069-3075 / :3144-3150）、CORE: 原版 units/（:356-357 / :3065-3067 / :3140-3142）、
 *  SHARED: 原版 units/shared/（:3061-3063 / :3136-3138）、SHADOW: 仅图片前缀（:3132-3135 / :3152-3155）。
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
                copyFrom: CORE:tanks/tank.ini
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

            val parent = index.resolveUnitRef("CORE:tanks/tank.ini")
            assertNotNull(parent, "CORE: 路径 copyFrom 应命中原版 tank 模板（原版仅按路径严格匹配）")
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
            // 原版只按路径严格匹配（FileHelper.java:219-221），裸文件名/裸 stem 不再兜底，
            // 同名不同目录不应串配（审计 2.6.3 / 3.4，真实模组 16 组重名 stem）。
            assertNull(index.resolveUnitRef("tank.ini"), "裸文件名不再按 stem 兜底")
            assertNull(index.resolveUnitRef("tank"), "裸名 stem 不再兜底")
            assertNull(index.resolveUnitRef("TANK"), "裸名大小写 stem 不再兜底")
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

            assertTrue(index.hasProjectAsset("units/tanks/tank.png"), "原版全路径图片应命中")
            assertTrue(index.hasProjectAsset("CORE:tanks/tank.png"), "CORE: 前缀应映射到原版 units/")
            assertTrue(index.hasProjectAsset("units/shared/beam1.png"), "原版 shared 全路径图片应命中")
            assertTrue(index.hasProjectAsset("SHARED:beam1.png"), "SHARED: 前缀应映射到原版 units/shared/")
            assertFalse(index.hasProjectAsset("tank.png"), "裸名不再按 basename 兜底（审计 2.6.5）")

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

            File(dir, "local_pic.png").writeBytes(ByteArray(8))
            assertTrue(index.hasProjectAsset("local_pic.png"), "项目内真实图片应命中")
            assertTrue(index.hasProjectAsset("auto"), "auto 占位返回 true")
            assertTrue(index.hasProjectAsset("none"), "none 占位返回 true")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 6. 额外模组（.rwmod）：包内 ini 可被 copyFrom 解析（兼容层）
    // ---------------------------------------------------------------------

    @Test
    fun rwmodIniCanBeCopyFromExtraMod() {
        val dir = newTempDir()
        try {
            val zipFile = File(dir, "extra_mod.rwmod")
            ZipOutputStream(zipFile.outputStream()).use { zo ->
                val entry = ZipEntry("units/mod/extra_template.ini")
                zo.putNextEntry(entry)
                zo.write("[core]\nname: extra_template\nmaxHp: 333\n".toByteArray())
                zo.closeEntry()
            }
            assertTrue(EngineProjectLoader.readRwmodInis(zipFile).isNotEmpty(), ".rwmod 应能读出 ini 文本")

            val childText = """
                [core]
                copyFrom: mod/extra_template.ini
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

            val hit = index.resolveUnitRef("mod/extra_template.ini")
            assertNotNull(hit, "归档内模板应作为额外模组被解析")
            assertEquals(DocOrigin.EXTRA, index.originOf(hit!!), "额外模组文档来源标记为 EXTRA")

            val merged = BuiltInValidator.mergeInherited(
                index, index.currentDoc, mutableSetOf<String>(), mutableListOf<ValidationIssue>()
            )
            assertEquals("333", merged["core"]?.get("maxhp"), "应继承归档模板的 maxHp")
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

    // ---------------------------------------------------------------------
    // 8. 多父 copyFrom：reverse 后先占坑者赢；后列出的父覆盖先列出的父
    // ---------------------------------------------------------------------

    @Test
    fun multiParent_copyFrom_priorityAndFill() {
        val dir = newTempDir()
        try {
            File(dir, "parentA.ini").writeText(
                """
                [core]
                radius: 10
                speed: 5
                """.trimIndent()
            )
            File(dir, "parentB.ini").writeText(
                """
                [core]
                radius: 20
                maxHp: 300
                """.trimIndent()
            )
            val childText = """
                [core]
                copyFrom: parentA, parentB
                name: multi_parent
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)

            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            val merged = BuiltInValidator.mergeInherited(
                index, index.currentDoc, mutableSetOf<String>(), mutableListOf<ValidationIssue>()
            )
            assertEquals("20", merged["core"]?.get("radius"), "后列出的 parentB 先占坑，radius 应取 B 的 20")
            assertEquals("5", merged["core"]?.get("speed"), "parentA 独有的 speed 应补缺")
            assertEquals("300", merged["core"]?.get("maxhp"), "parentB 独有的 maxHp 应继承")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 9. 递归相对路径：父模板再 copyFrom 子目录中的模板，相对路径解析生效
    // ---------------------------------------------------------------------

    @Test
    fun recursiveRelativePath_copyFromChain() {
        val dir = newTempDir()
        try {
            val sub = File(dir, "sub").apply { mkdirs() }
            File(sub, "deep.ini").writeText(
                """
                [core]
                maxHp: 120
                """.trimIndent()
            )
            File(dir, "parentA.ini").writeText(
                """
                [core]
                copyFrom: sub/deep.ini
                radius: 8
                """.trimIndent()
            )
            val childText = """
                [core]
                copyFrom: parentA
                name: recursive_child
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)

            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            val merged = BuiltInValidator.mergeInherited(
                index, index.currentDoc, mutableSetOf<String>(), mutableListOf<ValidationIssue>()
            )
            assertEquals("120", merged["core"]?.get("maxhp"), "应递归继承子目录 deep.ini 的 maxHp")
            assertEquals("8", merged["core"]?.get("radius"), "应继承 parentA 的 radius")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 10. copyFrom 含 `..` 拒绝（:345-347）
    // ---------------------------------------------------------------------

    @Test
    fun copyFrom_dotDot_rejected() {
        val dir = newTempDir()
        try {
            val childText = """
                [core]
                copyFrom: ../other/base
                name: dotdot_child
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            assertNull(index.resolveCopyFromPath(index.currentDoc, "../other/base"), "含 `..` 的 copyFrom 不应解析到目标")
            val merged = index.mergeUnit(index.currentDoc)
            assertTrue(merged.errors.any { it.contains("copyFrom") }, "含 `..` 的 copyFrom 应记录加载错误")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 11. 节内 @copyFromSection：精确节名继承；目标节缺失报错
    // ---------------------------------------------------------------------

    @Test
    fun sectionInheritance_copyFromSection() {
        val dir = newTempDir()
        try {
            val childText = """
                [core]
                name: section_inherit
                [turret_1]
                @copyFromSection: turret_base
                x: 4
                [turret_base]
                y: 9
                heat: 0.5
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)

            val merged = index.mergeUnit(index.currentDoc)
            assertEquals("9", merged.sections["turret_1"]?.get("y"), "应继承 turret_base 的 y")
            assertEquals("0.5", merged.sections["turret_1"]?.get("heat"), "应继承 turret_base 的 heat")
            assertEquals("4", merged.sections["turret_1"]?.get("x"), "子级 x 保留")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sectionInheritance_missingTarget_reportsError() {
        val dir = newTempDir()
        try {
            val childText = """
                [core]
                name: section_missing
                [turret_1]
                @copyFromSection: no_such_section
                x: 4
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            val merged = index.mergeUnit(index.currentDoc)
            assertTrue(merged.errors.any { it.contains("no_such_section") }, "目标节缺失应记录错误")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 12. @copyFrom_skipThisSection：父节整节跳过（IniFile.merge:866）
    // ---------------------------------------------------------------------

    @Test
    fun skipSection_notMerged() {
        val dir = newTempDir()
        try {
            File(dir, "base.ini").writeText(
                """
                [core]
                maxHp: 100
                [secret]
                @copyFrom_skipThisSection: true
                hidden: 1
                [normal]
                shown: 2
                """.trimIndent()
            )
            val childText = """
                [core]
                copyFrom: base
                name: skip_child
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            val merged = index.mergeUnit(index.currentDoc)
            assertNull(merged.sections["secret"]?.get("hidden"), "标记跳过的节不应合并")
            assertEquals("2", merged.sections["normal"]?.get("shown"), "普通节应正常合并")
            assertEquals("100", merged.sections["core"]?.get("maxhp"), "core 应正常合并")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 13. dont_load：原始 ini 判定（合并前），不进入单位索引
    // ---------------------------------------------------------------------

    @Test
    fun dontLoad_excludedFromUnitIndex() {
        val dir = newTempDir()
        try {
            File(dir, "hidden.ini").writeText(
                """
                [core]
                name: hidden_unit
                dont_load: true
                """.trimIndent()
            )
            val childText = "[core]\nname: loader\n"
            val child = File(dir, "loader.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            assertTrue(index.documents.none { it.relativePath == "hidden.ini" }, "dont_load 的 ini 不应进入单位索引")
            assertNotNull(index.currentDoc)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 14. all-units.template：同目录模板补缺；子目录模板覆盖父级
    // ---------------------------------------------------------------------

    @Test
    fun allUnitsTemplate_appliesToDirAndNested() {
        val dir = newTempDir()
        try {
            File(dir, "all-units.template").writeText(
                """
                [core]
                maxHp: 50
                templateFlag: root
                """.trimIndent()
            )
            val sub = File(dir, "sub").apply { mkdirs() }
            File(sub, "all-units.template").writeText(
                """
                [core]
                maxHp: 80
                templateFlag: nested
                """.trimIndent()
            )
            File(dir, "root_unit.ini").writeText("[core]\nname: root_unit\n")
            File(sub, "nested_unit.ini").writeText("[core]\nname: nested_unit\n")

            val rootIdx = EngineProjectLoader.load(
                File(dir, "root_unit.ini").absolutePath, "[core]\nname: root_unit\n", dir.absolutePath
            )
            val rootMerged = rootIdx.mergeUnit(rootIdx.currentDoc)
            assertEquals("50", rootMerged.sections["core"]?.get("maxhp"), "根目录单位应用根模板")
            assertEquals("root", rootMerged.sections["core"]?.get("templateflag"))

            val nestedIdx = EngineProjectLoader.load(
                File(sub, "nested_unit.ini").absolutePath, "[core]\nname: nested_unit\n", dir.absolutePath
            )
            val nestedMerged = nestedIdx.mergeUnit(nestedIdx.currentDoc)
            assertEquals("80", nestedMerged.sections["core"]?.get("maxhp"), "子目录单位应用子目录模板（覆盖父级）")
            assertEquals("nested", nestedMerged.sections["core"]?.get("templateflag"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 15. overrideAndReplace：有效目标解析成功；无效目标 resolved 为 null
    // ---------------------------------------------------------------------

    @Test
    fun overrideAndReplace_resolvesExistingAndMissing() {
        val dir = newTempDir()
        try {
            File(dir, "other.ini").writeText("[core]\nname: other_unit\n")
            val okText = """
                [core]
                name: ok_overrider
                overrideAndReplace: other_unit
            """.trimIndent()
            val ok = File(dir, "ok.ini")
            ok.writeText(okText)
            val okIdx = EngineProjectLoader.load(ok.absolutePath, okText, dir.absolutePath)
            val okRef = okIdx.overrideRefs(okIdx.currentDoc).single()
            assertNotNull(okRef.resolved, "有效 overrideAndReplace 目标应解析到 other_unit")
            assertEquals("other_unit", okRef.resolved?.section("core")?.value("name"))

            val badText = """
                [core]
                name: bad_overrider
                overrideAndReplace: missing_unit
            """.trimIndent()
            val bad = File(dir, "bad.ini")
            bad.writeText(badText)
            val badIdx = EngineProjectLoader.load(bad.absolutePath, badText, dir.absolutePath)
            val badRef = badIdx.overrideRefs(badIdx.currentDoc).single()
            assertNull(badRef.resolved, "无效 overrideAndReplace 目标应解析为 null")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 16. 名称解析：core.name 区分大小写；altNames 命中（:1233-1238 / :1260-1272）
    // ---------------------------------------------------------------------

    @Test
    fun nameResolution_caseSensitiveAndAltNames() {
        val dir = newTempDir()
        try {
            val text = """
                [core]
                name: MyUnit
                altNames: my_alt, alt_two
            """.trimIndent()
            val f = File(dir, "unit.ini")
            f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)

            assertNotNull(index.unitByName("MyUnit"), "区分大小写：精确 name 命中")
            assertNull(index.unitByName("myunit"), "区分大小写：小写 name 不应命中")
            assertNotNull(index.unitByName("my_alt"), "altNames 应命中")
            assertNotNull(index.unitByName("alt_two"), "altNames 第二个应命中")
            assertNull(index.unitByName("no_such"), "不存在的名称返回 null")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 17. mod-info.txt：标题/描述/minVersion 解析；壳目录自动下移
    // ---------------------------------------------------------------------

    @Test
    fun modInfo_parsedAndShellDirShift() {
        val dir = newTempDir()
        try {
            val inner = File(dir, "inner_mod").apply { mkdirs() }
            File(inner, "mod-info.txt").writeText(
                """
                [mod]
                title: 测试模组
                description: 第一行\n第二行
                minVersion: v1.10
                """.trimIndent()
            )
            val unit = File(inner, "unit.ini")
            unit.writeText("[core]\nname: mi_unit\n")
            val index = EngineProjectLoader.load(unit.absolutePath, "[core]\nname: mi_unit\n", dir.absolutePath)

            val mi = index.modInfo
            assertNotNull(mi, "应解析到 mod-info.txt")
            assertEquals("测试模组", mi?.title)
            assertTrue(mi?.description?.contains("\n") == true, "description 中 \\n 应替换为换行")
            assertEquals("v1.10", mi?.minVersion)
            assertNull(mi?.minVersionProblem, "合法版本格式不应有问题")
            assertEquals(inner.absolutePath, mi?.sourceRoot?.absolutePath, "壳目录应自动下移到含 mod-info.txt 的子目录")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun modInfo_badMinVersion_reportsProblem() {
        val dir = newTempDir()
        try {
            File(dir, "mod-info.txt").writeText(
                """
                [mod]
                minVersion: vX.Y.Z
                """.trimIndent()
            )
            val unit = File(dir, "unit.ini")
            unit.writeText("[core]\nname: bad_ver\n")
            val index = EngineProjectLoader.load(unit.absolutePath, "[core]\nname: bad_ver\n", dir.absolutePath)
            assertNotNull(index.modInfo?.minVersionProblem, "非法版本格式应记录问题描述")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 18. 资源路径 `..` 越界（PC canonical 规则）拒绝；目录内相对路径放行
    // ---------------------------------------------------------------------

    @Test
    fun assetDotDot_escapedRejectedInsideAllowed() {
        val dir = newTempDir()
        try {
            val sub = File(dir, "assets").apply { mkdirs() }
            File(sub, "pic.png").writeBytes(ByteArray(8))
            val f = File(dir, "unit.ini")
            f.writeText("[core]\nname: asset_dotdot\n")
            val index = EngineProjectLoader.load(f.absolutePath, f.readText(), dir.absolutePath)

            assertTrue(index.hasProjectAsset("assets/pic.png"), "目录内相对路径应命中")
            assertFalse(index.hasProjectAsset("../etc/passwd"), "越界 `..` 路径应拒绝")
            assertTrue(index.hasProjectAsset("assets/../assets/pic.png"), "归一化后仍在根内的 `..` 应放行")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 19. .rwmod 壳目录剥离 + 大小写不敏感条目回退
    // ---------------------------------------------------------------------

    @Test
    fun rwmod_shellDirStripped_caseInsensitiveLookup() {
        val dir = newTempDir()
        try {
            val zipFile = File(dir, "shell.rwmod")
            ZipOutputStream(zipFile.outputStream()).use { zo ->
                zo.putNextEntry(ZipEntry("ShellDir/Units/MyTemplate.ini"))
                zo.write("[core]\nname: shell_template\nmaxHp: 77\n".toByteArray())
                zo.closeEntry()
            }
            val inis = EngineProjectLoader.readRwmodInis(zipFile)
            assertTrue(inis.containsKey("Units/MyTemplate.ini") || inis.containsKey("units/mytemplate.ini") ||
                inis.values.any { it.contains("shell_template") }, "壳目录前缀应被剥离")

            val childText = """
                [core]
                copyFrom: units/mytemplate.ini
                name: shell_child
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(
                child.absolutePath, childText, dir.absolutePath,
                extraModRoots = listOf(zipFile.absolutePath)
            )
            val hit = index.resolveUnitRef("units/mytemplate.ini")
            assertNotNull(hit, "大小写不敏感路径解析应命中壳目录内模板")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 20. MOD|<uuid> 前缀解析到当前模组根（applyModPath:101-136）
    // ---------------------------------------------------------------------

    @Test
    fun modUuidPrefix_resolvesToCurrentMod() {
        val dir = newTempDir()
        try {
            File(dir, "other.ini").writeText("[core]\nname: mod_target\n")
            val text = """
                [core]
                name: mod_prefix_child
            """.trimIndent()
            val f = File(dir, "child.ini")
            f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)
            val uuid = index.modUuid
            assertNotNull(uuid)
            val hit = index.resolveCopyFromPath(index.currentDoc, "MOD|$uuid/other.ini")
            assertNotNull(hit, "MOD|<当前uuid> 应解析到当前模组内单位")
            assertNull(index.resolveCopyFromPath(index.currentDoc, "MOD|${"0".repeat(32)}/other.ini"), "其它 uuid 不应命中")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 21. 原版全量冒烟：打包 131 个 ini 均可被加载，mergeUnit 不抛异常
    // ---------------------------------------------------------------------
    @Test
    fun vanillaCatalog_smokeLoadAll() {
        if (!hasVanillaAssets()) return
        val inis = vanillaInis()
        assertTrue(inis.size > 100, "应扫描到大量原版 ini，实际 ${inis.size}")
        var failed = 0
        for ((rel, text) in inis) {
            val index = EngineProjectLoader.load(
                "vanilla/$rel", text, vanillaUnitsDir.absolutePath, vanillaInis = inis
            )
            try {
                index.mergeUnit(index.currentDoc)
            } catch (_: Throwable) {
                failed++
            }
        }
        assertEquals(0, failed, "原版 ini 合并冒烟不应有失败：$failed")
    }

    // ---------------------------------------------------------------------
    // 22. 内置枚举单位短名：isBuiltinUnit 大小写不敏感；overrideRefs 标记 builtin
    // ---------------------------------------------------------------------

    @Test
    fun builtinUnitName_recognized() {
        val dir = newTempDir()
        try {
            val text = """
                [core]
                name: builtin_ref
                overrideAndReplace: tank, TANK, missing_unit
            """.trimIndent()
            val f = File(dir, "unit.ini")
            f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)

            assertTrue(index.isBuiltinUnit("tank"), "tank 为内置枚举短名")
            assertTrue(index.isBuiltinUnit("TANK"), "内置枚举名大小写不敏感")
            assertFalse(index.isBuiltinUnit("missing_unit"), "未知名称不应判为内置")

            val refs = index.overrideRefs(index.currentDoc)
            val byRaw = refs.associate { it.raw to it }
            assertTrue(byRaw["tank"]!!.builtin, "内置枚举目标标记 builtin")
            assertTrue(byRaw["TANK"]!!.builtin, "大写内置枚举同样标记 builtin")
            assertFalse(byRaw["missing_unit"]!!.builtin, "未知目标不标记 builtin")
            assertNull(byRaw["tank"]!!.resolved, "内置枚举在引擎侧无 IniDocument")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 23. minVersion 三段 + p 构建号比较（引擎版本常量 1.15）
    // ---------------------------------------------------------------------

    @Test
    fun minVersion_comparedAgainstEngineVersion() {
        val dir = newTempDir()
        try {
            val results = mutableListOf<Pair<String, String?>>()
            fun loadModInfo(version: String) {
                File(dir, "mod-info.txt").writeText("[mod]\nminVersion: $version\n")
                val unit = File(dir, "unit.ini")
                unit.writeText("[core]\nname: mv_unit\n")
                val index = EngineProjectLoader.load(unit.absolutePath, "[core]\nname: mv_unit\n", dir.absolutePath)
                results.add(version to index.modInfo!!.minVersionProblem)
            }

            loadModInfo("1.10")
            loadModInfo("1.16")
            loadModInfo("vX.Y.Z")

            val byVer = results.associate { it.first to it.second }
            assertNull(byVer["1.10"], "1.10 ≤ 引擎 1.15，不应有问题")
            assertNotNull(byVer["1.16"], "1.16 > 引擎 1.15，应报版本过低")
            assertTrue(byVer["1.16"]!!.contains("Requires version: 1.16"))
            assertNotNull(byVer["vX.Y.Z"], "非法版本格式应记录问题")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 24. mod-info：music / thumbnail / steam.dat 全量字段解析
    // ---------------------------------------------------------------------

    @Test
    fun modInfo_musicThumbnailSteamFieldsParsed() {
        val dir = newTempDir()
        try {
            File(dir, "mod-info.txt").writeText(
                """
                [mod]
                title: 字段模组
                thumbnail: icon.png
                [music]
                sourceFolder: music/
                whenUsingUnitsFromThisMod_playExclusively: true
                addToNormalPlaylist: false
                """.trimIndent()
            )
            File(dir, "steam.dat").writeText("[steam]\nid: 76561198000000001\n")
            val unit = File(dir, "unit.ini")
            unit.writeText("[core]\nname: field_unit\n")
            val index = EngineProjectLoader.load(unit.absolutePath, "[core]\nname: field_unit\n", dir.absolutePath)
            val mi = index.modInfo
            assertNotNull(mi)
            assertEquals("icon.png", mi!!.thumbnail)
            assertEquals("music/", mi.musicFolder)
            assertTrue(mi.playMusicExclusively)
            assertFalse(mi.addToNormalPlaylist)
            assertEquals(76561198000000001L, mi.steamId)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 25. NEW_PATH|maps2 前缀：解析到外部 maps 目录；无清单时不误报
    // ---------------------------------------------------------------------

    @Test
    fun newPathMaps2_prefixRecognized() {
        val dir = newTempDir()
        try {
            val f = File(dir, "unit.ini")
            f.writeText("[core]\nname: newpath_unit\n")
            val index = EngineProjectLoader.load(f.absolutePath, f.readText(), dir.absolutePath)
            // 未提供原版清单：外部 maps 前缀无法核实，不误报缺失
            assertTrue(index.hasProjectAsset("NEW_PATH|maps2/level1/map.tmx"), "NEW_PATH|maps2 外部资源不误报")
            assertNull(index.resolveCopyFromPath(index.currentDoc, "NEW_PATH|maps2/x.ini"), "maps 路径不参与单位索引解析")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 26. 节内跨层继承：父模板提供的目标节，被子级 @copyFromSection 引用补键
    // ---------------------------------------------------------------------

    @Test
    fun sectionInheritance_crossLayerFromParentTemplate() {
        val dir = newTempDir()
        try {
            File(dir, "base.ini").writeText(
                """
                [core]
                maxHp: 100
                [turret_base]
                y: 9
                heat: 0.5
                """.trimIndent()
            )
            val childText = """
                [core]
                copyFrom: base
                name: cross_layer_child
                [turret_1]
                @copyFromSection: turret_base
                x: 4
            """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)

            val merged = index.mergeUnit(index.currentDoc)
            assertEquals("9", merged.sections["turret_1"]?.get("y"), "应从父模板 turret_base 补 y")
            assertEquals("0.5", merged.sections["turret_1"]?.get("heat"), "应从父模板 turret_base 补 heat")
            assertEquals("4", merged.sections["turret_1"]?.get("x"), "子级 x 保留")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 27. altNames 中 NONE 被忽略（Parser:1233-1238）
    // ---------------------------------------------------------------------

    @Test
    fun altNames_NONE_isIgnored() {
        val dir = newTempDir()
        try {
            val text = """
                [core]
                name: alt_none_unit
                altNames: real_alt, NONE
            """.trimIndent()
            val f = File(dir, "unit.ini")
            f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)

            assertNotNull(index.unitByName("real_alt"), "有效别名应能命中")
            assertNull(index.unitByName("NONE"), "NONE 不应作为别名参与名称解析")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 28. @copyFromSection 多目标逆序：最后列出的目标节优先（Parser:386-387）
    // ---------------------------------------------------------------------

    @Test
    fun copyFromSection_reverseOrder_lastListedWins() {
        val dir = newTempDir()
        try {
            val text = """
                [tgt_a]
                x: 1
                [tgt_b]
                x: 2
                [sec]
                @copyFromSection: tgt_a, tgt_b
            """.trimIndent()
            val f = File(dir, "unit.ini")
            f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)

            val merged = index.mergeUnit(index.currentDoc)
            // 逆序后先应用 tgt_b（x=2 占坑），tgt_a 不能覆盖；冲突键取最后列出者。
            assertEquals("2", merged.sections["sec"]?.get("x"), "逆序后最后列出的 tgt_b 先占坑，x 取 2")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 29. 阴影占位 AUTO / AUTO_ANIMATED 为程序化生成，不指向外部文件（Parser:1373-1397）
    // ---------------------------------------------------------------------

    @Test
    fun hasProjectAsset_autoShadowPlaceholders() {
        val dir = newTempDir()
        try {
            val f = File(dir, "unit.ini")
            f.writeText("[core]\nname: auto_shadow\n")
            val index = EngineProjectLoader.load(f.absolutePath, f.readText(), dir.absolutePath)

            assertTrue(index.hasProjectAsset("AUTO"), "AUTO 剪影阴影不指向外部文件，应可解析")
            assertTrue(index.hasProjectAsset("AUTO_ANIMATED"), "AUTO_ANIMATED 剪影阴影应可解析")
            assertTrue(index.hasProjectAsset("auto"), "小写 auto 占位应可解析")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 30. 中→英还原：内置键表映射中文节名/键名/布尔值（只作用于内存解析文本，保留行号）
    // ---------------------------------------------------------------------

    @Test
    fun builtinTranslatorMapsChineseSectionKeyAndBool() {
        val zh = """
            [核心]
            name: 中文单位
            禁止加载: 真
            [炮塔_1]
            x: 1
        """.trimIndent()
        val en = BuiltinIniTranslator.translate(zh)
        assertTrue(en.contains("[core]"), "节名 核心 应还原为 core")
        assertTrue(en.contains("dont_load: true"), "键 禁止加载 应还原为 dont_load，值 真 应还原为 true")
        assertTrue(en.contains("[turret_1]"), "前缀 炮塔_ 应还原为 turret_")
    }

    @Test
    fun loadAppliesDefaultTranslator_chineseDontLoad() {
        val dir = newTempDir()
        try {
            val text = """
                [核心]
                name: zh_dont_load_unit
                禁止加载: 真
            """.trimIndent()
            val f = File(dir, "unit.ini")
            f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)
            val record = index.records.firstOrNull { it.doc.file.name == "unit.ini" }
            assertNotNull(record)
            assertTrue(record!!.dontLoad, "中文「禁止加载:真」经还原后应识别为 dont_load=true")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun injectedTranslatorTakesPrecedenceOverBuiltin() {
        val dir = newTempDir()
        try {
            val text = "[custom_zh]\nname: x\n"
            val f = File(dir, "unit.ini")
            f.writeText(text)
            // 注入纯 JVM 自定义映射：把 custom_zh 节还原为 core
            val index = EngineProjectLoader.load(
                f.absolutePath, text, dir.absolutePath,
                translator = { it.replace("[custom_zh]", "[core]") }
            )
            assertNotNull(index.currentDoc.section("core"), "注入 translator 后 custom_zh 应还原为 core")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 31. 布尔 / 时间数值解析：中文「真」与 ms 后缀（IniFile.java:761-768）
    // ---------------------------------------------------------------------

    @Test
    fun parseBoolRecognizesChineseTrueAndFalse() {
        assertTrue(parseBool("真"))
        assertFalse(parseBool("假"))
        assertFalse(parseBool("false"))
        assertTrue(parseBool("true"))
        assertTrue(parseBool("1"))
    }

    @Test
    fun parseEngineNumberAcceptsMsSuffix() {
        assertEquals(60.0, parseEngineNumber("1s")!!, 0.001)
        assertEquals(30.0, parseEngineNumber("500ms")!!, 0.001) // 500ms / 16.6667 ≈ 30 tick
        assertEquals(20.0, parseEngineNumber("20")!!, 0.001)
        assertNull(parseEngineNumber("abc"))
    }

    // ---------------------------------------------------------------------
    // 32. 嵌套壳目录递归下钻两层（ModInfo.java:351-371,386-394）
    // ---------------------------------------------------------------------

    @Test
    fun nestedShellDir_drillsTwoLevelsToModInfo() {
        val dir = newTempDir()
        val shell = File(dir, "shell")
        val inner = File(shell, "inner")
        inner.mkdirs()
        File(inner, "mod-info.txt").writeText("[mod]\ntitle: nested\n")
        File(inner, "unit.ini").writeText("[core]\nname: nested_unit\n")

        val index = EngineProjectLoader.load(
            File(inner, "unit.ini").absolutePath,
            "[core]\nname: nested_unit\n",
            dir.absolutePath
        )
        val mi = index.modInfo
        assertNotNull(mi, "递归下钻应找到内层 mod-info.txt")
        assertEquals(inner.absolutePath, mi?.sourceRoot?.absolutePath, "sourceRoot 应下移到含 mod-info.txt 的最深目录")
        assertTrue(mi?.errors?.any { it.contains("extra folder", ignoreCase = true) } == true,
            "根无 txt 而内层找到时应记录 extra folder 错误（ModInfo.java:420）")
    }

    // ---------------------------------------------------------------------
    // 33. 同名 stem 分目录不再误配：路径写错目录应解析失败（审计 2.6.3 / 3.4）
    // ---------------------------------------------------------------------

    @Test
    fun sameStemDifferentDirs_strictPathNoCrossMatch() {
        val dir = newTempDir()
        val dirA = File(dir, "a")
        val dirB = File(dir, "b")
        dirA.mkdirs(); dirB.mkdirs()
        File(dirA, "common.ini").writeText("[core]\nname: common_a\n")
        File(dirB, "common.ini").writeText("[core]\nname: common_b\n")
        val unit = File(dir, "unit.ini")
        unit.writeText("[core]\nname: strict_unit\ncopyFrom: b/common.ini\n")

        val index = EngineProjectLoader.load(unit.absolutePath, unit.readText(), dir.absolutePath)
        // 路径正确：b/common.ini 命中
        val hit = index.resolveUnitRef("b/common.ini")
        assertNotNull(hit)
        // 写错目录：a/common.ini 存在，但引用 c/common.ini 不应命中 b 目录的同名文件
        assertNull(index.resolveUnitRef("c/common.ini"), "同名 stem 在其他目录，路径不符应解析失败")
    }

    // ---------------------------------------------------------------------
    // 未翻译原文值：翻译层把中文单位名/关键字改写后，引用校验必须读 rawValue
    // ---------------------------------------------------------------------

    @Test
    fun iniPropKeepsRawValue_whenTranslatorRewritesReference() {
        val dir = newTempDir()
        try {
            val unit = File(dir, "unit.ini")
            unit.writeText("[core]\nname: 陆地检测点\n[hiddenAction_a]\nspawnUnit: 陆地\n")
            val translator: IniTextTranslator = { t ->
                t.lines().joinToString("\n") { line ->
                    if (line.trimStart().startsWith("name:")) line else line.replace("陆地", "LAND")
                }
            }
            val index = EngineProjectLoader.load(unit.absolutePath, unit.readText(), dir.absolutePath, translator = translator)
            val prop = index.currentDoc.section("hiddenAction_a")?.prop("spawnUnit")
            assertNotNull(prop)
            assertEquals("LAND", prop.value, "译文值应保留翻译后的结果（供键/枚举分类使用）")
            assertEquals("陆地", prop.rawValue, "rawValue 必须保留未翻译原文")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unitRefValidation_usesRawValue_soTranslatedNameDoesNotFalsePositive() {
        val dir = newTempDir()
        try {
            // 真实模组「陆军工厂I.ini」同类写法：name 保留中文（翻译屏蔽），动作里引用中文单位名 陆地；
            // 翻译层会把动作值里的 陆地 改写成 LAND，若用译文校验就会误报 unit-ref-missing。
            val target = File(dir, "陆地检测点.ini")
            target.writeText("[core]\nname: 陆地\ndisplayText: 陆地检测点\n")
            val factory = File(dir, "工厂.ini")
            factory.writeText("[core]\nname: 工厂\n[hiddenAction_a]\nspawnUnit: 陆地\n")
            val translator: IniTextTranslator = { t ->
                t.lines().joinToString("\n") { line ->
                    if (line.trimStart().startsWith("name:")) line else line.replace("陆地", "LAND")
                }
            }
            val index = EngineProjectLoader.load(factory.absolutePath, factory.readText(), dir.absolutePath, translator = translator)
            val report = BuiltInValidator.validate(index)
            val refIssues = report.issues.filter { it.ruleId == "unit-ref-missing" }
            assertTrue(refIssues.isEmpty(), "原文值 陆地 能解析到同模组单位，不应报 unit-ref-missing，实际：${refIssues.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }
}
