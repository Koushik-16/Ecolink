package com.example.ecolink.link

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.Node
import com.example.ecolink.core.RadioChannel
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Connects paired devices over Bluetooth while they have no network in common.
 * The devices must also be paired in Android's Bluetooth settings. The core
 * encrypts everything itself, checks who is there, and prefers the network.
 */
@Singleton
@SuppressLint("MissingPermission") // isAllowed is checked before every use.
class BluetoothLink @Inject constructor(@ApplicationContext private val context: Context) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val open = ConcurrentHashMap<String, BluetoothSocket>()
    private val attempt = MutableStateFlow(0)
    private var job: Job? = null

    /** Devices that EcoLink has reached over Bluetooth before, the last one first. */
    private val preferences = context.getSharedPreferences("bluetooth_link", Context.MODE_PRIVATE)
    private var known: List<String> = preferences.getString(KNOWN, "").orEmpty().split(' ').filter { it.isNotEmpty() }

    /** Without a network, Bluetooth is the only way, and every second counts. */
    @Volatile
    var isUrgent = false

    /** An attempt can take many seconds if that device is away. */
    @Volatile
    private var attempting: BluetoothSocket? = null

    private val isAllowed: Boolean
        get() = adapter?.isEnabled == true && context.isGranted(Manifest.permission.BLUETOOTH_CONNECT)

    /** What Bluetooth devices nearby call this one. */
    val ownName: String?
        get() = if (isAllowed) adapter?.name?.ifBlank { null } else null

    /**
     * Runs until [stop]. [missing] is true while a paired device is not connected,
     * and [names] returns what these devices are called.
     */
    fun start(scope: CoroutineScope, node: Node, missing: Flow<Boolean>, names: () -> Set<String>) {
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            launch { attempt.collectLatest { listen(node) } }
            combine(missing, attempt) { isMissing, _ -> isMissing }.collectLatest { if (it) search(node, names) }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        open.values.forEach(::close)
    }

    /** Bluetooth was turned on or allowed, or the network is gone: do not wait any longer. */
    fun retryNow() {
        attempt.update { it + 1 }
        if (isUrgent) attempting?.let(::close)
    }

    private suspend fun listen(node: Node) {
        while (isAllowed) {
            val server = try {
                adapter?.listenUsingRfcommWithServiceRecord("EcoLink", SERVICE) ?: return
            } catch (e: IOException) {
                Log.w(TAG, "Bluetooth cannot listen now", e)
                delay(LONGEST_WAIT_MS)
                continue
            }
            // Closing it is the only way to end accept().
            coroutineScope {
                val closing = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        runCatching { server.close() }
                    }
                }
                try {
                    while (true) {
                        val socket = server.accept()
                        remember(socket.remoteDevice.address)
                        serve(node, socket)
                    }
                } catch (_: IOException) {
                    // Bluetooth was turned off, or this stops.
                } finally {
                    closing.cancel()
                }
            }
            delay(FIRST_WAIT_MS)
        }
    }

    private suspend fun search(node: Node, names: () -> Set<String>) {
        var wait = if (isUrgent) URGENT_WAIT_MS else FIRST_WAIT_MS
        while (true) {
            // The network usually is there first, and also at once after a short break.
            delay(wait)
            if (!isAllowed) return
            // Each device that is away costs several seconds.
            val best = bestFirst(synchronized(this) { known }, names())
            for (device in adapter?.bondedDevices.orEmpty().sortedWith(compareBy(best) { it.address to it.name })) {
                currentCoroutineContext().ensureActive()
                if (device.canRunEcolink && !open.containsKey(device.address)) connect(node, device)
            }
            wait = (wait * 2).coerceIn(FIRST_WAIT_MS, LONGEST_WAIT_MS)
        }
    }

    /** Headphones and watches are not disturbed. */
    private val BluetoothDevice.canRunEcolink: Boolean
        get() = when (bluetoothClass?.majorDeviceClass) {
            BluetoothClass.Device.Major.PHONE, BluetoothClass.Device.Major.COMPUTER -> true
            else -> false
        }

    private fun connect(node: Node, device: BluetoothDevice) {
        val socket = try {
            device.createRfcommSocketToServiceRecord(SERVICE)
        } catch (e: IOException) {
            Log.i(TAG, "Bluetooth is busy", e)
            return
        }
        attempting = socket
        try {
            socket.connect()
            attempting = null
            remember(device.address)
            serve(node, socket)
        } catch (_: IOException) {
            close(socket) // Not near, or without EcoLink.
        } finally {
            attempting = null
        }
    }

    private fun remember(address: String) {
        synchronized(this) {
            if (known.firstOrNull() == address) return
            known = (listOf(address) + known.filter { it != address }).take(MOST_KNOWN)
            preferences.edit { putString(KNOWN, known.joinToString(" ")) }
        }
    }

    private fun serve(node: Node, socket: BluetoothSocket) {
        val address = socket.remoteDevice.address
        val channel = object : RadioChannel {
            override fun write(data: ByteArray): Boolean = try {
                socket.outputStream.write(data)
                true
            } catch (_: IOException) {
                false
            }

            override fun disconnect() = close(socket)
        }
        val link = try {
            node.openRadio(channel)
        } catch (_: CoreException) {
            close(socket)
            return
        }
        open[address] = socket
        thread(name = "bluetooth link") {
            link.use {
                val buffer = ByteArray(8 * 1024)
                try {
                    while (true) {
                        val length = socket.inputStream.read(buffer)
                        if (length < 0) break
                        link.received(buffer.copyOf(length))
                    }
                } catch (_: IOException) {
                    // Out of reach, or closed here.
                } finally {
                    link.closed()
                    close(socket)
                    open.remove(address, socket)
                }
            }
        }
    }

    private fun close(socket: BluetoothSocket) {
        try {
            socket.close()
        } catch (e: IOException) {
            Log.i(TAG, "Closing failed", e)
        }
    }

    private companion object {
        const val TAG = "BluetoothLink"
        const val KNOWN = "known"
        const val MOST_KNOWN = 20
        const val URGENT_WAIT_MS = 500L
        const val FIRST_WAIT_MS = 5_000L
        const val LONGEST_WAIT_MS = 5 * 60_000L

        /** The Windows app uses the same one. */
        val SERVICE: UUID = UUID.fromString("284f4860-a8c7-48df-ba4d-72bec4b412d7")
    }
}

/**
 * Orders Bluetooth devices, given as address and name: first those with the name of a
 * [missing] EcoLink device, and those reached before, which are in [known], before others.
 */
internal fun bestFirst(known: List<String>, missing: Set<String>): Comparator<Pair<String, String?>> =
    compareBy({ it.second !in missing }, { known.indexOf(it.first).let { place -> if (place < 0) Int.MAX_VALUE else place } })
