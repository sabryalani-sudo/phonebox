package app.lumen.core.tplink

import app.lumen.core.net.AuthException
import app.lumen.core.net.HttpClient
import app.lumen.core.net.LightException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher

/** Sends one JSON request to a TP-Link device and returns its JSON answer. */
interface TpLinkTransport {
    suspend fun send(request: String): String

    /** Forget any session, so the next request signs in again. */
    fun reset() {}
}

/** User credentials plus TP-Link's well-known defaults that some devices still accept. */
internal fun credentialCandidates(username: String?, password: String?): List<Pair<String, String>> = buildList {
    if (!username.isNullOrEmpty() && password != null) add(username to password)
    add("kasa@tp-link.net" to "kasaSetup")
    add("test@tp-link.net" to "test")
    add("" to "")
}

/** Old Kasa firmware: XOR-scrambled JSON over TCP 9999 with a 4-byte length prefix. */
class XorTransport(private val host: String, private val port: Int = 9999, private val timeoutMs: Int = 5_000) : TpLinkTransport {
    override suspend fun send(request: String): String = withContext(Dispatchers.IO) {
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), timeoutMs)
                s.soTimeout = timeoutMs
                val payload = XorCipher.encrypt(request.encodeToByteArray())
                s.getOutputStream().apply {
                    write(payload.size.bytesBE())
                    write(payload)
                    flush()
                }
                val input = DataInputStream(s.getInputStream())
                val len = input.readInt()
                if (len < 0 || len > 1_000_000) throw LightException("Odd reply from $host")
                val buf = ByteArray(len)
                input.readFully(buf)
                XorCipher.decrypt(buf).decodeToString()
            }
        } catch (e: IOException) {
            throw LightException("No answer from the TP-Link light at $host (${e.message})", e)
        }
    }
}

/** KLAP: AES over HTTP after a two-step seed handshake. Used by Tapo and current Kasa firmware. */
class KlapTransport(
    private val host: String,
    private val http: HttpClient,
    private val credentials: () -> Pair<String?, String?>,
    private val port: Int = 80,
) : TpLinkTransport {
    private class State(val session: KlapSession, val cookie: String?)

    private val mutex = Mutex()
    private var state: State? = null
    private val random = SecureRandom()
    private val base get() = "http://$host:$port/app"

    override fun reset() {
        state = null
    }

    override suspend fun send(request: String): String = mutex.withLock {
        try {
            exchange(request)
        } catch (e: SessionExpired) {
            state = null
            exchange(request)
        }
    }

    private class SessionExpired : Exception()

    private suspend fun exchange(request: String): String {
        val st = state ?: handshake().also { state = it }
        val (body, seq) = st.session.encrypt(request.encodeToByteArray())
        val resp = http.request("POST", "$base/request?seq=$seq", headers(st.cookie), body, 8_000)
        if (resp.code == 403 || resp.code == 401) throw SessionExpired()
        if (resp.code != 200) throw LightException("TP-Link light at $host answered ${resp.code}")
        return st.session.decrypt(resp.body, seq).decodeToString()
    }

    private fun headers(cookie: String?) = buildMap {
        put("Content-Type", "application/octet-stream")
        if (cookie != null) put("Cookie", cookie)
    }

    private suspend fun handshake(): State {
        val local = ByteArray(16).also(random::nextBytes)
        val r1 = http.request("POST", "$base/handshake1", headers(null), local, 8_000)
        if (r1.code != 200 || r1.body.size < 48) throw LightException("TP-Link light at $host refused the handshake (${r1.code})")
        val remote = r1.body.copyOfRange(0, 16)
        val serverHash = r1.body.copyOfRange(16, 48)
        val cookie = r1.header("Set-Cookie").mapNotNull { c ->
            c.split(';').firstOrNull()?.trim()?.takeIf { it.startsWith("TP_SESSIONID=") }
        }.firstOrNull()

        val (user, pass) = credentials()
        val match = credentialCandidates(user, pass).firstNotNullOfOrNull { (u, p) ->
            KlapVersion.entries.firstNotNullOfOrNull { v ->
                val auth = v.authHash(u, p)
                if (v.serverHash(local, remote, auth).contentEquals(serverHash)) v to auth else null
            }
        } ?: throw AuthException(
            "The TP-Link light at $host didn't accept your TP-Link email and password. " +
                "Check the spelling (the email is case-sensitive) and turn on Third-Party Compatibility in the Tapo or Kasa app.",
        )
        val (version, auth) = match
        val r2 = http.request("POST", "$base/handshake2", headers(cookie), version.clientHash(local, remote, auth), 8_000)
        if (r2.code != 200) throw LightException("TP-Link light at $host refused the second handshake (${r2.code})")
        return State(KlapSession(local, remote, auth), cookie)
    }
}

/** Older Tapo firmware: RSA key exchange, then AES-wrapped JSON ("securePassthrough") with a login token. */
class AesTransport(
    private val host: String,
    private val http: HttpClient,
    private val credentials: () -> Pair<String?, String?>,
    private val port: Int = 80,
) : TpLinkTransport {
    private class State(val key: ByteArray, val iv: ByteArray, val cookie: String?, var token: String? = null)

    private val mutex = Mutex()
    private var state: State? = null

    override fun reset() {
        state = null
    }

    override suspend fun send(request: String): String = mutex.withLock {
        val st = state ?: handshakeAndLogin().also { state = it }
        try {
            passthrough(st, request)
        } catch (e: AuthException) {
            state = null
            passthrough(handshakeAndLogin().also { state = it }, request)
        }
    }

    private suspend fun handshakeAndLogin(): State {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val pem = "-----BEGIN PUBLIC KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.public.encoded) +
            "\n-----END PUBLIC KEY-----\n"
        val body = buildJsonObject {
            put("method", "handshake")
            putJsonObject("params") {
                put("key", pem)
            }
            put("request_time_milis", System.currentTimeMillis())
        }.toString()
        val resp = http.request("POST", "http://$host:$port/app", jsonHeaders(null), body.encodeToByteArray(), 8_000)
        if (resp.code != 200) throw LightException("Tapo light at $host refused the handshake (${resp.code})")
        val json = Json.parseToJsonElement(resp.text).jsonObject
        val keyB64 = json["result"]?.jsonObject?.get("key")?.jsonPrimitive?.content
            ?: throw LightException("Tapo light at $host sent no session key")
        val cookie = resp.header("Set-Cookie").mapNotNull { c ->
            c.split(';').firstOrNull()?.trim()?.takeIf { it.startsWith("TP_SESSIONID=") }
        }.firstOrNull()
        val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.DECRYPT_MODE, KeyFactory.getInstance("RSA").generatePrivate(java.security.spec.PKCS8EncodedKeySpec(kp.private.encoded)))
        }
        val keyIv = rsa.doFinal(Base64.getDecoder().decode(keyB64))
        val st = State(keyIv.copyOf(16), keyIv.copyOfRange(16, 32), cookie)

        val (user, pass) = credentials()
        val candidates = credentialCandidates(user, pass)
        for ((u, p) in candidates) {
            for (v2 in listOf(false, true)) {
                val params = buildJsonObject {
                    put("username", b64(sha1(u.encodeToByteArray()).hex()))
                    if (v2) put("password2", b64(sha1(p.encodeToByteArray()).hex())) else put("password", b64(p))
                }
                val login = buildJsonObject {
                    put("method", "login_device")
                    put("params", params)
                    put("request_time_milis", System.currentTimeMillis())
                }.toString()
                val answer = runCatching { passthrough(st, login) }.getOrNull() ?: continue
                val token = Json.parseToJsonElement(answer).jsonObject["result"]?.jsonObject?.get("token")?.jsonPrimitive?.content
                if (token != null) {
                    st.token = token
                    return st
                }
            }
        }
        throw AuthException("The Tapo light at $host didn't accept your TP-Link email and password.")
    }

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.encodeToByteArray())

    private fun jsonHeaders(cookie: String?) = buildMap {
        put("Content-Type", "application/json")
        put("Accept", "application/json")
        put("requestByApp", "true")
        if (cookie != null) put("Cookie", cookie)
    }

    private suspend fun passthrough(st: State, request: String): String {
        val enc = Base64.getEncoder().encodeToString(aesCbc(Cipher.ENCRYPT_MODE, st.key, st.iv, request.encodeToByteArray()))
        val body = buildJsonObject {
            put("method", "securePassthrough")
            putJsonObject("params") { put("request", enc) }
        }.toString()
        val url = "http://$host:$port/app" + (st.token?.let { "?token=$it" } ?: "")
        val resp = http.request("POST", url, jsonHeaders(st.cookie), body.encodeToByteArray(), 8_000)
        if (resp.code != 200) throw LightException("Tapo light at $host answered ${resp.code}")
        val outer = Json.parseToJsonElement(resp.text).jsonObject
        val code = outer["error_code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code == 9999 || code == -1501 || code == 1002) throw AuthException("Tapo session expired")
        if (code != 0) throw LightException("Tapo light at $host: error $code")
        val inner = outer["result"]?.jsonObject?.get("response")?.jsonPrimitive?.content
            ?: throw LightException("Tapo light at $host sent an empty answer")
        return aesCbc(Cipher.DECRYPT_MODE, st.key, st.iv, Base64.getDecoder().decode(inner)).decodeToString()
    }
}
