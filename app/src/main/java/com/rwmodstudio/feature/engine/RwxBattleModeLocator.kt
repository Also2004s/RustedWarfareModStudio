package com.rwmodstudio.feature.engine

import io.github.rwx.mod.registry.GameModeRegistry

/**
 * 宿主辅助：读取当前模组经原版 API `registerGameMode` 注册的开局方式（GameModeRegistry 只读快照）。
 *
 * 数据来源为引擎原版注册表，不解析 mod-info 文本、不臆造字段：
 * 模组未注册任何游戏模式时返回空列表，宿主回退原版默认遭遇战并在面板显示说明。
 */
object RwxBattleModeLocator {

    data class ModeEntry(
        val id: String,
        val displayName: String,
    )

    /** 读取当前已注册的模组开局方式；注册表不可用或未加载时返回空列表。 */
    fun listRegisteredModes(): List<ModeEntry> = runCatching {
        GameModeRegistry.listOptions().map { ModeEntry(it.id, it.displayName.ifBlank { it.id }) }
    }.getOrDefault(emptyList())
}
