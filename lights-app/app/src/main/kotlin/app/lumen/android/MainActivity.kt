package app.lumen

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.lumen.android.UiPrefsStore
import app.lumen.core.hub.PhoneboxImport
import app.lumen.ui.LumenRoot
import app.lumen.ui.theme.LumenTheme
import app.lumen.ui.theme.supportsDynamicColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val app get() = lumen
    private lateinit var prefsStore: UiPrefsStore

    private val importConfig = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) lifecycleScope.launch { import(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefsStore = UiPrefsStore(this)
        var prefs by mutableStateOf(prefsStore.load())
        var ready = false
        splash.setKeepOnScreenCondition { !ready }
        lifecycleScope.launch {
            app.ensureLoaded()
            ready = true
        }

        setContent {
            LumenTheme(prefs) {
                LumenRoot(
                    hub = app.hub,
                    appliances = app.appliances,
                    saveCredentials = app::saveCredentials,
                    prefs = prefs,
                    onPrefs = { prefs = it; prefsStore.save(it) },
                    dynamicColorAvailable = supportsDynamicColor,
                    onImportConfig = { importConfig.launch(arrayOf("application/json", "text/plain", "*/*")) },
                )
            }
        }

        // While the app is on screen: keep lights fresh and stream appliance updates.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.ensureLoaded()
                app.appliances.startLive()
                launch { app.appliances.refresh() }
                try {
                    var first = true
                    while (true) {
                        app.hub.refresh(force = first)
                        first = false
                        delay(4_000)
                    }
                } finally {
                    app.appliances.stopLive()
                }
            }
        }
    }

    private suspend fun import(uri: Uri) {
        val hub = app.hub
        try {
            val text = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: error("Couldn't open the file")
            }
            val result = PhoneboxImport.parse(text, hub.state.value.config)
            hub.replaceConfig(result.config)
            val c = hub.currentCredentials
            // Fill in keys the file has, without overwriting ones already entered on the phone.
            app.saveCredentials(
                c.copy(
                    goveeApiKey = c.goveeApiKey ?: result.credentials.goveeApiKey,
                    tplinkUsername = c.tplinkUsername ?: result.credentials.tplinkUsername,
                    tplinkPassword = c.tplinkPassword ?: result.credentials.tplinkPassword,
                ),
            )
            hub.notify(
                "Imported ${result.config.lights.size} lights, ${result.config.rooms.size} rooms and ${result.config.scenes.size} scenes" +
                    if (result.warnings.isEmpty()) "" else " (${result.warnings.size} skipped)",
            )
            hub.refresh(force = true)
        } catch (e: Exception) {
            hub.notify("Import failed: ${e.message}")
        }
    }
}
