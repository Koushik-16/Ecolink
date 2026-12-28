package com.example.ecolink.link

import com.example.ecolink.core.DeviceStatus
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.PeerRecord

/** A paired device and its live connection, if there is one. */
data class LinkedDevice(
    val peer: PeerRecord,
    val address: String? = null,
    val latencyMs: Int? = null,
    val status: DeviceStatus? = null,
    /** What the connected device can do; see `NodeConfig.features` in the core. */
    val offered: Set<String> = emptySet(),
    /** What the user has turned off on this device. */
    val off: Set<Part> = emptySet(),
    /** The name to show: with a number if several devices have the same one. */
    val label: String = peer.name,
    /** The user has disconnected it for now, on this device. */
    val isPaused: Boolean = false,
    /** Nothing has arrived from it for a while. It has probably left the network. */
    val isQuiet: Boolean = false,
    /** The name of the device that passes the connection on, if the two do not reach each other directly. */
    val through: String? = null,
) {
    val isConnected: Boolean get() = address != null

    /** What can be used now: offered there, and not turned off here. */
    val features: Set<String> = usable(offered, off)

    /** Files wait for a device that is away. What it wants then is not known. */
    val takesFiles: Boolean get() = if (isConnected) "files" in features else Part.Files.isOn(off)

    /** Without a network in common: slower, and without live pictures and sound. */
    val isOverBluetooth: Boolean get() = address?.substringBefore(':') == "bluetooth"

    /** The id of the device in between. */
    val hub: String?
        get() = address?.takeIf { it.startsWith("relay:") || it.startsWith("bluetooth:") }?.substringAfter(':')
}

/** Two phones of the same model often have the same name. The one paired first keeps it. */
fun List<LinkedDevice>.withLabels(): List<LinkedDevice> {
    val sameName = sortedWith(compareBy({ it.peer.pairedAtMs }, { it.peer.deviceId })).groupBy { it.peer.name }
    return map { device ->
        val number = sameName.getValue(device.peer.name).indexOfFirst { it.peer.deviceId == device.peer.deviceId } + 1
        val label = if (number == 1) device.peer.name else "${device.peer.name} ($number)"
        if (label == device.label) device else device.copy(label = label)
    }
}

enum class LinkStatus { Stopped, Running, Failed }

data class LinkState(
    val status: LinkStatus = LinkStatus.Stopped,
    val devices: List<LinkedDevice> = emptyList(),
    /** Ids of the devices the user has disconnected. */
    val paused: Set<String> = emptySet(),
    /** What the user has turned off on this device. */
    val off: Set<Part> = emptySet(),
) {
    val connectedCount: Int get() = devices.count { it.isConnected }

    /** True while some paired device still has to be found in the network. */
    val isSearching: Boolean
        get() = status == LinkStatus.Running && devices.any { !it.isPaused && (!it.isConnected || it.isOverBluetooth) }

    fun after(event: NodeEvent): LinkState = changed(event).completed()

    fun withPaused(ids: Set<String>): LinkState = copy(paused = ids).completed()

    fun withOff(parts: Set<Part>): LinkState = copy(off = parts).completed()

    /** What has become usable since [before], by device. Only for devices that were connected then too. */
    fun gainedSince(before: LinkState): Map<String, Set<String>> = differences(before) { old, new -> new - old }

    fun lostSince(before: LinkState): Map<String, Set<String>> = differences(before) { old, new -> old - new }

    private fun differences(before: LinkState, compare: (Set<String>, Set<String>) -> Set<String>) = buildMap {
        for (device in devices.filter { it.isConnected }) {
            val old = before.devices.find { it.peer.deviceId == device.peer.deviceId && it.isConnected } ?: continue
            compare(old.features, device.features).takeIf { it.isNotEmpty() }?.let { put(device.peer.deviceId, it) }
        }
    }

    /** [ids] are the devices that have sent nothing for a while. */
    fun withQuiet(ids: Set<String>): LinkState {
        fun isQuiet(it: LinkedDevice) = it.isConnected && it.peer.deviceId in ids
        if (devices.none { it.isQuiet != isQuiet(it) }) return this
        return copy(devices = devices.map { it.copy(isQuiet = isQuiet(it)) })
    }

    /** For the eye: devices in [justLost] still look as they did in [before], because most are back at once. */
    fun steady(before: LinkState, justLost: Set<String>): LinkState = if (justLost.isEmpty()) this else copy(
        devices = devices.map { device ->
            val old = before.devices.find { it.peer.deviceId == device.peer.deviceId && it.isConnected }
            if (device.isConnected || old == null || device.peer.deviceId !in justLost) device
            else old.copy(peer = device.peer, label = device.label, isQuiet = true)
        }
    )

    /** Fills in what depends on all devices together. */
    private fun completed() = copy(
        devices = devices.withLabels().let { all ->
            all.map { device ->
                val isPaused = device.peer.deviceId in paused
                val through = device.hub?.let { hub -> all.find { it.peer.deviceId == hub }?.label }
                if (device.isPaused == isPaused && device.through == through && device.off == off) {
                    device
                } else {
                    device.copy(isPaused = isPaused, through = through, off = off)
                }
            }
        }
    )

    private fun changed(event: NodeEvent): LinkState = when (event) {
        // Pairing again means that the user wants the connection.
        is NodeEvent.Paired -> withPeer(event.peer).copy(paused = paused - event.peer.deviceId)
        is NodeEvent.PeerUpdated -> withPeer(event.peer)
        is NodeEvent.PeerRemoved ->
            copy(devices = devices.filterNot { it.peer.deviceId == event.deviceId }, paused = paused - event.deviceId)
        is NodeEvent.SessionUp ->
            // While connected, only the way has changed. The status stays until the next one arrives.
            update(event.deviceId) {
                LinkedDevice(it.peer, event.address, status = it.status, offered = event.features.toSet())
            }
        is NodeEvent.SessionDown -> update(event.deviceId) { LinkedDevice(it.peer) }
        is NodeEvent.Status -> update(event.deviceId) {
            val current = event.status.features.toSet().ifEmpty { it.offered }
            if (it.isConnected) it.copy(status = event.status, offered = current) else it
        }
        is NodeEvent.Latency -> update(event.deviceId) {
            // A late measurement must not bring a closed connection back.
            if (it.isConnected) it.copy(latencyMs = event.rttMs.toInt(), isQuiet = false) else it
        }
        else -> this
    }

    private fun withPeer(peer: PeerRecord): LinkState =
        if (devices.any { it.peer.deviceId == peer.deviceId }) {
            update(peer.deviceId) { it.copy(peer = peer) }
        } else {
            copy(devices = devices + LinkedDevice(peer))
        }

    private fun update(deviceId: String, change: (LinkedDevice) -> LinkedDevice): LinkState =
        copy(devices = devices.map { if (it.peer.deviceId == deviceId) change(it) else it })
}
