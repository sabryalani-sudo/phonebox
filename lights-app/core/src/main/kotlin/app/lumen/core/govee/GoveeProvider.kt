package app.lumen.core.govee

import app.lumen.core.DiscoveryResult
import app.lumen.core.LightProvider
import app.lumen.core.mergeDiscoveries
import app.lumen.core.model.Brand
import app.lumen.core.model.Capabilities
import app.lumen.core.model.ColorMode
import app.lumen.core.model.Credentials
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.Discovered
import app.lumen.core.model.LightCommand
import app.lumen.core.model.LightKind
import app.lumen.core.model.LightState
import app.lumen.core.model.Rgb
import app.lumen.core.model.Snapshot
import app.lumen.core.net.AuthException
import app.lumen.core.net.HttpClient
import app.lumen.core.net.LightException
import app.lumen.core.net.LocalNetwork
import app.lumen.core.net.RateLimitException
import app.lumen.core.net.UrlConnectionHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/**
 * Govee lights: the official cloud API (needs an API key from the Govee Home app), and the LAN API
 * for lights with "LAN Control" turned on, which is faster and has no rate limit.
 */
class GoveeProvider(
    private val http: HttpClient = UrlConnectionHttp,
    private val lan: GoveeLan = GoveeLan(),
    private val network: LocalNetwork = LocalNetwork.Default,
    private val baseUrl: String = "https://openapi.api.govee.com/router/api/v1",
) : LightProvider {
    override val brand = Brand.GOVEE

    // The cloud allows about 10 commands a minute per light; LAN has no limit.
    override fun minCommandGapMs(ref: DeviceRef) = if ((ref as DeviceRef.Govee).lanIp != null) 60L else 1_200L

    override fun pollIntervalMs(ref: DeviceRef) = if ((ref as DeviceRef.Govee).lanIp != null) 10_000L else 60_000L

    override suspend fun discover(credentials: Credentials): DiscoveryResult {
        val problems = mutableListOf<String>()
        val cloud = if (credentials.hasGovee) {
            try {
                cloudDevices(credentials.goveeApiKey!!)
            } catch (e: LightException) {
                problems += "Govee cloud: ${e.message}"
                emptyList()
            }
        } else {
            emptyList()
        }
        val local = try {
            network.withMulticast { lan.scan() }.map { d ->
                Discovered(
                    ref = DeviceRef.Govee(sku = d.sku, device = d.device, lanIp = d.ip),
                    name = "Govee ${d.sku}",
                    model = d.sku,
                    kind = kindFor(d.sku, null),
                    capabilities = Capabilities(dimmable = true, color = true, minKelvin = 2000, maxKelvin = 9000),
                )
            }
        } catch (e: Exception) {
            problems += "Govee LAN scan: ${e.message}"
            emptyList()
        }
        if (!credentials.hasGovee && local.isEmpty()) {
            problems += "Govee: add your API key to find lights without LAN Control."
        }
        // Cloud entries carry the real names; LAN entries add the IP address.
        return DiscoveryResult(mergeDiscoveries(cloud, local), problems)
    }

    override suspend fun read(ref: DeviceRef, credentials: Credentials): Snapshot {
        ref as DeviceRef.Govee
        if (ref.lanIp != null) {
            val status = lan.status(ref.lanIp)
            if (status != null) return Snapshot(status)
            if (!credentials.hasGovee) return Snapshot(LightState(), online = false)
        }
        return cloudState(requireKey(credentials), ref)
    }

    override suspend fun send(ref: DeviceRef, command: LightCommand, credentials: Credentials) {
        ref as DeviceRef.Govee
        if (ref.lanIp != null) {
            lan.send(ref.lanIp, command)
            return
        }
        val (type, instance, value) = when (command) {
            is LightCommand.Power -> Triple("devices.capabilities.on_off", "powerSwitch", JsonPrimitive(if (command.on) 1 else 0))
            is LightCommand.Brightness -> Triple("devices.capabilities.range", "brightness", JsonPrimitive(command.percent.coerceIn(1, 100)))
            is LightCommand.Color -> Triple("devices.capabilities.color_setting", "colorRgb", JsonPrimitive(command.rgb.packed))
            is LightCommand.Temperature -> Triple("devices.capabilities.color_setting", "colorTemperatureK", JsonPrimitive(command.kelvin))
        }
        call(
            requireKey(credentials), "POST", "/device/control",
            buildJsonObject {
                put("requestId", UUID.randomUUID().toString())
                putJsonObject("payload") {
                    put("sku", ref.sku)
                    put("device", ref.device)
                    putJsonObject("capability") {
                        put("type", type)
                        put("instance", instance)
                        put("value", value)
                    }
                }
            },
        )
    }

    // ------------------------------------------------------------------ cloud

    private fun requireKey(c: Credentials) =
        c.goveeApiKey?.takeIf { it.isNotBlank() } ?: throw AuthException("Add your Govee API key in Settings.")

    internal suspend fun cloudDevices(apiKey: String): List<Discovered> {
        val data = call(apiKey, "GET", "/user/devices", null)["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { parseDevice(it.jsonObject) }
    }

    private suspend fun cloudState(apiKey: String, ref: DeviceRef.Govee): Snapshot {
        val result = call(
            apiKey, "POST", "/device/state",
            buildJsonObject {
                put("requestId", UUID.randomUUID().toString())
                putJsonObject("payload") {
                    put("sku", ref.sku)
                    put("device", ref.device)
                }
            },
        )
        return parseState(result)
    }

    private suspend fun call(apiKey: String, method: String, path: String, body: JsonObject?): JsonObject {
        val resp = http.request(
            method, baseUrl + path,
            mapOf("Govee-API-Key" to apiKey, "Content-Type" to "application/json"),
            body?.toString()?.encodeToByteArray(), 10_000,
        )
        when (resp.code) {
            429 -> throw RateLimitException("Govee's limit is about 10 changes a minute per light. Turn on LAN Control in the Govee app to lift it.")
            401, 403 -> throw AuthException("Govee didn't accept the API key. A newly requested key replaces the old one.")
        }
        if (resp.code !in 200..299) throw LightException("Govee answered ${resp.code}")
        val json = runCatching { Json.parseToJsonElement(resp.text).jsonObject }
            .getOrElse { throw LightException("Govee sent an answer the app can't read") }
        val code = json["code"]?.jsonPrimitive?.intOrNull ?: 200
        if (code != 200) {
            val msg = (json["message"] ?: json["msg"])?.jsonPrimitive?.content
            if (code == 429) throw RateLimitException("Govee rate limit reached; try again in a minute.")
            if (code == 401) throw AuthException("Govee didn't accept the API key.")
            throw LightException("Govee: ${msg ?: "error $code"}")
        }
        return json
    }

    companion object {
        internal fun parseDevice(o: JsonObject): Discovered? {
            val type = o["type"]?.jsonPrimitive?.content.orEmpty()
            if (!type.endsWith("light")) return null
            val sku = o["sku"]?.jsonPrimitive?.content ?: return null
            val device = o["device"]?.jsonPrimitive?.content ?: return null
            val caps = (o["capabilities"] as? JsonArray).orEmpty().map { it.jsonObject }
            fun cap(instance: String) = caps.firstOrNull { it["instance"]?.jsonPrimitive?.content == instance }
            val tempRange = cap("colorTemperatureK")?.get("parameters")?.jsonObject?.get("range")?.jsonObject
            val name = o["deviceName"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "Govee $sku"
            return Discovered(
                ref = DeviceRef.Govee(sku, device),
                name = name,
                model = sku,
                kind = kindFor(sku, name),
                capabilities = Capabilities(
                    dimmable = cap("brightness") != null,
                    color = cap("colorRgb") != null,
                    minKelvin = tempRange?.get("min")?.jsonPrimitive?.intOrNull,
                    maxKelvin = tempRange?.get("max")?.jsonPrimitive?.intOrNull,
                ),
            )
        }

        internal fun parseState(result: JsonObject): Snapshot {
            val caps = result["payload"]?.jsonObject?.get("capabilities")?.jsonArray.orEmpty().map { it.jsonObject }
            fun value(instance: String): JsonElement? =
                caps.firstOrNull { it["instance"]?.jsonPrimitive?.content == instance }
                    ?.get("state")?.jsonObject?.get("value")
            val online = value("online")?.jsonPrimitive?.let { it.booleanOrNull ?: (it.content == "true") } ?: true
            val power = value("powerSwitch")?.jsonPrimitive?.intOrNull == 1
            val brightness = value("brightness")?.jsonPrimitive?.intOrNull ?: 100
            val rgb = value("colorRgb")?.jsonPrimitive?.intOrNull
            val kelvin = value("colorTemperatureK")?.jsonPrimitive?.intOrNull ?: 0
            val white = kelvin > 0
            return Snapshot(
                state = LightState(
                    on = power,
                    brightness = brightness.coerceIn(1, 100),
                    mode = if (white) ColorMode.WHITE else ColorMode.COLOR,
                    color = rgb?.let { Rgb.fromPacked(it) } ?: Rgb.WHITE,
                    kelvin = if (white) kelvin else 4000,
                ),
                online = online,
            )
        }

        internal fun kindFor(sku: String, name: String?): LightKind {
            val n = name.orEmpty().lowercase()
            return when {
                "strip" in n || "rope" in n || sku.startsWith("H61") || sku.startsWith("H70") -> LightKind.STRIP
                "lamp" in n || "floor" in n -> LightKind.LAMP
                "ceiling" in n -> LightKind.CEILING
                else -> LightKind.BULB
            }
        }
    }
}

