package io.github.rwx.mod.impl

import io.github.rwx.mod.api.*

internal class UnitApiImpl : Units {
    private val lock = Any()
    private val unitDefinitions = linkedMapOf<String, UnitDefinition>()

    override fun registerUnit(definition: UnitDefinition) {
        validate(definition)
        synchronized(lock) {
            check(definition.id !in unitDefinitions) { "单位已注册：${definition.id}" }
            unitDefinitions[definition.id] = definition
        }
    }

    fun units(): List<UnitDefinition> = synchronized(lock) { unitDefinitions.values.toList() }

    private fun validate(definition: UnitDefinition) {
        val eventHandlerIds = hashSetOf<String>()
        definition.eventHandlers.forEach { binding ->
            require(eventHandlerIds.add(binding.id)) {
                "单位 ${definition.id} 上事件处理器 '${binding.id}' 重复"
            }
            require(binding.recursionLimit in 0..MAX_EVENT_RECURSION_LIMIT) {
                "单位事件 recursionLimit 必须在 0 到 $MAX_EVENT_RECURSION_LIMIT 之间：${definition.id}"
            }
            require(binding.actions.size <= MAX_EVENT_ACTIONS) {
                "单位事件处理器动作数不能超过 $MAX_EVENT_ACTIONS：${definition.id}"
            }
            require(binding.actions.isNotEmpty() || binding.listener != null) {
                "单位事件处理器必须包含动作或监听器：${definition.id}（${binding.id}）"
            }
            validate(binding.condition)
        }
    }

    private fun validate(condition: UnitCondition, depth: Int = 0) {
        require(depth <= MAX_CONDITION_DEPTH) { "单位条件超出最大深度 $MAX_CONDITION_DEPTH" }
        when (condition) {
            UnitCondition.Always,
            UnitCondition.Never,
            is UnitCondition.SubjectExists,
            is UnitCondition.BooleanProperty,
            is UnitCondition.HasTag -> Unit

            is UnitCondition.Compare -> {
                validate(condition.left, depth + 1)
                validate(condition.right, depth + 1)
            }

            is UnitCondition.All -> condition.conditions.forEach { validate(it, depth + 1) }
            is UnitCondition.Any -> condition.conditions.forEach { validate(it, depth + 1) }
            is UnitCondition.Not -> validate(condition.condition, depth + 1)
        }
    }

    private fun validate(expression: UnitNumberExpression, depth: Int) {
        require(depth <= MAX_CONDITION_DEPTH) { "单位表达式超出最大深度 $MAX_CONDITION_DEPTH" }
        when (expression) {
            is UnitNumberExpression.Constant -> require(expression.value.isFinite()) {
                "单位表达式常量必须为有限数值"
            }

            is UnitNumberExpression.Property -> Unit
            is UnitNumberExpression.Arithmetic -> {
                validate(expression.left, depth + 1)
                validate(expression.right, depth + 1)
                val right = expression.right
                if (
                    expression.operator == UnitArithmeticOperator.DIVIDE &&
                    right is UnitNumberExpression.Constant
                ) {
                    require(right.value != 0f) { "单位表达式不能除以零" }
                }
            }
        }
    }

    private companion object {
        const val MAX_EVENT_RECURSION_LIMIT = 50
        const val MAX_EVENT_ACTIONS = 256
        const val MAX_CONDITION_DEPTH = 64
    }
}
