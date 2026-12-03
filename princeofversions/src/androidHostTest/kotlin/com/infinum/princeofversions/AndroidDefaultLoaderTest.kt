package com.infinum.princeofversions

import com.infinum.princeofversions.util.ResourceUtils
import java.io.IOException
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.system.measureTimeMillis
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class AndroidDefaultLoaderTest {

    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
    }

    @After
    fun cleanup() {
        mockWebServer.shutdown()
    }

    @Test
    fun `androidDefaultLoader should load content successfully when server returns valid response`() = runTest {
        val filename = "valid_update_full.json"
        val responseBody = ResourceUtils.readFromFile(filename)
        val response = MockResponse().setBody(responseBody).setResponseCode(200)
        mockWebServer.enqueue(response)

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 60.seconds
        )
        val content = androidLoader.load()

        assertJsonEquals(content, responseBody)
    }

    @Test
    fun `androidDefaultLoader should throw IoException when network timeout is exceeded`() = runTest {
        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 1.seconds
        )
        assertFailsWith<IoException> {
            androidLoader.load()
        }
    }

    @Test
    fun `androidDefaultLoader should load malformed json content when server returns malformed response`() = runTest {
        val filename = "malformed_json.json"
        val responseBody = ResourceUtils.readFromFile(filename)
        val response = MockResponse().setBody(responseBody).setResponseCode(200)
        mockWebServer.enqueue(response)

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 60.seconds
        )
        val content = androidLoader.load()

        assertJsonEquals(content, responseBody)
    }

    @Test
    fun `androidDefaultLoader should return empty string when server returns response without body`() = runTest {
        val response = MockResponse().setResponseCode(200) // No body
        mockWebServer.enqueue(response)

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 60.seconds
        )
        val content = androidLoader.load()

        assertJsonEquals(content, "")
    }

    @Test
    fun `androidDefaultLoader should throw IoException when server returns error response`() = runTest {
        val response = MockResponse().setResponseCode(404)
        mockWebServer.enqueue(response)

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 60.seconds
        )
        assertFailsWith<IoException> {
            androidLoader.load()
        }
    }

    @Test
    fun `androidDefaultLoader should load content and send authorization header when basic auth credentials are provided`() = runTest {
        val filename = "valid_update_full.json"
        val responseBody = ResourceUtils.readFromFile(filename)
        val response = MockResponse().setBody(responseBody).setResponseCode(200)
        mockWebServer.enqueue(response)

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = "testuser",
            password = "testpass",
            networkTimeout = 60.seconds
        )
        val content = androidLoader.load()

        assertJsonEquals(content, responseBody)

        // Verify that the Authorization header was sent
        val request = mockWebServer.takeRequest()
        val authHeader = request.getHeader("Authorization")
        assert(authHeader?.startsWith("Basic ") == true)
    }

    @Test
    fun `androidDefaultLoader should throw IoException when server returns unauthorized response with wrong credentials`() = runTest {
        val response = MockResponse().setResponseCode(401)
        mockWebServer.enqueue(response)

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = "wronguser",
            password = "wrongpass",
            networkTimeout = 60.seconds
        )
        assertFailsWith<IoException> {
            androidLoader.load()
        }
    }

    @Test
    fun `androidDefaultLoader should send custom headers when headers are provided`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(200))

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 60.seconds,
            headers = mapOf("x-api-key" to "secret-key", "X-Client" to "sample"),
        )
        androidLoader.load()

        val request = mockWebServer.takeRequest()
        assertEquals("secret-key", request.getHeader("x-api-key"))
        assertEquals("sample", request.getHeader("X-Client"))
    }

    @Test
    fun `androidDefaultLoader should prefer basic auth credentials over a custom Authorization header`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(200))

        val androidLoader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = "testuser",
            password = "testpass",
            networkTimeout = 60.seconds,
            headers = mapOf("Authorization" to "Bearer token"),
        )
        androidLoader.load()

        val request = mockWebServer.takeRequest()
        assertEquals("Basic dGVzdHVzZXI6dGVzdHBhc3M=", request.getHeader("Authorization"))
    }

    @Test
    fun `androidDefaultLoader should cancel promptly when cancelled while waiting for response headers`() {
        assertCancelledPromptly(MockResponse().setResponseCode(200).setHeadersDelay(10, TimeUnit.SECONDS))
    }

    @Test
    fun `androidDefaultLoader should cancel promptly when cancelled while reading a slow response body`() {
        assertCancelledPromptly(
            MockResponse().setResponseCode(200).setBody("{}").setBodyDelay(10, TimeUnit.SECONDS),
        )
    }

    @Test
    fun `androidDefaultLoader should not block the calling thread while the request is in flight`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("ok").setHeadersDelay(2, TimeUnit.SECONDS))
        val executor = Executors.newSingleThreadExecutor()
        val callerDispatcher = executor.asCoroutineDispatcher()
        try {
            runBlocking {
                val loader = AndroidDefaultLoader(
                    url = mockWebServer.url("/").toString(),
                    username = null,
                    password = null,
                    networkTimeout = 60.seconds,
                )
                val load = async(callerDispatcher) { loader.load() }
                // Let the request start, then check that the "main" thread is still free to run work.
                delay(300)
                val ran = CompletableDeferred<Unit>()
                launch(callerDispatcher) { ran.complete(Unit) }

                withTimeout(1.seconds) { ran.await() }
                assertFalse(load.isCompleted, "Request should still be in flight")
                assertEquals("ok", withTimeout(10.seconds) { load.await() })
            }
        } finally {
            callerDispatcher.close()
        }
    }

    @Test
    fun `androidDefaultLoader should close the connection when cancelled while waiting for response headers`() {
        ServerSocket(0).use { server ->
            server.soTimeout = 5_000
            runBlocking {
                val loader = AndroidDefaultLoader(
                    url = "http://localhost:${server.localPort}/",
                    username = null,
                    password = null,
                    networkTimeout = 60.seconds,
                )
                val job = async(Dispatchers.Default) { loader.load() }

                withContext(Dispatchers.IO) {
                    server.accept().use { socket ->
                        // Swallow the request and never answer, so the client blocks waiting for headers.
                        val input = socket.getInputStream()
                        var tail = ""
                        while (!tail.endsWith("\r\n\r\n")) {
                            tail = (tail + input.read().toChar()).takeLast(4)
                        }
                        job.cancel()

                        // If the client never disconnects this read times out, which fails the test.
                        socket.soTimeout = 3_000
                        val closed = try {
                            input.read() == -1
                        } catch (_: SocketException) {
                            true // connection reset
                        }
                        assertTrue(closed, "Client should close the connection once cancelled")
                    }
                }
            }
        }
    }

    private fun assertCancelledPromptly(response: MockResponse) {
        mockWebServer.enqueue(response)
        runBlocking {
            val loader = AndroidDefaultLoader(
                url = mockWebServer.url("/").toString(),
                username = null,
                password = null,
                networkTimeout = 60.seconds,
            )
            val job = async(Dispatchers.Default) { loader.load() }
            delay(200)

            val elapsedMillis = measureTimeMillis {
                job.cancel()
                assertFailsWith<CancellationException> {
                    withTimeout(5.seconds) { job.await() }
                }
            }

            assertTrue(job.isCancelled)
            assertTrue(elapsedMillis < 3_000, "Cancelling took ${elapsedMillis} ms, expected well under the 10 s delay")
        }
    }

    private fun assertJsonEquals(actual: String, expected: String) {
        assertEquals(actual.replace("\n", ""), expected.replace("\n", ""))
    }
}
