package app.lumen.core.hub

import app.lumen.core.DiscoveryResult
import app.lumen.core.LightProvider
import app.lumen.core.model.Brand
import app.lumen.core.model.ColorMode
import app.lumen.core.model.Credentials
import app.lumen.core.model.Discovered
import app.lumen.core.model.HomeConfig
import app.lumen.core.model.LightCommand
import app.lumen.core.model.LightState
import app.lumen.core.model.Reachability
import app.lumen.core.model.Room
import app.lumen.core.model.RoomIcon
import app.lumen.core.model.SavedLight
import app.lumen.core.model.Scene
import app.lumen.core.model.SceneIcon
import app.lumen.core.model.SceneStep
import app.lumen.core.model.apply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Where the hub keeps the user's setup. On Android: a JSON file plus encrypted credentials. */
interface HomeStore {
    suspend fun loadConfig(): HomeConfig?
    suspend fun saveConfig(config: HomeConfig)
    suspend fun loadCredentials(): Credentials
    suspend fun saveCredentials(credentials: Credentials)
}

/** One light as the UI sees it: what's saved, plus live state. */
data class LightView(
    val saved: SavedLight,
    val state: LightState,
    val reachability: Reachability,
    val error: String? = null,
) {
    val id get() = saved.id
    val name get() = saved.name
    val online get() = reachability != Reachability.OFFLINE
}

data class RoomView(val room: Room?, val lights: List<LightView>) {
    val id get() = room?.id ?: UNASSIGNED
    val name get() = room?.name ?: "Other lights"
    val onCount get() = lights.count { it.state.on && it.online }
    val anyOn get() = onCount > 0

    companion object {
        const val UNASSIGNED = "_unassigned"
    }
}

data class HubState(
    val loaded: Boolean = false,
    val config: HomeConfig = HomeConfig(),
    val lights: List<LightView> = emptyList(),
    val hasGovee: Boolean = false,
    val hasTpLink: Boolean = false,
    val refreshing: Boolean = false,
    val activeSceneId: String? = null,
) {
    val rooms: List<RoomView>
        get() {
            val byRoom = lights.groupBy { l -> l.saved.roomId?.takeIf { id -> config.rooms.any { it.id == id } } }
            val out = config.rooms.map { RoomView(it, byRoom[it.id].orEmpty()) }
            val loose = byRoom[null].orEmpty()
            return if (loose.isEmpty()) out else out + RoomView(null, loose)
        }
    val scenes get() = config.scenes
    val onCount get() = lights.count { it.state.on && it.online }
    fun light(id: String) = lights.firstOrNull { it.id == id }
}

/**
 * The brand-neutral core of the app. It owns the user's lights, rooms and scenes, shows changes
 * instantly (optimistic UI), and sends commands in the background: per light, only the newest value
 * of each kind is sent, spaced so cloud rate limits hold while a finger drags a slider.
 */
class LightsHub(
    providers: List<LightProvider>,
    private val store: HomeStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val providers: Map<Brand, LightProvider> = providers.associateBy { it.brand }

    private val _state = MutableStateFlow(HubState())
    val state: StateFlow<HubState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Problems worth a snackbar. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** Shows a message to the user (as a snackbar in the app). */
    fun notify(message: String) {
        _messages.tryEmit(message)
    }

    private var credentials = Credentials()
    private val runtime = ConcurrentHashMap<String, Runtime>()
    private val queues = ConcurrentHashMap<String, Channel<LightCommand>>()
    private val lastRead = ConcurrentHashMap<String, Long>()
    private val lastCommand = ConcurrentHashMap<String, Long>()
    private var saveJob: Job? = null

    private data class Runtime(val state: LightState, val reachability: Reachability, val error: String? = null)

    // ------------------------------------------------------------------ setup

    suspend fun load() {
        credentials = store.loadCredentials()
        val config = store.loadConfig() ?: HomeConfig()
        config.lights.forEach { runtime[it.id] = Runtime(it.lastState, Reachability.UNKNOWN) }
        publish(config, loaded = true)
    }

    val currentCredentials: Credentials get() = credentials

    suspend fun updateCredentials(c: Credentials) {
        credentials = c
        store.saveCredentials(c)
        publish(_state.value.config)
    }

    @Synchronized
    private fun publish(config: HomeConfig, loaded: Boolean = _state.value.loaded) {
        _state.update { s ->
            s.copy(
                loaded = loaded,
                config = config,
                lights = config.lights.map { l ->
                    val rt = runtime[l.id] ?: Runtime(l.lastState, Reachability.UNKNOWN)
                    LightView(l, rt.state, rt.reachability, rt.error)
                },
                hasGovee = credentials.hasGovee,
                hasTpLink = credentials.hasTpLink,
            )
        }
    }

    @Synchronized
    private fun editConfig(save: Boolean = true, block: (HomeConfig) -> HomeConfig) {
        val next = block(_state.value.config)
        publish(next)
        if (save) scheduleSave()
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(600)
            val cfg = _state.value.config
            // Remember each light's last state so the app opens showing it.
            store.saveConfig(cfg.copy(lights = cfg.lights.map { l -> runtime[l.id]?.let { l.copy(lastState = it.state) } ?: l }))
        }
    }

    // ------------------------------------------------------------------ lights, rooms, scenes

    fun addLights(found: List<Discovered>, roomId: String?) = editConfig { cfg ->
        val existing = cfg.lights.associateBy { it.id }
        val added = found.filter { it.ref.key !in existing }.map { d ->
            SavedLight(d.ref, d.name, d.model, d.kind, d.capabilities, roomId, d.state ?: LightState())
                .also { runtime[it.id] = Runtime(it.lastState, if (d.state != null) Reachability.ONLINE else Reachability.UNKNOWN) }
        }
        // A light found again (say, with a new IP address or LAN control) keeps its name and room.
        val updated = cfg.lights.map { l -> found.firstOrNull { it.ref.key == l.id }?.let { l.copy(ref = it.ref, capabilities = it.capabilities) } ?: l }
        cfg.copy(lights = updated + added)
    }

    fun renameLight(id: String, name: String) = editConfig { cfg ->
        cfg.copy(lights = cfg.lights.map { if (it.id == id) it.copy(name = name.trim().ifEmpty { it.name }) else it })
    }

    fun moveLight(id: String, roomId: String?) = editConfig { cfg ->
        cfg.copy(lights = cfg.lights.map { if (it.id == id) it.copy(roomId = roomId) else it })
    }

    fun removeLight(id: String) = editConfig { cfg ->
        runtime.remove(id)
        cfg.copy(
            lights = cfg.lights.filterNot { it.id == id },
            scenes = cfg.scenes.map { s -> s.copy(steps = s.steps.filterNot { it.lightId == id }) },
        )
    }

    fun addRoom(name: String, icon: RoomIcon): String {
        val id = UUID.randomUUID().toString()
        editConfig { it.copy(rooms = it.rooms + Room(id, name.trim(), icon)) }
        return id
    }

    fun updateRoom(room: Room) = editConfig { cfg -> cfg.copy(rooms = cfg.rooms.map { if (it.id == room.id) room else it }) }

    fun removeRoom(id: String) = editConfig { cfg ->
        cfg.copy(rooms = cfg.rooms.filterNot { it.id == id }, lights = cfg.lights.map { if (it.roomId == id) it.copy(roomId = null) else it })
    }

    fun moveRoom(id: String, delta: Int) = editConfig { cfg ->
        val i = cfg.rooms.indexOfFirst { it.id == id }
        val j = (i + delta).coerceIn(0, cfg.rooms.lastIndex)
        if (i < 0 || i == j) cfg else cfg.copy(rooms = cfg.rooms.toMutableList().apply { add(j, removeAt(i)) })
    }

    /** Saves what the given lights are doing now as a scene. */
    fun saveScene(name: String, icon: SceneIcon, lightIds: List<String>, existingId: String? = null): String {
        val s = _state.value
        val steps = lightIds.mapNotNull { id -> s.light(id) }.map { l ->
            val st = l.state
            SceneStep(
                lightId = l.id,
                on = st.on,
                brightness = if (st.on && l.saved.capabilities.dimmable) st.brightness else null,
                color = if (st.on && st.mode == ColorMode.COLOR && l.saved.capabilities.color) st.color else null,
                kelvin = if (st.on && st.mode == ColorMode.WHITE && l.saved.capabilities.whiteTemperature) st.kelvin else null,
            )
        }
        val id = existingId ?: UUID.randomUUID().toString()
        val scene = Scene(id, name.trim(), icon, steps)
        editConfig { cfg ->
            if (cfg.scenes.any { it.id == id }) cfg.copy(scenes = cfg.scenes.map { if (it.id == id) scene else it })
            else cfg.copy(scenes = cfg.scenes + scene)
        }
        return id
    }

    fun removeScene(id: String) = editConfig { cfg -> cfg.copy(scenes = cfg.scenes.filterNot { it.id == id }) }

    fun replaceConfig(config: HomeConfig) {
        runtime.clear()
        config.lights.forEach { runtime[it.id] = Runtime(it.lastState, Reachability.UNKNOWN) }
        editConfig { config }
    }

    // ------------------------------------------------------------------ control

    fun command(lightId: String, cmd: LightCommand) {
        val light = _state.value.light(lightId) ?: return
        runtime[lightId] = Runtime(light.state.apply(cmd), light.reachability)
        lastCommand[lightId] = clock()
        _state.update { it.copy(activeSceneId = null) }
        publish(_state.value.config)
        queue(lightId).trySend(cmd)
        scheduleSave()
    }

    fun toggle(lightId: String) {
        val l = _state.value.light(lightId) ?: return
        command(lightId, LightCommand.Power(!l.state.on))
    }

    fun setRoom(roomId: String, on: Boolean) = roomLights(roomId).forEach { command(it.id, LightCommand.Power(on)) }

    fun setRoomBrightness(roomId: String, percent: Int) =
        roomLights(roomId).filter { it.saved.capabilities.dimmable }.forEach { command(it.id, LightCommand.Brightness(percent)) }

    fun setAll(on: Boolean) = _state.value.lights.forEach { command(it.id, LightCommand.Power(on)) }

    private fun roomLights(roomId: String) = _state.value.rooms.firstOrNull { it.id == roomId }?.lights.orEmpty()

    fun applyScene(sceneId: String) {
        val scene = _state.value.scenes.firstOrNull { it.id == sceneId } ?: return
        for (step in scene.steps) {
            val l = _state.value.light(step.lightId) ?: continue
            if (!step.on) {
                command(l.id, LightCommand.Power(false))
                continue
            }
            command(l.id, LightCommand.Power(true))
            step.brightness?.let { command(l.id, LightCommand.Brightness(it)) }
            step.color?.let { command(l.id, LightCommand.Color(it)) }
            step.kelvin?.let { command(l.id, LightCommand.Temperature(it)) }
        }
        _state.update { it.copy(activeSceneId = sceneId) }
    }

    private fun queue(lightId: String): Channel<LightCommand> = queues.getOrPut(lightId) {
        Channel<LightCommand>(Channel.UNLIMITED).also { ch -> scope.launch { worker(lightId, ch) } }
    }

    private suspend fun worker(lightId: String, ch: Channel<LightCommand>) {
        for (first in ch) {
            // Let a dragging finger settle briefly, then send only the newest value of each kind.
            delay(SETTLE_MS)
            val batch = mutableListOf(first)
            while (true) batch += ch.tryReceive().getOrNull() ?: break
            val light = _state.value.light(lightId) ?: continue
            val provider = providers[light.saved.ref.brand] ?: continue
            val gap = provider.minCommandGapMs(light.saved.ref)
            for (cmd in coalesce(batch)) {
                try {
                    provider.send(light.saved.ref, cmd, credentials)
                    markReachable(lightId, null)
                } catch (e: Exception) {
                    markReachable(lightId, e.message ?: "Couldn't reach ${light.name}")
                    _messages.tryEmit("${light.name}: ${e.message ?: "couldn't reach it"}")
                    break
                }
                if (gap > 0) delay(gap)
            }
            lastCommand[lightId] = clock()
        }
    }

    private fun markReachable(id: String, error: String?) {
        val rt = runtime[id] ?: return
        val next = rt.copy(reachability = if (error == null) Reachability.ONLINE else Reachability.OFFLINE, error = error)
        if (next != rt) {
            runtime[id] = next
            publish(_state.value.config)
        }
    }

    // ------------------------------------------------------------------ refresh and discovery

    /** Reads lights whose poll interval has passed (or all with [force]). Skips lights being changed right now. */
    suspend fun refresh(force: Boolean = false) {
        val now = clock()
        val due = _state.value.lights.filter { l ->
            val p = providers[l.saved.ref.brand] ?: return@filter false
            val recentCommand = now - (lastCommand[l.id] ?: 0) < 2_500
            !recentCommand && (force || now - (lastRead[l.id] ?: 0) >= p.pollIntervalMs(l.saved.ref))
        }
        if (due.isEmpty()) return
        _state.update { it.copy(refreshing = true) }
        val sem = Semaphore(6)
        try {
            kotlinx.coroutines.coroutineScope {
                due.map { l ->
                    async {
                        sem.withPermit { readOne(l) }
                    }
                }.awaitAll()
            }
        } finally {
            _state.update { it.copy(refreshing = false) }
            publish(_state.value.config)
            scheduleSave()
        }
    }

    private suspend fun readOne(l: LightView) {
        val provider = providers[l.saved.ref.brand] ?: return
        lastRead[l.id] = clock()
        try {
            val snap = provider.read(l.saved.ref, credentials)
            if (clock() - (lastCommand[l.id] ?: 0) < 2_500) return // a command went out meanwhile; keep the optimistic state
            runtime[l.id] = Runtime(snap.state, if (snap.online) Reachability.ONLINE else Reachability.OFFLINE)
            if (snap.ref != null || snap.capabilities != null) {
                editConfig { cfg ->
                    cfg.copy(lights = cfg.lights.map {
                        if (it.id == l.id) it.copy(ref = snap.ref ?: it.ref, capabilities = snap.capabilities ?: it.capabilities) else it
                    })
                }
            }
        } catch (e: Exception) {
            runtime[l.id] = (runtime[l.id] ?: Runtime(l.state, Reachability.UNKNOWN)).copy(reachability = Reachability.OFFLINE, error = e.message)
        }
    }

    suspend fun discover(): DiscoveryResult = kotlinx.coroutines.coroutineScope {
        val results = providers.values.map { p -> async { runCatching { p.discover(credentials) }.getOrElse { DiscoveryResult(emptyList(), listOf("${p.brand.label}: ${it.message}")) } } }.awaitAll()
        DiscoveryResult(results.flatMap { it.found }, results.flatMap { it.problems })
    }

    companion object {
        const val SETTLE_MS = 90L

        /** Newest value of each kind; "off" wins over everything; colour and white share a slot. */
        internal fun coalesce(batch: List<LightCommand>): List<LightCommand> {
            val power = batch.filterIsInstance<LightCommand.Power>().lastOrNull()
            if (power?.on == false && batch.last() is LightCommand.Power) return listOf(power)
            val lastPowerIndex = batch.indexOfLast { it is LightCommand.Power }
            val after = if (power?.on == false) batch.drop(lastPowerIndex + 1) else batch
            val brightness = after.filterIsInstance<LightCommand.Brightness>().lastOrNull()
            val colour = after.lastOrNull { it is LightCommand.Color || it is LightCommand.Temperature }
            return listOfNotNull(power?.takeIf { it.on }, colour, brightness).ifEmpty { listOfNotNull(power) }
        }
    }
}
