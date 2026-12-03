package app.lumen

import android.app.Application
import app.lumen.android.AndroidHomeStore
import app.lumen.android.AndroidNetwork
import app.lumen.core.appliance.AppliancesHub
import app.lumen.core.appliance.HomeConnectClient
import app.lumen.core.govee.GoveeProvider
import app.lumen.core.hub.LightsHub
import app.lumen.core.model.Credentials
import app.lumen.core.tplink.TpLinkProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Holds the hubs for the whole process, so the activity and the Quick Settings tile share them. */
class LumenApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store by lazy { AndroidHomeStore(this) }
    private val network by lazy { AndroidNetwork(this) }

    val hub: LightsHub by lazy {
        LightsHub(
            providers = listOf(GoveeProvider(network = network), TpLinkProvider(network = network)),
            store = store,
            scope = scope,
        )
    }

    private val homeConnect by lazy {
        HomeConnectClient().also { client ->
            // Home Connect rotates refresh tokens; keep the newest one with the other secrets.
            client.onRefreshToken = { token ->
                scope.launch {
                    val c = hub.currentCredentials
                    if (c.homeConnectRefreshToken != token) hub.updateCredentials(c.copy(homeConnectRefreshToken = token))
                }
            }
        }
    }

    val appliances: AppliancesHub by lazy { AppliancesHub(homeConnect, scope) }

    private val loadMutex = Mutex()
    @Volatile private var loaded = false

    suspend fun ensureLoaded() = loadMutex.withLock {
        if (loaded) return@withLock
        hub.load()
        var c = hub.currentCredentials
        // A build made with a Home Connect app baked in (local.properties or CI secret) fills it in once.
        if (!c.hasHomeConnectApp && BuildConfig.HOME_CONNECT_CLIENT_ID.isNotBlank()) {
            c = c.copy(
                homeConnectClientId = BuildConfig.HOME_CONNECT_CLIENT_ID,
                homeConnectClientSecret = BuildConfig.HOME_CONNECT_CLIENT_SECRET.ifBlank { null },
            )
            hub.updateCredentials(c)
        }
        appliances.configure(c)
        loaded = true
    }

    suspend fun saveCredentials(c: Credentials) {
        hub.updateCredentials(c)
        appliances.configure(c)
    }
}

val android.content.Context.lumen: LumenApplication get() = applicationContext as LumenApplication
