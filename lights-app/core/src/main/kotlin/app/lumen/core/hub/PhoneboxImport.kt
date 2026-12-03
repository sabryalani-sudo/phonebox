package app.lumen.core.hub

import app.lumen.core.model.Capabilities
import app.lumen.core.model.Credentials
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.HomeConfig
import app.lumen.core.model.LightKind
import app.lumen.core.model.Rgb
import app.lumen.core.model.Room
import app.lumen.core.model.RoomIcon
import app.lumen.core.model.SavedLight
import app.lumen.core.model.Scene
import app.lumen.core.model.SceneIcon
import app.lumen.core.model.SceneStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reads the config.json of the phonebox-lights script (extras/phonebox-lights), so lights, groups
 * and scenes set up for the Mac come across in one step. Groups become rooms.
 */
object PhoneboxImport {
    data class Result(val config: HomeConfig, val credentials: Credentials, val warnings: List<String>)

    fun parse(text: String, keepExisting: HomeConfig = HomeConfig()): Result {
        val root = runCatching { Json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw IllegalArgumentException("That file isn't valid JSON.") }
        val warnings = mutableListOf<String>()
        fun str(o: JsonObject, k: String) = o[k]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }

        val placeholder = Regex("paste-your|you@example|your-tplink")
        fun real(v: String?) = v?.takeUnless { placeholder.containsMatchIn(it) }

        val credentials = Credentials(
            goveeApiKey = real(str(root, "govee_api_key")),
            tplinkUsername = real(str(root, "tplink_username")),
            tplinkPassword = real(str(root, "tplink_password")),
        )

        // name in the script -> light
        val byName = LinkedHashMap<String, SavedLight>()
        (root["lights"] as? JsonObject)?.forEach { (name, v) ->
            val o = v as? JsonObject ?: return@forEach
            val ref = when (str(o, "brand")) {
                "govee" -> {
                    val sku = str(o, "sku")
                    val device = str(o, "device")
                    if (sku == null || device == null) {
                        warnings += "$name: Govee light without sku or device id, skipped"
                        return@forEach
                    }
                    DeviceRef.Govee(sku, device, str(o, "lan_ip"))
                }
                "tplink" -> DeviceRef.TpLink(str(o, "host") ?: run {
                    warnings += "$name: TP-Link light without host, skipped"
                    return@forEach
                })
                else -> {
                    warnings += "$name: unknown brand, skipped"
                    return@forEach
                }
            }
            byName[name] = SavedLight(
                ref = ref,
                name = pretty(name),
                model = str(o, "sku") ?: str(o, "model"),
                kind = guessKind(name),
                capabilities = if (ref is DeviceRef.Govee) Capabilities(true, true, 2000, 9000) else Capabilities(true, false),
            )
        }

        val rooms = mutableListOf<Room>()
        (root["groups"] as? JsonObject)?.forEach { (group, members) ->
            val id = "room-$group"
            rooms += Room(id, pretty(group), guessRoomIcon(group))
            members.jsonArray.mapNotNull { it.jsonPrimitive.content }.forEach { m ->
                byName[m]?.let { if (it.roomId == null) byName[m] = it.copy(roomId = id) }
            }
        }

        fun targets(t: String): List<String> = when {
            t == "all" -> byName.keys.toList()
            root["groups"]?.jsonObject?.containsKey(t) == true ->
                root["groups"]!!.jsonObject[t]!!.jsonArray.map { it.jsonPrimitive.content }
            else -> listOf(t)
        }

        val scenes = mutableListOf<Scene>()
        (root["scenes"] as? JsonObject)?.forEach { (sceneName, stepsEl) ->
            val steps = LinkedHashMap<String, SceneStep>()
            stepsEl.jsonArray.forEach { s ->
                val o = s.jsonObject
                val action = str(o, "action") ?: return@forEach
                val value = o["value"]?.jsonPrimitive
                for (n in targets(str(o, "target") ?: return@forEach)) {
                    val light = byName[n] ?: continue
                    val prev = steps[light.id] ?: SceneStep(light.id, on = true)
                    steps[light.id] = when (action) {
                        "on" -> prev.copy(on = true)
                        "off" -> prev.copy(on = false)
                        "brightness" -> prev.copy(on = true, brightness = value?.intOrNull?.coerceIn(1, 100))
                        "color" -> prev.copy(on = true, color = value?.content?.let { runCatching { Rgb.parse(it) }.getOrNull() }, kelvin = null)
                        "temp" -> prev.copy(on = true, kelvin = value?.intOrNull, color = null)
                        else -> prev
                    }
                }
            }
            scenes += Scene("scene-$sceneName", pretty(sceneName), guessSceneIcon(sceneName), steps.values.toList())
        }

        val existingIds = keepExisting.lights.map { it.id }.toSet()
        val config = HomeConfig(
            lights = keepExisting.lights + byName.values.filter { it.id !in existingIds },
            rooms = keepExisting.rooms + rooms.filter { r -> keepExisting.rooms.none { it.id == r.id } },
            scenes = keepExisting.scenes + scenes.filter { s -> keepExisting.scenes.none { it.id == s.id } },
        )
        return Result(config, credentials, warnings)
    }

    private fun pretty(s: String) = s.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }

    fun guessKind(name: String): LightKind {
        val n = name.lowercase()
        return when {
            "strip" in n || "led" in n -> LightKind.STRIP
            "lamp" in n || "desk" in n -> LightKind.LAMP
            "ceiling" in n || "main" in n -> LightKind.CEILING
            "plug" in n -> LightKind.PLUG
            else -> LightKind.BULB
        }
    }

    fun guessRoomIcon(name: String): RoomIcon {
        val n = name.lowercase()
        return when {
            "living" in n || "lounge" in n -> RoomIcon.LIVING
            "bed" in n -> RoomIcon.BEDROOM
            "office" in n || "study" in n || "desk" in n -> RoomIcon.OFFICE
            "kitchen" in n -> RoomIcon.KITCHEN
            "bath" in n -> RoomIcon.BATH
            "dining" in n -> RoomIcon.DINING
            "hall" in n || "entry" in n -> RoomIcon.HALL
            "garden" in n || "outdoor" in n || "patio" in n -> RoomIcon.OUTDOOR
            "kid" in n || "nursery" in n -> RoomIcon.KIDS
            "garage" in n -> RoomIcon.GARAGE
            else -> RoomIcon.OTHER
        }
    }

    fun guessSceneIcon(name: String): SceneIcon {
        val n = name.lowercase()
        return when {
            "movie" in n || "tv" in n || "cinema" in n -> SceneIcon.MOVIE
            "work" in n -> SceneIcon.WORK
            "focus" in n -> SceneIcon.FOCUS
            "bed" in n || "night" in n || "sleep" in n -> SceneIcon.NIGHT
            "morning" in n || "wake" in n -> SceneIcon.MORNING
            "party" in n -> SceneIcon.PARTY
            "read" in n -> SceneIcon.READ
            "dinner" in n -> SceneIcon.DINNER
            "away" in n -> SceneIcon.AWAY
            else -> SceneIcon.RELAX
        }
    }
}
