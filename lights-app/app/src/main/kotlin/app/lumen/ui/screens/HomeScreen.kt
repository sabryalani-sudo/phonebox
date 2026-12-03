package app.lumen.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lumen.core.appliance.ApplianceView
import app.lumen.core.hub.HubState
import app.lumen.core.hub.LightView
import app.lumen.core.model.LightCommand
import app.lumen.ui.components.EmptyArt
import app.lumen.ui.components.LightTile
import app.lumen.ui.components.RoomHeader
import app.lumen.ui.components.SceneCard
import app.lumen.ui.components.palette
import java.time.LocalTime

class HomeActions(
    val toggle: (String) -> Unit,
    val command: (String, LightCommand) -> Unit,
    val openLight: (String) -> Unit,
    val setRoom: (String, Boolean) -> Unit,
    val setAll: (Boolean) -> Unit,
    val applyScene: (String) -> Unit,
    val editScene: (String?) -> Unit,
    val refresh: () -> Unit,
    val discover: () -> Unit,
    val importConfig: () -> Unit,
    val openAppliance: (String) -> Unit = {},
    val appliancePower: (String, Boolean) -> Unit = { _, _ -> },
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    state: HubState,
    actions: HomeActions,
    contentPadding: PaddingValues,
    appliances: List<ApplianceView> = emptyList(),
) {
    if (!state.loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(64.dp)) }
        return
    }
    if (state.lights.isEmpty() && appliances.isEmpty()) {
        Welcome(actions, contentPadding)
        return
    }
    val pullState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = actions.refresh,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.LoadingIndicator(
                state = pullState,
                isRefreshing = state.refreshing,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding(),
            )
        },
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 24.dp,
            ),
        ) {
            item(key = "header") { Header(state, actions) }
            if (state.lights.isNotEmpty()) item(key = "scenes") { ScenesRow(state, actions) }
            if (appliances.isNotEmpty()) {
                item(key = "appliances-title") {
                    Text(
                        "Appliances",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 10.dp),
                    )
                }
                appliances.forEach { a ->
                    item(key = "appliance-${a.haId}") {
                        ApplianceCard(
                            appliance = a,
                            onOpen = { actions.openAppliance(a.haId) },
                            onPower = { actions.appliancePower(a.haId, it) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                        )
                    }
                }
            }
            for (room in state.rooms) {
                item(key = "room-${room.id}") {
                    RoomHeader(room, onToggle = { actions.setRoom(room.id, it) }, modifier = Modifier.padding(horizontal = 20.dp))
                }
                // Two tiles per row; rows are lazy items so long homes scroll smoothly.
                val rows = room.lights.chunked(2)
                rows.forEachIndexed { i, pair ->
                    item(key = "row-${room.id}-$i-${pair.joinToString { it.id }}") {
                        TileRow(pair, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun TileRow(pair: List<LightView>, actions: HomeActions) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        for (l in pair) {
            LightTile(
                light = l,
                onToggle = { actions.toggle(l.id) },
                onBrightness = { actions.command(l.id, LightCommand.Brightness(it)) },
                onOpen = { actions.openLight(l.id) },
                modifier = Modifier.weight(1f),
            )
        }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
    }
}

private fun greeting(): String {
    val h = LocalTime.now().hour
    return when (h) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        in 18..22 -> "Good evening"
        else -> "Good night"
    }
}

@Composable
private fun Header(state: HubState, actions: HomeActions) {
    val scheme = MaterialTheme.colorScheme
    val on = state.onCount
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 8.dp)) {
        Text(greeting(), style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (on) {
                    0 -> "Everything's off"
                    1 -> "1 light on"
                    else -> "$on lights on"
                },
                style = MaterialTheme.typography.displaySmall,
                color = scheme.onSurface,
                modifier = Modifier.weight(1f).animateContentSize(),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { actions.setAll(on == 0) },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(if (on == 0) "All on" else "All off")
            }
            val offline = state.lights.count { !it.online }
            AnimatedVisibility(offline > 0) {
                Surface(shape = RoundedCornerShape(20.dp), color = scheme.errorContainer) {
                    Text(
                        "$offline offline",
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ScenesRow(state: HubState, actions: HomeActions) {
    val scheme = MaterialTheme.colorScheme
    Column {
        Text(
            "Scenes",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 10.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(state.scenes, key = { it.id }) { s ->
                val colors = remember(s, state.lights.size) { s.palette(state.lights) }
                SceneCard(
                    scene = s,
                    colors = colors,
                    active = state.activeSceneId == s.id,
                    onClick = { actions.applyScene(s.id) },
                    onLongClick = { actions.editScene(s.id) },
                    modifier = Modifier.size(width = 148.dp, height = 104.dp),
                )
            }
            item(key = "new") {
                Surface(
                    onClick = { actions.editScene(null) },
                    shape = RoundedCornerShape(28.dp),
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier.size(width = 104.dp, height = 104.dp),
                ) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.Add, null, tint = scheme.primary)
                        Spacer(Modifier.height(4.dp))
                        Text("New", style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun Welcome(actions: HomeActions, contentPadding: PaddingValues) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().padding(contentPadding).padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        EmptyArt(Icons.Rounded.Lightbulb)
        Spacer(Modifier.height(28.dp))
        Text("All your lights, one place", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(
            "Lumen talks to Govee and TP-Link Kasa and Tapo lights directly, over your Wi-Fi where it can. " +
                "Add your Govee API key and TP-Link sign-in in Settings, then search.",
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = actions.discover, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Rounded.Search, null)
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Find my lights")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = actions.importConfig, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Rounded.FileOpen, null)
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Import phonebox-lights config")
        }
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = scheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                "Importing brings your rooms and scenes too.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}
