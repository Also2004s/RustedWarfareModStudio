package io.github.rwx.mod.registry

import com.corrodinggames.rts.game.map.MapLoadException
import com.corrodinggames.rts.game.map.MapObject
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.mission.MissionEngine
import io.github.rwx.mod.api.*
import io.github.rwx.mod.impl.ApiImpl
import io.github.rwx.mod.impl.MapObjectBridge
import java.util.IdentityHashMap
import java.util.Locale

object GameModeRegistry : OwnedRegistry {
    const val MAP_PROPERTY = "game_mode"

    private data class Registration(val owner: ApiImpl?, val definition: GameModeDefinition)
    private data class Session(val registration: Registration, val mode: GameMode)

    private val modes = linkedMapOf<String, Registration>()
    private val sessions = IdentityHashMap<MissionEngine, Session>()
    private val failures = ModFailureLog("Game mode")

    @Synchronized
    fun register(owner: ApiImpl, definition: GameModeDefinition) = registerOwned(owner, definition)


    private fun registerOwned(owner: ApiImpl?, definition: GameModeDefinition) {
        require(definition.id.isNotBlank()) { "游戏模式 id 不能为空" }
        val key = key(definition.id)
        require(key !in modes) { "游戏模式已注册：${definition.id}" }
        FeatureRegistry.declare(owner, "mode:$key")
        definition.features.forEach { FeatureRegistry.declare(owner, it) }
        modes[key] = Registration(owner, definition)
    }

    @Synchronized
    override fun unregister(owner: ApiImpl) {
        val retired = sessions.entries.filter { it.value.registration.owner === owner }.map { it.key }
        retired.forEach(::reset)
        modes.values.removeIf { it.owner === owner }
    }

    @Synchronized
    fun supports(id: String): Boolean = key(id) in modes

    @Synchronized
    fun displayName(id: String): LocalizedText? = modes[key(id)]?.definition?.displayName

    /** 宿主只读快照：当前模组经原版 API `registerGameMode` 注册的全部开局方式（id + 展示名）。 */
    @Synchronized
    fun listOptions(): List<GameModeOption> = modes.map { (_, registration) ->
        GameModeOption(
            id = registration.definition.id,
            displayName = registration.definition.displayName.resolve(),
        )
    }

    /** 一个模组注册的游戏模式（开局方式）的只读快照，供宿主配置面板展示。 */
    data class GameModeOption(val id: String, val displayName: String)

    @Synchronized
    fun ownsObject(objectType: String?): Boolean = modes.values.any {
        it.definition.objectTypes.any { type -> type.equals(objectType, ignoreCase = true) }
    }

    fun readMode(info: MapObject?): String? =
        info?.getDescriptionIgnoreCase(MAP_PROPERTY)?.trim()?.takeIf(String::isNotEmpty)

    @Synchronized
    fun active(mission: MissionEngine): Boolean = sessions[mission]?.mode?.active == true

    @Synchronized
    fun active(owner: ApiImpl): GameMode? = GameEngine.getInstance()?.missionEngine?.let { sessions[it] }
        ?.takeIf { it.registration.owner === owner }?.mode

    @Synchronized
    fun ensureEditorMode(owner: ApiImpl, id: String): GameMode {
        check(com.corrodinggames.rts.game.units.EditorOrBuilder.isEditorAvailable()) { "沙盒编辑器未激活" }
        val mission = checkNotNull(GameEngine.getInstance()?.missionEngine) { "未加载任务" }
        val existing = sessions[mission]
        if (existing != null) {
            check(existing.registration.owner === owner && key(existing.registration.definition.id) == key(id)) {
                "另一个游戏模式正在进行中"
            }
            return existing.mode
        }
        return start(mission, id, editor = true, expectedOwner = owner)
    }

    @Synchronized
    fun start(
        mission: MissionEngine, id: String, state: ByteArray? = null, editor: Boolean = false,
        expectedOwner: ApiImpl? = null
    ): GameMode {
        val registration = modes[key(id)] ?: throw MapLoadException("游戏模式模组未启用：$id")
        check(expectedOwner == null || expectedOwner === registration.owner) { "游戏模式属于其他模组" }
        val owner = registration.owner ?: throw MapLoadException("游戏模式由宿主托管，无法启动：$id")
        resetAll()
        val context = GameModeContext(owner, MapObjectBridge.properties(), MapObjectBridge.objects(), editor)
        val mode = checkNotNull(registration.definition.factory).create(context, state)
        sessions[mission] = Session(registration, mode)
        if (state != null) mode.editorData()?.let { data ->
            validateMapData(registration.definition, data)
            MapObjectBridge.update(registration.definition.objectTypes, data)
        }
        return mode
    }

    @Synchronized
    fun reset(mission: MissionEngine) {
        val session = sessions.remove(mission) ?: return
        failures.runSafely("dispose:${session.registration.definition.id}") { session.mode.dispose() }
    }

    @Synchronized
    fun resetAll() {
        sessions.keys.toList().forEach(::reset)
    }

    @Synchronized
    fun update(mission: MissionEngine, delta: Float) {
        val session = sessions[mission]?.takeIf { it.mode.active } ?: return
        failures.runSafelyOncePerId("update:${session.registration.definition.id}") { session.mode.update(delta) }
    }

    @Synchronized
    fun render(mission: MissionEngine) {
        val session = sessions[mission]?.takeIf { it.mode.active } ?: return
        val engine = GameEngine.getInstance() ?: return
        val graphics = engine.renderGraphicsEngine ?: return
        val canvas = RenderRegistry.EngineRenderCanvas(graphics)
        canvas.save()
        try {
            failures.runSafelyOncePerId("render:${session.registration.definition.id}") {
                session.mode.renderWorld(RenderRegistry.gameModeRenderContext(engine), canvas)
            }
        } finally {
            canvas.finish()
        }
    }

    @Synchronized
    fun snapshot(mission: MissionEngine): Pair<String, ByteArray>? = sessions[mission]
        ?.takeIf { it.mode.active || it.mode.editorData() != null }?.let {
            val bytes = it.mode.snapshot()
            require(bytes.size <= 8 * 1024 * 1024) { "游戏模式快照超过 8 MiB" }
            it.registration.definition.id to bytes
        }

    @Synchronized
    fun editorData(mission: MissionEngine): GameModeMapData? = sessions[mission]?.mode?.editorData()

    @Synchronized
    fun updateMap(owner: ApiImpl, data: GameModeMapData) {
        val mission = checkNotNull(GameEngine.getInstance()?.missionEngine) { "未加载任务" }
        val registration = checkNotNull(sessions[mission]) { "No game mode is active" }.registration
        check(registration.owner === owner) { "游戏模式属于其他模组" }
        validateMapData(registration.definition, data)
        MapObjectBridge.update(registration.definition.objectTypes, data)
    }

    @Synchronized
    fun export(mission: MissionEngine, path: String) {
        val session = sessions[mission] ?: return
        val data = session.mode.editorData() ?: return
        validateMapData(session.registration.definition, data)
        MapObjectBridge.export(path, session.registration.definition.objectTypes, data)
    }

    @Synchronized
    fun requireOwnedMode(owner: ApiImpl, id: String) {
        val registration = modes[key(id)]
        check(registration != null && (registration.owner === owner || registration.owner == null)) {
            "游戏模式未由本模组注册：$id"
        }
    }

    private fun validateMapData(definition: GameModeDefinition, data: GameModeMapData) {
        require(data.objects.all { objectData -> definition.objectTypes.any { it.equals(objectData.type, true) } }) {
            "地图更新包含未声明的对象类型"
        }
        require(data.properties.keys.all {
            it.equals(MAP_PROPERTY, true) || definition.mapPropertyKeys.any { key -> key.equals(it, true) }
        }) {
            "Map update contains an undeclared property"
        }
        require(data.objects.map { it.id }.distinct().size == data.objects.size) { "地图对象 id 必须唯一" }
    }

    private fun key(id: String) = id.trim().lowercase(Locale.ROOT)
}
