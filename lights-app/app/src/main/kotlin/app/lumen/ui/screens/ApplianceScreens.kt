package app.lumen.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DoorFront
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lumen.core.appliance.ApplianceView
import app.lumen.core.appliance.OperationState
import app.lumen.core.appliance.ProgramOption
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** A simple dishwasher glyph: Material's icon set has none. */
val DishwasherIcon: ImageVector by lazy {
    ImageVector.Builder("Dishwasher", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(6f, 2.5f); lineTo(18f, 2.5f)
            quadTo(20f, 2.5f, 20f, 4.5f); lineTo(20f, 19.5f)
            quadTo(20f, 21.5f, 18f, 21.5f); lineTo(6f, 21.5f)
            quadTo(4f, 21.5f, 4f, 19.5f); lineTo(4f, 4.5f)
            quadTo(4f, 2.5f, 6f, 2.5f); close()
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(7f, 4.8f); lineTo(9f, 4.8f)
        }
        path(fill = SolidColor(Color.Black)) {
            // the round window
            moveTo(12f, 9.5f)
            arcTo(4.5f, 4.5f, 0f, true, true, 11.99f, 9.5f)
            close()
        }
    }.build()
}

private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600 + 59) / 60
    return when {
        h > 0 && m >= 60 -> "${h + 1} h"
        h > 0 -> "$h h ${m} min"
        else -> "$m min"
    }
}

fun ApplianceView.summary(): String {
    val s = status
    if (!online) return "Offline"
    val program = programName(s.activeProgram ?: s.selectedProgram)
    return when (s.operation) {
        OperationState.RUN -> listOfNotNull(program, s.remainingSeconds?.let { formatDuration(it) + " left" }).joinToString(" · ").ifEmpty { "Running" }
        OperationState.DELAYED_START -> "Starts in " + (s.startInSeconds?.let(::formatDuration) ?: "a while")
        OperationState.FINISHED -> "Finished" + (program?.let { " · $it" } ?: "")
        OperationState.READY -> if (program != null) "Ready · $program" else "Ready"
        OperationState.UNKNOWN -> if (s.power == false) "Off" else "Connected"
        else -> s.operation.label
    }
}

/** The dishwasher (or any Home Connect appliance) as a wide card on the home screen. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ApplianceCard(appliance: ApplianceView, onOpen: () -> Unit, onPower: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val s = appliance.status
    val running = s.operation.busy
    val active = running || s.operation == OperationState.FINISHED
    val container = if (running) scheme.tertiaryContainer else scheme.surfaceContainerHigh
    val content = if (running) scheme.onTertiaryContainer else scheme.onSurface
    Surface(onClick = onOpen, shape = RoundedCornerShape(30.dp), color = container, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(MaterialShapes.Cookie6Sided.toShape())
                        .background(if (active) scheme.tertiary else scheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (appliance.online) DishwasherIcon else Icons.Rounded.CloudOff, null,
                        tint = if (active) scheme.onTertiary else scheme.onSurfaceVariant, modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(appliance.appliance.name, style = MaterialTheme.typography.titleMedium, color = content)
                    Text(appliance.summary(), style = MaterialTheme.typography.bodyMedium, color = content.copy(alpha = 0.8f))
                }
                if (appliance.online && s.power != null && !running) {
                    Switch(s.power == true, onPower, enabled = !appliance.pending)
                }
            }
            AnimatedVisibility(running && s.progressPercent != null) {
                val p by animateFloatAsState((s.progressPercent ?: 0) / 100f, label = "progress")
                LinearWavyProgressIndicator(
                    progress = { p },
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                    color = scheme.tertiary,
                )
            }
            if (s.alerts.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                s.alerts.values.forEach { a ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        Icon(Icons.Rounded.WarningAmber, null, tint = scheme.error, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(a, style = MaterialTheme.typography.bodySmall, color = content)
                    }
                }
            }
        }
    }
}

class ApplianceActions(
    val power: (Boolean) -> Unit,
    val select: (String, Map<String, JsonElement>) -> Unit,
    val start: (String, Map<String, JsonElement>) -> Unit,
    val stop: () -> Unit,
    val loadProgram: suspend (String) -> app.lumen.core.appliance.Program?,
    val dismissAlert: (String) -> Unit,
    val back: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun ApplianceDetailScreen(appliance: ApplianceView, actions: ApplianceActions) {
    val scheme = MaterialTheme.colorScheme
    val s = appliance.status
    val running = s.operation.busy
    var chosen by remember(appliance.haId) { mutableStateOf(s.activeProgram ?: s.selectedProgram ?: appliance.programs.firstOrNull()?.key) }
    val optionValues = remember(appliance.haId, chosen) { mutableStateMapOf<String, JsonElement>() }
    val details = chosen?.let { appliance.details[it] }

    LaunchedEffect(chosen) {
        chosen?.let { actions.loadProgram(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(appliance.appliance.name) },
                navigationIcon = { IconButton(onClick = actions.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            )
        },
        bottomBar = {
            Surface(color = scheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (running) {
                        Button(
                            onClick = actions.stop,
                            colors = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError),
                            modifier = Modifier.weight(1f).height(56.dp),
                            enabled = !appliance.pending,
                        ) {
                            Icon(Icons.Rounded.Stop, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Stop program")
                        }
                    } else {
                        OutlinedButton(
                            onClick = { chosen?.let { actions.select(it, optionValues.toMap()) } },
                            enabled = chosen != null && appliance.online && !appliance.pending,
                            modifier = Modifier.height(56.dp),
                        ) { Text("Select") }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = { chosen?.let { actions.start(it, optionValues.toMap()) } },
                            enabled = chosen != null && appliance.online && !appliance.pending && s.remoteStartAllowed,
                            modifier = Modifier.weight(1f).height(56.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Start")
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            // Hero: a wavy ring with the time left while running.
            Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                val progress by animateFloatAsState((s.progressPercent ?: 0) / 100f, label = "ring")
                when {
                    appliance.pending && !running -> LoadingIndicator(Modifier.size(96.dp))
                    running || s.operation == OperationState.FINISHED -> CircularWavyProgressIndicator(
                        progress = { if (s.operation == OperationState.FINISHED) 1f else progress },
                        modifier = Modifier.size(200.dp),
                        color = scheme.tertiary,
                    )
                    else -> Box(
                        Modifier.size(176.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(scheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) { Icon(DishwasherIcon, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(72.dp)) }
                }
                if (running || s.operation == OperationState.FINISHED) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            when {
                                s.operation == OperationState.FINISHED -> "Done"
                                s.remainingSeconds != null -> formatDuration(s.remainingSeconds!!)
                                else -> s.operation.label
                            },
                            style = MaterialTheme.typography.displaySmall,
                        )
                        Text(appliance.programName(s.activeProgram) ?: "", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                    }
                }
            }
            Text(
                appliance.summary(),
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                StatusChip(Icons.Rounded.DoorFront, if (s.doorOpen == true) "Door open" else "Door closed", warn = s.doorOpen == true)
                StatusChip(
                    Icons.Rounded.SettingsRemote,
                    if (s.remoteStartAllowed) "Remote start on" else "Remote start off",
                    warn = !s.remoteStartAllowed && !running,
                )
                if (!appliance.online) StatusChip(Icons.Rounded.CloudOff, "Offline", warn = true)
            }

            s.alerts.forEach { (key, text) ->
                Spacer(Modifier.height(10.dp))
                Surface(shape = RoundedCornerShape(20.dp), color = scheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.WarningAmber, null, tint = scheme.onErrorContainer)
                        Spacer(Modifier.width(12.dp))
                        Text(text, color = scheme.onErrorContainer, modifier = Modifier.weight(1f))
                        IconButton(onClick = { actions.dismissAlert(key) }) { Icon(Icons.Rounded.Close, "Dismiss", tint = scheme.onErrorContainer) }
                    }
                }
            }

            if (!s.remoteStartAllowed && !running && appliance.online) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "To start from your phone, press Remote Start on the dishwasher. Siemens requires this each time, for safety.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Power", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                FilledIconToggleButton(
                    checked = s.power == true,
                    onCheckedChange = actions.power,
                    enabled = appliance.online && !running && !appliance.pending,
                    shapes = IconButtonDefaults.toggleableShapes(),
                ) { Icon(Icons.Rounded.PowerSettingsNew, if (s.power == true) "Turn off" else "Turn on") }
            }

            if (appliance.programs.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("Program", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    appliance.programs.forEach { p ->
                        FilterChip(
                            selected = chosen == p.key,
                            onClick = { if (!running) chosen = p.key },
                            label = { Text(p.name) },
                            enabled = !running,
                            leadingIcon = if (chosen == p.key) ({ Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp)) }) else null,
                        )
                    }
                }
            }

            val options = details?.options.orEmpty().filter { it.isBoolean || it.allowedValues.isNotEmpty() }
            if (options.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("Options", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                options.forEach { o ->
                    OptionRow(
                        option = o,
                        value = optionValues[o.key] ?: s.options[o.key] ?: o.default,
                        enabled = !running,
                        onChange = { optionValues[o.key] = it },
                    )
                }
            } else if (chosen != null && details == null && appliance.online) {
                Spacer(Modifier.height(16.dp))
                LoadingIndicator(Modifier.size(40.dp).align(Alignment.CenterHorizontally))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StatusChip(icon: ImageVector, text: String, warn: Boolean) {
    val scheme = MaterialTheme.colorScheme
    AssistChip(
        onClick = {},
        label = { Text(text) },
        leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (warn) scheme.secondaryContainer else Color.Transparent,
            leadingIconContentColor = if (warn) scheme.onSecondaryContainer else scheme.primary,
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionRow(option: ProgramOption, value: JsonElement?, enabled: Boolean, onChange: (JsonElement) -> Unit) {
    if (option.isBoolean) {
        val on = (value as? JsonPrimitive)?.booleanOrNull == true
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled) { onChange(JsonPrimitive(!on)) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(option.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(on, { onChange(JsonPrimitive(it)) }, enabled = enabled)
        }
    } else {
        val current = (value as? JsonPrimitive)?.contentOrNull
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(option.name, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                option.allowedValues.forEachIndexed { i, v ->
                    FilterChip(
                        selected = current == v,
                        onClick = { onChange(JsonPrimitive(v)) },
                        enabled = enabled,
                        label = { Text(option.allowedNames.getOrNull(i) ?: app.lumen.core.appliance.ApplianceStatus.pretty(v)) },
                    )
                }
            }
        }
    }
}

/** Sign-in card content while the device-flow code is waiting for approval. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DeviceCodePanel(userCode: String, url: String, onOpen: () -> Unit, onCancel: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Approve this code in your browser", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(10.dp))
        Surface(shape = RoundedCornerShape(16.dp), color = scheme.primaryContainer) {
            Text(
                userCode,
                style = MaterialTheme.typography.headlineMedium,
                color = scheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(url, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator(Modifier.size(32.dp))
            Spacer(Modifier.width(12.dp))
            Button(onClick = onOpen) { Text("Open sign-in page") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}
