// Host boundary: in-memory PreferenceStorage for the headless engine.
package io.github.rwx.host

import io.github.rwx.Preference
import io.github.rwx.PreferenceStorage

class InMemoryPreferenceStorage : PreferenceStorage {
    private val stores = mutableMapOf<String, InMemoryPreference>()

    override fun preference(name: String): Preference =
        stores.getOrPut(name) { InMemoryPreference() }

    override fun flush() {
        // In-memory store has nothing to persist.
    }
}

private class InMemoryPreference : Preference {
    private val map = mutableMapOf<String, Any?>()

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        (map[key] as? Boolean) ?: defValue

    override fun getInt(key: String, defValue: Int): Int =
        (map[key] as? Int) ?: defValue

    override fun getLong(key: String, defValue: Long): Long =
        (map[key] as? Long) ?: defValue

    override fun getFloat(key: String, defValue: Float): Float =
        (map[key] as? Float) ?: defValue

    override fun getString(key: String, defValue: String?): String? =
        (map[key] as? String) ?: defValue

    override fun putBoolean(key: String, value: Boolean): Preference {
        map[key] = value
        return this
    }

    override fun putInt(key: String, value: Int): Preference {
        map[key] = value
        return this
    }

    override fun putLong(key: String, value: Long): Preference {
        map[key] = value
        return this
    }

    override fun putFloat(key: String, value: Float): Preference {
        map[key] = value
        return this
    }

    override fun putString(key: String, value: String?): Preference {
        map[key] = value
        return this
    }

    override fun contains(key: String): Boolean = map.containsKey(key)

    override fun remove(key: String): String? = map.remove(key) as? String

    override fun clear() {
        map.clear()
    }
}
