package com.infinum.princeofversions

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

/**
 * Name of the DataStore file. Changing it loses the saved version of apps that already use this library.
 *
 * It is the same string as the native library's SharedPreferences file name (`NATIVE_PREFERENCES_FILE_NAME` in
 * `NativeSavedVersionMigration.kt`), because the DataStore was named after it. The two are separate on purpose,
 * since each is fixed by what is already on devices: do not merge them.
 */
private const val FILE_NAME = "co.infinum.princeofversions.PREF_FILE"

/**
 * Defines the key for storing the last notified version code in DataStore.
 *
 * Persisted: changing the name loses the saved version of apps that already use this library.
 */
internal val LAST_NOTIFIED_VERSION_KEY = longPreferencesKey("PrinceOfVersions_LastNotifiedUpdate")

/**
 * Represents a local device storage object that can be used to save and retrieve the application version.
 */
public typealias Storage = BaseStorage<Long>

/**
 * Replaces a corrupt DataStore file with empty preferences. Without it a corrupt file would make every read, and
 * with it every update check, fail until the app data is cleared. The cost is that the saved version is lost.
 *
 * DataStore is then empty again, so [NativeSavedVersionMigration] re-imports the native library's value if its
 * file still holds one. That value can be older than the lost one, so the user may be notified again about an
 * update they already saw.
 */
internal val preferencesCorruptionHandler: ReplaceFileCorruptionHandler<Preferences> =
    ReplaceFileCorruptionHandler { emptyPreferences() }

/**
 * A top-level property delegate to create a single instance of DataStore for the application.
 *
 * Apps moving from the native library keep their saved version through [NativeSavedVersionMigration].
 */
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = FILE_NAME,
    corruptionHandler = preferencesCorruptionHandler,
    produceMigrations = { context -> nativeSavedVersionMigrations(context) },
)

/**
 * An implementation of [Storage] that uses Jetpack DataStore for persistence.
 */
internal class AndroidStorage(private val dataStoreProvider: () -> DataStore<Preferences>) : Storage {

    constructor(context: Context) : this({ context.dataStore })

    /**
     * Retrieves the last saved version from DataStore asynchronously.
     *
     * @return The last notified version code, or null if not set.
     */
    override suspend fun getLastSavedVersion(): Long? {
        val preferences = dataStoreProvider().data.first()
        return preferences[LAST_NOTIFIED_VERSION_KEY]
    }

    /**
     * Saves the given version to DataStore asynchronously.
     *
     * @param version The version code to save.
     */
    override suspend fun saveVersion(version: Long) {
        dataStoreProvider().edit { settings ->
            settings[LAST_NOTIFIED_VERSION_KEY] = version
        }
    }
}
