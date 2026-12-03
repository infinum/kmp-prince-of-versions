package com.infinum.princeofversions

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

private val httpThreadCount = AtomicInteger()

/**
 * Runs the default loaders' blocking `java.net` work: building the connection, reading, and disconnecting.
 *
 * It is a pool of its own rather than `Dispatchers.IO`. A read that the caller has given up on can stay blocked
 * until the network timeout (see [readTextAndDisconnect]), and so can the `disconnect()` that tries to abort it.
 * On `Dispatchers.IO` those would hold threads that the app shares, and when the app has used them up, loads and
 * cancellations would wait for one to free up. The pool starts threads as needed, and they end after a minute idle.
 * They are daemon threads, so they don't keep the JVM running.
 */
internal val httpDispatcher: CoroutineDispatcher = Executors.newCachedThreadPool { runnable ->
    Thread(runnable, "PrinceOfVersions-http-${httpThreadCount.incrementAndGet()}").apply { isDaemon = true }
}.asCoroutineDispatcher()

/**
 * Scope for blocking response reads that may outlive the coroutine that started them.
 */
private val readerScope = CoroutineScope(SupervisorJob() + httpDispatcher)

/**
 * Reads the response body and disconnects, returning to the caller as soon as it is cancelled.
 *
 * Blocking `java.net` reads ignore `Thread.interrupt()`, so the only way to abort them is to
 * `disconnect()` the connection. The read runs in [readerScope], not in the caller's coroutine, so the
 * caller is released the moment it is cancelled instead of waiting for the read to return. The
 * cancellation handler disconnects on [httpDispatcher], because `disconnect()` can block.
 *
 * The caller is always released immediately, but the background read is not always aborted immediately.
 * Until it ends, it holds a thread of [httpDispatcher] and the socket:
 * - **Waiting for the response headers:** `disconnect()` closes the socket, and the read fails at once.
 * - **Receiving the body, while bytes keep arriving:** the read stops at the next chunk.
 * - **Receiving the body, while the server sends nothing:** the JDK's `HttpURLConnection` (JVM, and the
 *   Android host tests) can't close the stream while a read is blocked on it, so `disconnect()` waits for that
 *   read. The read ends when more bytes arrive or the read timeout expires.
 * - **Small bodies on the JDK:** once the read stops early, the JDK's `HttpURLConnection` doesn't close the socket
 *   if the response's `Content-Length` is at most 512 KB (its `http.KeepAlive.remainingData` default). It hands
 *   the socket to its own keep-alive cleaner thread, which reads the rest of the body so the connection can be
 *   reused, and the socket stays open until the body ends or a read times out. No [httpDispatcher] thread is
 *   held. There is no public API to skip this, and larger bodies close the socket at once.
 * - **On Android devices,** `HttpURLConnection` is backed by OkHttp, whose `disconnect()` is expected to close the
 *   socket at once in the body cases above. That has not been verified on a device.
 * - **DNS lookup and TCP connect:** `disconnect()` does nothing until the connection is established, so the
 *   connect goes on until it is, or until the connect timeout expires. The read then checks for cancellation
 *   and doesn't send the request. A cancellation in the short gap between that check and `inputStream` sending
 *   the request can still let the request go out.
 */
internal suspend fun HttpURLConnection.readTextAndDisconnect(): String = suspendCancellableCoroutine { continuation ->
    readerScope.launch {
        val result = runCatching {
            // `disconnect()` does nothing until the connection is established, so a cancellation that arrives while
            // connecting is missed. Connecting first and checking again skips sending a request nobody waits for.
            if (continuation.isActive) connect()
            if (continuation.isActive) inputStream.use { it.readTextWhile { continuation.isActive } } else ""
        }
        // Resume even if disconnecting fails, so the caller is never left suspended.
        disconnectQuietly()
        continuation.resumeWith(result)
    }
    continuation.invokeOnCancellation { readerScope.launch { disconnectQuietly() } }
}

/**
 * Disconnects, ignoring failures. Nothing could handle them: the result is already decided, and an
 * exception escaping a [readerScope] coroutine would reach the thread's uncaught exception handler.
 */
private fun HttpURLConnection.disconnectQuietly() {
    runCatching { disconnect() }
}

/**
 * Reads the stream in chunks as UTF-8 text, checking [keepReading] between chunks. Returns an empty string
 * if it stopped early, as the caller has gone away and the partial text is of no use.
 */
private fun InputStream.readTextWhile(keepReading: () -> Boolean): String {
    val buffer = ByteArray(READ_BUFFER_SIZE)
    val output = ByteArrayOutputStream()
    while (keepReading()) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray().decodeToString()
        output.write(buffer, 0, count)
    }
    return ""
}

private const val READ_BUFFER_SIZE = 8 * 1024
