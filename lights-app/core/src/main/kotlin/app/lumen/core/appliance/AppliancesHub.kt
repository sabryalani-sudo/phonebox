package app.lumen.core.appliance

import app.lumen.core.model.Credentials
import app.lumen.core.net.AuthException
import app.lumen.core.net.RateLimitException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

sealed interface HomeConnectAccount {
    /** No developer client ID yet. */
    data object NotSetUp : HomeConnectAccount
    data object SignedOut : HomeConnectAccount
    data class SigningIn(val auth: DeviceAuthorization) : HomeConnectAccount
    data object SignedIn : HomeConnectAccount
}

data class ApplianceView(
    val appliance: Appliance,
    val status: ApplianceStatus = ApplianceStatus(),
    val programs: List<Program> = emptyList(),
    val details: Map<String, Program> = emptyMap(),
    /** A command is on its way. */
    val pending: Boolean = false,
) {
    val haId get() = appliance.haId
    val online get() = appliance.connected
    fun programName(key: String?) = key?.let { k -> programs.firstOrNull { it.key == k }?.name ?: ApplianceStatus.pretty(k) }
}

data class AppliancesState(
    val account: HomeConnectAccount = HomeConnectAccount.NotSetUp,
    val appliances: List<ApplianceView> = emptyList(),
    val loading: Boolean = false,
    val live: Boolean = false,
) {
    fun appliance(haId: String) = appliances.firstOrNull { it.haId == haId }
}

/**
 * Siemens (and other Home Connect) appliances: keeps a live picture of each one from the event
 * stream, and sends power, program and start/stop commands. Home Connect allows about 1,000 calls a
 * day, so the hub reads everything once and then relies on pushed events rather than polling.
 */
class AppliancesHub(
    private val client: HomeConnectClient,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(AppliancesState())
    val state: StateFlow<AppliancesState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var liveJob: Job? = null
    private var signInJob: Job? = null
    private var lastFullRead = 0L

    /** Applies the Home Connect part of the saved credentials. */
    fun configure(c: Credentials) {
        val prev = client.config
        client.config = if (c.hasHomeConnectApp) {
            HomeConnectClient.Config(c.homeConnectClientId!!.trim(), c.homeConnectClientSecret?.trim(), c.homeConnectSimulator, c.homeConnectRefreshToken)
        } else {
            null
        }
        val account = when {
            !c.hasHomeConnectApp -> HomeConnectAccount.NotSetUp
            _state.value.account is HomeConnectAccount.SigningIn && !c.homeConnectSignedIn -> _state.value.account
            c.homeConnectSignedIn -> HomeConnectAccount.SignedIn
            else -> HomeConnectAccount.SignedOut
        }
        val changedApp = prev?.clientId != client.config?.clientId || prev?.simulator != client.config?.simulator
        _state.update { it.copy(account = account, appliances = if (account == HomeConnectAccount.SignedIn && !changedApp) it.appliances else emptyList()) }
    }

    // ------------------------------------------------------------------ sign-in

    fun signIn() {
        signInJob?.cancel()
        signInJob = scope.launch {
            try {
                val auth = client.startDeviceAuthorization()
                _state.update { it.copy(account = HomeConnectAccount.SigningIn(auth)) }
                var interval = auth.intervalSeconds.coerceAtLeast(2) * 1000L
                while (isActive && System.currentTimeMillis() < auth.expiresAtMillis) {
                    delay(interval)
                    if (client.pollDeviceToken(auth)) {
                        _state.update { it.copy(account = HomeConnectAccount.SignedIn) }
                        refresh(force = true)
                        startLive()
                        return@launch
                    }
                    interval = (interval * 1.1).toLong().coerceAtMost(15_000)
                }
                throw AuthException("The sign-in code expired. Start again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(account = if (client.config == null) HomeConnectAccount.NotSetUp else HomeConnectAccount.SignedOut) }
                _messages.tryEmit(e.message ?: "Home Connect sign-in failed")
            }
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        _state.update { it.copy(account = if (client.config == null) HomeConnectAccount.NotSetUp else HomeConnectAccount.SignedOut) }
    }

    fun signOut() {
        stopLive()
        client.signOut()
        _state.update { AppliancesState(account = HomeConnectAccount.SignedOut) }
    }

    // ------------------------------------------------------------------ reading

    /** Reads appliances and their status. Skipped if done in the last 10 minutes unless [force]. */
    suspend fun refresh(force: Boolean = false) {
        if (_state.value.account != HomeConnectAccount.SignedIn) return
        if (!force && System.currentTimeMillis() - lastFullRead < 10 * 60_000) return
        lastFullRead = System.currentTimeMillis()
        _state.update { it.copy(loading = true) }
        try {
            val list = client.appliances()
            val known = _state.value.appliances.associateBy { it.haId }
            val views = list.map { a ->
                val prev = known[a.haId]
                if (!a.connected) {
                    ApplianceView(a, prev?.status ?: ApplianceStatus(), prev?.programs.orEmpty(), prev?.details.orEmpty())
                } else {
                    val status = runCatching { client.status(a.haId) }.getOrElse { prev?.status ?: ApplianceStatus() }
                    val programs = prev?.programs?.takeIf { it.isNotEmpty() } ?: runCatching { client.programs(a.haId) }.getOrDefault(emptyList())
                    ApplianceView(a, status.copy(alerts = prev?.status?.alerts.orEmpty() + status.alerts), programs, prev?.details.orEmpty())
                }
            }
            _state.update { it.copy(appliances = views) }
        } catch (e: AuthException) {
            _state.update { it.copy(account = if (client.config?.refreshToken == null) HomeConnectAccount.SignedOut else it.account) }
            _messages.tryEmit(e.message ?: "Home Connect sign-in needed")
        } catch (e: Exception) {
            _messages.tryEmit(e.message ?: "Couldn't reach Home Connect")
        } finally {
            _state.update { it.copy(loading = false) }
        }
    }

    suspend fun loadProgram(haId: String, programKey: String): Program? {
        _state.value.appliance(haId)?.details?.get(programKey)?.let { return it }
        return try {
            val p = client.programDetails(haId, programKey)
            edit(haId) { it.copy(details = it.details + (programKey to p)) }
            p
        } catch (e: Exception) {
            _messages.tryEmit(e.message ?: "Couldn't load the program's options")
            null
        }
    }

    // ------------------------------------------------------------------ live updates

    /** Opens the event stream while the app is in the foreground; reconnects with backoff. */
    fun startLive() {
        if (liveJob?.isActive == true || _state.value.account != HomeConnectAccount.SignedIn) return
        liveJob = scope.launch {
            var backoff = 5_000L
            while (isActive && _state.value.account == HomeConnectAccount.SignedIn) {
                try {
                    _state.update { it.copy(live = true) }
                    client.events(
                        onItems = { ha, items -> edit(ha) { v -> v.copy(status = v.status.withItems(items)) } },
                        onConnection = { ha, up -> edit(ha) { v -> v.copy(appliance = v.appliance.copy(connected = up)) } },
                    )
                    backoff = 5_000L
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AuthException) {
                    _messages.tryEmit(e.message ?: "Home Connect sign-in expired")
                    if (client.config?.refreshToken == null) {
                        _state.update { it.copy(account = HomeConnectAccount.SignedOut) }
                        break
                    }
                } catch (e: RateLimitException) {
                    backoff = 15 * 60_000L
                } catch (_: Exception) {
                    // network blip: retry below
                } finally {
                    _state.update { it.copy(live = false) }
                }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(5 * 60_000L)
            }
        }
    }

    fun stopLive() {
        liveJob?.cancel()
        liveJob = null
    }

    private fun edit(haId: String, f: (ApplianceView) -> ApplianceView) =
        _state.update { s -> s.copy(appliances = s.appliances.map { if (it.haId == haId) f(it) else it }) }

    // ------------------------------------------------------------------ commands

    private fun command(haId: String, optimistic: (ApplianceStatus) -> ApplianceStatus, block: suspend () -> Unit) {
        val before = _state.value.appliance(haId)?.status ?: return
        edit(haId) { it.copy(status = optimistic(it.status), pending = true) }
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                edit(haId) { it.copy(status = before) }
                _messages.tryEmit(e.message ?: "Couldn't reach the appliance")
            } finally {
                edit(haId) { it.copy(pending = false) }
            }
        }
    }

    fun setPower(haId: String, on: Boolean) =
        command(haId, { it.copy(power = on, operation = if (on) OperationState.READY else OperationState.INACTIVE) }) { client.setPower(haId, on) }

    fun select(haId: String, program: String, options: Map<String, JsonElement>) =
        command(haId, { it.copy(selectedProgram = program, options = it.options + options) }) { client.select(haId, program, options) }

    fun start(haId: String, program: String, options: Map<String, JsonElement>) {
        val st = _state.value.appliance(haId)?.status
        if (st != null && !st.remoteStartAllowed) {
            _messages.tryEmit("Press Remote Start on the dishwasher first, then try again.")
            return
        }
        command(haId, { it.copy(activeProgram = program, operation = OperationState.RUN, options = it.options + options) }) {
            client.start(haId, program, options)
        }
    }

    fun stop(haId: String) = command(haId, { it.copy(operation = OperationState.ABORTING) }) { client.stop(haId) }

    fun dismissAlert(haId: String, key: String) = edit(haId) { it.copy(status = it.status.copy(alerts = it.status.alerts - key)) }

    companion object {
        fun bool(v: Boolean): JsonElement = JsonPrimitive(v)
        fun text(v: String): JsonElement = JsonPrimitive(v)
    }
}
