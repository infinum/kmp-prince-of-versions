package com.infinum.princeofversions

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Scope for blocking response reads that may outlive the coroutine that started them.
 */
private val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Reads the response body and disconnects, returning to the caller as soon as it is cancelled.
 *
 * Blocking `java.net` reads ignore `Thread.interrupt()`, so the only way to abort them is to
 * `disconnect()` the connection. The read runs in [readerScope], not in the caller's coroutine, so the
 * caller is released the moment it is cancelled instead of waiting for the read to return. The
 * cancellation handler fires while the caller is still cancelling and disconnects off its own thread,
 * because `disconnect()` can block. Some JDK `HttpURLConnection` implementations block it until a
 * read in progress returns, in which case the read ends at the latest with the network timeout.
 *
 * The caller is always released immediately, but the background read is not always aborted immediately.
 * `disconnect()` does nothing while the connection is still being established (DNS lookup, TCP connect),
 * so a cancellation in that phase leaves the read holding a [Dispatchers.IO] thread until the connection
 * is established or the connect timeout expires.
 */
internal suspend fun HttpURLConnection.readTextAndDisconnect(): String = suspendCancellableCoroutine { continuation ->
    readerScope.launch {
        val result = runCatching {
            // `disconnect()` does nothing until the connection is established, so a cancellation that arrived
            // while connecting is only noticed by checking again after `inputStream` returns, then per chunk.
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
