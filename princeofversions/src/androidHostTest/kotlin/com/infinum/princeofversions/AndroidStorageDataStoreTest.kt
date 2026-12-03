package com.infinum.princeofversions

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests the DataStore building blocks that `AndroidStorage.kt` uses ([nativeSavedVersionMigrations] and
 * [preferencesCorruptionHandler]) end to end on a real DataStore file, against a fake native SharedPreferences
 * source.
 *
 * The private `Context.dataStore` delegate itself is not covered: it needs a real `Context`, and these are plain
 * JVM tests. A change to its file name or to the parts it passes in would not be caught here.
 */
@RunWith(JUnit4::class)
class AndroidStorageDataStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()

    private fun newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    /**
     * DataStore forbids two active instances on one file, and only releases it once its scope's job has completed,
     * so tests cancel the scope and join its job before reusing the file.
     */
    private fun newDataStore(file: File, scope: CoroutineScope, nativeValue: Any?): DataStore<Preferences> {
        val prefs = FakeSharedPreferences(
            if (nativeValue == null) emptyMap() else mapOf(LAST_NOTIFIED_VERSION_KEY_NAME to nativeValue),
        )
        return PreferenceDataStoreFactory.create(
            corruptionHandler = preferencesCorruptionHandler,
            migrations = nativeSavedVersionMigrations { prefs },
            scope = scope,
            produceFile = { file },
        )
    }

    private fun tempFile() = File(temporaryFolder.newFolder(), "$FILE_NAME.preferences_pb")

    @After
    fun tearDown() = runBlocking {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
    }

    @Test
    fun `native version is imported on first read and DataStore value wins afterwards`() = runBlocking {
        val file = tempFile()
        val firstScope = newScope()
        val first = newDataStore(file, firstScope, nativeValue = "42")

        assertEquals(42L, first.data.first()[LAST_NOTIFIED_VERSION_KEY])

        first.edit { it[LAST_NOTIFIED_VERSION_KEY] = 100L }
        firstScope.coroutineContext.job.cancelAndJoin()

        val second = newDataStore(file, newScope(), nativeValue = "42")
        assertEquals(100L, second.data.first()[LAST_NOTIFIED_VERSION_KEY])
    }

    @Test
    fun `AndroidStorage reads the imported native version and saves new ones`() = runBlocking {
        val dataStore = newDataStore(tempFile(), newScope(), nativeValue = "42")
        val storage = AndroidStorage { dataStore }

        assertEquals(42L, storage.getLastSavedVersion())

        storage.saveVersion(100L)
        assertEquals(100L, storage.getLastSavedVersion())
    }

    @Test
    fun `nothing is imported when native storage has no saved version`() = runBlocking {
        val dataStore = newDataStore(tempFile(), newScope(), nativeValue = null)

        assertNull(AndroidStorage { dataStore }.getLastSavedVersion())
    }

    @Test
    fun `corrupt DataStore file is replaced with empty preferences`() = runBlocking {
        val file = tempFile().apply { writeBytes(ByteArray(64) { 0x7F }) }
        val dataStore = newDataStore(file, newScope(), nativeValue = null)

        assertEquals(emptyPreferences(), dataStore.data.first())

        AndroidStorage { dataStore }.saveVersion(7L)
        assertEquals(7L, AndroidStorage { dataStore }.getLastSavedVersion())
    }

    @Test
    fun `native version is imported again after a corrupt DataStore file is reset`() = runBlocking {
        val file = tempFile().apply { writeBytes(ByteArray(64) { 0x7F }) }
        val dataStore = newDataStore(file, newScope(), nativeValue = "42")

        assertEquals(42L, AndroidStorage { dataStore }.getLastSavedVersion())
    }
}
