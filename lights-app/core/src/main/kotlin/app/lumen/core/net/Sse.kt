package app.lumen.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/** Server-sent events: calls [onEvent] for each event until the stream ends or the coroutine is cancelled. */
fun interface SseClient {
    suspend fun stream(url: String, headers: Map<String, String>, onEvent: (event: String, id: String?, data: String) -> Unit)
}

object UrlConnectionSse : SseClient {
    override suspend fun stream(url: String, headers: Map<String, String>, onEvent: (event: String, id: String?, data: String) -> Unit) =
        withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 0 // Home Connect sends keep-alives every 55 s; the caller decides when to give up.
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.setRequestProperty("Accept", "text/event-stream")
            // Closing the connection is the only way to unblock a read, so do it on cancellation.
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { runCatching { conn.disconnect() } }
                try {
                    val code = conn.responseCode
                    if (code == 401) throw AuthException("Home Connect sign-in expired")
                    if (code == 429) throw RateLimitException("Home Connect's daily limit was reached; live updates resume later.")
                    if (code != 200) throw LightException("Home Connect event stream answered $code")
                    var event = "message"
                    var id: String? = null
                    val data = StringBuilder()
                    conn.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            when {
                                line.isEmpty() -> {
                                    if (data.isNotEmpty() || event != "message") onEvent(event, id, data.toString())
                                    event = "message"
                                    id = null
                                    data.setLength(0)
                                }
                                line.startsWith("event:") -> event = line.substringAfter(":").trim()
                                line.startsWith("id:") -> id = line.substringAfter(":").trim()
                                line.startsWith("data:") -> {
                                    if (data.isNotEmpty()) data.append('\n')
                                    data.append(line.substringAfter(":").trim())
                                }
                            }
                        }
                    }
                    if (cont.isActive) cont.resume(Unit)
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                } finally {
                    conn.disconnect()
                }
            }
        }
}
