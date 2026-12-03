package app.lumen.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.lumen.core.appliance.HomeConnectAccount
import app.lumen.core.hub.HubState
import app.lumen.core.model.Credentials
import app.lumen.core.model.Room
import app.lumen.core.model.RoomIcon
import app.lumen.ui.components.SectionLabel
import app.lumen.ui.components.icon
import app.lumen.ui.theme.ThemeMode
import app.lumen.ui.theme.UiPrefs

class SettingsActions(
    val saveCredentials: (Credentials) -> Unit,
    val discover: () -> Unit,
    val importConfig: () -> Unit,
    val addByIp: (String) -> Unit,
    val addRoom: (String, RoomIcon) -> Unit,
    val updateRoom: (Room) -> Unit,
    val removeRoom: (String) -> Unit,
    val moveRoom: (String, Int) -> Unit,
    val setPrefs: (UiPrefs) -> Unit,
    val homeConnectSignIn: () -> Unit = {},
    val homeConnectCancel: () -> Unit = {},
    val homeConnectSignOut: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(
    state: HubState,
    credentials: Credentials,
    prefs: UiPrefs,
    dynamicColorAvailable: Boolean,
    actions: SettingsActions,
    contentPadding: PaddingValues,
    homeConnect: HomeConnectAccount = HomeConnectAccount.NotSetUp,
) {
    val scheme = MaterialTheme.colorScheme
    var roomDialog by remember { mutableStateOf<Room?>(null) }
    var newRoom by remember { mutableStateOf(false) }
    var ipDialog by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(top = contentPadding.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding() + 24.dp)
            .padding(horizontal = 20.dp),
    ) {
        SectionLabel("Accounts")
        AccountsCard(credentials, actions.saveCredentials)

        SectionLabel("Appliances (Siemens Home Connect)")
        HomeConnectCard(credentials, homeConnect, actions)

        SectionLabel("Lights")
        Card {
            ActionRow(Icons.Rounded.Search, "Find lights", "Search your Wi-Fi and Govee account", actions.discover)
            ActionRow(Icons.Rounded.FileOpen, "Import phonebox-lights config", "Lights, groups and scenes from config.json", actions.importConfig)
            ActionRow(Icons.Rounded.Lan, "Add a TP-Link light by IP", "For lights the search doesn't reach") { ipDialog = true }
        }

        SectionLabel("Rooms")
        Card {
            state.config.rooms.forEachIndexed { i, r ->
                ListItem(
                    headlineContent = { Text(r.name) },
                    supportingContent = {
                        val n = state.config.lights.count { it.roomId == r.id }
                        Text("$n light${if (n == 1) "" else "s"}")
                    },
                    leadingContent = { RoomBadge(r.icon) },
                    trailingContent = {
                        Row {
                            IconButton(onClick = { actions.moveRoom(r.id, -1) }, enabled = i > 0) { Icon(Icons.Rounded.ArrowUpward, "Move up") }
                            IconButton(onClick = { actions.moveRoom(r.id, 1) }, enabled = i < state.config.rooms.lastIndex) { Icon(Icons.Rounded.ArrowDownward, "Move down") }
                            IconButton(onClick = { roomDialog = r }) { Icon(Icons.Rounded.Edit, "Edit") }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            ActionRow(Icons.Rounded.Add, "Add a room", null) { newRoom = true }
        }

        SectionLabel("Appearance")
        Card {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Palette, null, tint = scheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text("Theme", style = MaterialTheme.typography.bodyLarge)
                }
                Spacer(Modifier.height(12.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = prefs.themeMode == m,
                            onClick = { actions.setPrefs(prefs.copy(themeMode = m)) },
                            shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size),
                        ) {
                            Text(
                                when (m) {
                                    ThemeMode.SYSTEM -> "System"
                                    ThemeMode.LIGHT -> "Light"
                                    ThemeMode.DARK -> "Dark"
                                },
                            )
                        }
                    }
                }
            }
            if (dynamicColorAvailable) {
                ListItem(
                    headlineContent = { Text("Colours from wallpaper") },
                    supportingContent = { Text("Material You. Off uses Lumen's warm lamplight palette.") },
                    trailingContent = { Switch(prefs.dynamicColor, { actions.setPrefs(prefs.copy(dynamicColor = it)) }) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }

        SectionLabel("About")
        Text(
            "Lumen controls your lights directly: Govee lights with LAN Control and all TP-Link lights over your Wi-Fi, " +
                "other Govee lights through Govee's cloud API. Your keys and password are encrypted on this phone and only sent to Govee and to your own lights.",
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
    }

    if (newRoom || roomDialog != null) {
        RoomDialog(
            room = roomDialog,
            onSave = { name, icon ->
                val r = roomDialog
                if (r == null) actions.addRoom(name, icon) else actions.updateRoom(r.copy(name = name, icon = icon))
                newRoom = false
                roomDialog = null
            },
            onDelete = roomDialog?.let { r -> { actions.removeRoom(r.id); roomDialog = null } },
            onDismiss = { newRoom = false; roomDialog = null },
        )
    }
    if (ipDialog) {
        var ip by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { ipDialog = false },
            title = { Text("Add a TP-Link light") },
            text = {
                Column {
                    Text("Enter the light's IP address. Your router's device list, or the Kasa or Tapo app, shows it.")
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        ip, { ip = it.trim() }, label = { Text("IP address") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        placeholder = { Text("192.168.1.50") },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { actions.addByIp(ip); ipDialog = false },
                    enabled = Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(ip),
                ) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { ipDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 4.dp)) { content() }
    }
}

@Composable
private fun ActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String?, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}


@Composable
private fun RoomBadge(icon: RoomIcon) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) { Icon(icon.icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun AccountsCard(credentials: Credentials, onSave: (Credentials) -> Unit) {
    var govee by remember(credentials) { mutableStateOf(credentials.goveeApiKey.orEmpty()) }
    var user by remember(credentials) { mutableStateOf(credentials.tplinkUsername.orEmpty()) }
    var pass by remember(credentials) { mutableStateOf(credentials.tplinkPassword.orEmpty()) }
    var showKey by remember { mutableStateOf(false) }
    var showPass by remember { mutableStateOf(false) }
    val changed = govee != credentials.goveeApiKey.orEmpty() || user != credentials.tplinkUsername.orEmpty() || pass != credentials.tplinkPassword.orEmpty()
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AccountTitle("Govee", credentials.hasGovee)
            OutlinedTextField(
                govee, { govee = it.trim() }, label = { Text("API key") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton(onClick = { showKey = !showKey }) { Icon(if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show") } },
                supportingText = { Text("Govee Home app › Profile › Settings › Apply for API Key. It arrives by email.") },
            )
            Spacer(Modifier.height(4.dp))
            AccountTitle("TP-Link (Kasa and Tapo)", credentials.hasTpLink)
            OutlinedTextField(
                user, { user = it.trim() }, label = { Text("TP-Link email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                supportingText = { Text("Exactly as in your TP-Link account; capitals matter.") },
            )
            OutlinedTextField(
                pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = { IconButton(onClick = { showPass = !showPass }) { Icon(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show") } },
                supportingText = { Text("Newer firmware needs Tapo app › Me › Tapo Lab › Third-Party Compatibility turned on.") },
            )
            Row {
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { onSave(credentials.copy(goveeApiKey = govee.ifBlank { null }, tplinkUsername = user.ifBlank { null }, tplinkPassword = pass.ifEmpty { null })) },
                    enabled = changed,
                ) { Text("Save") }
            }
        }
    }
}

@Composable
private fun AccountTitle(title: String, connected: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (connected) {
            Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Saved", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoomDialog(room: Room?, onSave: (String, RoomIcon) -> Unit, onDelete: (() -> Unit)?, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(room?.name ?: "") }
    var icon by remember { mutableStateOf(room?.icon ?: RoomIcon.LIVING) }
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (room == null) "New room" else "Edit room") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(16.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RoomIcon.entries.forEach { i ->
                        val sel = i == icon
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(if (sel) 22.dp else 14.dp))
                                .background(if (sel) scheme.primary else scheme.surfaceContainerHigh)
                                .clickable { icon = i },
                            contentAlignment = Alignment.Center,
                        ) { Icon(i.icon, i.name.lowercase(), tint = if (sel) scheme.onPrimary else scheme.onSurfaceVariant) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name.ifBlank { "Room" }, icon) }) { Text("Save") } },
        dismissButton = {
            Row {
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Delete", color = scheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun HomeConnectCard(credentials: Credentials, account: HomeConnectAccount, actions: SettingsActions) {
    var clientId by remember(credentials) { mutableStateOf(credentials.homeConnectClientId.orEmpty()) }
    var secret by remember(credentials) { mutableStateOf(credentials.homeConnectClientSecret.orEmpty()) }
    var simulator by remember(credentials) { mutableStateOf(credentials.homeConnectSimulator) }
    var showSecret by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val changed = clientId != credentials.homeConnectClientId.orEmpty() ||
        secret != credentials.homeConnectClientSecret.orEmpty() || simulator != credentials.homeConnectSimulator

    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AccountTitle("Home Connect", account == HomeConnectAccount.SignedIn)
            Text(
                "Register a free app at developer.home-connect.com with OAuth flow \"Device Flow\", then paste its client ID here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                clientId, { clientId = it.trim() }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                secret, { secret = it.trim() }, label = { Text("Client secret (if shown)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton(onClick = { showSecret = !showSecret }) { Icon(if (showSecret) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show") } },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use the simulator", style = MaterialTheme.typography.bodyLarge)
                    Text("For trying things out with the simulator client ID", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(simulator, { simulator = it })
            }
            if (changed) {
                Row {
                    Spacer(Modifier.weight(1f))
                    Button(onClick = {
                        actions.saveCredentials(
                            credentials.copy(
                                homeConnectClientId = clientId.ifBlank { null },
                                homeConnectClientSecret = secret.ifBlank { null },
                                homeConnectSimulator = simulator,
                                // A different app or server needs a fresh sign-in.
                                homeConnectRefreshToken = if (clientId == credentials.homeConnectClientId && simulator == credentials.homeConnectSimulator) credentials.homeConnectRefreshToken else null,
                            ),
                        )
                    }) { Text("Save") }
                }
            } else {
                when (account) {
                    HomeConnectAccount.NotSetUp -> Unit
                    HomeConnectAccount.SignedOut -> Button(onClick = actions.homeConnectSignIn, modifier = Modifier.fillMaxWidth()) { Text("Sign in to Home Connect") }
                    is HomeConnectAccount.SigningIn -> DeviceCodePanel(
                        userCode = account.auth.userCode,
                        url = account.auth.verificationUri,
                        onOpen = { uri.openUri(account.auth.verificationUriComplete ?: account.auth.verificationUri) },
                        onCancel = actions.homeConnectCancel,
                    )
                    HomeConnectAccount.SignedIn -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Signed in. Your appliances show on Home.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = actions.homeConnectSignOut) { Text("Sign out") }
                    }
                }
            }
        }
    }
}
