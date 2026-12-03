package app.lumen.ui.screens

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lumen.core.hub.HubState
import app.lumen.core.hub.LightView
import app.lumen.core.model.SceneIcon
import app.lumen.ui.components.EmptyArt
import app.lumen.ui.components.SceneCard
import app.lumen.ui.components.glow
import app.lumen.ui.components.icon
import app.lumen.ui.components.palette

@Composable
fun ScenesScreen(state: HubState, onApply: (String) -> Unit, onEdit: (String?) -> Unit, contentPadding: PaddingValues) {
    if (state.scenes.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(contentPadding).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            EmptyArt(Icons.Rounded.AutoAwesome)
            Spacer(Modifier.height(24.dp))
            Text("No scenes yet", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "Set your lights the way you like them, then save that as a scene to bring it back with one tap.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = { onEdit(null) }, enabled = state.lights.isNotEmpty()) { Text("Save current lights as a scene") }
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(160.dp),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 96.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                "Tap to set the mood. Long-press to edit.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
        items(state.scenes, key = { it.id }) { s ->
            SceneCard(
                scene = s,
                colors = remember(s, state.lights.size) { s.palette(state.lights) },
                active = state.activeSceneId == s.id,
                onClick = { onApply(s.id) },
                onLongClick = { onEdit(s.id) },
                large = true,
                modifier = Modifier.fillMaxWidth().height(150.dp),
            )
        }
    }
}

/**
 * Create or edit a scene. A scene stores what the chosen lights are doing right now, which is the
 * quickest way to make one: set the lights, then save.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SceneEditorSheet(
    state: HubState,
    sceneId: String?,
    onSave: (name: String, icon: SceneIcon, lightIds: List<String>) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val existing = state.scenes.firstOrNull { it.id == sceneId }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var icon by remember { mutableStateOf(existing?.icon ?: SceneIcon.RELAX) }
    val chosen = remember {
        mutableStateListOf<String>().apply {
            addAll(existing?.steps?.map { it.lightId } ?: state.lights.filter { it.state.on }.map { it.id }.ifEmpty { state.lights.map { it.id } })
        }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scheme = MaterialTheme.colorScheme

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding()) {
            Text(if (existing == null) "New scene" else "Edit scene", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                "Saves how the chosen lights look right now: on or off, brightness and colour.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SceneIcon.entries) { i ->
                    val selected = i == icon
                    Box(
                        Modifier.size(52.dp)
                            .clip(if (selected) MaterialShapes.Cookie7Sided.toShape() else CircleShape)
                            .background(if (selected) scheme.primary else scheme.surfaceContainerHigh)
                            .clickable { icon = i },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(i.icon, i.name.lowercase(), tint = if (selected) scheme.onPrimary else scheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Lights in this scene", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            state.lights.forEach { l -> LightPickRow(l, l.id in chosen) { if (it) chosen += l.id else chosen -= l.id } }
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (existing != null) TextButton(onClick = onDelete) { Text("Delete", color = scheme.error) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onSave(name.ifBlank { "Scene" }, icon, chosen.toList()) },
                    enabled = chosen.isNotEmpty(),
                ) { Text(if (existing == null) "Save scene" else "Update") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun LightPickRow(light: LightView, checked: Boolean, onChecked: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable { onChecked(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onChecked)
        Box(Modifier.size(14.dp).clip(CircleShape).background(if (light.state.on) light.state.glow() else scheme.outlineVariant))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(light.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (light.state.on) "On · ${light.state.brightness}%" else "Off",
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
        }
    }
}
