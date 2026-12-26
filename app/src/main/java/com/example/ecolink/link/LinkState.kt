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
    val features: Set<String> = emptySet(),
) {
    val isConnected: Boolean get() = address != null
}

enum class LinkStatus { Stopped, Running, Failed }

data class LinkState(
    val status: LinkStatus = LinkStatus.Stopped,
    val devices: List<LinkedDevice> = emptyList(),
) {
    val connectedCount: Int get() = devices.count { it.isConnected }

    /** True while some paired device still has to be found. */
    val isSearching: Boolean get() = status == LinkStatus.Running && connectedCount < devices.size

    fun after(event: NodeEvent): LinkState = when (event) {
        is NodeEvent.Paired -> withPeer(event.peer)
        is NodeEvent.PeerUpdated -> withPeer(event.peer)
        is NodeEvent.PeerRemoved ->
            copy(devices = devices.filterNot { it.peer.deviceId == event.deviceId })
        is NodeEvent.SessionUp ->
            update(event.deviceId) { LinkedDevice(it.peer, event.address, features = event.features.toSet()) }
        is NodeEvent.SessionDown -> update(event.deviceId) { LinkedDevice(it.peer) }
        is NodeEvent.Status -> update(event.deviceId) {
            val current = event.status.features.toSet().ifEmpty { it.features }
            if (it.isConnected) it.copy(status = event.status, features = current) else it
        }
        is NodeEvent.Latency -> update(event.deviceId) {
            // A late measurement must not bring a closed connection back.
            if (it.isConnected) it.copy(latencyMs = event.rttMs.toInt()) else it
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
