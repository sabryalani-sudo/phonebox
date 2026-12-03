package app.lumen.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Every brand the app can talk to. Adding a brand means adding a value here and a [app.lumen.core.LightProvider]. */
@Serializable
enum class Brand(val label: String) {
    @SerialName("govee") GOVEE("Govee"),
    @SerialName("tplink") TPLINK("TP-Link"),
}

/** An sRGB colour, 0..255 per channel. */
@Serializable
data class Rgb(val r: Int, val g: Int, val b: Int) {
    init {
        require(r in 0..255 && g in 0..255 && b in 0..255) { "RGB out of range: $r,$g,$b" }
    }

    val packed: Int get() = (r shl 16) or (g shl 8) or b
    val hex: String get() = "#%02x%02x%02x".format(r, g, b)

    companion object {
        val WHITE = Rgb(255, 255, 255)

        fun fromPacked(v: Int) = Rgb((v shr 16) and 0xff, (v shr 8) and 0xff, v and 0xff)

        fun parse(hex: String): Rgb {
            val v = hex.trim().removePrefix("#")
            require(v.length == 6) { "Colour must look like #ff8800, got $hex" }
            return fromPacked(v.toInt(16))
        }
    }
}

/** How a light describes itself, so the UI only offers what the light can do. */
@Serializable
data class Capabilities(
    val dimmable: Boolean = true,
    val color: Boolean = false,
    val minKelvin: Int? = null,
    val maxKelvin: Int? = null,
) {
    val whiteTemperature: Boolean get() = minKelvin != null && maxKelvin != null
    val kelvinRange: IntRange? get() = if (whiteTemperature) minKelvin!!..maxKelvin!! else null

    companion object {
        val SWITCH = Capabilities(dimmable = false)
    }
}

@Serializable
enum class ColorMode { @SerialName("color") COLOR, @SerialName("white") WHITE }

/** What a light is doing right now. [brightness] is 1..100. */
@Serializable
data class LightState(
    val on: Boolean = false,
    val brightness: Int = 100,
    val mode: ColorMode = ColorMode.WHITE,
    val color: Rgb = Rgb.WHITE,
    val kelvin: Int = 4000,
)

/** How to reach a device. Each brand stores what its protocol needs. */
@Serializable
sealed interface DeviceRef {
    val brand: Brand

    /** Stable identity, used as the light's id. */
    val key: String

    @Serializable
    @SerialName("govee")
    data class Govee(val sku: String, val device: String, val lanIp: String? = null) : DeviceRef {
        override val brand get() = Brand.GOVEE
        override val key get() = "govee:$device"
    }

    @Serializable
    @SerialName("tplink")
    data class TpLink(
        val host: String,
        val mac: String? = null,
        /** "xor" (old Kasa), "klap" (newer Kasa and Tapo) or "aes" (older Tapo firmware). */
        val transport: String? = null,
        /** True for Tapo-style "SMART." devices, false for Kasa-style "IOT." devices. */
        val smart: Boolean? = null,
        val port: Int? = null,
    ) : DeviceRef {
        override val brand get() = Brand.TPLINK
        override val key get() = "tplink:" + (mac?.lowercase()?.replace("-", ":") ?: host)
    }
}

enum class Reachability { UNKNOWN, ONLINE, OFFLINE }

@Serializable
enum class LightKind { BULB, STRIP, LAMP, CEILING, PLUG }

/** A light as saved on the phone. Runtime state lives in [LightView]. */
@Serializable
data class SavedLight(
    val ref: DeviceRef,
    val name: String,
    val model: String? = null,
    val kind: LightKind = LightKind.BULB,
    val capabilities: Capabilities = Capabilities(),
    val roomId: String? = null,
    val lastState: LightState = LightState(),
) {
    val id: String get() = ref.key
}

@Serializable
enum class RoomIcon { LIVING, BEDROOM, OFFICE, KITCHEN, BATH, DINING, HALL, OUTDOOR, KIDS, GARAGE, OTHER }

@Serializable
data class Room(val id: String, val name: String, val icon: RoomIcon = RoomIcon.OTHER)

/** One light's part in a scene. Null fields are left as they are. */
@Serializable
data class SceneStep(
    val lightId: String,
    val on: Boolean,
    val brightness: Int? = null,
    val color: Rgb? = null,
    val kelvin: Int? = null,
)

@Serializable
enum class SceneIcon { MOVIE, WORK, RELAX, NIGHT, MORNING, PARTY, READ, DINNER, FOCUS, AWAY }

@Serializable
data class Scene(
    val id: String,
    val name: String,
    val icon: SceneIcon = SceneIcon.RELAX,
    val steps: List<SceneStep> = emptyList(),
)

/** Sign-ins and keys. Kept in encrypted storage on the phone, never in the plain config. */
@Serializable
data class Credentials(
    val goveeApiKey: String? = null,
    val tplinkUsername: String? = null,
    val tplinkPassword: String? = null,
    /** Home Connect (Siemens, Bosch, Neff, Gaggenau) developer app, from developer.home-connect.com. */
    val homeConnectClientId: String? = null,
    val homeConnectClientSecret: String? = null,
    /** Use Home Connect's simulator instead of real appliances (needs the simulator client ID). */
    val homeConnectSimulator: Boolean = false,
    val homeConnectRefreshToken: String? = null,
) {
    val hasHomeConnectApp get() = !homeConnectClientId.isNullOrBlank()
    val homeConnectSignedIn get() = hasHomeConnectApp && !homeConnectRefreshToken.isNullOrBlank()

    val hasGovee get() = !goveeApiKey.isNullOrBlank()
    val hasTpLink get() = !tplinkUsername.isNullOrBlank() && !tplinkPassword.isNullOrBlank()
}

/** Everything the user set up: lights, rooms and scenes. */
@Serializable
data class HomeConfig(
    val lights: List<SavedLight> = emptyList(),
    val rooms: List<Room> = emptyList(),
    val scenes: List<Scene> = emptyList(),
)

/** A command for one light. */
sealed interface LightCommand {
    data class Power(val on: Boolean) : LightCommand
    data class Brightness(val percent: Int) : LightCommand
    data class Color(val rgb: Rgb) : LightCommand
    data class Temperature(val kelvin: Int) : LightCommand
}

fun LightState.apply(cmd: LightCommand): LightState = when (cmd) {
    is LightCommand.Power -> copy(on = cmd.on)
    is LightCommand.Brightness -> copy(on = true, brightness = cmd.percent.coerceIn(1, 100))
    is LightCommand.Color -> copy(on = true, mode = ColorMode.COLOR, color = cmd.rgb)
    is LightCommand.Temperature -> copy(on = true, mode = ColorMode.WHITE, kelvin = cmd.kelvin)
}

/** A device found on the network or in a cloud account, before the user adds it. */
data class Discovered(
    val ref: DeviceRef,
    val name: String,
    val model: String?,
    val kind: LightKind,
    val capabilities: Capabilities,
    val state: LightState? = null,
)

/** A fresh reading from a device. */
data class Snapshot(
    val state: LightState,
    val online: Boolean = true,
    val capabilities: Capabilities? = null,
    val name: String? = null,
    /** Set when the provider learned more about how to reach the device, so the app can save it. */
    val ref: DeviceRef? = null,
)
