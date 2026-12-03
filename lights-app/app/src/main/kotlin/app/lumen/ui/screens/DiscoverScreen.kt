package app.lumen.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lumen.core.DiscoveryResult
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.Discovered
import app.lumen.core.model.Room
import app.lumen.ui.components.icon

/**
 * Searches every brand at once and lets the user pick what to add. Lights that are already added
 * are shown ticked and greyed; adding them again just refreshes their address.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DiscoverScreen(
    existingIds: Set<String>,
    rooms: List<Room>,
    search: suspend () -> DiscoveryResult,
    onAdd: (List<Discovered>, String?) -> Unit,
    onBack: () -> Unit,
) {
    var result by remember { mutableStateOf<DiscoveryResult?>(null) }
    var run by remember { mutableIntStateOf(0) }
    val chosen = remember { mutableStateListOf<String>() }
    var roomId by remember { mutableStateOf<String?>(null) }
    var roomMenu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(run) {
        result = null
        val r = search()
        chosen.clear()
        chosen.addAll(r.found.map { it.ref.key }.filter { it !in existingIds })
        result = r
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Find lights") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { run++ }, enabled = result != null) { Icon(Icons.Rounded.Refresh, "Search again") }
                },
            )
        },
        bottomBar = {
            val r = result
            if (r != null && r.found.isNotEmpty()) {
                Surface(color = scheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            OutlinedButton(onClick = { roomMenu = true }) {
                                Text("Room: " + (rooms.firstOrNull { it.id == roomId }?.name ?: "None"))
                            }
                            DropdownMenu(expanded = roomMenu, onDismissRequest = { roomMenu = false }) {
                                DropdownMenuItem(text = { Text("None") }, onClick = { roomId = null; roomMenu = false })
                                rooms.forEach { rm ->
                                    DropdownMenuItem(
                                        text = { Text(rm.name) },
                                        leadingIcon = { Icon(rm.icon.icon, null) },
                                        onClick = { roomId = rm.id; roomMenu = false },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        val n = chosen.count { it !in existingIds }
                        Button(
                            onClick = { onAdd(r.found.filter { it.ref.key in chosen }, roomId) },
                            enabled = chosen.isNotEmpty(),
                        ) { Text(if (n == 0) "Update" else "Add $n") }
                    }
                }
            }
        },
    ) { padding ->
        AnimatedContent(result, label = "discover", modifier = Modifier.padding(padding)) { r ->
            if (r == null) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    ContainedLoadingIndicator(Modifier.size(96.dp))
                    Spacer(Modifier.height(24.dp))
                    Text("Looking for lights…", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Searching your Wi-Fi and your Govee account",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (r.problems.isNotEmpty()) {
                        item {
                            Surface(shape = RoundedCornerShape(20.dp), color = scheme.secondaryContainer) {
                                Row(Modifier.padding(16.dp)) {
                                    Icon(Icons.Rounded.Info, null, tint = scheme.onSecondaryContainer)
                                    Spacer(Modifier.width(12.dp))
                                    Text(r.problems.joinToString("\n"), style = MaterialTheme.typography.bodyMedium, color = scheme.onSecondaryContainer)
                                }
                            }
                        }
                    }
                    if (r.found.isEmpty()) {
                        item {
                            Text(
                                "Nothing found. Check that the phone is on the same Wi-Fi as your lights, and that your keys are saved in Settings.",
                                style = MaterialTheme.typography.bodyLarge,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                            )
                        }
                    }
                    items(r.found, key = { it.ref.key }) { d ->
                        val added = d.ref.key in existingIds
                        val checked = d.ref.key in chosen
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = if (checked) scheme.secondaryContainer else scheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).clickable {
                                if (checked) chosen -= d.ref.key else chosen += d.ref.key
                            },
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked, { if (it) chosen += d.ref.key else chosen -= d.ref.key })
                                Box(
                                    Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(scheme.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center,
                                ) { Icon(d.kind.icon, null, tint = scheme.onSurfaceVariant) }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(d.name, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        listOfNotNull(
                                            d.ref.brand.label,
                                            d.model,
                                            when (val ref = d.ref) {
                                                is DeviceRef.Govee -> if (ref.lanIp != null) "LAN ${ref.lanIp}" else "cloud"
                                                is DeviceRef.TpLink -> ref.host
                                            },
                                            if (added) "already added" else null,
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
