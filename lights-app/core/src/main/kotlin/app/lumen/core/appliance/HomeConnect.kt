package app.lumen.core.appliance

import app.lumen.core.net.AuthException
import app.lumen.core.net.HttpClient
import app.lumen.core.net.LightException
import app.lumen.core.net.RateLimitException
import app.lumen.core.net.SseClient
import app.lumen.core.net.UrlConnectionHttp
import app.lumen.core.net.UrlConnectionSse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder

/** An appliance in the user's Home Connect account (Siemens, Bosch, Neff, Gaggenau...). */
data class Appliance(
    val haId: String,
    val name: String,
    val type: String,
    val brand: String,
    val model: String?,
    val connected: Boolean,
)

enum class OperationState(val label: String) {
    INACTIVE("Off"), READY("Ready"), DELAYED_START("Starts later"), RUN("Running"), PAUSE("Paused"),
    ACTION_REQUIRED("Needs attention"), FINISHED("Finished"), ERROR("Error"), ABORTING("Stopping"), UNKNOWN("Unknown");

    val busy get() = this == RUN || this == DELAYED_START || this == PAUSE || this == ABORTING

    companion object {
        fun parse(v: String?): OperationState = when (v?.substringAfterLast('.')) {
            "Inactive" -> INACTIVE
            "Ready" -> READY
            "DelayedStart" -> DELAYED_START
            "Run" -> RUN
            "Pause" -> PAUSE
            "ActionRequired" -> ACTION_REQUIRED
            "Finished" -> FINISHED
            "Error" -> ERROR
            "Aborting" -> ABORTING
            else -> UNKNOWN
        }
    }
}

/** A program option the user can change, e.g. Dishcare.Dishwasher.Option.HalfLoad. */
data class ProgramOption(
    val key: String,
    val name: String,
    /** "Boolean", "Int", "Double" or an enum type name. */
    val type: String,
    val allowedValues: List<String> = emptyList(),
    val allowedNames: List<String> = emptyList(),
    val default: JsonElement? = null,
    val min: Double? = null,
    val max: Double? = null,
    val unit: String? = null,
) {
    val isBoolean get() = type == "Boolean"
}

data class Program(val key: String, val name: String, val options: List<ProgramOption>? = null)

/** Everything the app shows about one appliance. Null means "not known yet". */
data class ApplianceStatus(
    val power: Boolean? = null,
    val operation: OperationState = OperationState.UNKNOWN,
    val doorOpen: Boolean? = null,
    val remoteStartAllowed: Boolean = false,
    val remoteControlActive: Boolean = true,
    val activeProgram: String? = null,
    val selectedProgram: String? = null,
    val remainingSeconds: Long? = null,
    val progressPercent: Int? = null,
    val startInSeconds: Long? = null,
    /** Option values of the selected or running program, by key. */
    val options: Map<String, JsonElement> = emptyMap(),
    /** Warnings worth showing: rinse aid, salt, program finished... by event key -> readable text. */
    val alerts: Map<String, String> = emptyMap(),
) {
    /** Merges a list of {key, value} items from the API or the event stream. */
    fun withItems(items: List<JsonObject>): ApplianceStatus {
        var s = this
        for (it in items) {
            val key = it["key"]?.jsonPrimitive?.contentOrNull ?: continue
            val value = it["value"]
            val str = (value as? JsonPrimitive)?.contentOrNull
            s = when (key) {
                "BSH.Common.Setting.PowerState" -> s.copy(power = str?.endsWith(".On") == true)
                "BSH.Common.Status.OperationState" -> OperationState.parse(str).let { op ->
                    s.copy(
                        operation = op,
                        // Leaving the running states clears what only applies while running.
                        remainingSeconds = if (op.busy) s.remainingSeconds else null,
                        progressPercent = if (op.busy) s.progressPercent else if (op == OperationState.FINISHED) 100 else null,
                        activeProgram = if (op.busy || op == OperationState.FINISHED) s.activeProgram else null,
                        power = if (op == OperationState.INACTIVE) false else s.power ?: true,
                    )
                }
                "BSH.Common.Status.DoorState" -> s.copy(doorOpen = str?.endsWith(".Open") == true || str?.endsWith(".Ajar") == true)
                "BSH.Common.Status.RemoteControlStartAllowed" -> s.copy(remoteStartAllowed = (value as? JsonPrimitive)?.booleanOrNull == true)
                "BSH.Common.Status.RemoteControlActive" -> s.copy(remoteControlActive = (value as? JsonPrimitive)?.booleanOrNull != false)
                "BSH.Common.Root.ActiveProgram" -> s.copy(activeProgram = str)
                "BSH.Common.Root.SelectedProgram" -> s.copy(selectedProgram = str ?: s.selectedProgram)
                "BSH.Common.Option.RemainingProgramTime" -> s.copy(remainingSeconds = (value as? JsonPrimitive)?.longOrNull)
                "BSH.Common.Option.ProgramProgress" -> s.copy(progressPercent = (value as? JsonPrimitive)?.intOrNull)
                "BSH.Common.Option.StartInRelative" -> s.copy(startInSeconds = (value as? JsonPrimitive)?.longOrNull)
                else -> when {
                    key.contains(".Event.") -> {
                        // Event values are ...EventPresentState.Present / .Off / .Confirmed.
                        val present = str == null || str.endsWith(".Present")
                        if (present) s.copy(alerts = s.alerts + (key to eventText(key))) else s.copy(alerts = s.alerts - key)
                    }
                    key.contains(".Option.") && value != null -> s.copy(options = s.options + (key to value))
                    else -> s
                }
            }
        }
        return s
    }

    companion object {
        fun eventText(key: String): String = when (key.substringAfterLast('.')) {
            "RinseAidNearlyEmpty" -> "Rinse aid is running low"
            "SaltNearlyEmpty" -> "Salt is running low"
            "ProgramFinished" -> "Program finished"
            "ProgramAborted" -> "Program was stopped"
            "MachineCareReminder" -> "Time for machine care"
            "LowWaterPressure" -> "Low water pressure"
            "WaterheaterCalcified" -> "Descaling needed"
            else -> pretty(key)
        }

        fun pretty(key: String): String = key.substringAfterLast('.')
            .replace(Regex("(?<=[a-z])(?=[A-Z0-9])|(?<=[0-9])(?=[A-Z])"), " ")
            .replace("Vario Speed Plus", "VarioSpeed")
            .replace(Regex("""(\d+)$"""), "$1°")
    }
}

/** Device-flow sign-in in progress: show [userCode] and send the user to [verificationUri]. */
data class DeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String?,
    val intervalSeconds: Int,
    val expiresAtMillis: Long,
)

/**
 * The official Home Connect API. Sign-in uses the OAuth device flow, so no web server or redirect
 * is needed: the app shows a code, the user approves it in a browser, the app polls for the token.
 */
class HomeConnectClient(
    private val http: HttpClient = UrlConnectionHttp,
    private val sse: SseClient = UrlConnectionSse,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    internal fun haIdFromUri(uri: String): String? = Regex("/homeappliances/([^/]+)").find(uri)?.groupValues?.get(1)

    data class Config(val clientId: String, val clientSecret: String?, val simulator: Boolean, val refreshToken: String?)

    @Volatile var config: Config? = null

    /** Called when a new refresh token arrives, so the app can store it. */
    var onRefreshToken: (String?) -> Unit = {}

    private var accessToken: String? = null
    private var accessExpires = 0L
    private val tokenMutex = Mutex()

    // The simulator has no device-flow sign-in (it answers 404), so the app always talks to the real service.
    private val base = "https://api.home-connect.com"

    companion object {
        const val SCOPES = "IdentifyAppliance Monitor Control Settings"
        private const val JSON_TYPE = "application/vnd.bsh.sdk.v1+json"

        private fun form(vararg pairs: Pair<String, String?>) = pairs.filter { it.second != null }
            .joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }
            .encodeToByteArray()
    }

    private fun requireConfig() = config ?: throw AuthException("Add your Home Connect client ID in Settings.")

    // ------------------------------------------------------------------ sign-in

    suspend fun startDeviceAuthorization(): DeviceAuthorization {
        val c = requireConfig()
        val resp = http.request(
            "POST", "$base/security/oauth/device_authorization",
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            form("client_id" to c.clientId, "scope" to SCOPES), 15_000,
        )
        val j = parse(resp.text)
        if (resp.code != 200) throw AuthException("Home Connect refused the client ID: ${j["error_description"]?.jsonPrimitive?.contentOrNull ?: resp.code}")
        return DeviceAuthorization(
            deviceCode = j["device_code"]!!.jsonPrimitive.content,
            userCode = j["user_code"]!!.jsonPrimitive.content,
            verificationUri = j["verification_uri"]!!.jsonPrimitive.content,
            verificationUriComplete = j["verification_uri_complete"]?.jsonPrimitive?.contentOrNull,
            intervalSeconds = j["interval"]?.jsonPrimitive?.intOrNull ?: 5,
            expiresAtMillis = clock() + 1000L * (j["expires_in"]?.jsonPrimitive?.intOrNull ?: 300),
        )
    }

    /** One poll of the token endpoint. Returns true when signed in, false while the user hasn't approved yet. */
    suspend fun pollDeviceToken(auth: DeviceAuthorization): Boolean {
        val c = requireConfig()
        val resp = http.request(
            "POST", "$base/security/oauth/token",
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            form(
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                "device_code" to auth.deviceCode,
                "client_id" to c.clientId,
                "client_secret" to c.clientSecret?.takeIf { it.isNotBlank() },
            ),
            15_000,
        )
        val j = parse(resp.text)
        if (resp.code == 200) {
            acceptTokens(j)
            return true
        }
        when (j["error"]?.jsonPrimitive?.contentOrNull) {
            "authorization_pending", "slow_down" -> return false
            "expired_token" -> throw AuthException("The sign-in code expired. Start again.")
            "access_denied" -> throw AuthException("Sign-in was declined.")
            else -> throw AuthException("Home Connect sign-in failed: ${j["error_description"]?.jsonPrimitive?.contentOrNull ?: resp.code}")
        }
    }

    private fun acceptTokens(j: JsonObject) {
        accessToken = j["access_token"]?.jsonPrimitive?.contentOrNull
        accessExpires = clock() + 1000L * ((j["expires_in"]?.jsonPrimitive?.intOrNull ?: 3600) - 60)
        j["refresh_token"]?.jsonPrimitive?.contentOrNull?.let { rt ->
            config = config?.copy(refreshToken = rt)
            onRefreshToken(rt)
        }
    }

    fun signOut() {
        accessToken = null
        config = config?.copy(refreshToken = null)
        onRefreshToken(null)
    }

    private suspend fun token(): String = tokenMutex.withLock {
        accessToken?.takeIf { clock() < accessExpires }?.let { return it }
        val c = requireConfig()
        val rt = c.refreshToken ?: throw AuthException("Sign in to Home Connect in Settings.")
        val resp = http.request(
            "POST", "$base/security/oauth/token",
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            form("grant_type" to "refresh_token", "refresh_token" to rt, "client_secret" to c.clientSecret?.takeIf { it.isNotBlank() }),
            15_000,
        )
        if (resp.code != 200) {
            if (resp.code in 400..401) {
                signOut()
                throw AuthException("Home Connect sign-in expired. Sign in again in Settings.")
            }
            throw LightException("Home Connect answered ${resp.code}")
        }
        acceptTokens(parse(resp.text))
        accessToken ?: throw AuthException("Home Connect sent no access token")
    }

    // ------------------------------------------------------------------ API

    private fun parse(text: String): JsonObject = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrDefault(JsonObject(emptyMap()))

    private suspend fun api(method: String, path: String, body: JsonObject? = null, allow404: Boolean = false): JsonObject? {
        val resp = http.request(
            method, "$base/api$path",
            mapOf(
                "Authorization" to "Bearer ${token()}",
                "Accept" to JSON_TYPE,
                "Accept-Language" to java.util.Locale.getDefault().toLanguageTag(),
                "Content-Type" to JSON_TYPE,
            ),
            body?.toString()?.encodeToByteArray(), 15_000,
        )
        if (resp.code == 404 && allow404) return null
        if (resp.code == 401) {
            accessToken = null
            throw AuthException("Home Connect sign-in expired")
        }
        if (resp.code == 429) throw RateLimitException("Home Connect's limit was reached. Try again in a little while.")
        if (resp.code !in 200..299) {
            val err = parse(resp.text)["error"]?.jsonObject
            val key = err?.get("key")?.jsonPrimitive?.contentOrNull
            val desc = err?.get("description")?.jsonPrimitive?.contentOrNull
            throw LightException(friendlyError(key, desc, resp.code))
        }
        return if (resp.body.isEmpty()) JsonObject(emptyMap()) else parse(resp.text)
    }

    private fun friendlyError(key: String?, desc: String?, code: Int): String = when {
        key == null -> desc ?: "Home Connect answered $code"
        "RemoteStart" in key || "RemoteControl" in key -> "Turn on Remote Start on the dishwasher first."
        "Door" in key -> "Close the door first."
        "Offline" in key -> "The appliance is offline."
        "Busy" in key || key.endsWith("WrongOperationState") -> "Not possible while it's running."
        else -> desc ?: key
    }

    suspend fun appliances(): List<Appliance> =
        api("GET", "/homeappliances")?.get("data")?.jsonObject?.get("homeappliances")?.jsonArray.orEmpty().map {
            val o = it.jsonObject
            Appliance(
                haId = o["haId"]!!.jsonPrimitive.content,
                name = o["name"]?.jsonPrimitive?.contentOrNull ?: o["type"]?.jsonPrimitive?.contentOrNull ?: "Appliance",
                type = o["type"]?.jsonPrimitive?.contentOrNull ?: "",
                brand = o["brand"]?.jsonPrimitive?.contentOrNull ?: "",
                model = o["enumber"]?.jsonPrimitive?.contentOrNull ?: o["vib"]?.jsonPrimitive?.contentOrNull,
                connected = o["connected"]?.jsonPrimitive?.booleanOrNull != false,
            )
        }

    /** Status, settings and the running program, merged into one picture. */
    suspend fun status(haId: String): ApplianceStatus {
        var s = ApplianceStatus()
        s = s.withItems(items(api("GET", "/homeappliances/$haId/status"), "status"))
        s = s.withItems(items(api("GET", "/homeappliances/$haId/settings"), "settings"))
        api("GET", "/homeappliances/$haId/programs/active", allow404 = true)?.let { active ->
            val data = active["data"]?.jsonObject
            s = s.copy(activeProgram = data?.get("key")?.jsonPrimitive?.contentOrNull).withItems(items(active, "options"))
        }
        if (s.activeProgram == null) {
            runCatching { api("GET", "/homeappliances/$haId/programs/selected", allow404 = true) }.getOrNull()?.let { sel ->
                val data = sel["data"]?.jsonObject
                s = s.copy(selectedProgram = data?.get("key")?.jsonPrimitive?.contentOrNull).withItems(items(sel, "options"))
            }
        }
        return s
    }

    private fun items(o: JsonObject?, field: String): List<JsonObject> =
        (o?.get("data")?.jsonObject?.get(field) as? JsonArray).orEmpty().map { it.jsonObject }

    suspend fun programs(haId: String): List<Program> =
        api("GET", "/homeappliances/$haId/programs/available", allow404 = true)?.get("data")?.jsonObject?.get("programs")?.jsonArray.orEmpty().map {
            val o = it.jsonObject
            val key = o["key"]!!.jsonPrimitive.content
            Program(key, o["name"]?.jsonPrimitive?.contentOrNull ?: ApplianceStatus.pretty(key))
        }

    suspend fun programDetails(haId: String, programKey: String): Program {
        val data = api("GET", "/homeappliances/$haId/programs/available/$programKey")?.get("data")?.jsonObject
        val options = (data?.get("options") as? JsonArray).orEmpty().map { el ->
            val o = el.jsonObject
            val c = o["constraints"] as? JsonObject
            ProgramOption(
                key = o["key"]!!.jsonPrimitive.content,
                name = o["name"]?.jsonPrimitive?.contentOrNull ?: ApplianceStatus.pretty(o["key"]!!.jsonPrimitive.content),
                type = o["type"]?.jsonPrimitive?.contentOrNull ?: "",
                allowedValues = (c?.get("allowedvalues") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                allowedNames = (c?.get("displayvalues") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                default = c?.get("default"),
                min = c?.get("min")?.jsonPrimitive?.doubleOrNull,
                max = c?.get("max")?.jsonPrimitive?.doubleOrNull,
                unit = o["unit"]?.jsonPrimitive?.contentOrNull,
            )
        }
        return Program(programKey, data?.get("name")?.jsonPrimitive?.contentOrNull ?: ApplianceStatus.pretty(programKey), options)
    }

    suspend fun setPower(haId: String, on: Boolean) {
        api(
            "PUT", "/homeappliances/$haId/settings/BSH.Common.Setting.PowerState",
            buildJsonObject {
                putJsonObject("data") {
                    put("key", "BSH.Common.Setting.PowerState")
                    put("value", if (on) "BSH.Common.EnumType.PowerState.On" else "BSH.Common.EnumType.PowerState.Off")
                }
            },
        )
    }

    private fun programBody(programKey: String, options: Map<String, JsonElement>) = buildJsonObject {
        putJsonObject("data") {
            put("key", programKey)
            if (options.isNotEmpty()) {
                put(
                    "options",
                    buildJsonArray {
                        options.forEach { (k, v) -> add(buildJsonObject { put("key", k); put("value", v) }) }
                    },
                )
            }
        }
    }

    /** Selects a program on the appliance's display without starting it. */
    suspend fun select(haId: String, programKey: String, options: Map<String, JsonElement>) {
        api("PUT", "/homeappliances/$haId/programs/selected", programBody(programKey, options))
    }

    /** Starts a program. Needs Remote Start turned on at the appliance. */
    suspend fun start(haId: String, programKey: String, options: Map<String, JsonElement>) {
        api("PUT", "/homeappliances/$haId/programs/active", programBody(programKey, options))
    }

    suspend fun stop(haId: String) {
        api("DELETE", "/homeappliances/$haId/programs/active")
    }

    /**
     * Live updates for all appliances until cancelled or the stream drops.
     * [onItems] gets the appliance id and the changed items.
     */
    suspend fun events(onItems: (haId: String, items: List<JsonObject>) -> Unit, onConnection: (haId: String, connected: Boolean) -> Unit) {
        sse.stream("$base/api/homeappliances/events", mapOf("Authorization" to "Bearer ${token()}")) { event, id, data ->
            // The appliance id comes in the SSE "id:" field, or inside each item's uri.
            val j = parse(data)
            val items = (j["items"] as? JsonArray).orEmpty().map { it.jsonObject }
            val ha = id?.takeIf { it.isNotBlank() }
                ?: j["haId"]?.jsonPrimitive?.contentOrNull
                ?: items.firstNotNullOfOrNull { it["uri"]?.jsonPrimitive?.contentOrNull?.let(::haIdFromUri) }
                ?: return@stream
            when (event) {
                "STATUS", "EVENT", "NOTIFY" -> onItems(ha, items)
                "CONNECTED", "PAIRED" -> onConnection(ha, true)
                "DISCONNECTED", "DEPAIRED" -> onConnection(ha, false)
            }
        }
    }
}
