package com.infinum.princeofversions

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Tests the real `Context.dataStore` delegate from `AndroidStorage.kt`, through `AndroidStorage(context)`, with a
 * fake [Context] that provides only what the delegate uses: the application context, the files directory, and the
 * native SharedPreferences.
 *
 * File names, keys, and the mode are written out here instead of taken from the production constants, so a
 * change to any of them fails this test. The native file name, key and mode must stay what the native library (4.x)
 * used. The DataStore file name and key are persisted by apps that already use this library.
 *
 * What the checks prove:
 * - The corrupt file is replaced, the native version is imported, and the native SharedPreferences file name and
 *   mode are the ones the library used: the values read back through `AndroidStorage(context)` and the requested
 *   SharedPreferences.
 * - The DataStore file path and the key name in the file are pinned by the bytes of the DataStore file after the
 *   import: they replace the corrupt bytes and hold the literal key name.
 * - `saveVersion` persists: the bytes of the file after `saveVersion(100L)` differ from the bytes after the import.
 * - The read through `AndroidStorage(context)` after the save proves nothing about persistence, because the
 *   delegate returns its cached DataStore.
 *
 * Constraints:
 * - The delegate creates one DataStore per JVM process and keeps it, and the DataStore holds its file for as long
 *   as it lives. This test is therefore the only one that may use the delegate: `AndroidStorage(context)`, and
 *   `PrinceOfVersionsComponents.Builder.build(context)`, which calls it. It has to be a single test. A second user
 *   in the same JVM would get the cached DataStore of this test, whose files are gone.
 * - [FakeContext] implements only the [Context] methods the delegate and DataStore call today (application
 *   context, files directory, `getSharedPreferences`). A DataStore or AndroidX upgrade that calls another method
 *   fails here with a NullPointerException from the wrapper, not with an assertion, and the fake has to grow.
 */
class AndroidStorageContextTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `AndroidStorage(context) resets a corrupt file, imports the native version, and saves to the native file name`() =
        runBlocking {
            val filesDir = temporaryFolder.newFolder()
            val dataStoreFile = File(filesDir, "datastore/co.infinum.princeofversions.PREF_FILE.preferences_pb")
            val corruptBytes = ByteArray(64) { 0x7F }
            // A corrupt file where the delegate keeps its DataStore. Reading it only works if the delegate looks
            // there and has the corruption handler.
            dataStoreFile.parentFile!!.mkdirs()
            dataStoreFile.writeBytes(corruptBytes)
            val context = FakeContext(
                filesDir = filesDir,
                sharedPreferences = FakeSharedPreferences(mapOf("PrinceOfVersions_LastNotifiedUpdate" to "42")),
            )

            val storage = AndroidStorage(context)

            assertEquals(42L, storage.getLastSavedVersion(), "The native version should be imported")
            // The import is written to the file straight away, replacing the corrupt bytes.
            val importedBytes = dataStoreFile.readBytes()
            assertFalse(
                importedBytes.contentEquals(corruptBytes),
                "The DataStore file the native file name maps to should be replaced",
            )
            // Preferences are serialized as protobuf with the key name as plain UTF-8, so it can be found in the bytes.
            assertTrue(
                String(importedBytes, Charsets.ISO_8859_1).contains("PrinceOfVersions_LastNotifiedUpdate"),
                "The version should be stored in DataStore under the key name that apps already persist",
            )
            assertEquals(
                setOf<Pair<String?, Int>>("co.infinum.princeofversions.PREF_FILE" to Context.MODE_PRIVATE),
                context.requestedSharedPreferences.toSet(),
                "The native version should be read from the native library's SharedPreferences file",
            )

            storage.saveVersion(100L)

            assertFalse(
                dataStoreFile.readBytes().contentEquals(importedBytes),
                "saveVersion should write the new value to the DataStore file",
            )
            // Same cached DataStore as above, so this only checks that the saved value is readable, not that it
            // was persisted. The bytes check above is what shows that.
            assertEquals(100L, AndroidStorage(context).getLastSavedVersion())
            assertEquals(
                listOf("co.infinum.princeofversions.PREF_FILE.preferences_pb"),
                dataStoreFile.parentFile!!.list()!!.toList(),
                "The DataStore should not create any other file",
            )
        }

    /**
     * The only parts of a [Context] the DataStore delegate and its migration use. It is its own application
     * context, and it records which SharedPreferences files are requested.
     */
    private class FakeContext(
        private val filesDir: File,
        private val sharedPreferences: SharedPreferences,
    ) : ContextWrapper(null) {

        val requestedSharedPreferences = mutableListOf<Pair<String?, Int>>()

        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = filesDir

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            requestedSharedPreferences += name to mode
            return sharedPreferences
        }
    }
}
