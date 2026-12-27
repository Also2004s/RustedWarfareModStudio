package com.rwmodstudio.feature.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 线路 F：BuiltInValidator 规则补全的单元测试。
 * 仅依赖 EngineModels.kt 中的 IniParser / EngineProjectLoader / BuiltInValidator / ValidationReport，
 * 不引用 EngineSpec / EngineSimulator（由其它线路负责）。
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

    @Test
    fun vanillaCatalogScan_hasNoErrorOrWarning() {
        val root = File("D:/ALSO2004/Rusted Warfare/assets/units")
        if (!root.isDirectory) return
        var parsed = 0
        var errorCount = 0
        var warnCount = 0
        val problems = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension.equals("ini", true) }.forEach { f ->
            val text = f.readText()
            val index = EngineProjectLoader.load(f.absolutePath, text, root.absolutePath)
            val report = BuiltInValidator.validate(index)
            parsed++
            errorCount += report.errors.size
            warnCount += report.warnings.size
            if (report.errors.isNotEmpty() || report.warnings.isNotEmpty()) {
                problems.add(
                    "${f.relativeTo(root).path}: E=${report.errors.map { it.ruleId }} W=${report.warnings.map { it.ruleId }}"
                )
            }
        }
        assertTrue(parsed > 100, "应扫描到大量原版 ini，实际 $parsed")
        assertEquals(0, errorCount, "原版目录出现验证错误：${problems.take(10)}")
        assertEquals(0, warnCount, "原版目录出现验证警告：${problems.take(10)}")
    }
}
