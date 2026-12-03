package com.infinum.princeofversions

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.io.encoding.Base64
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Represents a concrete loader that loads a resource from the network using a provided URL.
 *
 * @param url The URL representing the resource locator.
 * @param username Optional username for Basic authentication.
 * @param password Optional password for Basic authentication.
 * @param networkTimeout Custom network timeout duration.
 * @param headers Additional HTTP headers sent with the request.
 */

internal class AndroidDefaultLoader(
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

    @Throws(IoException::class)
    override suspend fun load(): String = withContext(Dispatchers.IO) {
        // Connection setup below is cheap, but it runs on IO as well, so no part of the load runs on the
        // caller's thread, which may be the main thread. The blocking read itself runs in `readTextAndDisconnect`.
        try {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = networkTimeoutMilliseconds
                readTimeout = networkTimeoutMilliseconds

                headers.forEach { (name, value) -> setRequestProperty(name, value) }

                // Applied after custom headers, so credentials take precedence over an `Authorization` entry.
                if (username != null && password != null) {
                    val auth = Base64.encode("$username:$password".encodeToByteArray())
                    setRequestProperty("Authorization", "Basic $auth")
                }
            }

            connection.readTextAndDisconnect()
        } catch (e: IOException) {
            throw IoException(message = e.message, cause = e)
        }
    }
}

internal actual fun provideDefaultLoader(
    url: String,
    username: String?,
    password: String?,
    networkTimeout: Duration,
    headers: Map<String, String>,
): Loader = AndroidDefaultLoader(
    url = url,
    username = username,
    password = password,
    networkTimeout = networkTimeout,
    headers = headers,
)
