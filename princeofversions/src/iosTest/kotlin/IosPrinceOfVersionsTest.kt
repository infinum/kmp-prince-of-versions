package com.infinum.princeofversions

import com.infinum.princeofversions.PrinceOfVersionsBase.Companion.DEFAULT_NETWORK_TIMEOUT
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PrinceOfVersionsIosTest {

    @Test
    fun `factory creates instance`() {
        val pov = testPrinceOfVersionsWithInfo()
        assertNotNull(pov)
        assertIs<PrinceOfVersionsImpl>(pov)
    }

    @Test
    fun `propagates loader error`() = runTest {
        val pov = testPrinceOfVersionsWithInfo()
        assertFailsWith<IoException> { pov.checkForUpdates(source = FakeLoaderError(IoException("boom"))) }
    }

    @Test
    fun `invalid URL throws IoException via iOS loader`() = runTest {
        val pov = testPrinceOfVersionsWithInfo()
        assertFailsWith<IoException> {
            pov.checkForUpdatesFromUrl(
                url = "not a url",
                username = null,
                password = null,
                networkTimeout = DEFAULT_NETWORK_TIMEOUT,
            )
        }
    }

    @Test
    fun `invalid URL throws IoException via headers overload`() = runTest {
        val pov = testPrinceOfVersionsWithInfo()
        assertFailsWith<IoException> {
            pov.checkForUpdatesFromUrl(
                url = "not a url",
                headers = mapOf("x-api-key" to "secret-key"),
            )
        }
    }

    @Test
    fun `networkTimeoutFromSeconds converts seconds to a Duration`() {
        assertEquals(60.seconds, networkTimeoutFromSeconds(60.0))
        assertEquals(1500.milliseconds, networkTimeoutFromSeconds(1.5))
    }

    @Test
    fun `networkTimeoutFromSeconds uses the default timeout for NaN`() {
        assertEquals(DEFAULT_NETWORK_TIMEOUT, networkTimeoutFromSeconds(Double.NaN))
    }

    @Test
    fun `both versions null throws IllegalStateException`() = runTest {
        val pov = testPrinceOfVersionsWithInfo()
        val json = """{ "ios2": { "meta": { "note": "no versions present" } } }"""
        assertFailsWith<IllegalStateException> { pov.checkForUpdates(source = FakeLoaderSuccess(json)) }
    }

    @Test
    fun `error mapping keeps RequirementsNotSatisfiedException and its metadata`() = runTest {
        val pov = testPrinceOfVersionsWithInfo()
        val json = """
            {
              "meta": { "reason": "os too old" },
              "ios2": [
                {
                  "required_version": "1.0.0",
                  "last_version_available": "2.0.0",
                  "requirements": { "required_os_version": "999" }
                }
              ]
            }
        """.trimIndent()

        val exception = assertFailsWith<RequirementsNotSatisfiedException> {
            pov.checkForUpdatesMappingErrors(source = FakeLoaderSuccess(json))
        }

        assertEquals(mapOf<String, String?>("reason" to "os too old"), exception.metadata)
    }

    @Test
    fun `error mapping turns other IllegalStateExceptions into ConfigurationException`() = runTest {
        val pov = testPrinceOfVersionsWithInfo()
        val json = """{ "ios2": { "meta": { "note": "no versions present" } } }"""

        assertFailsWith<ConfigurationException> {
            pov.checkForUpdatesMappingErrors(source = FakeLoaderSuccess(json))
        }
    }

    internal fun testPrinceOfVersionsWithInfo(
        short: String = "1.0.0",
        buildNum: String = "1"
    ): PrinceOfVersions {
        val fakeInfo = object : InfoDictionaryProvider {
            override fun infoDictionary(): Map<String, Any?> = mapOf(
                "CFBundleShortVersionString" to short,
                "CFBundleVersion" to buildNum
            )
        }

        val appVersionProvider: ApplicationVersionProvider = IosApplicationVersionProvider(fakeInfo)

        val components = PrinceOfVersionsComponents
            .Builder()
            .withVersionProvider(appVersionProvider)
            .build()

        return createPrinceOfVersions(components)
    }
}


/* -------- helpers -------- */

private class FakeLoaderSuccess(private val body: String) : Loader {
    override suspend fun load(): String = body
}

private class FakeLoaderError(private val t: Throwable) : Loader {
    override suspend fun load(): String = throw t
}
