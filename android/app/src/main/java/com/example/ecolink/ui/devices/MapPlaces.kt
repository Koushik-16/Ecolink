package com.example.ecolink.ui.devices

import androidx.compose.ui.geometry.Offset
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.streams.StreamKey
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Whether files, pictures or sound are on their way to a device, from it, or both. */
internal data class Traffic(val sends: Boolean = false, val receives: Boolean = false)

/** What is on its way now, by the id of the other device. */
internal fun trafficOf(transfers: List<Transfer>, streams: Set<StreamKey>): Map<String, Traffic> {
    val running = transfers.filter { it.state == TransferState.RUNNING }.map { it.deviceId to it.outgoing } +
        streams.map { it.deviceId to !it.incoming }
    return running.groupBy({ it.first }, { it.second }).mapValues { (_, out) -> Traffic(true in out, false in out) }
}

/** The devices that a connection passes, in their order. The last one is [device] itself. */
internal fun wayTo(device: LinkedDevice, all: List<LinkedDevice>): List<LinkedDevice> {
    val way = ArrayDeque(listOf(device))
    while (true) {
        val hub = way.first().hub?.let { id -> all.find { it.peer.deviceId == id && it.isConnected } }
        if (hub == null || hub in way) return way
        way.addFirst(hub)
    }
}

/**
 * Whether the last step to [device] uses Bluetooth. With another device in between only one
 * step can, and it belongs to that device if that one itself is connected over Bluetooth.
 */
internal fun isLastStepOverBluetooth(device: LinkedDevice, all: List<LinkedDevice>): Boolean =
    device.isOverBluetooth && wayTo(device, all).dropLast(1).none { it.isOverBluetooth }

/** Where the devices are drawn, as a part of the width and height. */
internal class MapPlaces(val own: Offset, val others: Map<String, Offset>, val rows: Int)

/** With more, the names would not fit, and the map would fill the whole screen. The cards below have them. */
internal const val MOST_WITH_NAMES = 4

/** A little higher than the centre, because the names are below. */
private const val MIDDLE = 0.42f

/** Devices that are connected through another one stand next to it. */
internal fun mapPlaces(devices: List<LinkedDevice>): MapPlaces {
    val groups = devices.groupBy { wayTo(it, devices).first().peer.deviceId }.map { (root, members) ->
        val (first, rest) = members.partition { it.peer.deviceId == root }
        // In the middle, so that the lines to the others are short.
        (rest.take(rest.size / 2) + first + rest.drop(rest.size / 2)).map { it.peer.deviceId }
    }
    val all = groups.flatten()
    if (all.size > MOST_WITH_NAMES) {
        val ring = all.mapIndexed { index, id ->
            val angle = 2 * PI * index / all.size - PI / 2
            id to Offset((0.5 + cos(angle) / 2).toFloat(), (0.5 + sin(angle) / 2).toFloat())
        }
        return MapPlaces(Offset(0.5f, 0.5f), ring.toMap(), 1)
    }
    if (all.size == 1) return MapPlaces(Offset(0.72f, MIDDLE), mapOf(all.single() to Offset(0.28f, MIDDLE)), 1)
    if (all.size == 2 && groups.size == 1) {
        // One behind the other, in the order of the connection.
        val places = listOf(Offset(0.5f, MIDDLE), Offset(0.86f, MIDDLE))
        return MapPlaces(Offset(0.14f, MIDDLE), all.zip(places).toMap(), 1)
    }
    val left = mutableListOf<String>()
    val right = mutableListOf<String>()
    for (group in groups.sortedByDescending { it.size }) (if (left.size < right.size) left else right) += group
    fun side(x: Float, ids: List<String>) = ids.mapIndexed { index, id -> id to Offset(x, (index + MIDDLE) / ids.size) }
    val own = Offset(if (left.isEmpty()) 0.25f else 0.5f, if (left.isEmpty()) 0.5f else MIDDLE)
    return MapPlaces(own, (side(0.15f, left) + side(0.85f, right)).toMap(), maxOf(left.size, right.size))
}
