package com.rwmodstudio.ui.screens.engine

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.game.units.UnitMovementType
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig
import com.rwmodstudio.feature.engine.RwxUnitFields
import com.rwmodstudio.ui.components.AppDialog
import com.rwmodstudio.ui.components.DialogActionButton
import com.rwmodstudio.ui.theme.RustedOnBackground
import com.rwmodstudio.ui.theme.RustedPrimary
import com.rwmodstudio.ui.theme.RustedSurface

/**
 * 标靶运动类型分类。分类依据原版 [UnitMovementType] 枚举语义（寻路代价表 PathCostMap 对
 * 陆地/水面/悬崖的通行判定），不臆造：
 * - [GROUND] 陆地：LAND / BUILDING / OVER_CLIFF；
 * - [AIR] 空军：AIR；
 * - [NAVAL] 海军：WATER（纯水面）；
 * - [AMPHIBIOUS] 两栖：HOVER / OVER_CLIFF_WATER（水面与陆地/悬崖均可通行）；
 * - [OTHER] 其他：NONE / 空值。
 */
public enum class TargetMovementCategory(val label: String) {
    GROUND("陆地"),
    AIR("空军"),
    NAVAL("海军"),
    AMPHIBIOUS("两栖"),
    OTHER("其他");

    public companion object {
        public fun of(config: CustomUnitConfig): TargetMovementCategory {
            val type = config.effectiveMovementType ?: config.movementType
            return when (type) {
                UnitMovementType.AIR -> AIR
                UnitMovementType.WATER -> NAVAL
                UnitMovementType.HOVER, UnitMovementType.OVER_CLIFF_WATER -> AMPHIBIOUS
                UnitMovementType.LAND, UnitMovementType.BUILDING, UnitMovementType.OVER_CLIFF -> GROUND
                UnitMovementType.NONE, null -> OTHER
            }
        }
    }
}

/** 标靶选项：字段全部直读原版 [CustomUnitConfig]，不做规则改写或本地化改名。 */
public data class EngineTargetOption(
    val id: String,
    val displayName: String,
    val movementTypeLabel: String,
    val category: TargetMovementCategory,
)

/** 标靶选项建模助手：标识与分类均来自原版配置，供选择器与宿主层复用。 */
public object EngineTargetPickerModel {

    /** 单位稳定标识：优先原版 `name`，回退 [RwxUnitFields.id]。 */
    public fun idOf(config: CustomUnitConfig): String =
        config.name?.takeIf { it.isNotBlank() } ?: RwxUnitFields.id(config)

    public fun optionOf(config: CustomUnitConfig): EngineTargetOption = EngineTargetOption(
        id = idOf(config),
        displayName = RwxUnitFields.displayName(config),
        movementTypeLabel = RwxUnitFields.movementTypeLabel(config).ifBlank { "—" },
        category = TargetMovementCategory.of(config),
    )

    public fun options(configs: List<CustomUnitConfig>): List<EngineTargetOption> =
        configs.map { optionOf(it) }
}

/**
 * 标靶方案选择器：支持默认标靶 + 多个自定义标靶方案，可新建（多选单位）并删除自定义方案。
 * 选择后只回传方案，具体是否触发进入放置模式由调用方决定。
 */
@Composable
public fun EngineTargetPresetPicker(
    presets: List<EngineTargetPreset>,
    selectedId: String,
    unitNameResolver: (String) -> String,
    onSelect: (EngineTargetPreset) -> Unit,
    onCreate: (String, List<String>) -> Unit,
    onDelete: (EngineTargetPreset) -> Unit,
    modifier: Modifier = Modifier,
    triggerModifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    var showEditor by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<EngineTargetPreset?>(null) }
    val selected = EngineTargetPresetStore.resolveSelected(presets, selectedId)
    val triggerLabel = if (selected.builtIn || selected.unitIds.isEmpty()) {
        selected.name
    } else {
        "${selected.name}（${selected.unitIds.size}）"
    }

    Box(modifier) {
        Surface(
            color = RustedPrimary.copy(alpha = 0.08f),
            shape = RoundedCornerShape(9.dp),
            border = BorderStroke(1.dp, RustedPrimary.copy(alpha = 0.22f)),
            onClick = { expanded = true },
            modifier = triggerModifier.fillMaxWidth(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    triggerLabel,
                    fontSize = 11.sp,
                    color = RustedPrimary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 9.dp, top = 6.dp, bottom = 6.dp),
                )
                Icon(
                    Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    tint = RustedPrimary,
                    modifier = Modifier.padding(end = 7.dp).size(16.dp),
                )
            }
        }

        if (expanded) {
            AppDialog(
                onDismissRequest = { expanded = false },
                title = "选择标靶",
                actions = {
                    DialogActionButton("新建标靶") {
                        expanded = false
                        showEditor = true
                    }
                    DialogActionButton("关闭") { expanded = false }
                },
            ) {
                Column(Modifier.fillMaxWidth().width(320.dp)) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                        itemsIndexed(presets, key = { _, p -> p.id.ifBlank { "default" } }) { _, preset ->
                            val isSelected = preset.id == selected.id
                            Surface(
                                color = if (isSelected) RustedPrimary.copy(alpha = 0.12f) else Color.Transparent,
                                shape = RoundedCornerShape(8.dp),
                                onClick = {
                                    onSelect(preset)
                                    expanded = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            preset.name,
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = RustedOnBackground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            if (preset.builtIn) "由原版规则自动选择标靶单位" else {
                                                if (preset.unitIds.isEmpty()) "未包含单位" else {
                                                    preset.unitIds.joinToString("、") { unitNameResolver(it) }
                                                }
                                            },
                                            fontSize = 9.sp,
                                            color = RustedOnBackground.copy(alpha = 0.5f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = RustedPrimary,
                                            modifier = Modifier.padding(horizontal = 6.dp).size(16.dp),
                                        )
                                    }
                                    if (!preset.builtIn) {
                                        IconButton(
                                            onClick = { pendingDelete = preset },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "删除",
                                                tint = RustedOnBackground.copy(alpha = 0.5f),
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        pendingDelete?.let { target ->
            AppDialog(
                onDismissRequest = { pendingDelete = null },
                title = "删除标靶",
                actions = {
                    DialogActionButton("取消", color = RustedOnBackground.copy(alpha = 0.7f)) { pendingDelete = null }
                    DialogActionButton("删除") {
                        onDelete(target)
                        pendingDelete = null
                    }
                },
            ) {
                Text(
                    "确定删除“${target.name}”？",
                    fontSize = 12.sp,
                    color = RustedOnBackground,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }

        if (showEditor) {
            EngineTargetMultiSelectDialog(
                configs = currentTargetConfigs,
                onDismiss = { showEditor = false },
                onSave = { ids ->
                    val nextIndex = presets.count { !it.builtIn } + 1
                    onCreate("标靶组 $nextIndex", ids)
                    showEditor = false
                },
            )
        }
    }
}

/** 当前模组可作标靶的单位配置：直读原版 activeConfigs。 */
private val currentTargetConfigs: List<CustomUnitConfig>
    get() = com.corrodinggames.rts.game.units.custom.CustomUnitConfig.activeConfigs
        .mapNotNull { it as? CustomUnitConfig }

/**
 * 新建标靶方案：搜索 + 按运动类型分组 + 多选单位，保存后由调用方持久化。
 */
@Composable
public fun EngineTargetMultiSelectDialog(
    configs: List<CustomUnitConfig>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    val options = remember(configs) { EngineTargetPickerModel.options(configs) }
    val filtered = remember(options, query) {
        val q = query.trim().lowercase()
        val matched = if (q.isBlank()) options else options.filter { opt ->
            opt.displayName.lowercase().contains(q) ||
                opt.id.lowercase().contains(q) ||
                opt.movementTypeLabel.lowercase().contains(q)
        }
        TargetMovementCategory.values().flatMap { cat -> matched.filter { it.category == cat } }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = "新建标靶",
        actions = {
            DialogActionButton("取消", color = RustedOnBackground.copy(alpha = 0.7f), onClick = onDismiss)
            DialogActionButton(
                "保存" + if (selectedIds.isEmpty()) "" else "（${selectedIds.size}）",
                color = if (selectedIds.isEmpty()) RustedOnBackground.copy(alpha = 0.35f) else RustedPrimary,
            ) {
                if (selectedIds.isNotEmpty()) onSave(selectedIds.toList())
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().width(340.dp)) {
            Text(
                "勾选要同时放置的标靶单位，可多选",
                fontSize = 10.sp,
                color = RustedOnBackground.copy(alpha = 0.55f),
                modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 6.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("搜索标靶单位…", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                TargetMovementCategory.values().forEach { cat ->
                    val items = filtered.filter { it.category == cat }
                    if (items.isEmpty()) return@forEach
                    item(key = "header-${cat.name}") {
                        Text(
                            "${cat.label}（${items.size}）",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = RustedOnBackground.copy(alpha = 0.62f),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                    itemsIndexed(
                        items,
                        key = { index, opt -> "select-${cat.name}-${index}-${opt.id}" },
                    ) { _, opt ->
                        val isSelected = opt.id in selectedIds
                        Surface(
                            color = if (isSelected) RustedPrimary.copy(alpha = 0.12f) else Color.Transparent,
                            shape = RoundedCornerShape(7.dp),
                            onClick = {
                                selectedIds = if (isSelected) selectedIds - opt.id else selectedIds + opt.id
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        opt.displayName,
                                        fontSize = 11.sp,
                                        color = RustedOnBackground,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                    Text(
                                        opt.movementTypeLabel,
                                        fontSize = 9.sp,
                                        color = RustedOnBackground.copy(alpha = 0.5f),
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        tint = RustedPrimary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    Spacer(Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    item {
                        Text(
                            "无匹配单位",
                            fontSize = 11.sp,
                            color = RustedOnBackground.copy(alpha = 0.5f),
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
            }
        }
    }
}