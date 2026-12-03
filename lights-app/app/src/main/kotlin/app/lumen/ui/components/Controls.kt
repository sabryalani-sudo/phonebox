package app.lumen.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lumen.core.model.ColorMath
import app.lumen.core.model.Rgb
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A tall, finger-sized slider in the Material 3 Expressive style: the whole pill is the touch target,
 * the fill follows the finger, and haptics tick every 10%. [onChange] fires while dragging (the hub
 * coalesces the values), [onChangeFinished] when the finger lifts.
 */
@Composable
fun PillSlider(
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 72.dp,
    track: Brush? = null,
    fill: Color = MaterialTheme.colorScheme.primary,
    icon: ImageVector? = null,
    label: String,
    valueText: String,
    enabled: Boolean = true,
    onChangeFinished: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    var dragging by remember { mutableStateOf(false) }
    var local by remember { mutableFloatStateOf(value) }
    val shown = if (dragging) local else value
    val animated by animateFloatAsState(shown, label = "pill")
    val onChangeState by rememberUpdatedState(onChange)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val shape = RoundedCornerShape(height / 2.6f)

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(trackColor)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
                setProgress { v -> onChangeState(v.coerceIn(0f, 1f)); true }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                fun at(x: Float) = (x / size.width).coerceIn(0f, 1f)
                var lastTick = -1
                detectHorizontalDragGestures(
                    onDragStart = { o ->
                        dragging = true
                        local = at(o.x)
                        lastTick = (local * 10).toInt()
                        onChangeState(local)
                    },
                    onDragEnd = { dragging = false; onChangeFinished() },
                    onDragCancel = { dragging = false; onChangeFinished() },
                ) { change, _ ->
                    local = at(change.position.x)
                    val tick = (local * 10).toInt()
                    if (tick != lastTick) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                        lastTick = tick
                    }
                    onChangeState(local)
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { o ->
                    onChangeState((o.x / size.width).coerceIn(0f, 1f))
                    onChangeFinished()
                }
            },
    ) {
        if (track != null) {
            Box(Modifier.fillMaxSize().background(track))
        } else {
            val minFill = height * 0.9f
            val w = minFill + (maxWidth - minFill) * animated
            Box(Modifier.width(w).fillMaxHeight().clip(shape).background(fill))
        }
        val content = if (track != null) Color.White else if (animated > 0.5f) contentOn(fill) else MaterialTheme.colorScheme.onSurface
        Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, tint = if (track != null) Color.White else contentOn(fill), modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(12.dp))
            }
            Text(label, style = MaterialTheme.typography.titleMedium, color = content)
            Spacer(Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.titleMedium, color = content)
        }
        if (track != null) {
            // A thumb ring for gradient tracks, where the fill can't show the value.
            val x = (maxWidth - 20.dp) * animated + 10.dp
            Box(
                Modifier
                    .padding(start = x - 6.dp)
                    .align(Alignment.CenterStart)
                    .width(12.dp)
                    .fillMaxHeight(0.62f)
                    .shadow(4.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color.White),
            )
        }
    }
}

/** Warm-to-cool track for white light. */
fun kelvinBrush(min: Int, max: Int): Brush =
    Brush.horizontalGradient((0..6).map { i -> ColorMath.kelvinToRgb(min + (max - min) * i / 6).toColor() }.map { lerpForTrack(it) })

private fun lerpForTrack(c: Color) = androidx.compose.ui.graphics.lerp(c, Color(0xFF8C6A3F), 0.18f)

/**
 * Hue and saturation picker: a colour disc where the angle is the hue and the distance from the
 * centre is the saturation. Brightness stays on its own slider, like the lights themselves.
 */
@Composable
fun ColorWheel(
    color: Rgb,
    onChange: (Rgb) -> Unit,
    modifier: Modifier = Modifier,
    onChangeFinished: () -> Unit = {},
) {
    val hsv = remember(color) { ColorMath.rgbToHsv(color) }
    var dragging by remember { mutableStateOf<Offset?>(null) }
    val onChangeState by rememberUpdatedState(onChange)
    val haptics = LocalHapticFeedback.current
    val ring = MaterialTheme.colorScheme.surface

    Canvas(
        modifier
            .semantics { contentDescription = "Colour wheel" }
            .pointerInput(Unit) {
                fun pick(p: Offset): Rgb {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val r = min(size.width, size.height) / 2f
                    val dx = p.x - c.x
                    val dy = p.y - c.y
                    val hue = ((Math.toDegrees(atan2(dy, dx).toDouble()) + 360) % 360).toFloat()
                    val sat = (hypot(dx, dy) / r).coerceIn(0f, 1f)
                    return ColorMath.hsvToRgb(hue, sat, 1f)
                }
                detectDragGestures(
                    onDragStart = { o -> dragging = o; onChangeState(pick(o)) },
                    onDragEnd = { dragging = null; onChangeFinished() },
                    onDragCancel = { dragging = null; onChangeFinished() },
                ) { change, _ ->
                    dragging = change.position
                    onChangeState(pick(change.position))
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { o ->
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val r = min(size.width, size.height) / 2f
                    val hue = ((Math.toDegrees(atan2(o.y - c.y, o.x - c.x).toDouble()) + 360) % 360).toFloat()
                    val sat = (hypot(o.x - c.x, o.y - c.y) / r).coerceIn(0f, 1f)
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onChangeState(ColorMath.hsvToRgb(hue, sat, 1f))
                    onChangeFinished()
                }
            },
    ) {
        val r = size.minDimension / 2f
        val c = center
        val hues = (0..12).map { i -> ColorMath.hsvToRgb(i * 30f, 1f, 1f).toColor() }
        drawCircle(Brush.sweepGradient(hues, c), r, c)
        drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), c, r), r, c)
        // thumb
        val angle = Math.toRadians(hsv.hue.toDouble())
        val dist = r * (hsv.saturation / 100f)
        val t = Offset(c.x + (cos(angle) * dist).toFloat(), c.y + (sin(angle) * dist).toFloat())
        val thumbR = if (dragging != null) 22.dp.toPx() else 16.dp.toPx()
        drawCircle(Color.Black.copy(alpha = 0.18f), thumbR + 3.dp.toPx(), t + Offset(0f, 2.dp.toPx()))
        drawCircle(ring, thumbR + 3.dp.toPx(), t)
        drawCircle(color.toColor(), thumbR, t)
        drawCircle(Color.White.copy(alpha = 0.6f), thumbR, t, style = Stroke(1.dp.toPx()))
    }
}

/** A round colour swatch; [selected] draws a ring. */
@Composable
fun Swatch(color: Color, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val ring = MaterialTheme.colorScheme.onSurface
    val scale by animateFloatAsState(if (selected) 1f else 0.82f, label = "swatch")
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .then(if (selected) Modifier.border(2.dp, ring, CircleShape) else Modifier)
            .clickable(onClick = onClick)
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size * scale - 8.dp).clip(CircleShape).background(color))
    }
}

fun percentText(v: Float) = "${(v * 100).roundToInt().coerceIn(1, 100)}%"
