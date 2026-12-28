package com.rwmodstudio.feature.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * EngineSpec 解析层对齐测试：对照 VISUAL_DIGEST §6.1 与 RWX 逆向源码（CustomUnitConfigParser /
 * AnimationConfig / TurretConfig / CustomProjectileTemplate / EffectTemplate）核对解析覆盖。
 *
 * 约定：内置引擎只需「当前单位 + 一个标靶」；这里只校验规格解析，不跑模拟。
 */
class EngineSpecTest {

    private fun specFromText(text: String, dir: File): EngineUnitSpec {
        val ini = File(dir, "spec_test.ini")
        ini.writeText(text)
        val index = EngineProjectLoader.load(ini.absolutePath, text, dir.absolutePath)
        return EngineUnitSpec.from(index)
    }

    // ---------- 内联合成 ini：补齐字段逐项断言 ----------

    @Test
    fun parsesGraphicsShadowStatesAndOffsets() {
        val dir = File.createTempFile("enginespec_g", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                maxHp: 300
                radius: 10
                [graphics]
                image: a.png
                image_wreak: dead.png
                image_turret: t.png
                image_shadow: NONE
                image_shadow_frames: true
                total_frames: 4
                frame_width: 16
                scaleImagesTo: 32
                scaleTurretImagesTo: 40
                image_offsetH: 3
                splastEffectReverse: false
                repairEffect: CUSTOM:rep
                repairEffectAtTarget: rep_t
                repairEffectRate: 6
                reclaimEffect: rec
                reclaimEffectAtTarget: rec_t
                reclaimEffectRate: 7
                lock_leg_rotation_with_main_turret: true
                whenBeingBuiltMakeTransparentTill: 0.5
                imageSmoothing: true
                """.trimIndent(),
                dir
            )
            val g = spec.graphics
            // NONE 显式判别；image_shadow_frames 独立解析（Parser:1372-1403）
            assertTrue(g.shadowIsNone)
            assertFalse(g.shadowIsAuto)
            assertFalse(g.shadowIsAutoAnimated)
            assertTrue(g.imageShadowFrames)
            assertTrue(g.shadowHasFrames) // AUTO_ANIMATED 或 frames=true 任一成立
            assertNull(g.imageShadow)
            // 缩放 / 偏移（Parser:1409-1424,1313-1315）
            assertEquals(32f, g.scaleImagesTo, 0.001f)
            assertEquals(40f, g.scaleTurretImagesTo, 0.001f)
            assertEquals(3f, g.imageOffsetH, 0.001f)
            // 溅落 / 维修 / 回收特效（Parser:1606-1655）
            assertFalse(g.splastEffectReverse)
            assertEquals("CUSTOM:rep", g.repairEffect)
            assertEquals("rep_t", g.repairEffectAtTarget)
            assertEquals(6f, g.repairEffectRate, 0.001f)
            assertEquals("rec", g.reclaimEffect)
            assertEquals("rec_t", g.reclaimEffectAtTarget)
            assertEquals(7f, g.reclaimEffectRate, 0.001f)
            assertTrue(g.lockLegRotationWithMainTurret)
            assertEquals(0.5f, g.whenBeingBuiltMakeTransparentTill, 0.001f)
            assertTrue(g.imageSmoothing)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesAnimationActionsWithPingPongScaleBlendAndOnActions() {
        val dir = File.createTempFile("enginespec_a", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                total_frames: 4
                [animation_attack]
                start: 5
                end: 9
                speed: 10
                pingPong: true
                scale_start: 0.8
                scale_end: 1.2
                blendIn: 4
                blendOut: 6
                playbackRate: 1.5
                onActions: fire, flash
                [animation_created]
                start: 0
                end: 2
                speed: 20
                """.trimIndent(),
                dir
            )
            val attack = assertNotNull(spec.graphics.animations["attack"])
            assertEquals(5, attack.start)
            assertEquals(9, attack.end)
            assertEquals(10f, attack.speed, 0.001f)
            assertTrue(attack.pingPong)
            assertEquals(0.8f, attack.scaleStart, 0.001f)
            assertEquals(1.2f, attack.scaleEnd, 0.001f)
            assertEquals(4f, attack.blendIn, 0.001f)
            assertEquals(6f, attack.blendOut, 0.001f)
            assertEquals("1.5", attack.playbackRate)
            assertEquals(listOf("fire", "flash"), attack.onActions)

            val created = assertNotNull(spec.graphics.animations["created"])
            assertEquals(0, created.start)
            assertEquals(2, created.end)
            assertEquals(20f, created.speed, 0.001f)

            // 未配置的动作仍存在默认项（moving/idle 等），不缺键
            assertNotNull(spec.graphics.animations["moving"])
            assertNotNull(spec.graphics.animations["idle"])
            assertNotNull(spec.graphics.animations["underConstruction"])
            assertNotNull(spec.graphics.animations["repair"])
            assertNotNull(spec.graphics.animations["reclaim"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesTurretLinksWarmupChargeAndLight() {
        val dir = File.createTempFile("enginespec_t", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [turret_1]
                x: 2
                y: -1
                projectile: 1
                attachedTo: 2
                slave: true
                invisible: false
                warmup: 1.5s
                chargeEffectImage: charge.png
                shoot_sound: boom
                shoot_sound_vol: 0.4
                shoot_light: #FF884422
                yAxisScaling: 0.9
                height: 3
                linkDelayWithTurret: 2
                [turret_2]
                x: 0
                y: 0
                [projectile_1]
                directDamage: 20
                life: 60
                """.trimIndent(),
                dir
            )
            val t1 = spec.turrets.first { it.sectionName == "turret_1" }
            assertEquals("2", t1.attachedTo)
            assertEquals("turret_2", t1.attachedToSection)
            assertTrue(t1.slave)
            assertFalse(t1.invisible)
            assertEquals(90f, t1.warmupTicks, 0.001f) // 1.5s × 60
            assertEquals("charge.png", t1.chargeEffectImage)
            assertEquals("boom", t1.shootSound)
            assertEquals(0.4f, t1.shootSoundVol!!, 0.001f)
            assertNotNull(t1.shootLightColor)
            assertEquals(0.9f, t1.yAxisScaling, 0.001f)
            assertEquals(3f, t1.height, 0.001f)
            assertEquals("2", t1.linkDelayWithTurret)
            assertEquals("turret_2", t1.linkedTurretSection)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesProjectileTrailWobbleHitEffectAndBeamAdjacentFields() {
        val dir = File.createTempFile("enginespec_p", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [projectile_1]
                directDamage: 20
                life: 60
                trailEffect: true
                largeHitEffect: true
                lightCastOnGround: true
                wobbleAmplitude: 1.2
                wobbleFrequency: 0.5s
                drawType: 2
                invisible: false
                explodeEffect: CUSTOM:boom
                effectOnCreate: CUSTOM:spawn
                """.trimIndent(),
                dir
            )
            val p = assertNotNull(spec.projectiles["projectile_1"])
            assertTrue(p.hasTrail) // trailEffect: true → hasTrail（CPT:145-146）
            assertTrue(p.largeHitEffect)
            assertTrue(p.lightCastOnGround)
            assertEquals(1.2f, p.wobbleAmplitude, 0.001f)
            assertEquals(30f, p.wobbleFrequency, 0.001f) // 0.5s × 60
            assertEquals(2, p.drawType)
            assertFalse(p.invisible)
            assertEquals("CUSTOM:boom", p.explodeEffect)
            assertEquals("CUSTOM:spawn", p.effectOnCreate)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesEffectTemplateScaleSpeedOffsetsAndEmitChains() {
        val dir = File.createTempFile("enginespec_e", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [effect_myfx]
                image: fx.png
                life: 40
                scaleFrom: 0.7
                scaleTo: 1.2
                scaleXFrom: 0.8
                alpha: 0.6
                xSpeedRelative: 1
                dirSpeed: 2
                pivotOffset: 3
                drawUnderUnits: true
                alsoEmitEffects: CUSTOM:child
                """.trimIndent(),
                dir
            )
            val fx = assertNotNull(spec.customEffects["myfx"])
            assertEquals(40f, fx.lifeTicks, 0.001f)
            assertEquals(0.7f, fx.scaleFrom, 0.001f)
            assertEquals(1.2f, fx.scaleTo, 0.001f)
            assertEquals(0.8f, fx.scaleXFrom, 0.001f)
            assertEquals(1.2f, fx.scaleXTo, 0.001f) // 缺省跟随 scaleTo
            assertEquals(0.6f, fx.alpha, 0.001f)
            assertEquals(1f, fx.xSpeedRelative, 0.001f)
            assertEquals(2f, fx.dirSpeed, 0.001f)
            assertEquals(3f, fx.pivotOffset, 0.001f)
            assertTrue(fx.drawUnderUnits)
            assertEquals("CUSTOM:child", fx.alsoEmitEffects)
            assertEquals("alpha", fx.blendMode)
            assertTrue(fx.liveAfterAttachedDies)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- 原版真实样例：laser_tank / missile_tank ----------

    @Test
    fun vanillaLaserTankLinksAndChargeEffect() {
        val f = File("D:/ALSO2004/Rusted Warfare/assets/units/laser_tank/laser_tank.ini")
        if (!f.isFile) return
        val index = EngineProjectLoader.load(f.absolutePath, f.readText(), f.parent)
        val spec = EngineUnitSpec.from(index)

        val barrel = spec.turrets.first { it.sectionName == "turret_barrel" }
        assertEquals("base", barrel.attachedTo)
        assertEquals("turret_base", barrel.attachedToSection)
        assertTrue(barrel.slave)
        assertEquals(60f, barrel.warmupTicks, 0.001f)
        assertEquals("laser_tank_charge.png", barrel.chargeEffectImage)
        assertEquals(0.5f, barrel.shootSoundVol!!, 0.001f)
        assertEquals("plasma_fire", barrel.shootSound)

        val base = spec.turrets.first { it.sectionName == "turret_base" }
        assertFalse(base.canShoot)

        val laser = assertNotNull(spec.projectiles["projectile_laser"])
        assertTrue(laser.instant)
        assertTrue(laser.laserEffect)
        assertTrue(laser.instantReuseLast)
        assertTrue(laser.largeHitEffect)
        assertNotNull(laser.color)

        val fx = assertNotNull(spec.customEffects["lightslowfade"])
        assertEquals(40f, fx.lifeTicks, 0.001f)
        assertEquals(0.7f, fx.scaleFrom, 0.001f)
        assertEquals(0.7f, fx.scaleTo, 0.001f)
        assertEquals(0.5f, fx.alpha, 0.001f)
        assertTrue(fx.drawUnderUnits)
    }

    @Test
    fun vanillaMissileTankPodsTrailAndWobble() {
        val f = File("D:/ALSO2004/Rusted Warfare/assets/units/missile_tank/missile_tank.ini")
        if (!f.isFile) return
        val index = EngineProjectLoader.load(f.absolutePath, f.readText(), f.parent)
        val spec = EngineUnitSpec.from(index)

        val podLeft = spec.turrets.first { it.sectionName == "turret_2" }
        assertEquals("1", podLeft.attachedTo)
        assertEquals("turret_1", podLeft.attachedToSection)
        assertTrue(podLeft.slave)
        assertTrue(podLeft.invisible)
        assertEquals(2f, podLeft.warmupTicks, 0.001f)
        assertNotNull(podLeft.shootLightColor)

        val podRight = spec.turrets.first { it.sectionName == "turret_3" }
        assertEquals("2", podRight.copyFrom)
        assertEquals("2", podRight.linkDelayWithTurret)
        assertEquals("turret_2", podRight.linkedTurretSection)
        assertEquals(15f, podRight.warmupTicks, 0.001f)

        val p = assertNotNull(spec.projectiles["projectile_1"])
        assertTrue(p.hasTrail) // trailEffect: true
        assertTrue(p.largeHitEffect)
        assertEquals(4, p.frame)
        assertEquals(1.0f, p.wobbleAmplitude, 0.001f)
        assertEquals(42f, p.wobbleFrequency, 0.001f) // 0.7s × 60
    }

    @Test
    fun vanillaTankShadowIsAutoNotNone() {
        val f = File("D:/ALSO2004/Rusted Warfare/assets/units/tanks/tank.ini")
        if (!f.isFile) return
        val index = EngineProjectLoader.load(f.absolutePath, f.readText(), f.parent)
        val spec = EngineUnitSpec.from(index)
        assertTrue(spec.graphics.shadowIsAuto)
        assertFalse(spec.graphics.shadowIsNone)
        assertFalse(spec.graphics.imageShadowFrames)
    }

    @Test
    fun parsesLinkedBuiltTimeAnimationAndQueuedPlayAt() {
        val dir = File.createTempFile("enginespec_l", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [animation_underConstruction]
                start: 0
                end: 1
                [animation_underConstructionWithLinkedBuiltTime]
                start: 0
                end: 3
                speed: 30
                onActions: repair
                onActionsQueuedUnitPlayAt: 18
                """.trimIndent(),
                dir
            )
            val linked = assertNotNull(spec.graphics.animations["underConstructionWithLinkedBuiltTime"])
            assertEquals(3, linked.end)
            assertEquals(30f, linked.speed, 0.001f)
            assertEquals(listOf("repair"), linked.onActions)
            assertEquals(18f, linked.onActionsQueuedUnitPlayAt, 0.001f)
            // 原有建造动画动作仍独立保留（Parser:1668-1671）
            assertNotNull(spec.graphics.animations["underConstruction"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesProjectileTeamColorSourceRatioExplicitAndDefault() {
        val dir = File.createTempFile("enginespec_c", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [projectile_1]
                directDamage: 20
                life: 60
                teamColorRatio: 0.6
                teamColorRatio_sourceRatio: 0.8
                [projectile_2]
                directDamage: 10
                life: 30
                teamColorRatio: 0.6
                """.trimIndent(),
                dir
            )
            val p1 = assertNotNull(spec.projectiles["projectile_1"])
            assertEquals(0.6f, p1.teamColorRatio, 0.001f)
            assertEquals(0.8f, p1.teamColorRatioSourceRatio, 0.001f)
            // 缺省 = 1 - teamColorRatio（CPT:214）
            val p2 = assertNotNull(spec.projectiles["projectile_2"])
            assertEquals(0.4f, p2.teamColorRatioSourceRatio, 0.001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun resolvesTurretNameChainedAndIllegalReference() {
        val dir = File.createTempFile("enginespec_r", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [turret_1]
                x: 0
                y: 0
                [turret_2]
                x: 1
                y: 0
                attachedTo: 1
                [turret_3]
                x: 2
                y: 0
                attachedTo: turret_2
                [turret_4]
                x: 3
                y: 0
                attachedTo: missing_turret
                [projectile_1]
                directDamage: 20
                life: 60
                """.trimIndent(),
                dir
            )
            val t2 = spec.turrets.first { it.sectionName == "turret_2" }
            assertEquals("1", t2.attachedTo)
            assertEquals("turret_1", t2.attachedToSection)
            // 链式引用：turret_3 → turret_2 → turret_1
            val t3 = spec.turrets.first { it.sectionName == "turret_3" }
            assertEquals("turret_2", t3.attachedTo)
            assertEquals("turret_2", t3.attachedToSection)
            // 非法引用解析为 null，不抛异常（对应 findProjectileConfigByName 未命中）
            val t4 = spec.turrets.first { it.sectionName == "turret_4" }
            assertEquals("missing_turret", t4.attachedTo)
            assertNull(t4.attachedToSection)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun turretCopyFrom_resolvesParentAndInheritsMissingFields() {
        val dir = File.createTempFile("enginespec_t", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [turret_1]
                x: 0
                y: 0
                size: 20
                image: base.png
                [turret_2]
                copyFrom: 1
                x: 5
                """.trimIndent(),
                dir
            )
            val t1 = spec.turrets.first { it.sectionName == "turret_1" }
            val t2 = spec.turrets.first { it.sectionName == "turret_2" }
            assertEquals("turret_1", t2.parentTurretSection)
            assertEquals(20f, t2.size, 0.001f, "父炮塔 size 缺则补入（copyFieldsFrom:261-338）")
            assertEquals("base.png", t2.image, "父炮塔图像缺则补入")
            assertEquals(5f, t2.x, 0.001f, "子级已有 x 不被父覆盖")
            assertFalse(t2.turretCopyFromCycle)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun turretCopyFrom_detectsCycle() {
        val dir = File.createTempFile("enginespec_c", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [turret_1]
                copyFrom: 2
                [turret_2]
                copyFrom: 1
                """.trimIndent(),
                dir
            )
            spec.turrets.forEach { assertTrue(it.turretCopyFromCycle) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legArm_parseSectionsAndOneBasedCopyFrom() {
        val dir = File.createTempFile("enginespec_l", "").let { it.delete(); it.mkdirs(); it }
        try {
            val spec = specFromText(
                """
                [core]
                name: spec_test
                [graphics]
                image: a.png
                [leg_1]
                x: 10
                y: 0
                image_leg: leg1.png
                [leg_2]
                copyFrom: 1
                image_leg: leg2.png
                [arm_1]
                copyFrom: 5
                """.trimIndent(),
                dir
            )
            val leg1 = spec.legs.first { it.sectionName == "leg_1" }
            assertTrue(leg1.isLeg)
            assertEquals("leg1.png", leg1.image)
            val leg2 = spec.legs.first { it.sectionName == "leg_2" }
            assertTrue(leg2.isLeg)
            assertEquals(1, leg2.copyFrom)
            assertEquals("leg_1", leg2.parentLegSection)
            assertFalse(leg2.copyFromOutOfRange)
            val arm1 = spec.legs.first { it.sectionName == "arm_1" }
            assertFalse(arm1.isLeg)
            assertEquals(5, arm1.copyFrom)
            assertTrue(arm1.copyFromOutOfRange, "1-based 索引越界（LegConfig.java:157-158）")
        } finally {
            dir.deleteRecursively()
        }
    }
}
