package com.infinum.princeofversions

import com.infinum.princeofversions.util.ResourceUtils
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException
import kotlin.system.measureTimeMillis
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
        try {
            mockWebServer.shutdown()
        } finally {
            // The loaders' dispatcher is shared by the whole process, so a read that a test leaves blocked would make
            // a later test fail for the wrong reason. Failing here names the test that left it.
            runBlocking { awaitHttpDispatcherIdle("after the test") }
        }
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
    fun `androidDefaultLoader should decode a UTF-8 body larger than one read buffer`() = runTest {
        // The first euro sign (3 bytes) starts one byte before the 8 KiB read buffer ends, so its bytes are
        // split across reads. Many more multi-byte characters follow, so chunks of any other size split some too.
        val responseBody = "a".repeat(8 * 1024 - 1) + "€" + "žć€".repeat(2_000)
        mockWebServer.enqueue(MockResponse().setBody(responseBody).setResponseCode(200))

        val loader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 60.seconds
        )

        assertEquals(responseBody, loader.load())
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
    fun `androidDefaultLoader should not send basic auth when only the username is provided`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(200))

        val loader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = "testuser",
            password = null,
            networkTimeout = 60.seconds,
        )
        loader.load()

        val request = assertNotNull(mockWebServer.takeRequest(5, TimeUnit.SECONDS), "Request should reach the server")
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun `androidDefaultLoader should configure the connection on a daemon IO worker thread, not the caller's thread`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(200))
        val calls = CopyOnWriteArrayList<RecordedCall>()
        val callerThread = Thread.currentThread()

        val loader = AndroidDefaultLoader(
            url = mockWebServer.url("/").toString(),
            username = null,
            password = null,
            networkTimeout = 60.seconds,
            headers = ThreadRecordingHeaders(calls),
        )
        loader.load()

        assertTrue(calls.isNotEmpty(), "Headers should be read while configuring the connection")
        calls.forEach { call ->
            val thread = call.thread
            assertNotSame(callerThread, thread, "Connection was configured on the caller's thread")
            assertTrue(thread.isDaemon, "HTTP thread ${thread.name} should be a daemon thread")
            // `Dispatchers.IO` and `Dispatchers.Default` share their worker threads, so the name alone doesn't tell
            // them apart. The `limitedParallelism` view of the loader does show in the stack.
            assertTrue(thread.name.startsWith("DefaultDispatcher-worker-"), "Connection was configured on ${thread.name}")
            assertTrue(
                call.stack.any { it.className.startsWith("kotlinx.coroutines.internal.LimitedDispatcher") },
                "Connection should be configured on a limitedParallelism view. `LimitedDispatcher` is a kotlinx.coroutines " +
                    "internal class, so if kotlinx.coroutines was updated, check if it was renamed. The stack was ${call.stack}",
            )
        }
    }

    @Test
    fun `androidDefaultLoader should disconnect after a failed load, so the next load opens a new connection`() {
        ServerSocket(0).use { server ->
            server.soTimeout = 5_000
            runBlocking {
                val loader = AndroidDefaultLoader(
                    url = "http://localhost:${server.localPort}/",
                    username = null,
                    password = null,
                    networkTimeout = 60.seconds,
                )
                val failedConnectionClosed = CompletableDeferred<Unit>()
                val serving = async(Dispatchers.IO) {
                    server.accept().use { socket ->
                        readRequestHead(socket)
                        // The error body is left unread and the connection is offered for reuse, so only
                        // `disconnect()` makes the client close it.
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\n\r\nnot found".encodeToByteArray())
                            flush()
                        }
                        assertClientClosesConnection(socket)
                        failedConnectionClosed.complete(Unit)
                    }
                    server.accept().use { socket ->
                        readRequestHead(socket)
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".encodeToByteArray())
                            flush()
                        }
                    }
                }

                assertFailsWith<IoException> { loader.load() }
                // The next load only starts once the failed request's socket is seen to close.
                withTimeout(5.seconds) { failedConnectionClosed.await() }
                assertEquals("ok", loader.load())
                serving.await()
            }
        }
    }

    @Test
    fun `readTextAndDisconnect should not send the request when the caller is already cancelled`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val connection = URI(mockWebServer.url("/").toString()).toURL().openConnection() as HttpURLConnection

        runBlocking {
            val job = launch {
                cancel()
                readTextAndDisconnect { connection }
            }
            withTimeout(5.seconds) { job.join() }
            assertTrue(job.isCancelled, "Job should be cancelled")
        }

        assertNull(mockWebServer.takeRequest(1, TimeUnit.SECONDS), "No request should be sent once the caller is cancelled")
    }

    @Test
    fun `readTextAndDisconnect should not open a connection when the caller is already cancelled`() {
        val connection = BlockingConnectConnection()
        connection.releaseConnect.countDown()
        val openedForCancelled = AtomicBoolean(false)
        val openedForActive = AtomicBoolean(false)

        runBlocking {
            val job = launch {
                cancel()
                readTextAndDisconnect {
                    openedForCancelled.set(true)
                    connection
                }
            }
            withTimeout(5.seconds) { job.join() }
            assertTrue(job.isCancelled, "Job should be cancelled")

            // The read runs on its own, so wait for it to end: the slots are all free again once it has.
            awaitHttpDispatcherIdle("after the cancelled read")
            assertFalse(openedForCancelled.get(), "No connection should be opened once the caller is cancelled")

            // The same read for a caller that is still there does open its connection, so the check above can't
            // pass just because the read never ran.
            val text = withTimeout(5.seconds) {
                readTextAndDisconnect {
                    openedForActive.set(true)
                    connection
                }
            }
            assertEquals("ok", text)
            assertTrue(openedForActive.get(), "The read should open the connection of a caller that is still there")
        }
    }

    @Test
    fun `readTextAndDisconnect should throw the failure to open the connection and not leave the caller suspended`() {
        runBlocking {
            val failure = withTimeout(5.seconds) {
                assertFailsWith<IOException> { readTextAndDisconnect { throw IOException("cannot open") } }
            }
            assertEquals("cannot open", failure.message)
        }
    }

    @Test
    fun `androidDefaultLoader should throw IoException when the connection can't be created and not leave the caller suspended`() {
        // `foo` passes URI parsing but isn't a protocol a URL can be made of, so building the connection fails.
        val loader = AndroidDefaultLoader(
            url = "foo://bar",
            username = null,
            password = null,
            networkTimeout = 60.seconds,
        )
        runBlocking {
            withTimeout(5.seconds) { assertFailsWith<IoException> { loader.load() } }
        }
    }

    @Test
    fun `readTextAndDisconnect should not send the request when cancelled while connecting`() {
        val connection = BlockingConnectConnection()
        runBlocking {
            val job = async(Dispatchers.Default) { readTextAndDisconnect { connection } }
            assertTrue(connection.connectStarted.await(5, TimeUnit.SECONDS), "The read should start connecting")

            // `disconnect()` can't abort a connect, but the caller is released while the connect is still running.
            assertCancelledPromptly(job)
        }
        connection.releaseConnect.countDown()

        // The read disconnects when it ends, after the cancellation handler has.
        assertTrue(connection.disconnects.await(5, TimeUnit.SECONDS), "The read should end and disconnect")
        assertFalse(connection.requestSent, "No request should be sent once the caller is cancelled")
    }

    @Test
    fun `androidDefaultLoader should throw CancellationException from load when cancelled while waiting for response headers`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setHeadersDelay(10, TimeUnit.SECONDS))
        runBlocking {
            val loader = AndroidDefaultLoader(
                url = mockWebServer.url("/").toString(),
                username = null,
                password = null,
                networkTimeout = 60.seconds,
            )
            // `job.isCancelled` is true after `cancel()` whatever `load()` throws, so record what `load()` throws.
            val thrown = CompletableDeferred<Throwable?>()
            val job = launch(Dispatchers.Default) {
                try {
                    loader.load()
                    thrown.complete(null)
                } catch (e: Throwable) {
                    thrown.complete(e)
                    throw e
                }
            }
            assertNotNull(mockWebServer.takeRequest(5, TimeUnit.SECONDS), "Request should reach the server")
            job.cancel()

            val exception = withTimeout(5.seconds) { thrown.await() }
            assertTrue(exception is CancellationException, "load() should throw CancellationException, but threw $exception")
        }
    }

    @Test
    fun `androidDefaultLoader should release the caller promptly when cancelled while waiting for response headers`() {
        assertCancelledPromptly(MockResponse().setResponseCode(200).setHeadersDelay(10, TimeUnit.SECONDS))
    }

    @Test
    fun `androidDefaultLoader should release the caller promptly when cancelled while reading a slow response body`() {
        ServerSocket(0).use { server ->
            server.soTimeout = 5_000
            runBlocking {
                val loader = AndroidDefaultLoader(
                    url = "http://localhost:${server.localPort}/",
                    username = null,
                    password = null,
                    networkTimeout = 60.seconds,
                )
                val alreadyReading = threadsReadingBody()
                val job = async(Dispatchers.Default) { loader.load() }

                withContext(Dispatchers.IO) {
                    server.accept().use { socket ->
                        readRequestHead(socket)
                        // Send the headers and no body, so the client ends up blocked reading the body.
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\n\r\n".encodeToByteArray())
                            flush()
                        }
                        awaitBodyRead(alreadyReading)

                        assertCancelledPromptly(job)
                    }
                }
            }
        }
    }

    @Test
    fun `androidDefaultLoader should disconnect a cancelled load at once while every HTTP slot is blocked`() {
        withEveryHttpSlotBlocked { loader, server, jobs, sockets ->
            // All slots are taken, so one more load has to wait. It sends no request yet.
            val waiting = CoroutineScope(Dispatchers.Default).async { loader.load() }
            try {
                server.soTimeout = 500
                assertFailsWith<SocketTimeoutException> { server.accept().close() }
                server.soTimeout = 5_000

                // The disconnects must not queue behind the blocked reads, which only end once they run.
                jobs.forEach { it.cancel() }
                sockets.forEach { assertClientClosesConnection(it) }
                withTimeout(5.seconds) { jobs.forEach { it.join() } }

                // The disconnects ended the reads, so their slots are free for the waiting load.
                sockets += server.accept()
                readRequestHead(sockets.last())
            } finally {
                waiting.cancel()
            }
        }
    }

    @Test
    fun `androidDefaultLoader should release a caller that is cancelled while its load waits for a free HTTP slot`() {
        withEveryHttpSlotBlocked { loader, server, _, _ ->
            // Not a child of this scope: if the cancelled caller is not released, waiting for it as a child would
            // hang the test (until a slot frees) instead of failing it.
            val waiting = CoroutineScope(Dispatchers.Default).async { loader.load() }
            server.soTimeout = 500
            assertFailsWith<SocketTimeoutException> { server.accept().close() }

            // Every slot stays blocked, so the caller has to be released without one.
            waiting.cancel()
            withTimeout(3.seconds) { waiting.join() }
            assertTrue(waiting.isCancelled, "Job should be cancelled")
        }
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
    fun `androidDefaultLoader should stop reading at the next chunk when cancelled while a response body is arriving`() {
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
                        assertTrue(closed, "Client should stop reading and close the connection once cancelled")
                    }
                }
                assertCancelledPromptly(job)
            }
        }
    }

    @Test
    fun `androidDefaultLoader should release the caller promptly when cancelled while a small keep-alive body is arriving`() {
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
                        // A body this small makes the JDK keep the connection alive: when the read stops early, its
                        // cleaner thread reads the rest of the body instead of closing the socket. Keep trickling it in,
                        // so the body is still arriving when the caller is cancelled.
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n".encodeToByteArray())
                        output.flush()
                        val bytesSent = CountDownLatch(TRICKLE_STEPS_BEFORE_CANCEL)
                        val trickling = AtomicBoolean(true)
                        val trickler = thread {
                            try {
                                while (trickling.get()) {
                                    output.write('x'.code)
                                    output.flush()
                                    bytesSent.countDown()
                                    Thread.sleep(TRICKLE_INTERVAL_MILLIS.toLong())
                                }
                            } catch (_: IOException) {
                                // The client closed the connection.
                            }
                        }
                        try {
                            assertTrue(bytesSent.await(5, TimeUnit.SECONDS), "The body should start arriving")
                            assertCancelledPromptly(job)
                        } finally {
                            trickling.set(false)
                            trickler.join(5_000)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `androidDefaultLoader should release the caller at once and close the connection by the read timeout when the body stalls`() {
        ServerSocket(0).use { server ->
            server.soTimeout = 5_000
            runBlocking {
                val loader = AndroidDefaultLoader(
                    url = "http://localhost:${server.localPort}/",
                    username = null,
                    password = null,
                    networkTimeout = STALL_READ_TIMEOUT_MILLIS.milliseconds,
                )
                val job = async(Dispatchers.Default) { loader.load() }

                withContext(Dispatchers.IO) {
                    server.accept().use { socket ->
                        readRequestHead(socket)
                        // Announce a large body, send a few bytes of it, then go silent, so the client blocks reading
                        // the body. The body is too large for the JDK to drain when closing the stream.
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\n\r\nabc".encodeToByteArray())
                        output.flush()
                        Thread.sleep(STALL_BEFORE_CANCEL_MILLIS)

                        val releaseMillis = measureTimeMillis {
                            job.cancel()
                            withTimeout(5.seconds) { job.join() }
                        }
                        assertTrue(job.isCancelled, "Job should be cancelled")
                        assertTrue(
                            releaseMillis < STALL_READ_TIMEOUT_MILLIS / 2,
                            "Releasing the caller took $releaseMillis ms, expected it not to wait for the read timeout",
                        )

                        // The JDK's `disconnect()` can't abort a read blocked on a silent body, so the read only ends,
                        // and closes the connection, when the read timeout expires.
                        assertClientClosesConnection(socket, timeoutMillis = STALL_READ_TIMEOUT_MILLIS + 3_000)
                    }
                }
            }
        }
    }

    @Test
    fun `androidDefaultLoader should load while every Dispatchers IO thread is busy`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val release = CountDownLatch(1)
        val busyScope = CoroutineScope(Dispatchers.IO)
        // Dispatchers.IO runs at most this many blocking tasks at once. The loader uses a view of it, which is
        // elastic: it is not counted against that limit, so the load must still find a thread.
        val ioParallelism = System.getProperty("kotlinx.coroutines.io.parallelism")?.toInt()
            ?: maxOf(64, Runtime.getRuntime().availableProcessors())
        val started = CountDownLatch(ioParallelism)
        try {
            // Take every Dispatchers.IO thread, and wait until they are all taken, so none is free for the load.
            repeat(ioParallelism) {
                busyScope.launch {
                    started.countDown()
                    release.await()
                }
            }
            assertTrue(started.await(10, TimeUnit.SECONDS), "Every Dispatchers.IO thread should be busy before the load")
            runBlocking {
                val loader = AndroidDefaultLoader(
                    url = mockWebServer.url("/").toString(),
                    username = null,
                    password = null,
                    networkTimeout = 60.seconds,
                )
                // Not a child of `runBlocking`: a load stuck behind the busy threads could not even finish cancelling,
                // so waiting for it as a child would hang the test instead of failing it.
                val load = CoroutineScope(Dispatchers.Default).async { loader.load() }

                assertEquals("ok", withTimeout(10.seconds) { load.await() })
            }
        } finally {
            release.countDown()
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
     * The threads that are blocked in a loader's response body read right now. The body read is the only place the
     * loaders call `readTextWhile` from, and a thread inside it that is in a socket call has received the response
     * headers and is waiting for body bytes. The loader has no hook for this, so the test looks at the thread stacks.
     */
    private fun threadsReadingBody(): Set<Thread> = Thread.getAllStackTraces()
        .filterValues { stack -> stack.any { it.methodName == "readTextWhile" } && stack.any { it.className.contains("Socket") } }
        .keys

    /**
     * Waits until a thread that was not in [alreadyReading] is blocked reading a response body. Taking the threads
     * from before the load starts keeps a read that another test left blocked from counting.
     */
    private fun awaitBodyRead(alreadyReading: Set<Thread>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if ((threadsReadingBody() - alreadyReading).isNotEmpty()) return
            Thread.sleep(10)
        }
        fail("No thread started reading a response body")
    }

    /**
     * Waits until every slot of the loaders' dispatcher is free, by running a task in each slot at once. A read that
     * an earlier test left blocked makes this fail instead of letting the test pass for the wrong reason. The failure
     * lists the blocked reads, taken when the wait gave up, as they are gone again once they free their slot.
     */
    private suspend fun awaitHttpDispatcherIdle(moment: String) {
        val running = CountDownLatch(HTTP_PARALLELISM)
        val blockedReads = AtomicReference<String?>()
        // Not children of the caller: a probe that is stuck in the queue must not be able to hold the test up.
        val probeScope = CoroutineScope(Dispatchers.Default)
        val probes = List(HTTP_PARALLELISM) {
            probeScope.async(httpDispatcher) {
                running.countDown()
                // Interruptible, so cancelling the probe frees its slot even while it waits.
                runInterruptible { running.await(10, TimeUnit.SECONDS) }.also { allRunning ->
                    if (!allRunning) blockedReads.compareAndSet(null, describeBlockedReads())
                }
            }
        }
        // The probes wait at most 10 s, but one stuck behind a blocked read only starts once that read ends.
        val freeSlots = try {
            withTimeoutOrNull(12.seconds) { probes.awaitAll() }
                // On a timeout, take the snapshot before the reads can end and free their slots.
                .also { if (it == null) blockedReads.compareAndSet(null, describeBlockedReads()) }
        } finally {
            // Also when the caller is cancelled, so no probe holds a slot into the next test.
            probeScope.cancel()
        }
        if (freeSlots?.all { it } != true) {
            fail("Every HTTP slot should be free $moment, but a read is still blocked: ${blockedReads.get() ?: describeBlockedReads()}")
        }
    }

    private fun describeBlockedReads(): String = Thread.getAllStackTraces()
        .filterValues { stack -> stack.any { it.className.contains("CancellableHttpRead") } }
        .values
        .joinToString { stack -> stack.take(12).joinToString(" < ") }
        .ifEmpty { "no thread is in CancellableHttpRead (the blocked read may have just ended, or another task holds the slot)" }

    /**
     * Blocks every slot of the loaders' dispatcher with a load that waits for response headers, then runs [block].
     * Cancels the loads, closes their sockets and waits for the slots to free up afterwards.
     */
    private fun withEveryHttpSlotBlocked(
        block: suspend CoroutineScope.(
            loader: AndroidDefaultLoader,
            server: ServerSocket,
            jobs: List<Deferred<String>>,
            sockets: MutableList<Socket>,
        ) -> Unit,
    ) {
        ServerSocket(0, HTTP_PARALLELISM + 2).use { server ->
            server.soTimeout = 5_000
            runBlocking {
                // The slots are shared by the whole process, so none may be held by a read from an earlier test.
                awaitHttpDispatcherIdle("before blocking the slots")
                val loader = AndroidDefaultLoader(
                    url = "http://localhost:${server.localPort}/",
                    username = null,
                    password = null,
                    networkTimeout = 60.seconds,
                )
                val jobs = List(HTTP_PARALLELISM) { async(Dispatchers.Default) { loader.load() } }
                val sockets = mutableListOf<Socket>()
                try {
                    withContext(Dispatchers.IO) {
                        // Swallow every request and never answer, so each load blocks waiting for headers.
                        repeat(HTTP_PARALLELISM) {
                            sockets += server.accept()
                            readRequestHead(sockets.last())
                        }
                        block(loader, server, jobs, sockets)
                    }
                } finally {
                    jobs.forEach { it.cancel() }
                    // Close the server first: when the JDK's `HttpURLConnection` sees its connection closed while it
                    // waits for headers, it retries once on a new connection, which would block a slot again.
                    server.close()
                    sockets.forEach { it.close() }
                }
                // Closing the sockets ends the reads, so nothing is left blocked for the next test.
                awaitHttpDispatcherIdle("after closing the sockets")
            }
        }
    }

    /**
     * Asserts that the client closes its end, which `disconnect()` does. If it never does, this read
     * times out, which fails the test.
     */
    private fun assertClientClosesConnection(socket: Socket, timeoutMillis: Int = 3_000) {
        socket.soTimeout = timeoutMillis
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
        assertTrue(elapsedMillis < 5_000, "Cancelling took $elapsedMillis ms, expected well under the 10 s delay")
    }

    private fun assertJsonEquals(actual: String, expected: String) {
        assertEquals(actual.replace("\n", ""), expected.replace("\n", ""))
    }

    /**
     * Headers that record the threads, and their stacks, reading them. The loader reads its headers while configuring the
     * connection, so this shows which thread that ran on.
     */
    private class ThreadRecordingHeaders(private val calls: MutableList<RecordedCall>) : AbstractMap<String, String>() {
        override val entries: Set<Map.Entry<String, String>>
            get() {
                calls += RecordedCall(Thread.currentThread(), Thread.currentThread().stackTrace.toList())
                return mapOf("X-Probe" to "1").entries
            }
    }

    private class RecordedCall(val thread: Thread, val stack: List<StackTraceElement>)

    /**
     * A connection whose connect blocks until [releaseConnect] opens. It records whether the request was sent,
     * which `getInputStream()` does, and counts disconnects.
     */
    private class BlockingConnectConnection : HttpURLConnection(URI("http://localhost/").toURL()) {
        val connectStarted = CountDownLatch(1)
        val releaseConnect = CountDownLatch(1)
        val disconnects = CountDownLatch(2)

        @Volatile
        var requestSent = false

        override fun connect() {
            if (connected) return
            connectStarted.countDown()
            releaseConnect.await(5, TimeUnit.SECONDS)
            connected = true
        }

        override fun getInputStream(): InputStream {
            connect()
            requestSent = true
            return ByteArrayInputStream("ok".encodeToByteArray())
        }

        override fun disconnect() = disconnects.countDown()

        override fun usingProxy(): Boolean = false
    }

    private companion object {
        const val TRICKLE_INTERVAL_MILLIS = 50
        const val TRICKLE_STEPS_BEFORE_CANCEL = 6
        const val TRICKLE_MAX_STEPS = 100
        const val STALL_READ_TIMEOUT_MILLIS = 2_000
        const val STALL_BEFORE_CANCEL_MILLIS = 300L
    }
}
