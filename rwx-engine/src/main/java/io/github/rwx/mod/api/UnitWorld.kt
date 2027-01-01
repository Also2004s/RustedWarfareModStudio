package io.github.rwx.mod.api

data class WorldPosition(
    val x: Float,
    val y: Float,
    val height: Float = 0f,
) {
    init {
        require(x.isFinite() && y.isFinite() && height.isFinite()) {
            "世界坐标必须为有限数值"
        }
    }
}

data class UnitRuntimeState(
    val ref: UnitRuntimeRef,
    val position: WorldPosition,
    val rotationDegrees: Float,
    val typeId: String = ref.definitionId.orEmpty(),
    val health: Float = 0f,
    val maxHealth: Float = 0f,
    val shield: Float = 0f,
    val maxShield: Float = 0f,
    val energy: Float = 0f,
    val maxEnergy: Float = 0f,
    val armor: Float = 0f,
    val constructionProgress: Float = 1f,
    val radius: Float = 0f,
    val destroyed: Boolean = false,
    val orderable: Boolean = false,
    val alive: Boolean = !destroyed,
    val excludedFromDefeat: Boolean = false,
    val transported: Boolean = false,
    val attached: Boolean = false,
    val airborne: Boolean = false,
    val canMove: Boolean? = null,
    val canAttack: Boolean? = null,
    val isBuilding: Boolean = false,
    val isBuilder: Boolean = false,
    val isFactory: Boolean = false,
    val currentTargetId: Long? = null,
    val tags: Set<String> = emptySet(),
    val availableActions: List<UnitAvailableAction> = emptyList(),
    val properties: kotlin.collections.Map<String, Any?> = emptyMap(),
)

data class UnitAvailableAction(
    val actionId: String,
    val displayName: String? = null,
    val actionType: String? = null,
    val unitTypeId: String? = null,
    val unitTypeIsBuilding: Boolean = false,
    val queueSize: Int = 1,
    val available: Boolean = true,
    val queued: Boolean = false,
    val active: Boolean = false,
    val stockpileCount: Int? = null,
    val cooldownRemainingTicks: Int = 0,
    val cooldownRemainingFraction: Float = 0f,
    val properties: kotlin.collections.Map<String, Any?> = emptyMap(),
)

data class UnitQuery(
    val teamId: Int? = null,
    val definitionIds: Set<String> = emptySet(),
    val includeDestroyed: Boolean = false,
    val center: WorldPosition? = null,
    val radius: Float? = null,
) {
    init {
        require(radius == null || center != null) { "单位查询半径需要中心点" }
        require(radius == null || radius.isFinite() && radius >= 0f) {
            "单位查询半径必须为有限数值且非负"
        }
    }
}

/** Geometry and participation flags without action lists or detailed unit statistics. */
data class UnitPresence(
    val instanceId: Long,
    val teamId: Int,
    val position: WorldPosition,
    val alive: Boolean,
    val orderable: Boolean,
    val excludedFromDefeat: Boolean,
    val transported: Boolean,
    val attached: Boolean,
    val airborne: Boolean,
)

data class UnitSpawnRequest(
    val unitId: String,
    val teamId: Int,
    val position: WorldPosition,
    val rotationDegrees: Float = 0f,
    val initialHealth: Float? = null,
    val constructionProgress: Float = 1f,
) {
    init {
        require(rotationDegrees.isFinite()) { "单位生成朝向必须为有限数值" }
        require(initialHealth == null || initialHealth.isFinite() && initialHealth >= 0f) {
            "单位生成生命值必须为有限数值且非负"
        }
        require(constructionProgress.isFinite() && constructionProgress in 0f..1f) {
            "单位生成建造进度必须在 0 到 1 之间"
        }
    }
}

data class UnitRuntimeUpdate(
    val health: Float? = null,
    val constructionProgress: Float? = null,
) {
    init {
        require(health != null || constructionProgress != null) {
            "单位运行时更新至少包含一个值"
        }
        require(health == null || health.isFinite() && health >= 0f) {
            "单位生命值必须为有限数值且非负"
        }
        require(constructionProgress == null || constructionProgress.isFinite() && constructionProgress in 0f..1f) {
            "单位建造进度必须在 0 到 1 之间"
        }
    }
}

interface UnitWorld {
    /** Returns the current live state, or null when the unit is destroyed or no longer tracked. */
    fun state(ref: UnitRuntimeRef): UnitRuntimeState?

    /** Returns matching units ordered by [UnitRuntimeRef.instanceId]. */
    fun query(query: UnitQuery = UnitQuery()): List<UnitRuntimeState>
    fun presence(query: UnitQuery = UnitQuery()): List<UnitPresence> = query(query).map {
        UnitPresence(
            it.ref.instanceId, it.ref.teamId, it.position, it.alive, it.orderable,
            it.excludedFromDefeat, it.transported, it.attached, it.airborne
        )
    }

    /** Returns false when the referenced unit is no longer live. */
    fun teleport(ref: UnitRuntimeRef, destination: WorldPosition): Boolean

    /** Creates one unit declared by this Mod. */
    fun spawn(request: UnitSpawnRequest): UnitRuntimeRef?

    /** Applies primitive runtime values to a live unit. */
    fun update(ref: UnitRuntimeRef, update: UnitRuntimeUpdate): Boolean
}
