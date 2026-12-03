package app.lumen.core.tplink

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** What a TP-Link device says about itself when it answers a broadcast. */
data class TpLinkAnnounce(
    val host: String,
    val mac: String?,
    val model: String?,
    val deviceType: String?,
    /** "xor", "klap" or "aes". */
    val transport: String,
    val smart: Boolean,
    val port: Int?,
    /** Present for old Kasa devices, which send their full sysinfo. */
    val sysinfo: JsonObject? = null,
)

/**
 * Broadcast discovery on both TP-Link ports: 9999 (old Kasa, XOR) and 20002 (Tapo and newer Kasa,
 * which answer with how they want to be spoken to).
 */
object TpLinkDiscovery {
    private val LEGACY_QUERY = """{"system":{"get_sysinfo":{}}}"""

    // python-kasa's fixed discovery probe for port 20002 (16-byte header, no body).
    private val NEW_QUERY = byteArrayOf(
        0x02, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x46, 0x3c, 0xb5.toByte(), 0xd3.toByte(),
    )

    /** Asks one known address how it wants to be spoken to. */
    suspend fun probe(host: String): TpLinkAnnounce? =
        discover(listOf(host), windowMs = 1_500).firstOrNull()

    suspend fun discover(broadcast: String, windowMs: Int = 3_000): List<TpLinkAnnounce> =
        discover(listOf(broadcast, "255.255.255.255").distinct(), windowMs)

    suspend fun discover(targets: List<String>, windowMs: Int): List<TpLinkAnnounce> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, TpLinkAnnounce>()
        DatagramSocket().use { s ->
            s.broadcast = true
            s.soTimeout = 250
            val addrs = targets.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
            val legacy = XorCipher.encrypt(LEGACY_QUERY.encodeToByteArray())
            val deadline = System.currentTimeMillis() + windowMs
            var nextProbe = 0L
            var probes = 0
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                if (probes < 3 && System.currentTimeMillis() >= nextProbe) {
                    for (a in addrs) {
                        runCatching { s.send(DatagramPacket(legacy, legacy.size, a, 9999)) }
                        runCatching { s.send(DatagramPacket(NEW_QUERY, NEW_QUERY.size, a, 20002)) }
                    }
                    probes++
                    nextProbe = System.currentTimeMillis() + 700
                }
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val host = p.address.hostAddress ?: continue
                val bytes = p.data.copyOf(p.length)
                val parsed = if (p.port == 9999) parseLegacy(host, bytes) else parseNew(host, bytes)
                if (parsed != null) {
                    // Prefer the 20002 answer: it says whether the device needs KLAP.
                    val prev = found[host]
                    if (prev == null || prev.transport == "xor") found[host] = parsed.copy(sysinfo = parsed.sysinfo ?: prev?.sysinfo)
                }
            }
        }
        found.values.toList()
    }

    internal fun parseLegacy(host: String, bytes: ByteArray): TpLinkAnnounce? {
        val json = runCatching { Json.parseToJsonElement(XorCipher.decrypt(bytes).decodeToString()).jsonObject }.getOrNull() ?: return null
        val info = json["system"]?.jsonObject?.get("get_sysinfo")?.jsonObject ?: return null
        val type = (info["mic_type"] ?: info["type"])?.jsonPrimitive?.content
        return TpLinkAnnounce(
            host = host,
            mac = (info["mac"] ?: info["mic_mac"])?.jsonPrimitive?.content?.let(::normalizeMac),
            model = info["model"]?.jsonPrimitive?.content,
            deviceType = type,
            transport = "xor",
            smart = false,
            port = null,
            sysinfo = info,
        )
    }

    internal fun parseNew(host: String, bytes: ByteArray): TpLinkAnnounce? {
        if (bytes.size <= 16) return null
        val json = runCatching { Json.parseToJsonElement(bytes.copyOfRange(16, bytes.size).decodeToString()).jsonObject }.getOrNull() ?: return null
        val r = json["result"]?.jsonObject ?: return null
        val type = r["device_type"]?.jsonPrimitive?.content
        val schm = r["mgt_encrypt_schm"]?.jsonObject
        val enc = schm?.get("encrypt_type")?.jsonPrimitive?.content?.lowercase()
        return TpLinkAnnounce(
            host = r["ip"]?.jsonPrimitive?.content ?: host,
            mac = r["mac"]?.jsonPrimitive?.content?.let(::normalizeMac),
            model = r["device_model"]?.jsonPrimitive?.content,
            deviceType = type,
            transport = if (enc == "aes") "aes" else "klap",
            smart = type?.startsWith("SMART.") == true,
            port = schm?.get("http_port")?.jsonPrimitive?.intOrNull,
        )
    }

    fun normalizeMac(mac: String): String = mac.replace('-', ':').lowercase()
}
