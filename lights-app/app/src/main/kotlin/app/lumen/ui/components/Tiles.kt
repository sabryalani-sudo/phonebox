package app.lumen.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lumen.core.hub.LightView
import app.lumen.core.hub.RoomView
import app.lumen.core.model.Scene
import kotlin.math.roundToInt

/**
 * A light as a tile, in the spirit of Android's own device controls:
 * tap to switch, slide sideways to dim, long-press for everything else.
 * The fill shows brightness and glows in the light's actual colour.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LightTile(
    light: LightView,
    onToggle: () -> Unit,
    onBrightness: (Int) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val st = light.state
    val on = st.on && light.online
    val dimmable = light.saved.capabilities.dimmable

    var pressed by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf<Float?>(null) }
    val level = dragValue ?: if (dimmable) st.brightness / 100f else 1f
    val fillFraction by animateFloatAsState(if (on || dragValue != null) level else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "fill")
    val corner by animateDpAsState(if (pressed) 18.dp else 30.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner")
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "scale")
    val base = scheme.surfaceContainerHigh
    val glow by animateColorAsState(tint(base, st.glow()), label = "glow")
    val textColor = if (on && fillFraction > 0.55f) contentOn(glow) else scheme.onSurface
    val subColor = if (on && fillFraction > 0.55f) textColor.copy(alpha = 0.78f) else scheme.onSurfaceVariant
    val shape = RoundedCornerShape(corner)
    val onToggleState by rememberUpdatedState(onToggle)
    val onBrightnessState by rememberUpdatedState(onBrightness)
    val onOpenState by rememberUpdatedState(onOpen)
    val latest by rememberUpdatedState(st)

    val status = when {
        !light.online -> "Offline"
        dragValue != null -> "${(level * 100).roundToInt().coerceIn(1, 100)}%"
        !st.on -> "Off"
        dimmable -> "${st.brightness}%"
        else -> "On"
    }

    BoxWithConstraints(
        modifier
            .height(112.dp)
            .scale(scale)
            .clip(shape)
            .background(base)
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                contentDescription = light.name
                stateDescription = status
                onLongClick("More controls") { onOpenState(); true }
            }
            .pointerInput(light.id) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        haptics.performHapticFeedback(if (latest.on) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                        onToggleState()
                    },
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onOpenState()
                    },
                )
            }
            .pointerInput(light.id, dimmable) {
                if (!dimmable) return@pointerInput
                var start = 0f
                var acc = 0f
                var lastTick = -1
                detectHorizontalDragGestures(
                    onDragStart = {
                        start = if (latest.on) latest.brightness / 100f else 0f
                        acc = 0f
                        dragValue = start
                    },
                    onDragEnd = {
                        dragValue?.let { onBrightnessState((it * 100).roundToInt().coerceIn(1, 100)) }
                        dragValue = null
                    },
                    onDragCancel = { dragValue = null },
                ) { change, dx ->
                    change.consume()
                    acc += dx
                    val v = (start + acc / size.width).coerceIn(0.01f, 1f)
                    dragValue = v
                    val tick = (v * 10).toInt()
                    if (tick != lastTick) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                        lastTick = tick
                    }
                    onBrightnessState((v * 100).roundToInt().coerceIn(1, 100))
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .width(maxWidth * fillFraction)
                .background(Brush.horizontalGradient(listOf(glow, tint(glow, st.glow(), 0.35f)))),
        )
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
            val iconBg = if (on) Color.White.copy(alpha = 0.35f) else scheme.surfaceContainerHighest
            Box(Modifier.size(40.dp).clip(CircleShape).background(iconBg), contentAlignment = Alignment.Center) {
                Icon(
                    if (light.online) light.saved.kind.icon else Icons.Rounded.CloudOff,
                    contentDescription = null,
                    tint = if (on) textColor else scheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column {
                Text(light.name, style = MaterialTheme.typography.titleMedium, color = textColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status, style = MaterialTheme.typography.bodyMedium, color = subColor, maxLines = 1)
            }
        }
    }
}

/** Room title with its icon, how many lights are on, and a switch for the whole room. */
@Composable
fun RoomHeader(room: RoomView, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(14.dp))
                .background(if (room.anyOn) scheme.primaryContainer else scheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                room.room?.icon?.icon ?: app.lumen.core.model.RoomIcon.OTHER.icon, null,
                tint = if (room.anyOn) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(room.name, style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
            Text(
                when {
                    room.lights.isEmpty() -> "No lights yet"
                    room.onCount == 0 -> "All off"
                    room.onCount == room.lights.size -> "All on"
                    else -> "${room.onCount} of ${room.lights.size} on"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        if (room.lights.isNotEmpty()) {
            Switch(checked = room.anyOn, onCheckedChange = onToggle)
        }
    }
}

/** A scene as a glowing card. The icon sits in one of Material's expressive shapes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SceneCard(
    scene: Scene,
    colors: List<Color>,
    active: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    val haptics = LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "scene")
    val shapes = listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny, MaterialShapes.Clover4Leaf, MaterialShapes.Flower, MaterialShapes.SoftBurst, MaterialShapes.Pill)
    val iconShape = shapes[(scene.icon.ordinal) % shapes.size].toShape()
    val text = contentOn(colors.first())
    val brush = Brush.linearGradient(colors.ifEmpty { listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary) })
    val shape = RoundedCornerShape(if (large) 32.dp else 28.dp)
    Box(
        modifier
            .scale(scale)
            .clip(shape)
            .background(brush)
            .then(if (active) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Scene ${scene.name}"
                if (active) stateDescription = "Active"
            }
            .pointerInput(scene.id) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onClick()
                    },
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    },
                )
            }
            .padding(if (large) 18.dp else 14.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(if (large) 48.dp else 40.dp).clip(iconShape).background(Color.White.copy(alpha = 0.32f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(scene.icon.icon, null, tint = text, modifier = Modifier.size(if (large) 26.dp else 22.dp))
                }
                Spacer(Modifier.weight(1f))
                if (active) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(text), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Check, null, tint = colors.first(), modifier = Modifier.size(16.dp))
                    }
                }
            }
            Column {
                Text(
                    scene.name,
                    style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    color = text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (large) {
                    val on = scene.steps.count { it.on }
                    Text(
                        if (on == 0) "Turns ${scene.steps.size} lights off" else "$on light${if (on == 1) "" else "s"}",
                        style = MaterialTheme.typography.bodyMedium, color = text.copy(alpha = 0.8f),
                    )
                }
            }
        }
    }
}

/** A friendly empty state with an expressive shape behind the icon. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EmptyArt(icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.size(140.dp).clip(MaterialShapes.Cookie12Sided.toShape()).background(scheme.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(64.dp))
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp),
    )
}
