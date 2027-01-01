package io.github.rwx.mod.api


internal val INI_SECTION_NAME_PATTERN = Regex("""[\p{L}\p{N}_.-]+""")

internal val INI_MUTATOR_NAME_PATTERN = Regex("""[\p{L}\p{N}.-]+""")

internal fun requireIniSectionName(name: String): String {
    require(name.matches(INI_SECTION_NAME_PATTERN)) { "原生 INI 节名无效：$name" }
    return name
}

internal fun requireIniMutatorName(name: String) {
    require(name.matches(INI_MUTATOR_NAME_PATTERN)) {
        "抛射物修改器名 '$name' 无效：原生修改器名不能包含下划线"
    }
}
