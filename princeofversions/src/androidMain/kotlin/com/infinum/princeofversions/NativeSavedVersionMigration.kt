package com.infinum.princeofversions

import android.content.SharedPreferences
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences

/**
 * The migrations applied to the DataStore that holds the last notified version.
 *
 * @param sharedPreferencesProvider Provides the native library's SharedPreferences.
 */
internal fun nativeSavedVersionMigrations(
    sharedPreferencesProvider: () -> SharedPreferences,
): List<DataMigration<Preferences>> = listOf(NativeSavedVersionMigration(sharedPreferencesProvider))

/**
 * Imports the last notified version saved by the native Android library (4.x) into DataStore.
 *
 * The native library kept it as a String (`String.valueOf(version)`, so possibly the literal `"null"`) in the
 * SharedPreferences file [FILE_NAME], under the same key that DataStore uses here as a Long.
 *
 * The migration never throws. A failing migration would make every DataStore read fail, and with it every
 * update check, so anything unreadable (a failing provider, an unexpected type, a value that is not a number)
 * is silently treated as if there were nothing to import. This is on purpose. The library has no logging hook,
 * so nothing is reported.
 *
 * @param sharedPreferencesProvider Provides the native library's SharedPreferences. It is only called while
 * DataStore has no saved version.
 */
internal class NativeSavedVersionMigration(
    private val sharedPreferencesProvider: () -> SharedPreferences,
) : DataMigration<Preferences> {

    /**
     * True only while DataStore has no saved version and the native file holds a usable one. Without the first
     * check every start would import again and overwrite a value DataStore has since updated.
     */
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        !currentData.contains(LAST_NOTIFIED_VERSION_KEY) && readNativeVersion() != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val version = readNativeVersion() ?: return currentData
        return currentData.toMutablePreferences().apply { this[LAST_NOTIFIED_VERSION_KEY] = version }.toPreferences()
    }

    /**
     * Intentionally does nothing. The native SharedPreferences file and key are kept instead of deleted, so a
     * downgrade or rollback to the native library, or any other reader of that file, does not lose the old
     * state. After the import the native value is stale: this library only writes to DataStore, so the two are
     * not kept in sync.
     */
    override suspend fun cleanUp() = Unit

    private fun readNativeVersion(): Long? = try {
        // Read the raw value: getString would throw ClassCastException if the type is not a String. The native
        // library only wrote Strings, but Int and Long cost nothing to accept if an app wrote the key itself.
        when (val value = sharedPreferencesProvider().all[LAST_NOTIFIED_VERSION_KEY_NAME]) {
            is String -> value.toLongOrNull()
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }
    } catch (ignored: Exception) {
        null
    }
}
