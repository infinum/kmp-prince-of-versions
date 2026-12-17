package com.infinum.princeofversions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class IosDefaultVersionComparatorTest {

    private val comparator = IosDefaultVersionComparator()

    @Test
    fun `compares builds when the versions are equal`() {
        assertTrue(comparator.compare("1.2.3-45", "1.2.3-46") < 0)
    }

    @Test
    fun `compares date-based builds that do not fit in an Int`() {
        assertTrue(comparator.compare("1.2.3-202611301200", "1.2.3-202611301201") < 0)
        assertTrue(comparator.compare("1.2.3-202611301200", "1.2.3-45") > 0)
    }

    @Test
    fun `counts a dotted build as 0 like the native library`() {
        assertEquals(0, comparator.compare("1.2.3-1.0.1", "1.2.3"))
        assertTrue(comparator.compare("1.2.3-1.0.1", "1.2.3-1") < 0)
    }

    @Test
    fun `counts a build that is not a number as 0 like the native library`() {
        assertEquals(0, comparator.compare("1.2.3-beta", "1.2.3"))
        assertEquals(0, comparator.compare("1.2.3-beta-45", "1.2.3"))
        assertEquals(0, comparator.compare("1.2.3--5", "1.2.3"))
    }

    @Test
    fun `counts an empty build as 0`() {
        assertEquals(0, comparator.compare("1.2.3-", "1.2.3"))
    }

    @Test
    fun `compares builds that do not fit in a Long`() {
        assertTrue(comparator.compare("1.2.3-99999999999999999999", "1.2.3-99999999999999999998") > 0)
        assertTrue(comparator.compare("1.2.3-99999999999999999999", "1.2.3-202611301200") > 0)
    }

    @Test
    fun `ignores leading zeros in the build`() {
        assertEquals(0, comparator.compare("1.2.3-007", "1.2.3-7"))
        assertEquals(0, comparator.compare("1.2.3-0", "1.2.3"))
    }

    @Test
    fun `compares the version before the build`() {
        assertTrue(comparator.compare("1.2.3-1.0.1", "1.2.4") < 0)
        assertTrue(comparator.compare("1.3.0-1", "1.2.9-202611301200") > 0)
    }

    @Test
    fun `throws for an invalid version`() {
        assertFailsWith<IllegalArgumentException> { comparator.compare("abc-1", "1.0.0") }
        assertFailsWith<IllegalArgumentException> { comparator.compare("1.2.3.4-1", "1.0.0") }
    }

    @Test
    fun `check succeeds for an app with a dotted build`() = runTest {
        val result = princeOfVersions(build = "1.0.1").checkForUpdates(source = Loader { CONFIG })

        assertEquals(UpdateStatus.OPTIONAL, result.status)
        assertEquals("2.0.0", result.version)
    }

    @Test
    fun `check succeeds for an app with a date-based build`() = runTest {
        val result = princeOfVersions(build = "202611301200").checkForUpdates(source = Loader { CONFIG })

        assertEquals(UpdateStatus.OPTIONAL, result.status)
        assertEquals("2.0.0", result.version)
    }

    private fun princeOfVersions(build: String): PrinceOfVersions {
        val info = object : InfoDictionaryProvider {
            override fun infoDictionary(): Map<String, Any?> = mapOf(
                "CFBundleShortVersionString" to "1.2.3",
                "CFBundleVersion" to build,
            )
        }
        val components = PrinceOfVersionsComponents.Builder()
            .withVersionProvider(IosApplicationVersionProvider(info))
            .withStorage(InMemoryStorage())
            .build()
        return createPrinceOfVersions(components)
    }

    // Keeps the "already notified" state out of NSUserDefaults, so the tests don't affect each other.
    private class InMemoryStorage : Storage {
        private var version: String? = null

        override suspend fun getLastSavedVersion(): String? = version

        override suspend fun saveVersion(version: String) {
            this.version = version
        }
    }

    private companion object {
        const val CONFIG = """{ "ios2": { "required_version": "1.0.0", "last_version_available": "2.0.0" } }"""
    }
}
