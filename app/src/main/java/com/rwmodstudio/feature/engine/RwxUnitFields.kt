package com.rwmodstudio.feature.engine

import com.corrodinggames.rts.game.units.UnitMovementType
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig

/**
 * 原版单位字段读取助手。全部字段直接读 [CustomUnitConfig] / [CustomUnitConfig.unitStats]
 * 的原版公共字段，不做任何规则改写、单位换算或字段映射。
 */
object RwxUnitFields {

    /** 单位内部标识（原版 `name`）。 */
    fun id(config: CustomUnitConfig): String = config.name ?: ""

    /** 本地化名称（原版 `displayText.resolveText()`），缺失时回退到内部标识。 */
    fun displayName(config: CustomUnitConfig): String {
        val localized = config.displayText?.resolveText()
        return if (!localized.isNullOrBlank() && localized != "<NO DEFAULT TEXT FOUND>") {
            localized
        } else {
            config.name ?: ""
        }
    }

    /** 造价（原版 `price.credits`）。 */
    fun credits(config: CustomUnitConfig): Int = config.price?.credits ?: 0

    fun maxHp(config: CustomUnitConfig): Int = config.unitStats.maxHp
    fun moveSpeed(config: CustomUnitConfig): Float = config.unitStats.moveSpeed
    fun maxShield(config: CustomUnitConfig): Int = config.unitStats.maxShield
    fun armour(config: CustomUnitConfig): Float = config.unitStats.armour
    fun maxEnergy(config: CustomUnitConfig): Float = config.unitStats.maxEnergy
    fun maxAttackRange(config: CustomUnitConfig): Float = config.unitStats.maxAttackRange
    fun sightRange(config: CustomUnitConfig): Int = config.unitStats.fogOfWarSightRange

    fun isBuilder(config: CustomUnitConfig): Boolean = config.isBuilder
    fun canBuildUnits(config: CustomUnitConfig): Boolean = config.canBuildUnits
    fun isBuildingUnit(config: CustomUnitConfig): Boolean = config.isBuildingUnit
    fun canRepairUnits(config: CustomUnitConfig): Boolean = config.canRepairUnits
    fun isFactory(config: CustomUnitConfig): Boolean = config.isFactory

    /** 移动类型（原版 `movementType` 枚举名）。 */
    fun movementType(config: CustomUnitConfig): String =
        config.movementType?.toString() ?: ""

    /** 移动类型中文显示名（仅界面展示；分类口径与标靶选择器一致：陆地/空军/海军/两栖/其他）。 */
    fun movementTypeLabel(config: CustomUnitConfig): String {
        val type = config.effectiveMovementType ?: config.movementType ?: return ""
        return when (type) {
            UnitMovementType.AIR -> "空军"
            UnitMovementType.WATER -> "海军"
            UnitMovementType.HOVER, UnitMovementType.OVER_CLIFF_WATER -> "两栖"
            UnitMovementType.LAND, UnitMovementType.BUILDING, UnitMovementType.OVER_CLIFF -> "陆地"
            UnitMovementType.NONE -> "其他"
        }
    }

    /** 配置文件路径（原版 `configPath`）。 */
    fun configPath(config: CustomUnitConfig): String = config.configPath ?: ""
}
