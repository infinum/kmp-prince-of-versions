package com.infinum.princeofversions

import com.infinum.princeofversions.util.ResourceUtils
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.measureTimeMillis
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Ignore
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
                // Wait until the server has the request, then check that the "main" thread is still free to run work.
                assertNotNull(mockWebServer.takeRequest(5, TimeUnit.SECONDS), "Request should reach the server")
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
                        readRequestHead(socket)
                        job.cancel()

                        assertClientClosesConnection(socket)
                    }
                }
                assertCancelledPromptly(job)
            }
        }
    }

    @Test
    fun `androidDefaultLoader should close the connection when cancelled while a response body is arriving`() {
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
                        readRequestHead(socket)
                        // Announce a body and trickle it in, so the client is reading the body, not the headers. It is
                        // too large for the JDK to drain when closing the stream, which would block on this server.
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\n\r\n".encodeToByteArray())
                        socket.soTimeout = TRICKLE_INTERVAL_MILLIS
                        var closed = false
                        var step = 0
                        while (!closed && step < TRICKLE_MAX_STEPS) {
                            // Writing to a closed connection fails, which is how the close shows up here too.
                            closed = try {
                                output.write('x'.code)
                                output.flush()
                                // Doubles as the pause between bytes, and sees the client closing.
                                socket.getInputStream().read() == -1
                            } catch (_: SocketTimeoutException) {
                                false
                            } catch (_: IOException) {
                                true
                            }
                            if (++step == TRICKLE_STEPS_BEFORE_CANCEL) job.cancel()
                        }
                        assertTrue(closed, "Client should close the connection once cancelled")
                    }
                }
                assertCancelledPromptly(job)
            }
        }
    }

    // The JDK's `disconnect()` waits for a read in progress, and closing a keep-alive stream drains a small
    // remainder of the body, so a stalled body is only released by the network timeout. This documents that gap:
    // enable it once a stalled body can be aborted.
    @Ignore("JDK HttpURLConnection.disconnect() blocks while a body read is stalled")
    @Test
    fun `androidDefaultLoader should close the connection when cancelled while a response body is stalled`() {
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
                        readRequestHead(socket)
                        // Send the headers and only part of the announced body, then stall.
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\npartial".encodeToByteArray())
                            flush()
                        }
                        // The client cannot report that it has started reading the body, so give it a moment to.
                        Thread.sleep(BODY_PHASE_GRACE_MILLIS)
                        job.cancel()

                        assertClientClosesConnection(socket)
                    }
                }
                assertCancelledPromptly(job)
            }
        }
    }

    /**
     * Reads the request line and headers, failing if the client goes away or sends nothing for too long.
     */
    private fun readRequestHead(socket: Socket) {
        socket.soTimeout = 5_000
        val input = socket.getInputStream()
        var tail = ""
        while (!tail.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next == -1) fail("Client closed the connection before sending the full request")
            tail = (tail + next.toChar()).takeLast(4)
        }
    }

    /**
     * Asserts that the client closes its end, which `disconnect()` does. If it never does, this read
     * times out, which fails the test.
     */
    private fun assertClientClosesConnection(socket: Socket) {
        socket.soTimeout = 3_000
        val closed = try {
            socket.getInputStream().read() == -1
        } catch (_: SocketException) {
            true // connection reset
        }
        assertTrue(closed, "Client should close the connection once cancelled")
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
            // Wait until the server has the request, so the request is in flight when it is cancelled.
            assertNotNull(mockWebServer.takeRequest(5, TimeUnit.SECONDS), "Request should reach the server")

            assertCancelledPromptly(job)
        }
    }

    /**
     * Cancels the job and asserts that it ends soon after. The `join` sits inside `withTimeout`, so a hang fails
     * with a `TimeoutCancellationException`, which can not be mistaken for the job being cancelled.
     */
    private suspend fun assertCancelledPromptly(job: Deferred<String>) {
        val elapsedMillis = measureTimeMillis {
            job.cancel()
            withTimeout(5.seconds) { job.join() }
        }

        assertTrue(job.isCancelled, "Job should be cancelled")
        assertTrue(elapsedMillis < 3_000, "Cancelling took $elapsedMillis ms, expected well under the 10 s delay")
    }

    private fun assertJsonEquals(actual: String, expected: String) {
        assertEquals(actual.replace("\n", ""), expected.replace("\n", ""))
    }

    private companion object {
        const val BODY_PHASE_GRACE_MILLIS = 300L
        const val TRICKLE_INTERVAL_MILLIS = 50
        const val TRICKLE_STEPS_BEFORE_CANCEL = 6
        const val TRICKLE_MAX_STEPS = 100
    }
}
