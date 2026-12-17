package com.infinum.princeofversions

import android.content.SharedPreferences

/**
 * Hand-written [SharedPreferences] backed by a map. Any attempt to edit it is counted in [editCount].
 */
internal class FakeSharedPreferences(
    private val values: Map<String, Any?>,
    private val failOnRead: Boolean = false,
) : SharedPreferences {

    var editCount = 0
        private set

    override fun getAll(): Map<String, *> {
        check(!failOnRead) { "Failed to read preferences" }
        return values
    }

    override fun contains(key: String?): Boolean = all.containsKey(key)

    override fun edit(): SharedPreferences.Editor {
        editCount++
        throw UnsupportedOperationException("The native preferences must not be edited")
    }

    override fun getString(key: String?, defValue: String?): String? = unsupported()

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = unsupported()

    override fun getInt(key: String?, defValue: Int): Int = unsupported()

    override fun getLong(key: String?, defValue: Long): Long = unsupported()

    override fun getFloat(key: String?, defValue: Float): Float = unsupported()

    override fun getBoolean(key: String?, defValue: Boolean): Boolean = unsupported()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private fun unsupported(): Nothing = throw UnsupportedOperationException("Read values through getAll")
}
