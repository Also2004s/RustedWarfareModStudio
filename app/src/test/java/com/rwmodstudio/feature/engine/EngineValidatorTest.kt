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
    fun illegalMovementType_reportsWarning() {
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
                report.warnings.any { it.ruleId == "movement-type-unknown" },
                "非法 movementType 应报 movement-type-unknown：${report.warnings.map { it.message }}"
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
    fun unknownEvent_reportsWarning() {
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
                report.warnings.any { it.ruleId == "event-unknown" },
                "未知事件应报 event-unknown：${report.warnings.map { it.message }}"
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
    fun unknownKey_reportsWarning() {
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
                report.warnings.any { it.ruleId == "unknown-key" },
                "未收录的键应报 unknown-key：${report.warnings.map { it.message }}"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unknownLogicFunction_reportsWarning() {
        val dir = newTempDir()
        try {
            val report = validateText(
                dir, "m.ini",
                """
                [core]
                name: m
                [action_x]
                autoTrigger: if self.madeUpGetter( > 0)
                """.trimIndent()
            )
            assertTrue(
                report.warnings.any { it.ruleId == "logic-function-unknown" },
                "未知 self 取值函数应报 logic-function-unknown：${report.warnings.map { it.message }}"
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
    fun builtFromName_missingTarget_reportsWarning() {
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
                report.warnings.any { it.ruleId == "unit-ref-missing" },
                "builtFrom 目标单位缺失应报 unit-ref-missing：${report.warnings.map { it.message }}"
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
}
