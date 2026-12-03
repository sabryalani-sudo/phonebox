package app.lumen.core

import app.lumen.core.model.Brand
import app.lumen.core.model.Credentials
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.Discovered
import app.lumen.core.model.LightCommand
import app.lumen.core.model.Snapshot

/**
 * One brand's way of finding, reading and controlling lights.
 *
 * Providers are stateless from the app's point of view: the hub owns lights, rooms, scenes and the
 * optimistic UI state, and only asks providers to talk to devices. A new brand (Hue, LIFX, Matter...)
 * is a new implementation of this interface registered in [LightsHub].
 */
interface LightProvider {
    val brand: Brand

    /** Shortest gap between two commands to the same device, so cloud rate limits are respected. */
    fun minCommandGapMs(ref: DeviceRef): Long = 0

    /** Whether [read] is cheap enough to call on every refresh. Cloud reads count against rate limits. */
    fun pollIntervalMs(ref: DeviceRef): Long = 15_000

    suspend fun discover(credentials: Credentials): DiscoveryResult

    suspend fun read(ref: DeviceRef, credentials: Credentials): Snapshot

    suspend fun send(ref: DeviceRef, command: LightCommand, credentials: Credentials)
}

data class DiscoveryResult(val found: List<Discovered>, val problems: List<String> = emptyList()) {
    companion object {
        val EMPTY = DiscoveryResult(emptyList())
    }
}

/** Merges two lists of discoveries, keeping the first one of each device and joining what both know. */
fun mergeDiscoveries(a: List<Discovered>, b: List<Discovered>): List<Discovered> {
    val out = LinkedHashMap<String, Discovered>()
    for (d in a + b) {
        val prev = out[d.ref.key]
        out[d.ref.key] = if (prev == null) d else prev.mergeWith(d)
    }
    return out.values.toList()
}

private fun Discovered.mergeWith(other: Discovered): Discovered {
    val ref = when {
        ref is DeviceRef.Govee && other.ref is DeviceRef.Govee -> ref.copy(lanIp = ref.lanIp ?: other.ref.lanIp)
        else -> ref
    }
    return copy(ref = ref, model = model ?: other.model, state = state ?: other.state)
}
