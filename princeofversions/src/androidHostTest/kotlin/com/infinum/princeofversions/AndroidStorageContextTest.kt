package com.infinum.princeofversions

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Tests the real `Context.dataStore` delegate from `AndroidStorage.kt`, through `AndroidStorage(context)`, with a
 * fake [Context] that provides only what the delegate uses: the application context, the files directory, and the
 * native SharedPreferences.
 *
 * File names, the key, and the mode are written out here instead of taken from the production constants, so a
 * change to any of them fails this test. They must stay what the native library (4.x) used.
 *
 * The delegate creates one DataStore per process and keeps it, so all checks are in one test, and no other test
 * may call `AndroidStorage(context)`.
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
            assertEquals(
                setOf<Pair<String?, Int>>("co.infinum.princeofversions.PREF_FILE" to Context.MODE_PRIVATE),
                context.requestedSharedPreferences.toSet(),
                "The native version should be read from the native library's SharedPreferences file",
            )

            storage.saveVersion(100L)

            assertEquals(100L, AndroidStorage(context).getLastSavedVersion())
            assertFalse(
                dataStoreFile.readBytes().contentEquals(corruptBytes),
                "The saved version should be written to the DataStore file the native file name maps to",
            )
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
