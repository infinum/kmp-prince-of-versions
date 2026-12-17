package com.infinum.princeofversions

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * How many default-loader requests can be in flight at once. Further loads wait in line.
 *
 * Both [httpDispatcher] and [disconnectDispatcher] must use this value: the reasoning on [disconnectDispatcher]
 * (a slot for every disconnect that can block) depends on it.
 */
internal const val HTTP_PARALLELISM = 8

/**
 * Runs the default loaders' blocking `java.net` work: building the connection, connecting, and reading.
 *
 * It is a view of `Dispatchers.IO` that runs at most [HTTP_PARALLELISM] of these tasks at a time. A view of
 * `Dispatchers.IO` is elastic: it is not counted against the 64 threads of `Dispatchers.IO` itself (see the
 * documentation of `Dispatchers.IO` and `limitedParallelism` in kotlinx.coroutines 1.11), so the app's own use of
 * `Dispatchers.IO` can't starve the loader, and the loader can't take the app's threads. It reuses the threads of
 * `Dispatchers.IO` instead of creating a pool of its own.
 *
 * A read that the caller has given up on can stay blocked until the network timeout (see [readTextAndDisconnect]).
 * The limit bounds how many threads such reads can hold. When [HTTP_PARALLELISM] reads are blocked, a new load
 * waits until one of them ends. The network timeout does not bound that wait, as it only starts once the connection
 * is made, so the wait can last as long as the blocked reads do. The caller of a waiting load is still released as
 * soon as it is cancelled, and such a load never starts.
 *
 * The `disconnect()` that aborts a cancelled read does not run here, but on [disconnectDispatcher]. It is what ends
 * a blocked read, so it must not queue behind the reads it is meant to end.
 */
internal val httpDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(HTTP_PARALLELISM, "PrinceOfVersions-http")

/**
 * Runs the `disconnect()` that a cancellation triggers. It is a view of its own, so it never waits for a free slot
 * of [httpDispatcher], whose slots may all be held by blocked reads.
 *
 * `disconnect()` can block too: the JDK's `HttpURLConnection` waits for a read that is blocked on a silent body.
 * Each of those belongs to a read that holds a slot of [httpDispatcher], and each read is disconnected at most
 * once by a cancellation, so a limit of [HTTP_PARALLELISM] leaves a slot for every disconnect that can block.
 */
internal val disconnectDispatcher: CoroutineDispatcher =
    Dispatchers.IO.limitedParallelism(HTTP_PARALLELISM, "PrinceOfVersions-disconnect")

/**
 * Scope for blocking response reads that may outlive the coroutine that started them.
 */
private val readerScope = CoroutineScope(SupervisorJob() + httpDispatcher)

/**
 * Scope for the `disconnect()` calls that cancellations trigger.
 */
private val disconnectScope = CoroutineScope(SupervisorJob() + disconnectDispatcher)

/**
 * Opens a connection with [openConnection], reads the response body from it and disconnects, returning to the
 * caller as soon as it is cancelled.
 *
 * Blocking `java.net` reads ignore `Thread.interrupt()`, so the only way to abort them is to
 * `disconnect()` the connection. All the work, including [openConnection], runs in [readerScope], not in the
 * caller's coroutine. The caller only suspends, so it is released the moment it is cancelled instead of waiting
 * for a free slot of [httpDispatcher] or for the read to return. The cancellation handler disconnects on
 * [disconnectDispatcher], because `disconnect()` can block.
 *
 * A load that is cancelled before its turn in [readerScope] comes never calls [openConnection].
 *
 * The caller is always released immediately, but the background read is not always aborted immediately.
 * Until it ends, it holds a slot of [httpDispatcher] and the socket:
 * - **Waiting for the response headers:** `disconnect()` closes the socket, and the read fails at once.
 * - **Receiving the body, while bytes keep arriving:** the read stops at the next chunk.
 * - **Receiving the body, while the server sends nothing:** the JDK's `HttpURLConnection` (JVM, and the
 *   Android host tests) can't close the stream while a read is blocked on it, so `disconnect()` waits for that
 *   read. The read ends when more bytes arrive or the read timeout expires.
 * - **Small bodies on the JDK:** once the read stops early, the JDK's `HttpURLConnection` may keep the connection
 *   for reuse instead of closing it. This applies to a response whose `Content-Length` is at most 512 KB (its
 *   `http.KeepAlive.remainingData` default). If the rest of the body has already arrived, the JDK reads it on the
 *   spot and the socket is free at once. Otherwise it normally hands the socket to its keep-alive cleaner thread,
 *   which reads the rest of the body, so the socket stays open until the body ends or a read times out, and no
 *   [httpDispatcher] slot is held. If the cleaner's queue is full, the JDK closes the socket instead. There is no
 *   public API to choose between these, and larger bodies close the socket at once.
 * - **On Android devices,** `HttpURLConnection` is backed by OkHttp, whose `disconnect()` is expected to close the
 *   socket at once in the body cases above. That has not been verified on a device.
 * - **DNS lookup:** `disconnect()` does nothing until the connection is established. On the JDK the host name is
 *   resolved before the timed socket connect starts, so the connect timeout does not limit the lookup. A slow
 *   resolver can keep the read blocked for longer than the connect timeout, until the lookup returns.
 * - **TCP connect:** the connect goes on until it succeeds or the connect timeout expires. The read then checks for
 *   cancellation and doesn't send the request. A cancellation in the short gap between that check and `inputStream`
 *   sending the request can still let the request go out.
 * - **A JVM-wide `java.net.ResponseCache`:** none is installed by default on the JVM or on Android, so this applies
 *   only to an app that installs one. If the cache has the response, the connection opens the cached body while
 *   connecting. A cancellation that arrives just then makes the read skip `inputStream.use`, so nothing closes
 *   that cached body, and its file descriptor stays open until the garbage collector reclaims it. This is a known
 *   edge case that is not handled; a fix has to take ownership of the cached stream, which is left for a follow-up.
 *
 * While [HTTP_PARALLELISM] reads hold their slots, new loads wait for one to end (see [httpDispatcher]). Their
 * callers can still be cancelled meanwhile.
 */
internal suspend fun readTextAndDisconnect(openConnection: () -> HttpURLConnection): String =
    suspendCancellableCoroutine { continuation ->
        // The connection, once the reader has made it. The cancellation handler aborts it if it exists by then.
        // If it doesn't, the reader sees that the caller is gone before it connects, and disconnects at the end.
        val opened = AtomicReference<HttpURLConnection?>()
        readerScope.launch {
            val result = runCatching { readResponse(openConnection, opened) { continuation.isActive } }
            // Resume even if disconnecting fails, so the caller is never left suspended.
            opened.get()?.disconnectQuietly()
            continuation.resumeWith(result)
        }
        continuation.invokeOnCancellation {
            opened.get()?.let { connection -> disconnectScope.launch { connection.disconnectQuietly() } }
        }
    }

/**
 * Opens the connection, connects and reads the body as text while [keepReading]. Returns an empty string if the
 * caller went away first.
 *
 * [keepReading] is checked before [openConnection] is called, so a caller that is already gone opens no connection.
 * That first check must stay. The connection is stored in [opened] as soon as it exists, before the next check of
 * [keepReading], so a cancellation that arrives from then on disconnects it. That disconnect only takes effect once
 * the connection is established, so a cancellation during `connect()` is caught by the check after it instead.
 */
private fun readResponse(
    openConnection: () -> HttpURLConnection,
    opened: AtomicReference<HttpURLConnection?>,
    keepReading: () -> Boolean,
): String {
    if (!keepReading()) return ""
    val connection = openConnection().also { opened.set(it) }
    // `disconnect()` does nothing until the connection is established, so a cancellation that arrives while
    // connecting is missed. Connecting first and checking again skips sending a request nobody waits for.
    if (keepReading()) connection.connect()
    return if (keepReading()) connection.inputStream.use { it.readTextWhile(keepReading) } else ""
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
