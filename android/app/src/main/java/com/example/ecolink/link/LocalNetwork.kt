package com.example.ecolink.link

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the network to the other devices. Android keeps mobile data as the default
 * when a Wi-Fi has no internet, for example the hotspot of a tablet or a PC, and
 * then sends everything there. In that case the Wi-Fi has to be chosen explicitly.
 */
class LocalNetwork(private val connectivity: ConnectivityManager) {
    /** Wi-Fi and Ethernet networks that work now, with the names of their interfaces. */
    private val networks = ConcurrentHashMap<Network, String>()

    fun found(network: Network, properties: LinkProperties) {
        networks[network] = properties.interfaceName.orEmpty()
    }

    fun lost(network: Network) {
        networks -= network
    }

    fun clear() = networks.clear()

    val isEmpty: Boolean get() = networks.isEmpty()

    /** The network to use, or null if Android's own choice is right. */
    fun choose(): Network? {
        val all = networks.toMap()
        if (all.isEmpty()) return null
        return chooseNetwork(all, connectivity.activeNetwork, ownInterfaces())
    }
}

/** Interfaces with an address of a local network. That includes the hotspot of this device. */
private fun ownInterfaces(): Set<String> = try {
    NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
        .filter { one ->
            one.isUp && one.inetAddresses.asSequence().any { it is Inet4Address && it.isSiteLocalAddress }
        }
        .map { it.name }.toSet()
} catch (_: SocketException) {
    emptySet()
}

/** Whether this device is in any network where others can be: a Wi-Fi, a cable or its own hotspot. */
internal fun hasLocalNetwork(): Boolean = ownInterfaces().any { name -> NOT_LOCAL.none(name::startsWith) }

/** Mobile data and VPNs. Nobody else is in them. */
private val NOT_LOCAL = listOf("rmnet", "ccmni", "v4-", "tun", "ppp", "dummy", "ipsec", "wg")

/**
 * [networks] are those this device has joined, with their interfaces. An interface in
 * [local] that belongs to none of them is the hotspot of this device: Android then
 * finds the way to its guests only without a chosen network.
 */
internal fun <N> chooseNetwork(networks: Map<N, String>, default: N?, local: Set<String>): N? {
    if (default in networks) return null
    val hasHotspot = local.any { name -> name !in networks.values && NOT_LOCAL.none(name::startsWith) }
    return if (hasHotspot) null else networks.keys.firstOrNull()
}
