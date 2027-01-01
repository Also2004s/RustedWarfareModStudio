package com.rwmodstudio.ui.screens.engine

import com.rwmodstudio.core.SettingsManager
import org.json.JSONArray
import org.json.JSONObject

/** 内置引擎单单位演示：一个标靶方案（可包含多个标靶单位 name）。默认方案为空列表，由原版逻辑选择默认标靶。 */
data class EngineTargetPreset(
    val id: String,
    val name: String,
    val unitIds: List<String>,
    val builtIn: Boolean = false,
)

/**
 * 标靶方案的本地持久化：全部写入现有 SettingsManager（settings.json），
 * 保存方案列表、上次选中的方案，并兼容旧版本保存的单个标靶 id。
 */
object EngineTargetPresetStore {
    const val DEFAULT_ID = ""

    val defaultPreset: EngineTargetPreset
        get() = EngineTargetPreset(DEFAULT_ID, "默认标靶", emptyList(), builtIn = true)

    fun newId(): String = "preset_${System.currentTimeMillis()}_${(1000..9999).random()}"

    fun load(): List<EngineTargetPreset> {
        var custom = decode(SettingsManager.builtInDemoTargetPresets)
        if (custom.isEmpty()) {
            val legacyId = SettingsManager.builtInDemoTargetUnitId.trim()
            if (legacyId.isNotEmpty()) {
                val legacy = EngineTargetPreset("legacy_$legacyId", "上次标靶", listOf(legacyId))
                custom = listOf(legacy)
                saveCustom(custom)
                if (SettingsManager.builtInDemoTargetPresetId.isBlank()) {
                    SettingsManager.builtInDemoTargetPresetId = legacy.id
                }
            }
        }
        return listOf(defaultPreset) + custom
    }

    fun saveCustom(custom: List<EngineTargetPreset>) {
        SettingsManager.builtInDemoTargetPresets = encode(custom)
    }

    fun resolveSelected(presets: List<EngineTargetPreset>, selectedId: String): EngineTargetPreset {
        return presets.firstOrNull { it.id == selectedId } ?: presets.firstOrNull() ?: defaultPreset
    }

    private fun encode(presets: List<EngineTargetPreset>): String {
        val array = JSONArray()
        for (preset in presets) {
            if (preset.builtIn) continue
            val obj = JSONObject()
            obj.put("id", preset.id)
            obj.put("name", preset.name)
            obj.put("unitIds", JSONArray(preset.unitIds))
            array.put(obj)
        }
        return array.toString()
    }

    private fun decode(raw: String): List<EngineTargetPreset> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<EngineTargetPreset>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isBlank() || id == DEFAULT_ID) continue
                val name = obj.optString("name").trim().ifBlank { "标靶组" }
                val idsRaw = obj.optJSONArray("unitIds") ?: JSONArray()
                val ids = ArrayList<String>()
                for (j in 0 until idsRaw.length()) {
                    val unitId = idsRaw.optString(j).trim()
                    if (unitId.isNotEmpty() && !ids.contains(unitId)) ids.add(unitId)
                }
                out.add(EngineTargetPreset(id, name, ids))
            }
            out
        }.getOrDefault(emptyList())
    }
}