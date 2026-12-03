package com.infinum.princeofversions

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlin.io.encoding.Base64
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Represents a concrete loader that loads a resource from the network using a provided URL.
 *
 * @param url The URL representing the resource locator.
 * @param username Optional username for Basic authentication.
 * @param password Optional password for Basic authentication.
 * @param networkTimeout The network timeout duration.
 * @param headers Additional HTTP headers sent with the request.
 */

internal class JvmDefaultLoader(
    private val url: String,
    private val username: String?,
    private val password: String?,
    networkTimeout: Duration,
    private val headers: Map<String, String> = emptyMap(),
) : Loader {

    /**
     * Custom network timeout in milliseconds.
     */
    private val networkTimeoutMilliseconds = networkTimeout.inWholeMilliseconds.toInt()

    @Throws(IOException::class)
    override suspend fun load(): String = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        // The connection is only opened by the read, which also disconnects it.
        try {
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }

            // Apply Basic Authentication if credentials are provided. Applied after custom headers,
            // so credentials take precedence over an `Authorization` entry.
            if (username != null && password != null) {
                val credentials = "$username:$password"
                val basicAuth = "Basic ${
                    Base64.encode(credentials.encodeToByteArray())
                }"
                connection.setRequestProperty("Authorization", basicAuth)
            }

            connection.connectTimeout = networkTimeoutMilliseconds
            connection.readTimeout = networkTimeoutMilliseconds

            connection.readTextAndDisconnect()
        } catch (e: IOException) {
            // If the connection was closed because of a cancellation, report that, not a network failure.
            ensureActive()
            throw e
        }
    }
}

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
 */
private suspend fun HttpURLConnection.readTextAndDisconnect(): String = suspendCancellableCoroutine { continuation ->
    readerScope.launch {
        val result = runCatching {
            // `disconnect()` does nothing until the connection is established, so a cancellation that arrived
            // while connecting is only noticed by checking again after `inputStream` returns, then per chunk.
            if (continuation.isActive) inputStream.use { it.readTextWhile { continuation.isActive } } else ""
        }
        // Resume even if disconnecting fails, so the caller is never left suspended.
        runCatching { disconnect() }
        continuation.resumeWith(result)
    }
    continuation.invokeOnCancellation { readerScope.launch { disconnect() } }
}

/**
 * Reads the stream in chunks as UTF-8 text, checking [keepReading] between chunks. Returns an empty string
 * if it stopped early, as the caller has gone away and the partial text is of no use.
 */
private inline fun InputStream.readTextWhile(keepReading: () -> Boolean): String {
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

internal actual fun provideDefaultLoader(
    url: String,
    username: String?,
    password: String?,
    networkTimeout: Duration,
    headers: Map<String, String>,
): Loader = JvmDefaultLoader(
    url = url,
    username = username,
    password = password,
    networkTimeout = networkTimeout,
    headers = headers,
)
