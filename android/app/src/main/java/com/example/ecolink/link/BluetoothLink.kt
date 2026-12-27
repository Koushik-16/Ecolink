package com.example.ecolink.link

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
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
import kotlinx.coroutines.delay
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

    private val isAllowed: Boolean
        get() = adapter?.isEnabled == true && context.isGranted(Manifest.permission.BLUETOOTH_CONNECT)

    /** What Bluetooth devices nearby call this one. */
    val ownName: String?
        get() = if (isAllowed) adapter?.name?.ifBlank { null } else null

    /** Runs until [stop]. [missing] is true while a paired device is not connected. */
    fun start(scope: CoroutineScope, node: Node, missing: Flow<Boolean>) {
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            launch { attempt.collectLatest { listen(node) } }
            combine(missing, attempt) { isMissing, _ -> isMissing }.collectLatest { if (it) search(node) }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        open.values.forEach(::close)
    }

    /** Bluetooth was turned on or allowed, or the network is gone: do not wait any longer. */
    fun retryNow() = attempt.update { it + 1 }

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
                    while (true) serve(node, server.accept())
                } catch (_: IOException) {
                    // Bluetooth was turned off, or this stops.
                } finally {
                    closing.cancel()
                }
            }
            delay(FIRST_WAIT_MS)
        }
    }

    private suspend fun search(node: Node) {
        var wait = FIRST_WAIT_MS
        while (true) {
            // The network usually is there first, and also at once after a short break.
            delay(wait)
            if (!isAllowed) return
            for (device in adapter?.bondedDevices.orEmpty()) {
                if (device.canRunEcolink && !open.containsKey(device.address)) connect(node, device)
            }
            wait = (wait * 2).coerceAtMost(LONGEST_WAIT_MS)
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
        try {
            socket.connect()
            serve(node, socket)
        } catch (_: IOException) {
            close(socket) // Not near, or without EcoLink.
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
        const val FIRST_WAIT_MS = 5_000L
        const val LONGEST_WAIT_MS = 5 * 60_000L

        /** The Windows app uses the same one. */
        val SERVICE: UUID = UUID.fromString("284f4860-a8c7-48df-ba4d-72bec4b412d7")
    }
}
