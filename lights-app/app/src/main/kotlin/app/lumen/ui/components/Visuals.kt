package app.lumen.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bathtub
import androidx.compose.material.icons.rounded.Bed
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.Chair
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DoorFront
import androidx.compose.material.icons.rounded.Garage
import androidx.compose.material.icons.rounded.Grass
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Kitchen
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Light
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Power
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.TableRestaurant
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material.icons.rounded.WorkOutline
import androidx.compose.material.icons.rounded.FlightTakeoff
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import app.lumen.core.hub.LightView
import app.lumen.core.model.ColorMath
import app.lumen.core.model.LightKind
import app.lumen.core.model.LightState
import app.lumen.core.model.Rgb
import app.lumen.core.model.RoomIcon
import app.lumen.core.model.Scene
import app.lumen.core.model.SceneIcon

fun Rgb.toColor() = Color(r, g, b)

fun Color.toRgb() = Rgb((red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/** The colour a light is glowing, as drawn on screen. */
fun LightState.glow(): Color = ColorMath.displayColor(this).toColor()

/** Readable text on top of [background]. */
fun contentOn(background: Color): Color = if (background.luminance() > 0.45f) Color(0xFF1D1B16) else Color.White

/** Blends a light's colour into a surface so tiles stay calm even for saturated colours. */
fun tint(surface: Color, light: Color, amount: Float = 0.78f): Color = lerp(surface, light, amount)

val LightKind.icon: ImageVector
    get() = when (this) {
        LightKind.BULB -> Icons.Rounded.Lightbulb
        LightKind.STRIP -> Icons.Rounded.LinearScale
        LightKind.LAMP -> Icons.Rounded.Light
        LightKind.CEILING -> Icons.Rounded.LightMode
        LightKind.PLUG -> Icons.Rounded.Power
    }

val LightKind.label: String
    get() = when (this) {
        LightKind.BULB -> "Bulb"
        LightKind.STRIP -> "Light strip"
        LightKind.LAMP -> "Lamp"
        LightKind.CEILING -> "Ceiling / switch"
        LightKind.PLUG -> "Smart plug"
    }

val RoomIcon.icon: ImageVector
    get() = when (this) {
        RoomIcon.LIVING -> Icons.Rounded.Chair
        RoomIcon.BEDROOM -> Icons.Rounded.Bed
        RoomIcon.OFFICE -> Icons.Rounded.Computer
        RoomIcon.KITCHEN -> Icons.Rounded.Kitchen
        RoomIcon.BATH -> Icons.Rounded.Bathtub
        RoomIcon.DINING -> Icons.Rounded.TableRestaurant
        RoomIcon.HALL -> Icons.Rounded.DoorFront
        RoomIcon.OUTDOOR -> Icons.Rounded.Grass
        RoomIcon.KIDS -> Icons.Rounded.ChildCare
        RoomIcon.GARAGE -> Icons.Rounded.Garage
        RoomIcon.OTHER -> Icons.Rounded.Home
    }

val SceneIcon.icon: ImageVector
    get() = when (this) {
        SceneIcon.MOVIE -> Icons.Rounded.Movie
        SceneIcon.WORK -> Icons.Rounded.WorkOutline
        SceneIcon.RELAX -> Icons.Rounded.SelfImprovement
        SceneIcon.NIGHT -> Icons.Rounded.Bedtime
        SceneIcon.MORNING -> Icons.Rounded.WbTwilight
        SceneIcon.PARTY -> Icons.Rounded.Celebration
        SceneIcon.READ -> Icons.Rounded.MenuBook
        SceneIcon.DINNER -> Icons.Rounded.Restaurant
        SceneIcon.FOCUS -> Icons.Rounded.TrackChanges
        SceneIcon.AWAY -> Icons.Rounded.FlightTakeoff
    }

/** Colours for a scene card: what its lights will glow, or a calm night blue for "all off". */
fun Scene.palette(lights: List<LightView>): List<Color> {
    val colours = steps.filter { it.on }.mapNotNull { step ->
        step.color?.toColor()
            ?: step.kelvin?.let { ColorMath.kelvinToRgb(it).toColor() }
            ?: lights.firstOrNull { it.id == step.lightId }?.state?.glow()
    }.distinct()
    return when {
        colours.isEmpty() -> listOf(Color(0xFF2B2F4A), Color(0xFF4A3F6B))
        colours.size == 1 -> listOf(colours[0], lerp(colours[0], Color.Black, 0.25f))
        else -> colours.take(4)
    }
}
