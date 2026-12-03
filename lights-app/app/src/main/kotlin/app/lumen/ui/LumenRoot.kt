package app.lumen.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import app.lumen.core.appliance.AppliancesHub
import app.lumen.core.hub.LightsHub
import app.lumen.core.model.Credentials
import app.lumen.ui.screens.ApplianceActions
import app.lumen.ui.screens.ApplianceDetailScreen
import app.lumen.core.model.Capabilities
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.Discovered
import app.lumen.core.model.LightKind
import app.lumen.ui.screens.DetailActions
import app.lumen.ui.screens.DiscoverScreen
import app.lumen.ui.screens.HomeActions
import app.lumen.ui.screens.HomeScreen
import app.lumen.ui.screens.LightDetailScreen
import app.lumen.ui.screens.SceneEditorSheet
import app.lumen.ui.screens.ScenesScreen
import app.lumen.ui.screens.SettingsActions
import app.lumen.ui.screens.SettingsScreen
import app.lumen.ui.theme.UiPrefs
import kotlinx.coroutines.launch

enum class Tab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME("Home", Icons.Outlined.Home, Icons.Rounded.Home),
    SCENES("Scenes", Icons.Outlined.AutoAwesome, Icons.Rounded.AutoAwesome),
    SETTINGS("Settings", Icons.Outlined.Settings, Icons.Rounded.Settings),
}

/** Screens shown on top of the tabs. */
sealed interface Overlay {
    data class Light(val id: String) : Overlay
    data object Discover : Overlay
    data class Appliance(val haId: String) : Overlay
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LumenRoot(
    hub: LightsHub,
    appliances: AppliancesHub,
    saveCredentials: suspend (Credentials) -> Unit,
    prefs: UiPrefs,
    onPrefs: (UiPrefs) -> Unit,
    dynamicColorAvailable: Boolean,
    onImportConfig: () -> Unit,
) {
    val state by hub.state.collectAsState()
    val applianceState by appliances.state.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var tab by remember { mutableStateOf(Tab.HOME) }
    val overlays = remember { mutableStateListOf<Overlay>() }
    var editingScene by remember { mutableStateOf<String?>(null) }
    var sceneSheet by remember { mutableStateOf(false) }
    var credentials by remember(state.hasGovee, state.hasTpLink, applianceState.account) { mutableStateOf(hub.currentCredentials) }

    LaunchedEffect(Unit) {
        hub.messages.collect { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        appliances.messages.collect { snackbar.showSnackbar(it) }
    }

    AppBackHandler(enabled = overlays.isNotEmpty() || tab != Tab.HOME) {
        if (overlays.isNotEmpty()) overlays.removeAt(overlays.lastIndex) else tab = Tab.HOME
    }

    val openScene: (String?) -> Unit = { editingScene = it; sceneSheet = true }
    val homeActions = remember(hub) {
        HomeActions(
            toggle = hub::toggle,
            command = hub::command,
            openLight = { overlays += Overlay.Light(it) },
            setRoom = hub::setRoom,
            setAll = hub::setAll,
            applyScene = hub::applyScene,
            editScene = openScene,
            refresh = { scope.launch { hub.refresh(force = true) } },
            discover = { overlays += Overlay.Discover },
            importConfig = onImportConfig,
            openAppliance = { overlays += Overlay.Appliance(it) },
            appliancePower = appliances::setPower,
        )
    }

    val top = overlays.lastOrNull()
    AnimatedContent(
        targetState = top,
        transitionSpec = {
            if (targetState != null && (initialState == null || overlays.size > 1)) {
                (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (fadeOut() + scaleOut(targetScale = 0.96f))
            } else {
                (fadeIn() + scaleIn(initialScale = 0.96f)) togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
            }
        },
        label = "overlay",
    ) { overlay ->
        when (overlay) {
            is Overlay.Light -> {
                val light = state.light(overlay.id)
                if (light == null) {
                    LaunchedEffect(Unit) { overlays.remove(overlay) }
                } else {
                    LightDetailScreen(
                        light = light,
                        rooms = state.config.rooms,
                        actions = DetailActions(
                            command = { hub.command(light.id, it) },
                            rename = { hub.renameLight(light.id, it) },
                            move = { hub.moveLight(light.id, it) },
                            remove = { overlays.remove(overlay); hub.removeLight(light.id) },
                            back = { overlays.remove(overlay) },
                        ),
                    )
                }
            }
            is Overlay.Appliance -> {
                val a = applianceState.appliance(overlay.haId)
                if (a == null) {
                    LaunchedEffect(Unit) { overlays.remove(overlay) }
                } else {
                    ApplianceDetailScreen(
                        appliance = a,
                        actions = ApplianceActions(
                            power = { appliances.setPower(a.haId, it) },
                            select = { p, o -> appliances.select(a.haId, p, o) },
                            start = { p, o -> appliances.start(a.haId, p, o) },
                            stop = { appliances.stop(a.haId) },
                            loadProgram = { appliances.loadProgram(a.haId, it) },
                            dismissAlert = { appliances.dismissAlert(a.haId, it) },
                            back = { overlays.remove(overlay) },
                        ),
                    )
                }
            }
            Overlay.Discover -> DiscoverScreen(
                existingIds = state.lights.map { it.id }.toSet(),
                rooms = state.config.rooms,
                search = { hub.discover() },
                onAdd = { found, room ->
                    hub.addLights(found, room)
                    overlays.remove(Overlay.Discover)
                    tab = Tab.HOME
                    scope.launch { hub.refresh(force = true) }
                },
                onBack = { overlays.remove(Overlay.Discover) },
            )
            null -> Tabs(
                tab = tab,
                onTab = { tab = it },
                snackbar = snackbar,
            ) { shown, padding ->
                when (shown) {
                    Tab.HOME -> HomeScreen(state, homeActions, padding, applianceState.appliances)
                    Tab.SCENES -> ScenesScreen(state, hub::applyScene, openScene, padding)
                    Tab.SETTINGS -> SettingsScreen(
                        state = state,
                        credentials = credentials,
                        prefs = prefs,
                        dynamicColorAvailable = dynamicColorAvailable,
                        actions = SettingsActions(
                            saveCredentials = { c ->
                                credentials = c
                                scope.launch {
                                    saveCredentials(c)
                                    snackbar.showSnackbar("Saved")
                                }
                            },
                            homeConnectSignIn = appliances::signIn,
                            homeConnectCancel = appliances::cancelSignIn,
                            homeConnectSignOut = appliances::signOut,
                            discover = { overlays += Overlay.Discover },
                            importConfig = onImportConfig,
                            addByIp = { ip ->
                                hub.addLights(
                                    listOf(Discovered(DeviceRef.TpLink(ip), "TP-Link light", null, LightKind.BULB, Capabilities())),
                                    null,
                                )
                                tab = Tab.HOME
                                scope.launch { hub.refresh(force = true) }
                            },
                            addRoom = { n, i -> hub.addRoom(n, i) },
                            updateRoom = hub::updateRoom,
                            removeRoom = hub::removeRoom,
                            moveRoom = hub::moveRoom,
                            setPrefs = onPrefs,
                        ),
                        contentPadding = padding,
                        homeConnect = applianceState.account,
                    )
                }
            }
        }
    }

    if (sceneSheet) {
        SceneEditorSheet(
            state = state,
            sceneId = editingScene,
            onSave = { name, icon, ids ->
                hub.saveScene(name, icon, ids, editingScene)
                sceneSheet = false
                scope.launch { snackbar.showSnackbar("Scene “$name” saved") }
            },
            onDelete = {
                editingScene?.let(hub::removeScene)
                sceneSheet = false
            },
            onDismiss = { sceneSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Tabs(
    tab: Tab,
    onTab: (Tab) -> Unit,
    snackbar: SnackbarHostState,
    content: @Composable (Tab, PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = if (tab == Tab.HOME) Modifier else Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            if (tab != Tab.HOME) {
                LargeFlexibleTopAppBar(
                    title = { Text(tab.label) },
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            }
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = t == tab,
                        onClick = { onTab(t) },
                        icon = { Icon(if (t == tab) t.selectedIcon else t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val enterSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        val exitSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            tab,
            transitionSpec = { fadeIn(enterSpec) togetherWith fadeOut(exitSpec) },
            label = "tab",
        ) { shown ->
            Box(Modifier.fillMaxSize()) { content(shown, padding) }
        }
    }
}
