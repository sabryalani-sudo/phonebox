package app.lumen.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class HttpResponse(val code: Int, val headers: Map<String, List<String>>, val body: ByteArray) {
    fun header(name: String): List<String> =
        headers.entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }

    val text: String get() = body.decodeToString()
}

/** The small slice of HTTP the providers need, so tests can swap in a fake. */
fun interface HttpClient {
    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        timeoutMs: Int,
    ): HttpResponse
}

/** [HttpClient] on [HttpURLConnection], which exists on Android and the JVM alike. */
object UrlConnectionHttp : HttpClient {
    override suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        timeoutMs: Int,
    ): HttpResponse = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            HttpResponse(code, conn.headerFields.filterKeys { it != null }, bytes)
        } catch (e: IOException) {
            throw LightException("Could not reach ${URL(url).host}: ${e.message ?: e::class.simpleName}", e)
        } finally {
            conn.disconnect()
        }
    }
}

/** A failure worth showing to the user as is. */
open class LightException(message: String, cause: Throwable? = null) : Exception(message, cause)

class AuthException(message: String) : LightException(message)

class RateLimitException(message: String) : LightException(message)

/**
 * What the platform knows about the local network. On Android this holds the Wi-Fi multicast lock
 * while discovery runs and reports the Wi-Fi broadcast address.
 */
interface LocalNetwork {
    /** Broadcast address of the network the phone is on, e.g. 192.168.1.255. */
    fun broadcastAddress(): String = "255.255.255.255"

    /** Runs [block] with multicast reception allowed. */
    suspend fun <T> withMulticast(block: suspend () -> T): T = block()

    object Default : LocalNetwork
}
