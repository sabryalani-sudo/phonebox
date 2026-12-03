package app.lumen.core.tplink

import app.lumen.core.DiscoveryResult
import app.lumen.core.LightProvider
import app.lumen.core.model.Brand
import app.lumen.core.model.Capabilities
import app.lumen.core.model.ColorMath
import app.lumen.core.model.ColorMode
import app.lumen.core.model.Credentials
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.Discovered
import app.lumen.core.model.LightCommand
import app.lumen.core.model.LightKind
import app.lumen.core.model.LightState
import app.lumen.core.model.Snapshot
import app.lumen.core.net.HttpClient
import app.lumen.core.net.LightException
import app.lumen.core.net.LocalNetwork
import app.lumen.core.net.UrlConnectionHttp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * TP-Link Kasa and Tapo lights, plugs and switches, all over the local network.
 *
 * Kasa devices speak "IOT" JSON ({"system":{"get_sysinfo":{}}}); Tapo devices speak "SMART" JSON
 * ({"method":"get_device_info"}). Either can travel over XOR (old Kasa), KLAP (current firmware) or
 * AES (older Tapo firmware). Discovery tells which; for a light added by IP only, the app asks it.
 */
class TpLinkProvider(
    private val http: HttpClient = UrlConnectionHttp,
    private val network: LocalNetwork = LocalNetwork.Default,
    private val transportFactory: ((DeviceRef.TpLink, () -> Pair<String?, String?>) -> TpLinkTransport)? = null,
) : LightProvider {
    override val brand = Brand.TPLINK

    override fun minCommandGapMs(ref: DeviceRef) = 40L

    override fun pollIntervalMs(ref: DeviceRef) = 8_000L

    private val transports = ConcurrentHashMap<String, TpLinkTransport>()

    /** Device type per host ("IOT.SMARTBULB", "IOT.SMARTPLUGSWITCH", ...) so commands use the right service. */
    private val kinds = ConcurrentHashMap<String, IotKind>()

    @Volatile private var creds: Credentials = Credentials()

    private fun transport(ref: DeviceRef.TpLink): TpLinkTransport {
        val key = "${ref.host}|${ref.transport}|${ref.port}"
        return transports.getOrPut(key) {
            val c = { creds.tplinkUsername to creds.tplinkPassword }
            transportFactory?.invoke(ref, c) ?: when (ref.transport) {
                "klap" -> KlapTransport(ref.host, http, c, ref.port ?: 80)
                "aes" -> AesTransport(ref.host, http, c, ref.port ?: 80)
                else -> XorTransport(ref.host)
            }
        }
    }

    /** Fills in transport and protocol for a light that was added by IP address only. */
    private suspend fun resolve(ref: DeviceRef.TpLink): DeviceRef.TpLink {
        if (ref.transport != null && ref.smart != null) return ref
        val a = network.withMulticast { TpLinkDiscovery.probe(ref.host) }
            ?: throw LightException("No TP-Link device answered at ${ref.host}. Is it on the same Wi-Fi?")
        return ref.copy(transport = a.transport, smart = a.smart, port = a.port, mac = ref.mac ?: a.mac)
    }

    override suspend fun discover(credentials: Credentials): DiscoveryResult = coroutineScope {
        creds = credentials
        val problems = mutableListOf<String>()
        val announced = try {
            network.withMulticast { TpLinkDiscovery.discover(network.broadcastAddress()) }
        } catch (e: Exception) {
            problems += "TP-Link search: ${e.message}"
            emptyList()
        }
        val found = announced.map { a ->
            async {
                val ref = DeviceRef.TpLink(a.host, a.mac, a.transport, a.smart, a.port)
                val snap = runCatching {
                    if (a.sysinfo != null) parseIot(a.sysinfo).also { kinds[a.host] = iotKind(a.sysinfo) } else read(ref, credentials)
                }.onFailure { problems += "${a.model ?: "TP-Link"} at ${a.host}: ${it.message}" }.getOrNull()
                Discovered(
                    ref = ref,
                    name = snap?.name ?: a.model ?: "TP-Link light",
                    model = a.model,
                    kind = kindFor(a.model, a.deviceType),
                    capabilities = snap?.capabilities ?: Capabilities(),
                    state = snap?.state,
                )
            }
        }.awaitAll()
        if (announced.isEmpty()) problems += "TP-Link: nothing answered on this Wi-Fi."
        DiscoveryResult(found, problems)
    }

    override suspend fun read(ref: DeviceRef, credentials: Credentials): Snapshot {
        creds = credentials
        val r = resolve(ref as DeviceRef.TpLink)
        val t = transport(r)
        val snap = try {
            if (r.smart == true) {
                parseSmart(smartCall(t, "get_device_info", null))
            } else {
                val info = iotCall(t, """{"system":{"get_sysinfo":{}}}""")["system"]!!.jsonObject["get_sysinfo"]!!.jsonObject
                kinds[r.host] = iotKind(info)
                parseIot(info)
            }
        } catch (e: LightException) {
            t.reset()
            throw e
        }
        return if (r != ref) snap.copy(ref = r) else snap
    }

    override suspend fun send(ref: DeviceRef, command: LightCommand, credentials: Credentials) {
        creds = credentials
        val r = resolve(ref as DeviceRef.TpLink)
        val t = transport(r)
        try {
            if (r.smart == true) {
                smartCall(t, "set_device_info", smartParams(command))
            } else {
                val kind = kinds[r.host] ?: run {
                    read(r, credentials)
                    kinds[r.host] ?: IotKind.BULB
                }
                iotCall(t, iotRequest(kind, command))
            }
        } catch (e: LightException) {
            t.reset()
            throw e
        }
    }

    // ------------------------------------------------------------------ SMART (Tapo)

    private suspend fun smartCall(t: TpLinkTransport, method: String, params: JsonObject?): JsonObject {
        val req = buildJsonObject {
            put("method", method)
            if (params != null) put("params", params)
            put("request_time_milis", System.currentTimeMillis())
            put("terminal_uuid", Base64.getEncoder().encodeToString(UUID.randomUUID().toString().encodeToByteArray()))
        }
        val resp = Json.parseToJsonElement(t.send(req.toString())).jsonObject
        val code = resp["error_code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) throw LightException("TP-Link light refused $method (error $code)")
        return resp["result"] as? JsonObject ?: JsonObject(emptyMap())
    }

    // ------------------------------------------------------------------ IOT (Kasa)

    private suspend fun iotCall(t: TpLinkTransport, request: String): JsonObject {
        val resp = Json.parseToJsonElement(t.send(request)).jsonObject
        resp.values.forEach { svc ->
            (svc as? JsonObject)?.values?.forEach { m ->
                val code = (m as? JsonObject)?.get("err_code")?.jsonPrimitive?.intOrNull ?: 0
                if (code != 0) throw LightException("TP-Link light refused the command (${(m as JsonObject)["err_msg"]?.jsonPrimitive?.content ?: code})")
            }
        }
        return resp
    }

    internal enum class IotKind { BULB, STRIP, PLUG, DIMMER }

    companion object {
        internal fun iotKind(info: JsonObject): IotKind {
            val type = (info["mic_type"] ?: info["type"])?.jsonPrimitive?.content.orEmpty().uppercase()
            return when {
                "BULB" in type && "length" in info -> IotKind.STRIP
                "BULB" in type -> IotKind.BULB
                "brightness" in info -> IotKind.DIMMER
                else -> IotKind.PLUG
            }
        }

        internal fun kindFor(model: String?, type: String?): LightKind {
            val m = model.orEmpty().uppercase()
            val t = type.orEmpty().uppercase()
            return when {
                m.startsWith("KL4") || m.startsWith("L9") || m.startsWith("KL43") -> LightKind.STRIP
                "BULB" in t || m.startsWith("KL") || m.startsWith("LB") || m.startsWith("L5") || m.startsWith("L6") -> LightKind.BULB
                m.startsWith("HS2") || m.startsWith("KS2") || m.startsWith("S5") -> LightKind.CEILING // wall switches
                else -> LightKind.PLUG
            }
        }

        private fun kelvinRangeFor(model: String?): Pair<Int, Int> {
            val m = model.orEmpty().uppercase()
            return when {
                m.startsWith("KL130") || m.startsWith("LB130") || m.startsWith("LB230") -> 2500 to 9000
                m.startsWith("KL120") || m.startsWith("LB120") -> 2700 to 6500
                else -> 2500 to 6500
            }
        }

        internal fun parseIot(info: JsonObject): Snapshot {
            fun i(o: JsonObject?, k: String) = o?.get(k)?.jsonPrimitive?.intOrNull
            val name = info["alias"]?.jsonPrimitive?.content
            val model = info["model"]?.jsonPrimitive?.content
            return when (iotKind(info)) {
                IotKind.BULB, IotKind.STRIP -> {
                    val ls = info["light_state"] as? JsonObject
                    val on = i(ls, "on_off") == 1
                    val src = if (on) ls else (ls?.get("dft_on_state") as? JsonObject ?: ls)
                    val temp = i(src, "color_temp") ?: 0
                    val (lo, hi) = kelvinRangeFor(model)
                    val color = i(info, "is_color") == 1
                    Snapshot(
                        state = LightState(
                            on = on,
                            brightness = (i(src, "brightness") ?: 100).coerceIn(1, 100),
                            mode = if (temp > 0 || !color) ColorMode.WHITE else ColorMode.COLOR,
                            color = ColorMath.hsvToRgb((i(src, "hue") ?: 0).toFloat(), (i(src, "saturation") ?: 0) / 100f, 1f),
                            kelvin = if (temp > 0) temp else 4000,
                        ),
                        capabilities = Capabilities(
                            dimmable = i(info, "is_dimmable") != 0,
                            color = color,
                            minKelvin = if (i(info, "is_variable_color_temp") == 1) lo else null,
                            maxKelvin = if (i(info, "is_variable_color_temp") == 1) hi else null,
                        ),
                        name = name,
                    )
                }
                IotKind.PLUG, IotKind.DIMMER -> Snapshot(
                    state = LightState(on = i(info, "relay_state") == 1, brightness = (i(info, "brightness") ?: 100).coerceIn(1, 100)),
                    capabilities = Capabilities(dimmable = "brightness" in info),
                    name = name,
                )
            }
        }

        internal fun iotRequest(kind: IotKind, cmd: LightCommand): String {
            if (kind == IotKind.PLUG || kind == IotKind.DIMMER) {
                return when (cmd) {
                    is LightCommand.Power -> """{"system":{"set_relay_state":{"state":${if (cmd.on) 1 else 0}}}}"""
                    is LightCommand.Brightness ->
                        """{"system":{"set_relay_state":{"state":1}},"smartlife.iot.dimmer":{"set_brightness":{"brightness":${cmd.percent.coerceIn(1, 100)}}}}"""
                    else -> """{"system":{"set_relay_state":{"state":1}}}"""
                }
            }
            val state = buildJsonObject {
                put("ignore_default", 1)
                put("transition_period", 150)
                when (cmd) {
                    is LightCommand.Power -> put("on_off", if (cmd.on) 1 else 0)
                    is LightCommand.Brightness -> {
                        put("on_off", 1)
                        put("brightness", cmd.percent.coerceIn(1, 100))
                    }
                    is LightCommand.Color -> {
                        val hsv = ColorMath.rgbToHsv(cmd.rgb)
                        put("on_off", 1)
                        put("hue", hsv.hue)
                        put("saturation", hsv.saturation)
                        put("color_temp", 0)
                    }
                    is LightCommand.Temperature -> {
                        put("on_off", 1)
                        put("color_temp", cmd.kelvin)
                    }
                }
            }
            return if (kind == IotKind.STRIP) {
                buildJsonObject { putJsonObject("smartlife.iot.lightStrip") { put("set_light_state", state) } }.toString()
            } else {
                buildJsonObject { putJsonObject("smartlife.iot.smartbulb.lightingservice") { put("transition_light_state", state) } }.toString()
            }
        }

        internal fun parseSmart(r: JsonObject): Snapshot {
            fun i(k: String) = r[k]?.jsonPrimitive?.intOrNull
            val name = r["nickname"]?.jsonPrimitive?.content?.let {
                runCatching { Base64.getDecoder().decode(it).decodeToString() }.getOrDefault(it)
            }?.takeIf { it.isNotBlank() }
            val range = (r["color_temp_range"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            val hasColor = "hue" in r
            val temp = i("color_temp") ?: 0
            return Snapshot(
                state = LightState(
                    on = r["device_on"]?.jsonPrimitive?.booleanOrNull == true,
                    brightness = (i("brightness") ?: 100).coerceIn(1, 100),
                    mode = if (hasColor && temp == 0) ColorMode.COLOR else ColorMode.WHITE,
                    color = ColorMath.hsvToRgb((i("hue") ?: 0).toFloat(), (i("saturation") ?: 0) / 100f, 1f),
                    kelvin = if (temp > 0) temp else 4000,
                ),
                capabilities = Capabilities(
                    dimmable = "brightness" in r,
                    color = hasColor,
                    minKelvin = range?.getOrNull(0)?.takeIf { it > 0 },
                    maxKelvin = range?.getOrNull(1)?.takeIf { it > 0 },
                ),
                name = name,
            )
        }

        internal fun smartParams(cmd: LightCommand): JsonObject = buildJsonObject {
            when (cmd) {
                is LightCommand.Power -> put("device_on", cmd.on)
                is LightCommand.Brightness -> {
                    put("device_on", true)
                    put("brightness", cmd.percent.coerceIn(1, 100))
                }
                is LightCommand.Color -> {
                    val hsv = ColorMath.rgbToHsv(cmd.rgb)
                    put("device_on", true)
                    put("hue", hsv.hue)
                    put("saturation", hsv.saturation)
                    put("color_temp", 0)
                }
                is LightCommand.Temperature -> {
                    put("device_on", true)
                    put("color_temp", cmd.kelvin)
                }
            }
        }
    }
}
