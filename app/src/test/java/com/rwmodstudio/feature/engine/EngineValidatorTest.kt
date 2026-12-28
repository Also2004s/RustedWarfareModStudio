package com.rwmodstudio.feature.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 线路 V：BuiltInValidator 规则补全的单元测试。
 * 仅依赖 EngineModels.kt 中的 IniParser / EngineProjectLoader / BuiltInValidator / ValidationReport，
 * 不引用 EngineSpec / EngineSimulator（由其它线路负责）。
 *
 * 定级对照 RWX 逆向源码：
 * - 原版解析抛 RuntimeException / ConfigParseException → ERROR（拒绝加载）。
 * - 原版回退默认值 / 运行期再解析 / 仅告警 → WARNING。
 */
class EngineValidatorTest {

    private fun validateText(dir: File, fileName: String, text: String): ValidationReport {
        val f = File(dir, fileName)
        f.writeText(text)
        val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)
        return BuiltInValidator.validate(index)
    }

    private fun newTempDir(): File =
        File.createTempFile("engine_validator", "").let { f -> f.delete(); f.mkdirs(); f }

    // ======================================================================
    // 既有规则（保留，与 BuiltInEngineSmokeTest.validatorCatchesBrokenCode 对齐）
    // ======================================================================

    @Test
    fun turretProjectileMissing_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "tank.ini",
                """
                [core]
                name: broken_turret
                [attack]
                maxAttackRange: 130
                [turret_1]
                x: 0
                y: 0
                projectile: 99
                [projectile_1]
                directDamage: 25
                speed: 5
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "turret-projectile-missing" },
                "引用不存在的投射物应报 turret-projectile-missing：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun turretAltProjectileMissing_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "tank.ini",
                """
                [core]
                name: broken_alt
                [attack]
                maxAttackRange: 130
                [turret_1]
                x: 0
                y: 0
                projectile: 1
                altProjectile: 77
                altProjectileCondition: if self.completed
                [projectile_1]
                directDamage: 25
                speed: 5
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "turret-alt-projectile-missing" },
                "altProjectile 引用不存在应报 turret-alt-projectile-missing：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun altProjectileWithoutCondition_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "tank.ini",
                """
                [core]
                name: broken_alt_cond
                [attack]
                maxAttackRange: 130
                [turret_1]
                x: 0
                y: 0
                projectile: 1
                altProjectile: 2
                [projectile_1]
                directDamage: 25
                speed: 5
                [projectile_2]
                directDamage: 25
                speed: 5
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "turret-alt-projectile-condition-missing" },
                "altProjectile 缺 altProjectileCondition 应报 ERROR：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun turretProjectileInheritedFromParent_isValid() {
        val dir = newTempDir()
        try {
            File(dir, "base.ini").writeText(
                """
                [core]
                name: base
                [attack]
                maxAttackRange: 130
                [turret_1]
                x: 0
                y: 0
                projectile: 1
                [projectile_1]
                directDamage: 25
                speed: 5
                """.trimIndent()
            )
            val childText = """
                [core]
                copyFrom: base
                name: child
                [turret_2]
                x: 4
                y: 0
                projectile: 1
                """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            val report = BuiltInValidator.validate(index)
            assertTrue(
                report.errors.none { it.ruleId == "turret-projectile-missing" },
                "继承自父模板的投射物引用不应报错：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun illegalMovementType_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [movement]
                movementType: SPACE
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "movement-type-unknown" },
                "非法 movementType 应报 ERROR movement-type-unknown：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun illegalAttackMovement_reportsWarning() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [attack]
                attackMovement: strafe_right
                """.trimIndent()
            )
            assertTrue(
                report.warnings.any { it.ruleId == "attack-movement-unknown" },
                "非法 attackMovement 应报 attack-movement-unknown：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unknownEvent_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTriggerOnEvent: madeUpEvent()
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "event-unknown" },
                "未知事件应报 ERROR event-unknown：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unbalancedAutoTriggerParen_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if self.hp(lessThan=100
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "logic-paren" },
                "括号未配对应报 logic-paren：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyAutoTrigger_reportsWarning() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger:
                """.trimIndent()
            )
            assertTrue(
                report.warnings.any { it.ruleId == "autotrigger-empty" },
                "空 autoTrigger 应报 autotrigger-empty：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unknownMemoryType_reportsWarning() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                @memory hp: int
                """.trimIndent()
            )
            assertTrue(
                report.warnings.any { it.ruleId == "memory-type" },
                "源码不支持的 memory 类型 int 应报 memory-type：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun knownMemoryTypes_areAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                @memory hp: number
                @memory alive: boolean
                @memory tag: string
                @memory target: unit
                @memory tags: string[]
                """.trimIndent()
            )
            assertTrue(
                report.warnings.none { it.ruleId == "memory-type" },
                "源码认可的 memory 类型不应报 memory-type：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================================================================
    // 线路 V 新增：未知键 / 类型 / 枚举 / 引用 / 逻辑函数
    // ======================================================================

    @Test
    fun unknownKey_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                bogusKey: 1
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "unknown-key" },
                "未收录的键应报 ERROR unknown-key：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidBoolean_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                isBio: maybe
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "boolean-invalid" },
                "非 true/false 的布尔值应报 boolean-invalid：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidColor_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [turret_1]
                shoot_light: bluish
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "color-invalid" },
                "非法颜色值应报 color-invalid：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidLandOnGround_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [movement]
                landOnGround: floating
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "enum-invalid" },
                "非法 landOnGround 应报 enum-invalid：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun alsoTriggerAction_missingTarget_reportsWarning() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_a]
        alsoTriggerAction: noSuchAction
                """.trimIndent()
            )
            assertTrue(
                report.warnings.any { it.ruleId == "action-ref-missing" },
                "联动动作目标缺失应报 action-ref-missing：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun spawnUnit_missingTarget_reportsWarning() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [projectile_1]
                spawnUnit: noSuchUnit
                """.trimIndent()
            )
            assertTrue(
                report.warnings.any { it.ruleId == "unit-ref-missing" },
                "spawnUnit 目标单位缺失应报 unit-ref-missing：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun builtFromName_missingTarget_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                builtFrom_1_name: noSuchUnit
                builtFrom_1_pos: 1
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "unit-ref-missing" },
                "builtFrom/canBuild 目标单位缺失应报 ERROR unit-ref-missing：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun copyFromMissing_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                copyFrom: missing_template
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "copyfrom-missing" },
                "copyFrom 目标缺失应报 copyfrom-missing：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun validateAll_reportsOneReportPerDocument() {
        val dir = newTempDir()
        try {
            File(dir, "unit_a.ini").writeText(
                """
                [core]
                name: unit_a
                """.trimIndent()
            )
            File(dir, "unit_b.ini").writeText(
                """
                [core]
                name: unit_b
                """.trimIndent()
            )
            val current = File(dir, "unit_a.ini")
            val index = EngineProjectLoader.load(current.absolutePath, current.readText(), dir.absolutePath)
            val all = BuiltInValidator.validateAll(index)
            assertTrue(all.size >= 2, "validateAll 应覆盖当前文档 + 项目内其它文档，实际 ${all.size}")
            assertTrue(all.keys.any { it.contains("unit_a") })
            assertTrue(all.keys.any { it.contains("unit_b") })
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================================================================
    // G2：逻辑函数参数个数 / 参数名 / 类型混用校验
    // ======================================================================

    @Test
    fun validFunctionArgs_areAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if self.hp(lessThan=50) and max(self.hp, 10) > 0
                """.trimIndent()
            )
            assertTrue(
                report.errors.none { it.ruleId == "logic-arg-count" || it.ruleId == "logic-arg-name" || it.ruleId == "logic-type-mix" },
                "合法参数不应报错：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tooFewArgs_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if max(7) > 0
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "logic-arg-count" },
                "max 参数过少应报 logic-arg-count：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tooManyArgs_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if max(7, 10, 1) > 0
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "logic-arg-count" },
                "max 参数过多应报 logic-arg-count：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unknownParamName_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if self.hp(noSuchParam=1)
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "logic-arg-name" },
                "未知参数名应报 logic-arg-name：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun numberBoolMix_reportsWarning() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if max(self.isMoving, 10) > 0
                """.trimIndent()
            )
            assertTrue(
                report.warnings.any { it.ruleId == "logic-type-mix" },
                "布尔属性混入数值参数应报 WARNING logic-type-mix：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================================================================
    // G2：@memory 先声明检查
    // ======================================================================

    @Test
    fun undeclaredMemoryInExpression_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if memory('missingCount') > 0
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "memory-undeclared" },
                "表达式引用未声明内存应报 memory-undeclared：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun undeclaredMemoryWriteTarget_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: true
                setUnitMemory: missingVar = 1
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "memory-undeclared" },
                "写入未声明内存应报 memory-undeclared：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun declaredMemoryWrite_isAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                @memory count: number
                [action_x]
                autoTrigger: true
                setUnitMemory: count = self.hp
                """.trimIndent()
            )
            assertTrue(
                report.errors.none { it.ruleId == "memory-undeclared" },
                "已声明内存写入不应报错：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun defineUnitMemory_declaresMemoryAndReadsAreAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                defineUnitMemory: number count, boolean flag
                [action_x]
                autoTrigger: if memory(count) > 0 and flag
                """.trimIndent()
            )
            assertTrue(
                report.errors.none { it.ruleId == "memory-undeclared" },
                "defineUnitMemory 声明的内存读取不应报错：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun duplicateMemoryDeclaration_sameTypeAllowed_differentTypeErrors() {
        // 依据：VariableScope.addSingleDefine 271-289 同名同类型直接放行，同名不同类型抛 RuntimeException
        val dir = newTempDir()
        try {
            val same = validateText(dir, "same.ini", "[core]\nname: same\n@memory count: number\n@memory count: number\n")
            assertTrue(same.errors.none { it.ruleId == "memory-type-conflict" || it.ruleId == "memory-duplicate" },
                "同名同类型重复声明应放行：${same.errors.map { it.message }}")
            val diff = validateText(dir, "diff.ini", "[core]\nname: diff\n@memory count: number\n@memory count: boolean\n")
            assertTrue(diff.errors.any { it.ruleId == "memory-type-conflict" },
                "同名不同类型应报 ERROR memory-type-conflict：${diff.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test
    fun memoryWithComma_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                @memory count: number, boolean
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "memory-format" },
                "@memory 含逗号应报 ERROR memory-format：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun memoryInheritedFromCopyFrom_isVisibleToChild() {
        val dir = newTempDir()
        try {
            File(dir, "base.ini").writeText(
                """
                [core]
                name: base
                @memory inheritedCount: number
                """.trimIndent()
            )
            val childText = """
                [core]
                copyFrom: base
                name: child
                [action_x]
                autoTrigger: true
                setUnitMemory: inheritedCount = 1
                """.trimIndent()
            val child = File(dir, "child.ini")
            child.writeText(childText)
            val index = EngineProjectLoader.load(child.absolutePath, childText, dir.absolutePath)
            val report = BuiltInValidator.validate(index)
            assertTrue(
                report.errors.none { it.ruleId == "memory-undeclared" },
                "继承自父模板的内存声明对子级可见：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================================================================
    // 原版目录扫描
    // ======================================================================

    @Test
    fun vanillaTank_hasNoErrorOrWarning() {
        val tank = File("D:/ALSO2004/Rusted Warfare/assets/units/tanks/tank.ini")
        if (!tank.isFile) return
        val text = tank.readText()
        val index = EngineProjectLoader.load(tank.absolutePath, text, tank.parentFile.absolutePath)
        val report = BuiltInValidator.validate(index)
        assertEquals(0, report.errors.size, "原版 tank.ini 不应有错误：${report.errors.map { it.message }}")
        assertEquals(0, report.warnings.size, "原版 tank.ini 不应有警告：${report.warnings.map { it.message }}")
    }

    /**
     * 原版 131 个 ini 扫描：必须 0 ERROR。
     * WARNING 仅允许环境相关的跨文件引用提示（unit-ref-missing / action-ref-missing）——
     * 这类引用在真实 App 由线路 L 的原版/额外模组索引解析；独立单文件加载时无法兜底，按 WARNING 列明。
     */
    @Test
    fun vanillaCatalogScan_hasNoError() {
        val root = File("D:/ALSO2004/Rusted Warfare/assets/units")
        if (!root.isDirectory) return
        var parsed = 0
        var errorCount = 0
        val problems = mutableListOf<String>()
        val allowedWarningRules = setOf("unit-ref-missing", "action-ref-missing")
        root.walkTopDown().filter { it.isFile && it.extension.equals("ini", true) }.forEach { f ->
            val text = f.readText()
            val index = EngineProjectLoader.load(f.absolutePath, text, root.absolutePath)
            val report = BuiltInValidator.validate(index)
            parsed++
            errorCount += report.errors.size
            report.errors.forEach {
                problems.add("E|${f.relativeTo(root).path}|${it.ruleId}|${it.message}")
            }
            report.warnings.filter { it.ruleId !in allowedWarningRules }.forEach {
                problems.add("W|${f.relativeTo(root).path}|${it.ruleId}|${it.message}")
            }
        }
        assertTrue(parsed > 100, "应扫描到大量原版 ini，实际 $parsed")
        assertEquals(0, errorCount, "原版目录出现验证错误：${problems.filter { it.startsWith("E|") }.take(10)}")
        assertTrue(problems.none { it.startsWith("W|") }, "原版目录出现未列明的警告：${problems.filter { it.startsWith("W|") }.take(10)}")
    }

    // ======================================================================
    // 第二波：对齐原版解析期 throw 规则的新增回归测试

    @Test
    fun duplicateSectionSuffixes_mergeLikeOriginalIniFile() {
        // 依据：IniFile.java:240-249 同名节复用同一个 LinkedHashMap，后写键覆盖前键；不产生第二个节/不报重复节名
        val dir = newTempDir()
        try {
            val text = """
                [core]
                name: dup
                [projectile_1]
                directDamage: 10
                [projectile_1]
                directDamage: 20
                [turret_a]
                x: 0
                [turret_a]
                y: 3
                [action_run]
                [action_run]
                """.trimIndent()
            val doc = IniParser.parse(File(dir, "dup.ini"), "dup.ini", text)
            assertEquals(1, doc.sections.count { it.name == "projectile_1" })
            assertEquals(1, doc.sections.count { it.name == "turret_a" })
            assertEquals("20", doc.section("projectile_1")?.value("directDamage"))
            assertEquals("3", doc.section("turret_a")?.value("y"))
            val report = validateText(dir, "dup.ini", text)
            assertTrue(report.errors.none { it.ruleId in setOf("duplicate-projectile", "duplicate-turret", "duplicate-action") },
                "同名节按原版合并，不应报重复节名：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test
    fun reservedUnitName_reportError() {
        val dir = newTempDir()
        try {
            val reserved = validateText(
                dir, "r1.ini",
                """
                [core]
                name: self
                """.trimIndent()
            )
            assertTrue(reserved.errors.any { it.ruleId == "unit-name-reserved" }, "保留名 self 应报错：${reserved.errors.map { it.message }}")
            val prefix = validateText(
                dir, "r2.ini",
                """
                [core]
                name: self.foo
                """.trimIndent()
            )
            assertTrue(prefix.errors.any { it.ruleId == "unit-name-prefix" }, "self. 前缀应报错：${prefix.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingMainImage_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "noimage.ini",
                """
                [core]
                name: no_image
                maxHp: 100
                radius: 10
                [graphics]
                total_frames: 3
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "image-required" }, "主单位贴图缺失应报 image-required：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun techLevelOutOfRange_reportError() {
        val dir = newTempDir()
        try {
            val high = validateText(
                dir, "t1.ini",
                """
                [core]
                name: tl_high
                techLevel: 5
                """.trimIndent()
            )
            assertTrue(high.errors.any { it.ruleId == "numeric-range" && it.message.contains("科技等级") }, "techLevel>3 应报错：${high.errors.map { it.message }}")
            val low = validateText(
                dir, "t2.ini",
                """
                [core]
                name: tl_low
                techLevel: 0
                """.trimIndent()
            )
            assertTrue(low.errors.any { it.ruleId == "numeric-range" && it.message.contains("科技等级") }, "techLevel<1 应报错：${low.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aiUpgradePriorityBounds_reportError() {
        val dir = newTempDir()
        try {
            val bad = validateText(
                dir, "p1.ini",
                """
                [core]
                name: pri_bad
                [ai]
                ai_upgradePriority: 2
                """.trimIndent()
            )
            assertTrue(bad.errors.any { it.ruleId == "numeric-range" && it.message.contains("AI 升级优先级") }, "ai_upgradePriority>1 应报错：${bad.errors.map { it.message }}")
            val ok = validateText(
                dir, "p2.ini",
                """
                [core]
                name: pri_ok
                [ai]
                ai_upgradePriority: -1
                """.trimIndent()
            )
            assertTrue(ok.errors.none { it.ruleId == "numeric-range" && it.message.contains("AI 升级优先级") }, "-1 应为默认合法值：${ok.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun projectileWithoutDamage_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "pd.ini",
                """
                [core]
                name: pd
                [projectile_1]
                speed: 5
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "projectile-no-damage" }, "投射物无伤害应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun beamWithoutBeamImage_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "bm.ini",
                """
                [core]
                name: bm
                [projectile_1]
                directDamage: 10
                beamImageStart: foo.png
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "beam-image-missing" }, "beamImageStart/End 缺 beamImage 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun instantReuseFlagsRequireInstantReuseLast_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ir.ini",
                """
                [core]
                name: ir
                [projectile_1]
                directDamage: 10
                instantReuseLast_acrossTurrets: true
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "instant-reuse-missing" }, "跨炮塔复用标志缺 instantReuseLast 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun effectNeverCreated_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ef.ini",
                """
                [core]
                name: ef
                [effect_x]
                createWhenOverLiquid: false
                createWhenOverLand: false
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "effect-create-never" }, "水陆都不生成应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun effectShadowWithoutShadowImage_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "sh.ini",
                """
                [core]
                name: sh
                [effect_x]
                shadow: true
                image: a.png
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "effect-shadow-missing" }, "shadow:true 缺 imageShadow 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun effectEnumInvalid_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "en.ini",
                """
                [core]
                name: en
                [effect_x]
                blendMode: weird
                priority: bogus
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "enum-invalid" && it.message.contains("blendMode") }, "blendMode 非法枚举应报错：${report.errors.map { it.message }}")
            assertTrue(report.errors.any { it.ruleId == "enum-invalid" && it.message.contains("priority") }, "priority 非法枚举应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun eventParamValidation_reportErrors() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ev.ini",
                """
                [core]
                name: ev
                [hiddenAction_x]
                autoTriggerOnEvent: tookDamage(withTag=foo), newMessage(withProjectileTag='x'), tookDamage(bogus=1), tookDamage(withTag='a', withTag='b')
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "event-param-quoted" }, "事件参数值未加引号应报错：${report.errors.map { it.message }}")
            assertTrue(report.errors.any { it.ruleId == "event-param-unknown" }, "未知事件参数应报错：${report.errors.map { it.message }}")
            assertTrue(report.errors.any { it.ruleId == "event-param-unsupported" }, "事件不支持该参数应报错：${report.errors.map { it.message }}")
            assertTrue(report.errors.any { it.ruleId == "event-param-duplicate" }, "重复事件参数应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun turretCopyFromMissing_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "tc.ini",
                """
                [core]
                name: tc
                [turret_1]
                copyFrom: ghost
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "turret-copyfrom-missing" }, "炮塔 copyFrom 目标缺失应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun actionIdInvalid_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ai.ini",
                """
                [core]
                name: aid
                [action_a]
                id: bad id
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "action-id-invalid" }, "动作 id 含空格应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun illegalResourceCodename_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "rs.ini",
                """
                [core]
                name: rs
                [resource_a b]
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "resource-name-invalid" }, "资源代号含空格应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun nestedTurretAttachment_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "na.ini",
                """
                [core]
                name: na
                [graphics]
                image: x.png
                [turret_1]
                attachedTo: 2
                [turret_2]
                attachedTo: 3
                [turret_3]
                x: 0
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "turret-attach-depth" }, "炮塔挂接到已挂接炮塔应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun guiBuildUnitConflict_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "gb.ini",
                """
                [core]
                name: gb
                [action_a]
                guiBuildUnit: tank
                convertTo: other
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "conflict-gui-build" }, "guiBuildUnit 与 convertTo 同动作应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun limitingRangeBelowMaxAttackRange_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "lr.ini",
                """
                [core]
                name: lr
                [attack]
                maxAttackRange: 200
                [turret_1]
                limitingRange: 100
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "limiting-range" }, "limitingRange 小于 maxAttackRange 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reclaimTagsRequireRepair_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "rc.ini",
                """
                [core]
                name: rc
                canReclaimUnitsOnlyWithTags: tag_x
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "requires-repair" }, "回收标签缺维修能力应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun meleeDistanceWithoutMelee_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "me.ini",
                """
                [core]
                name: me
                [attack]
                meleeEngangementDistance: 5
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "melee-distance-mismatch" }, "近战距离缺 isMelee 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun effectStripIndexMissing_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "si.ini",
                """
                [core]
                name: si
                [effect_x]
                stripIndex: ghost
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "effect-strip-missing" }, "stripIndex 指向缺失效果节应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recursionLimitOutOfRange_reportError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "rl.ini",
                """
                [core]
                name: rl
                autoTriggerOnEventRecursionLimit: 60
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "numeric-range" && it.message.contains("事件递归上限") }, "递归上限>50 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun minimalValidUnit_hasNoErrors() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ok.ini",
                """
                [core]
                name: minimal_ok
                maxHp: 100
                mass: 10
                radius: 10
                [attack]
                canAttack: false
                [graphics]
                image: a.png
                total_frames: 3
                [movement]
                movementType: LAND
                moveSpeed: 1
                """.trimIndent()
            )
            assertTrue(report.errors.isEmpty(), "最小合法单位不应有错误：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================================================================
    // 新增规则（对照 RWX 源码加载期 throw 条件）
    // ======================================================================

    @Test
    fun cooldownTooLow_reportsErrorWithoutOverride() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "cd.ini",
                """
                [core]
                name: cd_low
                autoTriggerCooldownTime: 3
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "cooldown-too-low" }, "冷却<5 且未开 override 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cooldownTooLow_withOverride_isAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "cd.ini",
                """
                [core]
                name: cd_ok
                autoTriggerCooldownTime: 3
                autoTriggerCooldownTime_allowDangerousHighCPU: true
                """.trimIndent()
            )
            assertTrue(report.errors.none { it.ruleId == "cooldown-too-low" }, "开 override 后冷却<5 不应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun scaleTurretImagesToWithoutTurretImage_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "st.ini",
                """
                [core]
                name: st_no_turret
                [graphics]
                image: a.png
                total_frames: 3
                scaleTurretImagesTo: 2
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "scale-turret-no-image" }, "scaleTurretImagesTo>0 缺 image_turret 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legDrawUnderAndOverBody_bothTrue_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "leg.ini",
                """
                [core]
                name: leg_conflict
                [leg_1]
                drawUnderAllUnits: true
                drawOverBody: true
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "leg-draw-conflict" }, "drawUnderAllUnits 与 drawOverBody 同真应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyAutoTriggerOnEvent_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ev.ini",
                """
                [core]
                name: ev_empty
                [action_x]
                autoTriggerOnEvent:
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "event-empty" }, "空 autoTriggerOnEvent 应报 ERROR：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun wobbleFrequencyNonPositive_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "wb.ini",
                """
                [core]
                name: wb_bad
                [graphics]
                image: a.png
                total_frames: 3
                [projectile_1]
                directDamage: 10
                speed: 5
                wobbleFrequency: 0
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "numeric-range" && it.message.contains("摆动频率") }, "wobbleFrequency<=0 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun teamColorRatioOutOfRange_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "tc.ini",
                """
                [core]
                name: tc_bad
                [graphics]
                image: a.png
                total_frames: 3
                [projectile_1]
                directDamage: 10
                speed: 5
                teamColorRatio: 1.5
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "numeric-range" && it.message.contains("队伍配色比例") }, "teamColorRatio>1 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun teamColorRatioWithinRange_isAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "tc.ini",
                """
                [core]
                name: tc_ok
                [graphics]
                image: a.png
                total_frames: 3
                [projectile_1]
                directDamage: 10
                speed: 5
                teamColorRatio: 0.5
                teamColorRatio_sourceRatio: 0.5
                """.trimIndent()
            )
            assertTrue(report.errors.none { it.ruleId == "numeric-range" }, "teamColorRatio 0..1 内不应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun actionStreamingCostWithSwitchPrice_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ac.ini",
                """
                [core]
                name: ac_bad
                [action_x]
                switchPriceWithStreamingCost: true
                streamingCost: 10
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "conflict-action-streaming" }, "动作内 streamingCost 与 switchPrice 同用应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun effectTotalFramesBelowOne_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "ef.ini",
                """
                [core]
                name: ef_bad
                [effect_1]
                image: a.png
                totalFrames: 0
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "anim-frame-range" && it.message.contains("TOTAL_FRAMES") }, "效果 TOTAL_FRAMES<1 应报错：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun upgradedFromUnresolved_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "up.ini",
                """
                [core]
                name: up_mod
                [ai]
                upgradedFrom: nonexistent_unit_xyz
                """.trimIndent()
            )
            assertTrue(report.errors.any { it.ruleId == "unit-ref-missing" }, "upgradedFrom 目标缺失应报 ERROR：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================================================================
    // 对照审计报告：放宽/兜底规则回归（合法值不得误报；中文未还原键不得当未知键）
    // ======================================================================

    @Test
    fun friendlyFireOnlyIgnoreEnemy_isAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "f.ini",
                """
                [core]
                name: ff_ok
                maxHp: 100
                mass: 10
                radius: 10
                [attack]
                canAttack: false
                [projectile_1]
                life: 60
                friendlyFire: only-ignoreEnemy
                """.trimIndent()
            )
            assertTrue(
                report.errors.none { it.ruleId == "boolean-invalid" },
                "friendlyFire=only-ignoreEnemy 为源码合法字面量（CPT:61-69），不应报布尔非法：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun timeValueWithMsSuffix_isAccepted() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "t.ini",
                """
                [core]
                name: ms_ok
                maxHp: 100
                mass: 10
                radius: 10
                [attack]
                canAttack: false
                [movement]
                movementType: LAND
                moveSpeed: 500ms
                """.trimIndent()
            )
            assertTrue(
                report.errors.none { it.ruleId == "numeric-invalid" },
                "带 ms 时间后缀的数值为源码合法（IniFile 761-768），不应报数值非法：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun shadowPlaceholderValues_areNotMissingImage() {
        val dir = newTempDir()
        try {
            // 主图真实落盘，避免主图缺失的 image-missing 干扰阴影占位值断言。
            File(dir, "a.png").writeBytes(ByteArray(4))
            val report = validateText(
                dir, "s.ini",
                """
                [core]
                name: shadow_ok
                maxHp: 100
                mass: 10
                radius: 10
                [attack]
                canAttack: false
                [graphics]
                image: a.png
                image_shadow: AUTO_ANIMATED
                """.trimIndent()
            )
            assertTrue(
                report.warnings.none { it.ruleId == "image-missing" },
                "AUTO/AUTO_ANIMATED/NONE 为阴影占位值，不应报图片缺失：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unmappedCjkKeys_areNotReportedAsUnknown() {
        val dir = newTempDir()
        try {
            // 词典未加载时回退原文：中文节/键/值属于待翻译原文，不得判未知键或类型非法。
            val report = validateText(
                dir, "中文.ini",
                """
                [核心]
                名称: 测试单位
                最大生命: 100
                质量: 10
                半径: 10
                [移动]
                移动类型: 陆地
                """.trimIndent()
            )
            val badRules = setOf("unknown-key", "numeric-invalid", "boolean-invalid", "color-invalid", "enum-invalid")
            assertTrue(
                report.errors.none { it.ruleId in badRules },
                "未还原中文键不得判未知键/类型非法：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun hiddenActionIsVisible_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "h.ini",
                """
                [core]
                name: hidden_vis
                maxHp: 100
                mass: 10
                radius: 10
                [attack]
                canAttack: false
                [hiddenAction_1]
                isVisible: true
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "hidden-isvisible" },
                "hiddenAction 节写 isVisible 应报 ERROR（Parser:2746）：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun duplicateKeyInHiddenActionSection_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "d.ini",
                """
                [core]
                name: dup_action
                maxHp: 100
                mass: 10
                radius: 10
                [attack]
                canAttack: false
                [hiddenAction_1]
                cooldownTime: 10
                cooldownTime: 20
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "duplicate-key" },
                "hiddenAction_ 节内重复键应报 ERROR（Parser:2427-2429）：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun canBuildTargetMissing_reportsError() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "c.ini",
                """
                [core]
                name: build_ref
                maxHp: 100
                mass: 10
                radius: 10
                [attack]
                canAttack: false
                canBuild_1_name: nonexistent_building
                canBuild_1_pos: 1
                """.trimIndent()
            )
            assertTrue(
                report.errors.any { it.ruleId == "unit-ref-missing" },
                "canBuild 目标缺失应报 ERROR（Parser:716）：${report.errors.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ======================================================================
    // 原版源码依据回归（2026-12-28 对齐）
    // ======================================================================

    @Test
    fun onNewMapSpawn_matchesSpawnPointTypeEnumExactlyIgnoringCase() {
        // 依据：SpawnPointType.java:5-11 枚举常量含下划线；IniFile.parseEnum:913-922 name().equalsIgnoreCase
        val dir = newTempDir()
        try {
            val ok = validateText(
                dir, "ok.ini",
                """
                [core]
                name: ok
                onNewMapSpawn: spawnPoint_eachActiveTeam
                """.trimIndent()
            )
            assertTrue(ok.errors.none { it.ruleId == "enum-invalid" },
                "原版 SpawnPointType 合法枚举名不应误报：${ok.errors.map { it.message }}")
            val bad = validateText(
                dir, "bad.ini",
                """
                [core]
                name: bad
                onNewMapSpawn: spawnPoint_eachActiveTeam_typo
                """.trimIndent()
            )
            assertTrue(bad.errors.any { it.ruleId == "enum-invalid" && it.message.contains("onNewMapSpawn") },
                "不在 SpawnPointType 的枚举值应按 getEnum 报错：${bad.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun overrideAndReplace_noneIsNullReference() {
        // 依据：UnitReference.java:119 空串/NONE 返回 null；CustomUnitConfigParser overrideAndReplace 无目标
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                overrideAndReplace: NONE
                """.trimIndent()
            )
            assertTrue(report.errors.none { it.ruleId == "unit-ref-missing" },
                "NONE 不应按单位引用报缺失：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sharedCopyFromParentInSiblingBranches_isNotCycle() {
        // 依据：CustomUnitConfigParser.reloadSingleUnitConfig:332-375 仅用递归层数 >10 判环，不记录 visited
        val dir = newTempDir()
        try {
            File(dir, "base.ini").writeText("[core]\nname: base\n")
            File(dir, "branch.ini").writeText("[core]\nname: branch\ncopyFrom: base.ini\n")
            val text = "[core]\nname: top\ncopyFrom: base.ini, branch.ini\n"
            val f = File(dir, "top.ini"); f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)
            val allIssues = BuiltInValidator.validateAll(index).values.flatMap { it.issues }
            val cycle = allIssues.filter { it.path == f.absolutePath && it.ruleId == "copyfrom-cycle" }
            assertTrue(cycle.isEmpty(), "两个分支共享同一父模板不应判循环：${cycle.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tripleQuoteCopyFromValue_isJoinedLikeOriginalIniFileParse() {
        // 依据：IniFile.java:177-211 三引号多行直接拼接（不插换行），闭合后作为 key:value 解析
        val dir = newTempDir()
        try {
            File(dir, "base.ini").writeText("[core]\nname: base\n")
            val text = "[core]\nname: top\ncopyFrom:\"\"\"\nbase.ini\n\"\"\"\n"
            val f = File(dir, "top.ini"); f.writeText(text)
            val index = EngineProjectLoader.load(f.absolutePath, text, dir.absolutePath)
            val allIssues = BuiltInValidator.validateAll(index).values.flatMap { it.issues }
            val missing = allIssues.filter { it.path == f.absolutePath && it.ruleId == "copyfrom-missing" }
            assertTrue(missing.isEmpty(), "三引号 copyFrom 应拼接出 base.ini：${missing.map { it.message }}")
            // 直接走 IniParser（无翻译器插入空格），核对原版闭合回放后的精确 value
            val doc = IniParser.parse(f, "top.ini", text)
            assertEquals("base.ini", doc.copyFromValue())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun canBuildKeys_coverAllParseCanBuildEntryKeys() {
        // 依据：CustomUnitConfigParser.parseCanBuildEntry:2555-2605（16 键）
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [canBuild_1]
                name: tank
                extraLagHidingInUI: false
                pos: 0
                tech: 0
                forceNano: false
                type: ground
                price: 100
                isGuiBlinking: false
                isVisible: true
                isLocked: false
                isLockedMessage: NONE
                isLockedAlt: false
                isLockedAltMessage: NONE
                isLockedAlt2: false
                isLockedAlt2Message: NONE
                addResources: 0
                """.trimIndent()
            )
            assertTrue(report.errors.none { it.ruleId == "unknown-key" },
                "parseCanBuildEntry 的 16 个键都应被识别：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun actionDynamicKeys_recognizedPerOriginalActions() {
        // 依据：WaypointAction:101/104/107/169/184、MessageAction:41-46、TakeResourcesAction:113、Parser:2869-2870
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                addWaypoint_type: move
                addWaypoint_target_nearestUnit_team: own
                addWaypoint_target_randomUnit_team: enemy
                addWaypoint_unitType: NONE
                addWaypoint_target_mapMustBeReachable: false
                takeResources_includeUnitsWithinRange_team: own
                showMessageToAllPlayers: hi
                showMessageToPlayer: hi
                showMessageToAllEnemyPlayers: hi
                fireTurretXAtGround_count: 1
                """.trimIndent()
            )
            assertTrue(report.errors.none { it.ruleId == "unknown-key" },
                "原版动作读取的键都应被识别：${report.errors.map { it.message }}")
        } finally {
            dir.deleteRecursively()
        }
    }}
