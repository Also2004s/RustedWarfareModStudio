// Host boundary stub: subset of net.peanuuutz.tomlkt used by JvmModLoader.kt.
// The headless engine loads legacy ini-based mods; JVM .toml mod discovery is
// not exercised here, so parsing is intentionally a no-op. This file exposes
// only the API surface, no TOML rule implementation.
package net.peanuuutz.tomlkt

import java.io.Reader

class TomlConfig {
    var ignoreUnknownKeys: Boolean = false
}

class Toml {
    constructor(configure: TomlConfig.() -> Unit = {})

    fun parseToTomlTable(reader: Reader): TomlTable = TomlTable.empty
}

class TomlArray {
    val size: Int = 0

    fun getStringOrNull(index: Int): String? = null
}

class TomlTable private constructor() {
    companion object {
        val empty: TomlTable = TomlTable()
    }

    fun asTomlTable(): TomlTable = this

    fun getStringOrNull(key: String): String? = null

    fun getIntegerOrNull(key: String): Long? = null

    fun getArrayOrNull(key: String): TomlArray? = null
}

fun decodeFromString(input: String, @Suppress("UNUSED_PARAMETER") config: TomlConfig): Any? = null
