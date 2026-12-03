package com.infinum.princeofversions

import android.content.SharedPreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for [NativeSavedVersionMigration], which imports the version saved by the native 4.x library.
 */
@RunWith(JUnit4::class)
class NativeSavedVersionMigrationTest {

    private fun migrationOf(vararg entries: Pair<String, Any?>): Pair<NativeSavedVersionMigration, FakeSharedPreferences> {
        val prefs = FakeSharedPreferences(mapOf(*entries))
        return NativeSavedVersionMigration { prefs } to prefs
    }

    private fun nativeValue(value: Any?) = LAST_NOTIFIED_VERSION_KEY_NAME to value

    @Test
    fun `native String value is imported as Long`() = runTest {
        val (migration, _) = migrationOf(nativeValue("42"))

        assertTrue(migration.shouldMigrate(emptyPreferences()))
        val migrated = migration.migrate(emptyPreferences())

        assertEquals(42L, migrated[LAST_NOTIFIED_VERSION_KEY])
    }

    @Test
    fun `value larger than Int is imported`() = runTest {
        val (migration, _) = migrationOf(nativeValue("9999999999"))

        assertEquals(9_999_999_999L, migration.migrate(emptyPreferences())[LAST_NOTIFIED_VERSION_KEY])
    }

    @Test
    fun `null, garbage and empty String values are skipped without throwing`() = runTest {
        listOf("null", "abc", "", " ", "4.2", "9999999999999999999999").forEach { raw ->
            val (migration, _) = migrationOf(nativeValue(raw))

            migration.shouldMigrate(emptyPreferences())
            val migrated = migration.migrate(emptyPreferences())

            assertNull(migrated[LAST_NOTIFIED_VERSION_KEY], "'$raw' should not be imported")
        }
    }

    @Test
    fun `unusable value leaves other preferences untouched`() = runTest {
        val (migration, _) = migrationOf(nativeValue("null"))
        val current = preferencesOf(longPreferencesKey("other") to 5L)

        assertEquals(current, migration.migrate(current))
    }

    @Test
    fun `Int value is imported and Boolean is skipped without throwing`() = runTest {
        val (intMigration, _) = migrationOf(nativeValue(7))
        val (boolMigration, _) = migrationOf(nativeValue(true))

        assertEquals(7L, intMigration.migrate(emptyPreferences())[LAST_NOTIFIED_VERSION_KEY])
        boolMigration.shouldMigrate(emptyPreferences())
        assertNull(boolMigration.migrate(emptyPreferences())[LAST_NOTIFIED_VERSION_KEY])
    }

    @Test
    fun `Long value is imported`() = runTest {
        val (migration, _) = migrationOf(nativeValue(123L))

        assertEquals(123L, migration.migrate(emptyPreferences())[LAST_NOTIFIED_VERSION_KEY])
    }

    @Test
    fun `existing DataStore value is not overwritten`() = runTest {
        val (migration, _) = migrationOf(nativeValue("42"))
        val current: Preferences = preferencesOf(LAST_NOTIFIED_VERSION_KEY to 100L)

        assertFalse(migration.shouldMigrate(current))
    }

    @Test
    fun `nothing to migrate when native preferences have no saved version`() = runTest {
        val (migration, _) = migrationOf("some_other_key" to "42")

        assertFalse(migration.shouldMigrate(emptyPreferences()))
        assertEquals(emptyPreferences(), migration.migrate(emptyPreferences()))
    }

    @Test
    fun `native preferences are left untouched after migrate and cleanUp`() = runTest {
        val (migration, prefs) = migrationOf(nativeValue("42"))

        migration.migrate(emptyPreferences())
        migration.cleanUp()

        assertEquals("42", prefs.all[LAST_NOTIFIED_VERSION_KEY_NAME])
        assertEquals(0, prefs.editCount)
    }

    @Test
    fun `migration does not throw when native preferences fail`() = runTest {
        val throwingPrefs = FakeSharedPreferences(emptyMap(), failOnRead = true)
        val failingMigrations = listOf(
            NativeSavedVersionMigration { throwingPrefs },
            NativeSavedVersionMigration { error("Provider failed") },
        )

        failingMigrations.forEach { migration ->
            assertFalse(migration.shouldMigrate(emptyPreferences()))
            assertEquals(emptyPreferences(), migration.migrate(emptyPreferences()))
            migration.cleanUp()
        }
    }
}

/**
 * Hand-written [SharedPreferences] backed by a map. Any attempt to edit it is counted in [editCount].
 */
private class FakeSharedPreferences(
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
