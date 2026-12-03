package com.infinum.princeofversions

import java.io.IOException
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
            if (continuation.isActive) inputStream.bufferedReader().use { it.readText() } else ""
        }
        // Resume even if disconnecting fails, so the caller is never left suspended.
        runCatching { disconnect() }
        continuation.resumeWith(result)
    }
    continuation.invokeOnCancellation { readerScope.launch { disconnect() } }
}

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
