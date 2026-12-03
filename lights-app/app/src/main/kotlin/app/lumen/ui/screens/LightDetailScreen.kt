package app.lumen.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import app.lumen.core.hub.LightView
import app.lumen.core.model.ColorMath
import app.lumen.core.model.ColorMode
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.LightCommand
import app.lumen.core.model.Rgb
import app.lumen.core.model.Room
import app.lumen.ui.components.ColorWheel
import app.lumen.ui.components.PillSlider
import app.lumen.ui.components.Swatch
import app.lumen.ui.components.contentOn
import app.lumen.ui.components.glow
import app.lumen.ui.components.icon
import app.lumen.ui.components.kelvinBrush
import app.lumen.ui.components.label
import app.lumen.ui.components.percentText
import app.lumen.ui.components.toColor
import kotlin.math.roundToInt

private val PRESETS = listOf(
    "#ff5a00", "#ff2d55", "#ff9f0a", "#ffd60a", "#30d158", "#64d2ff", "#0a84ff", "#5e5ce6", "#bf5af2", "#ff375f",
).map(Rgb::parse)

private val WHITE_PRESETS = listOf("Candle" to 2200, "Warm" to 2700, "Soft" to 3500, "Neutral" to 4500, "Daylight" to 5500, "Cool" to 6500)

class DetailActions(
    val command: (LightCommand) -> Unit,
    val rename: (String) -> Unit,
    val move: (String?) -> Unit,
    val remove: () -> Unit,
    val back: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LightDetailScreen(light: LightView, rooms: List<Room>, actions: DetailActions) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val st = light.state
    val caps = light.saved.capabilities
    val glow by animateColorAsState(st.glow(), label = "glow")
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var mode by remember(light.id) {
        mutableStateOf(if (caps.color && (st.mode == ColorMode.COLOR || !caps.whiteTemperature)) ColorMode.COLOR else ColorMode.WHITE)
    }

    Scaffold(
        containerColor = scheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(light.name) },
                navigationIcon = {
                    IconButton(onClick = actions.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                },
                actions = {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text("Move to room") }, leadingIcon = { Icon(Icons.Rounded.DriveFileMove, null) }, onClick = { menu = false; moving = true })
                        DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = { menu = false; confirmRemove = true })
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
        ) {
            // The glow: a soft halo in the light's colour that breathes while it's on.
            val pulse = rememberInfiniteTransition(label = "pulse")
            val breathe by pulse.animateFloat(0.92f, 1f, infiniteRepeatable(tween(2600), RepeatMode.Reverse), label = "breathe")
            val intensity by animateFloatAsState(if (st.on && light.online) 0.25f + 0.75f * st.brightness / 100f else 0f, label = "intensity")
            Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2f * breathe
                    drawCircle(
                        Brush.radialGradient(
                            listOf(glow.copy(alpha = 0.85f * intensity), glow.copy(alpha = 0.35f * intensity), Color.Transparent),
                            center, r,
                        ),
                        r, center,
                    )
                }
                FilledIconToggleButton(
                    checked = st.on,
                    onCheckedChange = {
                        haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                        actions.command(LightCommand.Power(it))
                    },
                    modifier = Modifier.size(112.dp),
                    shapes = IconButtonDefaults.toggleableShapes(),
                    colors = IconButtonDefaults.filledIconToggleButtonColors(
                        containerColor = scheme.surfaceContainerHighest,
                        checkedContainerColor = glow,
                        checkedContentColor = contentOn(glow),
                    ),
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew, if (st.on) "Turn off" else "Turn on", Modifier.size(44.dp))
                }
            }
            Text(
                when {
                    !light.online -> "Offline" + (light.error?.let { " · $it" } ?: "")
                    !st.on -> "Off"
                    st.mode == ColorMode.WHITE && caps.whiteTemperature -> "On · ${st.kelvin} K"
                    else -> "On"
                },
                style = MaterialTheme.typography.titleMedium,
                color = if (light.online) scheme.onSurfaceVariant else scheme.error,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(24.dp))

            if (caps.dimmable) {
                PillSlider(
                    value = st.brightness / 100f,
                    onChange = { actions.command(LightCommand.Brightness((it * 100).roundToInt().coerceIn(1, 100))) },
                    fill = if (st.on) glow else scheme.primary,
                    icon = Icons.Rounded.WbSunny,
                    label = "Brightness",
                    valueText = percentText(st.brightness / 100f),
                )
                Spacer(Modifier.height(20.dp))
            }

            if (caps.color && caps.whiteTemperature) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(ColorMode.COLOR to "Colour", ColorMode.WHITE to "White").forEachIndexed { i, (m, label) ->
                        SegmentedButton(
                            selected = mode == m,
                            onClick = { mode = m },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) { Text(label) }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }

            val enterSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            val exitSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            AnimatedContent(
                targetState = if (caps.color && mode == ColorMode.COLOR) ColorMode.COLOR else if (caps.whiteTemperature) ColorMode.WHITE else null,
                transitionSpec = { fadeIn(enterSpec) togetherWith fadeOut(exitSpec) },
                label = "mode",
            ) { m ->
                when (m) {
                    ColorMode.COLOR -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        ColorWheel(
                            color = if (st.mode == ColorMode.COLOR) st.color else Rgb.WHITE,
                            onChange = { actions.command(LightCommand.Color(it)) },
                            modifier = Modifier.fillMaxWidth(0.82f).aspectRatio(1f),
                        )
                        Spacer(Modifier.height(20.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            PRESETS.forEach { c ->
                                Swatch(c.toColor(), selected = st.mode == ColorMode.COLOR && st.color == c, onClick = { actions.command(LightCommand.Color(c)) })
                            }
                        }
                    }
                    ColorMode.WHITE -> Column {
                        val min = caps.minKelvin ?: 2700
                        val max = caps.maxKelvin ?: 6500
                        val k = st.kelvin.coerceIn(min, max)
                        PillSlider(
                            value = (k - min).toFloat() / (max - min).coerceAtLeast(1),
                            onChange = { actions.command(LightCommand.Temperature((min + it * (max - min)).roundToInt() / 50 * 50)) },
                            track = kelvinBrush(min, max),
                            label = "Warmth",
                            valueText = "$k K",
                        )
                        Spacer(Modifier.height(14.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            WHITE_PRESETS.filter { it.second in min..max }.forEach { (name, kelvin) ->
                                SuggestionChip(
                                    onClick = { actions.command(LightCommand.Temperature(kelvin)) },
                                    label = { Text(name) },
                                    icon = {
                                        Canvas(Modifier.size(14.dp)) { drawCircle(ColorMath.kelvinToRgb(kelvin).toColor()) }
                                    },
                                )
                            }
                        }
                    }
                    null -> Spacer(Modifier.height(0.dp))
                }
            }

            Spacer(Modifier.height(28.dp))
            DeviceInfo(light, rooms)
            Spacer(Modifier.height(24.dp))
        }
    }

    if (renaming) {
        var name by remember { mutableStateOf(light.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename light") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { actions.rename(name); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (moving) {
        AlertDialog(
            onDismissRequest = { moving = false },
            title = { Text("Move to room") },
            text = {
                Column {
                    (listOf<Room?>(null) + rooms).forEach { r ->
                        ListItem(
                            headlineContent = { Text(r?.name ?: "No room") },
                            leadingContent = { RadioButton(selected = light.saved.roomId == r?.id, onClick = null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.fillMaxWidth().clickable { actions.move(r?.id); moving = false },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { moving = false }) { Text("Close") } },
        )
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${light.name}?") },
            text = { Text("It disappears from Lumen and its scenes. The light itself isn't reset; you can add it again by searching.") },
            confirmButton = { TextButton(onClick = { confirmRemove = false; actions.remove() }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DeviceInfo(light: LightView, rooms: List<Room>) {
    val scheme = MaterialTheme.colorScheme
    val ref = light.saved.ref
    val rows = buildList {
        add("Type" to light.saved.kind.label)
        add("Brand" to ref.brand.label + (light.saved.model?.let { " · $it" } ?: ""))
        add("Room" to (rooms.firstOrNull { it.id == light.saved.roomId }?.name ?: "No room"))
        when (ref) {
            is DeviceRef.Govee -> add("Connection" to (ref.lanIp?.let { "Wi-Fi (LAN) · $it" } ?: "Govee cloud"))
            is DeviceRef.TpLink -> add(
                "Connection" to "Wi-Fi · ${ref.host}" + when (ref.transport) {
                    "klap" -> " · KLAP"
                    "aes" -> " · AES"
                    "xor" -> " · legacy"
                    else -> ""
                },
            )
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Text("About this light", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        androidx.compose.material3.Surface(shape = RoundedCornerShape(24.dp), color = scheme.surfaceContainer) {
            Column(Modifier.padding(vertical = 6.dp)) {
                rows.forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                        Text(k, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, modifier = Modifier.weight(0.4f))
                        Text(v, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, modifier = Modifier.weight(0.6f))
                    }
                }
            }
        }
    }
}
