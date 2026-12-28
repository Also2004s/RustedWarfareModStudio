package com.rwmodstudio.feature.engine

import kotlin.math.cos
import kotlin.math.sin

/**
 * 线路 B：运输搭载模型 + 运行时控制器（对齐 RWX 逆向源码，只读参考）。
 *
 * 源码依据（RWX core/src/main/java/com/corrodinggames/rts/）：
 * - CustomUnit.java:373-400（canLoadUnit 装载前全部校验：容量 0 / 卸载中 / 未建成 / 无槽位 / 自身 /
 *   队伍 / 标签 / 移动类型 / canTransport 规则）、
 *   404-410（loadUnit 校验后 loadTransportedUnit）、
 *   413-422（loadTransportedUnit：transportContainer=this、加入 transportedUnits、中立转队、
 *   transportingNewUnit / enteredTransport 事件、取消选中）、
 *   425-431（unloadTransportedUnit：transportUnloadedOrRemovedUnit / leftTransport 事件、
 *   convertToNeutralIfNotTransporting 队伍归零）、
 *   435-443（removeTransportedUnit：移除、transportContainer=null、unloadTransportedUnit）、
 *   446-452（startUnloading：isUnloading + transportUnloadTimer=30）、
 *   455-460（finishUnloading）、
 *   463-470（unloadLastTransportedUnit：弹出最后一名后 ejectTransportedUnit）、
 *   573-587（getTransportedUnitsWeight / getMaxTransportWeight：showTransportBar 关闭返回 -1）、
 *   590-607（dropTransportedUnitsOnDeath / dropTransportedUnits：死亡抛舱、身后 9px、markForDeath）、
 *   774-869（ejectTransportedUnit：出舱落点四点探测；被挡则载员留在舱内不触发卸载事件；
 *   出舱后清零速度/朝向、清航点、挂载攻击目标）、
 *   2028-2039（transportUnitsHealBy：逐 tick 治疗载员）、
 *   2041-2053（连续卸载状态机：间隔计时归零 → 重置间隔 → 空舱停卸 / 弹出最后一名）、
 *   4213-4215（getTransportSlotsNeeded）、4644-4646（canUnloadTransportedUnits 条件）、
 *   5023-5033（hasTransportSpaceFor 按槽位求和）、5036-5047（getUsedTransportSlots）、
 *   5051-5071（changeTeam 队伍级联到载员 / 挂载单位，teamChanged 事件）。
 * - GameViewUtils.java:134-145（canTransport：禁载其他运输 / 建筑 / 空军水军 / 已在舱内 / 已挂载 /
 *   不可运输）。
 * - OrderableUnit.java:155-157（transportedBy / isTransportAttached）、162（transportedUnitCount）、
 *   172/175（transportOffsetX/Y）、864-865（spawnExitLockTimer 向 0 衰减）、
 *   992/2840（锁定期间不寻路/位移）、1188-1200（被搭载方与运输者互相推挤时推重 ×1.7）、
 *   2621-2623（跟随运输者位置 = 运输者位置 + 偏移）。
 * - CustomUnitConfigParser.java:1296-1299（队伍相关布尔）、1817-1845（容量/槽位/类型/标签/禁载规则、
 *   卸载间隔、卸载条件、保航点、死亡处死、治疗量、队伍换队保留）、1912-1919（useAsTransport：
 *   建造者/建筑/容量 0 不作为运输单位）、1952（showTransportBar）。
 * - UnitEventType.java:16（teamChanged）、17-18（transportingNewUnit /
 *   transportUnloadedOrRemovedUnit）、20-21（enteredTransport / leftTransport）。
 *
 * 说明：本模型只做容量/载员/装卸/队伍/事件/槽位/重量/治疗的纯逻辑，供 Simulator 接线；不做编队槽位、
 * 航线、出舱朝向偏移（exit_x/exit_y/exit_dirOffset）与落点阻挡探测的世界查询（由 Simulator 探测后传入）。
 */

/** 中立队伍编号（对齐 PlayerTeam.TEAM_ALL，运输单位未搭载时可回到中立）。 */
const val TRANSPORT_TEAM_NEUTRAL: Int = -1

/**
 * 运输事件回调（对齐 UnitEventType 17-21 / CustomUnit.loadTransportedUnit 419-420、
 * unloadTransportedUnit 426-427、changeTeam 5070）。
 */
interface TransportEvents {
    /** 运输者：搭载了一名新单位（transportingNewUnit）。 */
    fun onTransportingNewUnit(cargo: TransportCargo)

    /** 货物：进入运输者（enteredTransport）。 */
    fun onEnteredTransport(cargo: TransportCargo)

    /** 运输者：卸载/移除一名单位（transportUnloadedOrRemovedUnit）。 */
    fun onTransportUnloadedOrRemoved(cargo: TransportCargo)

    /** 货物：离开运输者（leftTransport）。 */
    fun onLeftTransport(cargo: TransportCargo)

    /** 运输者队伍变更（teamChanged，CustomUnit.changeTeam 5070）；默认空实现，不破坏旧回调。 */
    fun onTeamChanged(transport: TransportModel) {}
}

/** 一名被搭载的货物单位。 */
data class TransportCargo(
    val id: String,
    /** 货物自身队伍；装载后按运输者队伍规则跟随。 */
    var team: Int,
    val state: MovementState,
    /** 货物推重质量（软碰撞对；OrderableUnit 1188-1200：被搭载方与运输者互相推挤时推重 ×1.7）。 */
    val mass: Float,
    /** 装载后是否把货物队伍转换为运输者队伍（对应 CustomUnit.changeTeam 5057-5061 的级联规则）。 */
    val convertTeamOnLoad: Boolean = false,
    /** 是否为挂载单位（isTransportAttached，OrderableUnit:157）。 */
    val isAttached: Boolean = false,
    /** 舱内相对运输者的偏移（transportOffsetX/Y，OrderableUnit:172/175）；卸载出舱落点 = 运输者位置 + 偏移。 */
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,

    /** 占用槽位数（transportSlotsNeeded，CustomUnitConfigParser:1845，默认 1）。 */
    val slotsNeeded: Int = 1,
    /** 货物标签（transportUnitsRequireTag 匹配用，Parser:1822）。 */
    val tags: Set<String> = emptySet(),
    /** 货物移动类型（transportUnitsRequireMovementType 匹配用，Parser:1823-1826）。 */
    val movementType: String = "LAND",
    /** 是否建筑单位（GameViewUtils.canTransport:138，建筑不可被运输）。 */
    val isBuilding: Boolean = false,
    /** 是否空军（canTransport:138/141，受 blockAirAndWater 约束）。 */
    val isAir: Boolean = false,
    /** 是否水军（canTransport:138/141，受 blockAirAndWater 约束）。 */
    val isWater: Boolean = false,
    /** 货物自身是否可作为运输单位（canTransport:135，受 blockOtherTransports 约束）。 */
    val canTransport: Boolean = false,
    /** 是否已在别的运输者舱内（transportContainer != null，canTransport:141）。 */
    val alreadyOnboard: Boolean = false,
    /** 是否已挂载到父实体（parentEntity != null，canTransport:141）。 */
    val parentAttached: Boolean = false,
    /** 是否标记为不可运输（isUntransportable，canTransport:141）。 */
    val isUntransportable: Boolean = false,
    /** 死亡抛舱时是否随运输者一并处死（transportUnitsKillOnDeath，CustomUnit:592/603）。 */
    var markedForDeath: Boolean = false,
)

/**
 * 运输单位模型。
 *
 * @param capacity 最大槽位数（maxTransportingUnits，CustomUnitConfigParser:1817）
 * @param team 运输者队伍；[TRANSPORT_TEAM_NEUTRAL] 表示中立
 * @param whileNeutralConvertToTransportedTeam 中立运输者装载时转为货物队伍（416-418）
 * @param convertToNeutralIfNotTransporting 卸载至空后回到中立（428-430）
 * @param singleSlotPerUnit 每个单位固定占用 1 槽（transportUnitsEachUnitAlwaysUsesSingleSlot，Parser:1829）
 * @param whileNeutralTransportAnyTeam 中立运输者可装载异队单位（Parser:1296；canLoadUnit:377）
 * @param requireTags 仅可装载带这些标签的货物（transportUnitsRequireTag，Parser:1822）
 * @param requireMovementTypes 仅可装载这些移动类型的货物（transportUnitsRequireMovementType，Parser:1823-1826）
 * @param blockAirAndWater 禁载空军/水军（transportUnitsBlockAirAndWaterUnits，Parser:1830）
 * @param blockOtherTransports 禁载其他运输单位（transportUnitsBlockOtherTransports，Parser:1831，默认 true）
 * @param keepCargoTeamOnTeamChange 运输者换队时载员保持原队（transportUnitsOnTeamChangeKeepCurrentTeam，Parser:1844）
 * @param unloadDelayBetweenEachUnit 连续卸载两名单位之间的间隔（tick，Parser:1821，默认 30）
 * @param selfId 运输者自身标识（canLoadUnit:374 的 `baseUnit == this` 自身校验；为空则跳过自身校验）
 * @param showTransportBar 是否显示运输槽位血条（Parser:1952；关闭时重量/上限对外返回 -1，574-586）
 * @param killOnDeath 死亡抛舱时是否处死载员（transportUnitsKillOnDeath，Parser:1833，默认 true）
 * @param keepWaypoints 出舱后是否保留载员航点（transportUnitsKeepWaypoints，Parser:1834；false 时清航点，844-849）
 * @param isBuilder 运输者是否为建造者（useAsBuilder；Parser:1914/1943，仅作可用性提示，canLoadUnit 不检查）
 * @param canUnloadUnits 允许卸载开关（transportUnitsCanUnloadUnits，Parser:1836；具体环境条件由 Simulator 判定传入）
 * @param healPerTick 逐 tick 治疗载员量（transportUnitsHealBy，Parser:1835；健康值由 Simulator 持有，模型只暴露数值）
 */
class TransportModel(
    val capacity: Int,
    var team: Int,
    val whileNeutralConvertToTransportedTeam: Boolean = false,
    val convertToNeutralIfNotTransporting: Boolean = false,
    val singleSlotPerUnit: Boolean = false,
    val whileNeutralTransportAnyTeam: Boolean = false,
    val requireTags: Set<String> = emptySet(),
    val requireMovementTypes: Set<String> = emptySet(),
    val blockAirAndWater: Boolean = false,
    val blockOtherTransports: Boolean = true,
    val keepCargoTeamOnTeamChange: Boolean = false,
    val unloadDelayBetweenEachUnit: Float = 30f,
    val selfId: String? = null,
    val showTransportBar: Boolean = true,
    val killOnDeath: Boolean = true,
    val keepWaypoints: Boolean = false,
    val isBuilder: Boolean = false,
    val canUnloadUnits: Boolean = true,
    val healPerTick: Float = 0f,
) {
    private val _cargo = ArrayList<TransportCargo>()

    /** 事件回调（可空；null 时不触发）。 */
    var events: TransportEvents? = null

    /** 当前载员列表（只读快照）。 */
    val cargo: List<TransportCargo> get() = _cargo.toList()

    /** 已占用槽位数（getUsedTransportSlots，5036-5047）。 */
    val usedTransportSlots: Int
        get() = if (singleSlotPerUnit) {
            _cargo.size
        } else {
            _cargo.sumOf { it.slotsNeeded }
        }

    /** 剩余槽位（对齐 hasTransportSpaceFor 5029：已用 + 待载 ≤ capacity）。 */
    val remainingCapacity: Int get() = (capacity - usedTransportSlots).coerceAtLeast(0)

    /** 当前载员数（对齐 OrderableUnit.transportedUnitCount / CustomUnit.getTransportedUnitCount）。 */
    val transportedUnitCount: Int get() = _cargo.size

    /** 出厂/卸载锁定计时（spawnExitLockTimer；>0 期间不寻路/位移，OrderableUnit:992/2840）。 */
    var spawnExitLockTimer: Float = 0f

    /** 是否正在连续卸载（isUnloading，CustomUnit:450/459）。 */
    var isUnloading: Boolean = false

    /** 单位是否已建造完成（buildProgress ≥ 1.0f，canLoadUnit:374 未建成不可装载）。 */
    var built: Boolean = true

    /** 卸载间隔计时（transportUnloadTimer，CustomUnit:451/2042/2044）。 */
    var transportUnloadTimer: Float = 0f

    /** 货物总质量（供软碰撞对推重计算；运输血条重量用 [usedTransportSlots]，见 getTransportedUnitsWeight 577）。 */
    val cargoMass: Float get() = _cargo.sumOf { it.mass.toDouble() }.toFloat()

    /** 最近一次装载被拒绝的原因（键值见 [rejectReasonOf]；未拒绝为 null），供诊断/日志，不参与判定。 */
    var lastRejectReason: String? = null
        private set

    /**
     * 运输血条重量（getTransportedUnitsWeight 573-578）：showTransportBar 关闭或容量 0 返回 -1。
     */
    val transportBarWeight: Int
        get() = if (capacity == 0 || !showTransportBar) -1 else usedTransportSlots

    /**
     * 运输血条上限（getMaxTransportWeight 582-587）：showTransportBar 关闭或容量 0 返回 -1。
     */
    val transportBarMax: Int
        get() = if (capacity == 0 || !showTransportBar) -1 else capacity

    /** 待载单位是否还有槽位（hasTransportSpaceFor，5023-5033）。 */
    fun hasTransportSpaceFor(cargo: TransportCargo): Boolean {
        val needed = if (singleSlotPerUnit) 1 else cargo.slotsNeeded
        return usedTransportSlots + needed <= capacity
    }

    /**
     * 装载前校验（对齐 canLoadUnit 373-400 + GameViewUtils.canTransport 134-145）。
     * @return 拒绝原因；null 表示通过
     */
    private fun rejectReason(cargo: TransportCargo, allowForeignTeam: Boolean): String? {
        if (capacity == 0) return "capacity-zero"
        if (isUnloading) return "unloading"
        if (!built) return "not-built"
        if (!hasTransportSpaceFor(cargo)) return "no-space"
        // 374：不能装载自身（baseUnit == this）。
        if (selfId != null && cargo.id == selfId) return "self"
        // 377：异队且未强制放行，且（未开启中立可载异队 或 运输者非中立）→ 拒绝。
        if (team != cargo.team && !allowForeignTeam &&
            (!whileNeutralTransportAnyTeam || team != TRANSPORT_TEAM_NEUTRAL)
        ) return "team-mismatch"
        if (requireTags.isNotEmpty() && requireTags.none { it in cargo.tags }) return "tag-required"
        if (requireMovementTypes.isNotEmpty() && cargo.movementType !in requireMovementTypes) return "movement-type-required"
        if (cargo.canTransport && blockOtherTransports) return "cargo-is-transport"
        if (blockAirAndWater && (cargo.isAir || cargo.isWater)) return "cargo-air-water"
        if (cargo.isBuilding) return "cargo-building"
        if (cargo.isUntransportable) return "cargo-untransportable"
        if (cargo.alreadyOnboard) return "cargo-already-onboard"
        if (cargo.parentAttached) return "cargo-parent-attached"
        return null
    }

    /** 暴露装载校验拒绝原因（[rejectReason] 公开只读版）；null 表示可装载。 */
    fun rejectReasonOf(cargo: TransportCargo, allowForeignTeam: Boolean = false): String? {
        return rejectReason(cargo, allowForeignTeam)
    }

    /** 是否可装载（对齐 canLoadUnit 373-400）；不记录诊断原因。 */
    fun canLoad(cargo: TransportCargo, allowForeignTeam: Boolean = false): Boolean {
        return rejectReason(cargo, allowForeignTeam) == null
    }

    /**
     * 装载一名单位（对齐 loadUnit 404-410 / loadTransportedUnit 413-422）。
     * 校验不通过返回 false，原因记入 [lastRejectReason]；成功返回 true。
     *
     * @param cargo 待载单位
     * @param transportPos 运输者当前世界坐标（装载后货物位置跟随，414 行 transportContainer）
     * @param allowForeignTeam 命令级放行异队（loadUnit 第二参 z，canLoadUnit:377）
     */
    fun load(cargo: TransportCargo, transportPos: Pair<Float, Float>, allowForeignTeam: Boolean = false): Boolean {
        val reason = rejectReason(cargo, allowForeignTeam)
        if (reason != null) {
            lastRejectReason = reason
            return false
        }

        // 416-418：中立运输者且开启转换 → 运输者队伍转为货物队伍。
        if (whileNeutralConvertToTransportedTeam && team == TRANSPORT_TEAM_NEUTRAL) {
            team = cargo.team
        }
        if (cargo.convertTeamOnLoad) {
            // 货物队伍跟随运输者（changeTeam 5057-5061 级联语义）。
            cargo.team = team
        }

        _cargo.add(cargo)
        // 搭载后位置跟随运输者（2622-2623），按舱内偏移落位。
        cargo.state.x = transportPos.first + cargo.offsetX
        cargo.state.y = transportPos.second + cargo.offsetY
        cargo.state.isMoving = false

        events?.onTransportingNewUnit(cargo)
        events?.onEnteredTransport(cargo)
        return true
    }

    /**
     * 运输者换队（对齐 CustomUnit.changeTeam 5051-5071）。
     * 未开启 [keepCargoTeamOnTeamChange] 时载员队伍级联跟随；触发 teamChanged 事件。
     */
    fun changeTeam(newTeam: Int) {
        if (team == newTeam) return
        team = newTeam
        if (!keepCargoTeamOnTeamChange) {
            for (c in _cargo) c.team = newTeam
        }
        events?.onTeamChanged(this)
    }

    /**
     * 卸载一名单位（对齐 removeTransportedUnit 435-443 / ejectTransportedUnit 774-869）。
     * 落点被世界阻挡（[exitBlocked]）或当前不满足卸载条件（[canUnload]）时，载员留在舱内、不触发卸载事件
     * （ejectTransportedUnit 805-868：z3=false 时载员重新留在 transportedUnits）。
     *
     * @param id 单位标识
     * @param transportPos 运输者当前世界坐标（计算出舱落点）
     * @param exitBlocked 出舱落点是否被阻挡（由 Simulator 探测传入；源码 791-803 的四点探测）
     * @param canUnload 是否满足卸载条件（transportUnitsCanUnloadCondition，canUnloadTransportedUnits 4645）
     * @return 被卸载的货物；不存在 / 被挡 / 不可卸载返回 null
     */
    fun unload(
        id: String,
        transportPos: Pair<Float, Float>,
        exitBlocked: Boolean = false,
        canUnload: Boolean = true,
    ): TransportCargo? {
        if (!canUnload) return null
        val idx = _cargo.indexOfFirst { it.id == id }
        if (idx < 0) return null
        if (exitBlocked) return null
        val removed = _cargo.removeAt(idx)
        applyExitState(removed, transportPos)

        events?.onTransportUnloadedOrRemoved(removed)
        events?.onLeftTransport(removed)

        // 428-430：载员清空且开启回中立 → 运输者回到中立队伍。
        if (convertToNeutralIfNotTransporting && _cargo.isEmpty()) {
            team = TRANSPORT_TEAM_NEUTRAL
        }
        return removed
    }

    /** 弹出最后一名载员卸载（unloadLastTransportedUnit 463-470）；舱空返回 null。 */
    fun unloadLast(
        transportPos: Pair<Float, Float>,
        exitBlocked: Boolean = false,
        canUnload: Boolean = true,
    ): TransportCargo? {
        if (_cargo.isEmpty()) return null
        val last = _cargo.last()
        return unload(last.id, transportPos, exitBlocked, canUnload)
    }

    /**
     * 卸载全部货物（返回被卸载列表），落点均按运输者位置 + 各舱偏移。
     * 注意：死亡抛舱走 [dropOnDeath]，不触发 leftTransport 事件（dropTransportedUnits 597-607）。
     */
    fun unloadAll(
        transportPos: Pair<Float, Float>,
        exitBlocked: Boolean = false,
        canUnload: Boolean = true,
    ): List<TransportCargo> {
        if (!canUnload) return emptyList()
        val all = _cargo.toList()
        if (exitBlocked) return emptyList()
        _cargo.clear()
        for (removed in all) {
            applyExitState(removed, transportPos)
            events?.onTransportUnloadedOrRemoved(removed)
            events?.onLeftTransport(removed)
        }
        if (convertToNeutralIfNotTransporting) team = TRANSPORT_TEAM_NEUTRAL
        return all
    }

    /**
     * 出舱状态复位（对齐 ejectTransportedUnit 825-849）：落点 = 运输者位置 + 舱偏移；
     * 清零滑行速度；[keepWaypoints] 关闭时航点由 Simulator 侧清（模型不持有航点）。
     */
    private fun applyExitState(cargo: TransportCargo, transportPos: Pair<Float, Float>) {
        cargo.state.x = transportPos.first + cargo.offsetX
        cargo.state.y = transportPos.second + cargo.offsetY
        cargo.state.velocityX = 0f
        cargo.state.velocityY = 0f
        cargo.state.isMoving = false
    }

    /**
     * 死亡抛舱（对齐 dropTransportedUnitsOnDeath 590-594 / dropTransportedUnits 597-607）。
     * 载员放到运输者身后 9px 处；[killCargo] 为 true 时标记随运输者一并处死。
     * 源码此路径直接置 transportContainer=null，不触发 entered/leftTransport 事件。
     */
    fun dropOnDeath(
        killCargo: Boolean,
        transportPos: Pair<Float, Float>,
        headingDeg: Float = 0f,
    ): List<TransportCargo> {
        if (_cargo.isEmpty()) return emptyList()
        val all = _cargo.toList()
        _cargo.clear()
        val rad = Math.toRadians(headingDeg.toDouble())
        for (removed in all) {
            // 600-601：posX + cos(rot)*(-9)，posY + sin(rot)*(-9)。
            removed.state.x = transportPos.first + (cos(rad) * -9.0f).toFloat()
            removed.state.y = transportPos.second + (sin(rad) * -9.0f).toFloat()
            removed.markedForDeath = killCargo
        }
        return all
    }

    /**
     * 死亡抛舱重载（killCargo 缺省取配置 [killOnDeath]，Parser:1833）。
     * 对齐 590-594：舱空时不抛舱、不处死。
     */
    fun dropOnDeath(
        transportPos: Pair<Float, Float>,
        headingDeg: Float = 0f,
        killCargo: Boolean? = null,
    ): List<TransportCargo> {
        return dropOnDeath(killCargo ?: this.killOnDeath, transportPos, headingDeg)
    }

    /** 开始连续卸载（startUnloading 446-452）：置 isUnloading，间隔计时初始 30。 */
    fun startUnloading() {
        if (capacity == 0) return
        isUnloading = true
        transportUnloadTimer = 30f
    }

    /** 结束连续卸载（finishUnloading 455-460）。 */
    fun finishUnloading() {
        if (capacity == 0) return
        isUnloading = false
    }

    /** 卸载间隔计时向 0 衰减（2042：moveTowardsZero）；计时归零后可 eject 下一名。 */
    fun decayUnloadTimer(dt: Float) {
        if (transportUnloadTimer != 0f) {
            transportUnloadTimer = if (transportUnloadTimer > dt) transportUnloadTimer - dt else 0f
        }
    }

    /** 当前是否可卸载下一名（间隔计时已归零）。 */
    val canEjectNext: Boolean get() = transportUnloadTimer <= 0f

    /** 一名卸载完成后重置间隔计时（2044：transportUnloadTimer = delayBetweenEachUnit）。 */
    fun resetUnloadTimer() {
        transportUnloadTimer = unloadDelayBetweenEachUnit
    }

    /** 锁定计时向 0 衰减（对齐 OrderableUnit.java:864-865：moveTowardsZero）。
     *  注：源码中该计时只约束寻路/位移（992/2840），canLoadUnit 373-400 并不检查它。 */
    fun decaySpawnLock(dt: Float) {
        if (spawnExitLockTimer != 0f) {
            spawnExitLockTimer = if (spawnExitLockTimer > dt) spawnExitLockTimer - dt else 0f
        }
    }

    /** 把运输者当前位置同步到所有货物（搭载单位跟随，2622-2623）。 */
    fun syncCargoPosition(transportX: Float, transportY: Float) {
        for (c in _cargo) {
            c.state.x = transportX + c.offsetX
            c.state.y = transportY + c.offsetY
        }
    }

    /**
     * 连续卸载状态机推进（对齐 CustomUnit:2041-2053）。
     * 仅当 isUnloading 且 [canUnloadUnits] 允许时：间隔计时归零 → 重置间隔 → 舱空停卸，
     * 否则弹出最后一名；弹出后舱空同样停卸。返回本 tick 被卸载的货物（已触发卸载事件）。
     *
     * @param dt 本 tick 时长
     * @param transportPos 运输者当前世界坐标（卸载落点计算用）
     * @param exitBlocked 出舱落点是否被阻挡（Simulator 探测传入）
     * @param canUnloadUnits 环境卸载条件（4644-4646；缺省取模型 [canUnloadUnits]）
     */
    fun tickUnloading(
        dt: Float,
        transportPos: Pair<Float, Float>,
        exitBlocked: Boolean = false,
        canUnloadUnits: Boolean = this.canUnloadUnits,
    ): List<TransportCargo> {
        if (!isUnloading || !canUnloadUnits) return emptyList()
        decayUnloadTimer(dt)
        if (transportUnloadTimer != 0f) return emptyList()

        // 2044：重置间隔；2045-2051：空舱停卸，否则卸载最后一名。
        resetUnloadTimer()
        if (_cargo.isEmpty()) {
            isUnloading = false
            return emptyList()
        }
        val ejected = unloadLast(transportPos, exitBlocked = exitBlocked, canUnload = canUnloadUnits)
        if (_cargo.isEmpty()) isUnloading = false
        return if (ejected != null) listOf(ejected) else emptyList()
    }
}

/**
 * 运输域对外事件（供模拟核心聚合后投递）；对齐 UnitEventType 17-21。
 */
sealed class TransportEvent {
    /** 运输者搭载新单位（transportingNewUnit）。 */
    data class Loaded(val transportId: String, val cargo: TransportCargo) : TransportEvent()

    /** 货物进入运输者（enteredTransport）。 */
    data class Entered(val transportId: String, val cargo: TransportCargo) : TransportEvent()

    /** 运输者卸载/移除单位（transportUnloadedOrRemovedUnit）。 */
    data class Unloaded(val transportId: String, val cargo: TransportCargo) : TransportEvent()

    /** 货物离开运输者（leftTransport）。 */
    data class Left(val transportId: String, val cargo: TransportCargo) : TransportEvent()

    /** 运输者队伍变更（teamChanged）。 */
    data class TeamChanged(val transportId: String, val transport: TransportModel) : TransportEvent()
}

/**
 * 事件录制器（实现 [TransportEvents]）：把模型回调转成可轮询的 [TransportEvent] 列表。
 * 模拟核心每 tick 调用 [pollEvents] 取走事件并清空。
 */
class RecordingTransportEvents : TransportEvents {
    private val _events = ArrayList<TransportEvent>()

    /** 已录制事件（只读快照）。 */
    val events: List<TransportEvent> get() = _events.toList()

    override fun onTransportingNewUnit(cargo: TransportCargo) {
        _events.add(TransportEvent.Loaded(ownerId ?: "", cargo))
    }

    override fun onEnteredTransport(cargo: TransportCargo) {
        _events.add(TransportEvent.Entered(ownerId ?: "", cargo))
    }

    override fun onTransportUnloadedOrRemoved(cargo: TransportCargo) {
        _events.add(TransportEvent.Unloaded(ownerId ?: "", cargo))
    }

    override fun onLeftTransport(cargo: TransportCargo) {
        _events.add(TransportEvent.Left(ownerId ?: "", cargo))
    }

    override fun onTeamChanged(transport: TransportModel) {
        _events.add(TransportEvent.TeamChanged(ownerId ?: "", transport))
    }

    /** 当前绑定的运输者标识（由控制器注册时回填；空字符串表示未绑定）。 */
    var ownerId: String? = null

    /** 取走并清空本批事件。 */
    fun pollEvents(): List<TransportEvent> {
        val snapshot = _events.toList()
        _events.clear()
        return snapshot
    }

    /** 清空录制（不取走回调引用）。 */
    fun clear() = _events.clear()
}

/**
 * 运输域运行时控制器（additive，不改 EngineSimulator）。
 *
 * 职责：登记运输者模型、逐 tick 驱动装卸状态机、提供搭载查询/装载判定/上下车/换队级联/死亡掉落，
 * 并把模型事件汇总到可轮询的事件队列。世界查询（落点阻挡、地形/水面卸载条件、健康值治疗、航点清除）
 * 仍由模拟核心探测后以参数传入；本控制器不持有这些宿主状态。
 */
class TransportController {
    private val transports = LinkedHashMap<String, TransportModel>()
    private val recorders = LinkedHashMap<String, RecordingTransportEvents>()

    /** 登记一名运输者模型；重复标识覆盖旧模型。 */
    fun register(transportId: String, model: TransportModel) {
        val recorder = RecordingTransportEvents()
        recorder.ownerId = transportId
        model.events = recorder
        transports[transportId] = model
        recorders[transportId] = recorder
    }

    /** 注销一名运输者；不存在返回 false。 */
    fun unregister(transportId: String): Boolean {
        recorders.remove(transportId)
        return transports.remove(transportId) != null
    }

    /** 取运输者模型；不存在返回 null。 */
    fun get(transportId: String): TransportModel? = transports[transportId]

    /** 取某运输者的事件录制器；不存在返回 null。 */
    fun recorderOf(transportId: String): RecordingTransportEvents? = recorders[transportId]

    /** 当前登记的运输者标识列表（只读快照）。 */
    val transportIds: List<String> get() = transports.keys.toList()

    /** 查询某运输者当前搭载列表（只读快照）。 */
    fun cargoOf(transportId: String): List<TransportCargo> = transports[transportId]?.cargo ?: emptyList()

    /** 某运输者当前载员数。 */
    fun cargoCount(transportId: String): Int = transports[transportId]?.transportedUnitCount ?: 0

    /** 装载判定（canLoadUnit 373-400）；不可装载时拒绝原因写入模型 [TransportModel.lastRejectReason]。 */
    fun canLoad(transportId: String, cargo: TransportCargo, allowForeignTeam: Boolean = false): Boolean {
        val model = transports[transportId] ?: return false
        return model.canLoad(cargo, allowForeignTeam)
    }

    /**
     * 装载一名单位（loadUnit 404-410）。成功触发 loaded/entered 事件；失败返回 false。
     * @param transportPos 运输者当前世界坐标
     */
    fun load(
        transportId: String,
        cargo: TransportCargo,
        transportPos: Pair<Float, Float>,
        allowForeignTeam: Boolean = false,
    ): Boolean {
        val model = transports[transportId] ?: return false
        return model.load(cargo, transportPos, allowForeignTeam)
    }

    /**
     * 卸载一名单位（ejectTransportedUnit 774-869）。被挡/不可卸载/不存在返回 null，载员留在舱内。
     * @param exitBlocked 出舱落点是否被阻挡（Simulator 探测传入）
     * @param canUnload 是否满足卸载条件（4644-4646）
     */
    fun unload(
        transportId: String,
        cargoId: String,
        transportPos: Pair<Float, Float>,
        exitBlocked: Boolean = false,
        canUnload: Boolean = true,
    ): TransportCargo? {
        val model = transports[transportId] ?: return null
        return model.unload(cargoId, transportPos, exitBlocked, canUnload)
    }

    /** 弹出最后一名载员卸载（unloadLastTransportedUnit 463-470）。 */
    fun unloadLast(
        transportId: String,
        transportPos: Pair<Float, Float>,
        exitBlocked: Boolean = false,
        canUnload: Boolean = true,
    ): TransportCargo? {
        val model = transports[transportId] ?: return null
        return model.unloadLast(transportPos, exitBlocked, canUnload)
    }

    /** 卸载全部货物（非死亡路径，触发 leftTransport 事件）。 */
    fun unloadAll(
        transportId: String,
        transportPos: Pair<Float, Float>,
        exitBlocked: Boolean = false,
        canUnload: Boolean = true,
    ): List<TransportCargo> {
        val model = transports[transportId] ?: return emptyList()
        return model.unloadAll(transportPos, exitBlocked, canUnload)
    }

    /** 运输者换队（changeTeam 5051-5071）；未配置保留载员队伍时级联跟随，触发 teamChanged 事件。 */
    fun changeTeam(transportId: String, newTeam: Int) {
        transports[transportId]?.changeTeam(newTeam)
    }

    /** 开始连续卸载（startUnloading 446-452）。 */
    fun startUnloading(transportId: String) {
        transports[transportId]?.startUnloading()
    }

    /** 结束连续卸载（finishUnloading 455-460）。 */
    fun finishUnloading(transportId: String) {
        transports[transportId]?.finishUnloading()
    }

    /**
     * 死亡抛舱（dropTransportedUnitsOnDeath 590-594）；不触发 entered/leftTransport 事件。
     * @param killCargo 缺省取模型配置 [TransportModel.killOnDeath]
     */
    fun dropOnDeath(
        transportId: String,
        transportPos: Pair<Float, Float>,
        headingDeg: Float = 0f,
        killCargo: Boolean? = null,
    ): List<TransportCargo> {
        val model = transports[transportId] ?: return emptyList()
        return model.dropOnDeath(transportPos, headingDeg, killCargo)
    }

    /**
     * 逐 tick 推进全部运输者（对齐 2028-2053）：
     * - 连续卸载状态机（[TransportModel.tickUnloading]）；
     * - 把运输者位置同步到舱内载员（2621-2623）；
     * - 衰减出厂/卸载锁定计时（OrderableUnit:864-865）。
     * 健康值治疗（transportUnitsHealBy）由模拟核心按 [TransportModel.healPerTick] 自行结算。
     *
     * @param dt 本 tick 时长
     * @param positions 运输者当前世界坐标（transportId → (x, y)）；缺坐标的运输者跳过位置同步
     * @param exitBlocked 本 tick 出舱落点被阻挡的运输者标识集合（Simulator 探测）
     * @param canUnloadUnits 环境卸载条件判定（缺省各模型取自身 [TransportModel.canUnloadUnits]）
     * @return 本 tick 被卸载的货物（已触发卸载事件；供模拟核心投递 leftTransport 等）
     */
    fun tick(
        dt: Float,
        positions: Map<String, Pair<Float, Float>> = emptyMap(),
        exitBlocked: Set<String> = emptySet(),
        canUnloadUnits: (TransportModel) -> Boolean = { it.canUnloadUnits },
    ): List<TransportCargo> {
        val ejected = ArrayList<TransportCargo>()
        for ((id, model) in transports) {
            val pos = positions[id]
            if (pos != null) {
                model.syncCargoPosition(pos.first, pos.second)
            }
            model.decaySpawnLock(dt)
            val unloaded = model.tickUnloading(
                dt = dt,
                transportPos = pos ?: 0f to 0f,
                exitBlocked = id in exitBlocked,
                canUnloadUnits = canUnloadUnits(model),
            )
            ejected.addAll(unloaded)
        }
        return ejected
    }

    /** 取走并清空全部运输者的事件队列（每 tick 一次，按登记顺序聚合）。 */
    fun pollEvents(): List<TransportEvent> {
        val all = ArrayList<TransportEvent>()
        for (recorder in recorders.values) {
            all.addAll(recorder.pollEvents())
        }
        return all
    }
}
