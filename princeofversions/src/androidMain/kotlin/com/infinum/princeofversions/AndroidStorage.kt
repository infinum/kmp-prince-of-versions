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
 * Name of the DataStore file. It is also the name of the SharedPreferences file used by the native library
 * (4.x), which is what [NativeSavedVersionMigration] imports the saved version from.
 */
internal const val FILE_NAME = "co.infinum.princeofversions.PREF_FILE"

/**
 * Name of the key that holds the last notified version, both in DataStore and in the native library's
 * SharedPreferences file.
 */
internal const val LAST_NOTIFIED_VERSION_KEY_NAME = "PrinceOfVersions_LastNotifiedUpdate"

/**
 * Defines the key for storing the last notified version code in DataStore.
 */
internal val LAST_NOTIFIED_VERSION_KEY = longPreferencesKey(LAST_NOTIFIED_VERSION_KEY_NAME)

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
    produceMigrations = { context ->
        nativeSavedVersionMigrations {
            context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        }
    },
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
