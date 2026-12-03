package app.lumen.core.govee

import app.lumen.core.model.ColorMode
import app.lumen.core.model.LightCommand
import app.lumen.core.model.LightState
import app.lumen.core.model.Rgb
import app.lumen.core.net.LightException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * Govee's LAN API: JSON over UDP. Lights listen on 4003 and answer on 4002; discovery is a multicast
 * to 239.255.255.250:4001. Only one socket can own port 4002, so this class keeps a single one and
 * hands each reply to whoever is waiting for it.
 */
class GoveeLan(
    private val replyPort: Int = 4002,
    private val commandPort: Int = 4003,
    private val scanAddress: String = "239.255.255.250",
    private val scanPort: Int = 4001,
) {
    data class Packet(val from: String, val cmd: String, val data: JsonObject)

    data class Found(val ip: String, val device: String, val sku: String)

    private val packets = MutableSharedFlow<Packet>(extraBufferCapacity = 64)
    private var socket: DatagramSocket? = null
    private var reader: Thread? = null

    @Synchronized
    private fun socket(): DatagramSocket {
        socket?.takeIf { !it.isClosed }?.let { return it }
        val s = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(replyPort))
            }
        } catch (e: SocketException) {
            throw LightException("Can't listen for Govee lights on UDP port $replyPort: ${e.message}")
        }
        socket = s
        reader = Thread({ readLoop(s) }, "govee-lan").apply { isDaemon = true; start() }
        return s
    }

    private fun readLoop(s: DatagramSocket) {
        val buf = ByteArray(8192)
        while (!s.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
            } catch (_: Exception) {
                break
            }
            val msg = runCatching {
                Json.parseToJsonElement(String(p.data, 0, p.length)).jsonObject["msg"]?.jsonObject
            }.getOrNull() ?: continue
            val cmd = msg["cmd"]?.jsonPrimitive?.content ?: continue
            val data = msg["data"] as? JsonObject ?: JsonObject(emptyMap())
            packets.tryEmit(Packet(p.address.hostAddress ?: continue, cmd, data))
        }
    }

    @Synchronized
    fun close() {
        socket?.close()
        socket = null
    }

    private suspend fun sendRaw(ip: String, port: Int, cmd: String, data: JsonObject) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("msg") {
                put("cmd", cmd)
                put("data", data)
            }
        }.toString().encodeToByteArray()
        socket().send(DatagramPacket(body, body.size, InetAddress.getByName(ip), port))
    }

    suspend fun send(ip: String, command: LightCommand) {
        val (cmd, data) = encode(command)
        sendRaw(ip, commandPort, cmd, data)
    }

    /** Asks a light for its state; null if it doesn't answer (LAN Control off, or not on this network). */
    suspend fun status(ip: String, timeoutMs: Long = 1_500): LightState? = coroutineScope {
        socket()
        val reply = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(timeoutMs) { packets.first { it.from == ip && it.cmd == "devStatus" } }
        }
        sendRaw(ip, commandPort, "devStatus", JsonObject(emptyMap()))
        reply.await()?.let { decodeStatus(it.data) }
    }

    /** Multicasts a scan and collects every light that answers within [windowMs]. */
    suspend fun scan(windowMs: Long = 2_500): List<Found> = coroutineScope {
        socket()
        val collected = async(start = CoroutineStart.UNDISPATCHED) {
            val out = LinkedHashMap<String, Found>()
            withTimeoutOrNull(windowMs) {
                packets.collect { p ->
                    if (p.cmd != "scan") return@collect
                    val ip = p.data["ip"]?.jsonPrimitive?.content ?: p.from
                    val device = p.data["device"]?.jsonPrimitive?.content ?: return@collect
                    val sku = p.data["sku"]?.jsonPrimitive?.content ?: "Govee"
                    out[device] = Found(ip, device, sku)
                }
            }
            out.values.toList()
        }
        val probe = buildJsonObject { put("account_topic", "reserve") }
        repeat(2) {
            sendRaw(scanAddress, scanPort, "scan", probe)
            delay(400)
        }
        collected.await()
    }

    companion object {
        internal fun encode(command: LightCommand): Pair<String, JsonObject> = when (command) {
            is LightCommand.Power -> "turn" to buildJsonObject { put("value", if (command.on) 1 else 0) }
            is LightCommand.Brightness -> "brightness" to buildJsonObject { put("value", command.percent.coerceIn(1, 100)) }
            is LightCommand.Color -> "colorwc" to buildJsonObject {
                putJsonObject("color") {
                    put("r", command.rgb.r)
                    put("g", command.rgb.g)
                    put("b", command.rgb.b)
                }
                put("colorTemInKelvin", 0)
            }
            is LightCommand.Temperature -> "colorwc" to buildJsonObject {
                putJsonObject("color") {
                    put("r", 0)
                    put("g", 0)
                    put("b", 0)
                }
                put("colorTemInKelvin", command.kelvin.coerceIn(2000, 9000))
            }
        }

        internal fun decodeStatus(d: JsonObject): LightState {
            val kelvin = d["colorTemInKelvin"]?.jsonPrimitive?.intOrNull ?: 0
            val c = d["color"] as? JsonObject
            fun ch(k: String) = c?.get(k)?.jsonPrimitive?.intOrNull?.coerceIn(0, 255) ?: 255
            return LightState(
                on = d["onOff"]?.jsonPrimitive?.intOrNull == 1,
                brightness = (d["brightness"]?.jsonPrimitive?.intOrNull ?: 100).coerceIn(1, 100),
                mode = if (kelvin > 0) ColorMode.WHITE else ColorMode.COLOR,
                color = Rgb(ch("r"), ch("g"), ch("b")),
                kelvin = if (kelvin > 0) kelvin else 4000,
            )
        }
    }
}
