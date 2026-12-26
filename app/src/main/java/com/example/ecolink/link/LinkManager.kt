package com.example.ecolink.link

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.example.ecolink.BuildConfig
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DeviceInfo
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.DeviceStatus
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeConfig
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.NodeListener
import com.example.ecolink.core.PairingCode
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.wake.WakeAlert
import com.example.ecolink.wake.WakeRadio
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How a wake-up call is on its way. */
enum class WakeProgress { Connected, Calling, BluetoothUnavailable }

/** Owns the running core node. [LinkService] keeps it alive in the background. */
@Singleton
class LinkManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: DeviceStore,
    private val radio: WakeRadio,
    private val alert: WakeAlert,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()

    // Runs start and stop requests in the order they were made.
    private val inOrder = Dispatchers.IO.limitedParallelism(1)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val events = Channel<NodeEvent>(Channel.UNLIMITED)

    @Volatile
    private var node: Node? = null

    private val _state = MutableStateFlow(LinkState())
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _paired = MutableSharedFlow<PeerRecord>(extraBufferCapacity = 4)

    /** Emits every newly paired device. */
    val paired: SharedFlow<PeerRecord> = _paired.asSharedFlow()

    private val _codeClosed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the shown code was closed after too many wrong attempts. */
    val codeClosed: SharedFlow<Unit> = _codeClosed.asSharedFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = retryNow()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = retryNow()
        private fun retryNow() {
            node?.networkChanged()
        }
    }

    private var calling: Job? = null

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Android forgets scans when Bluetooth is turned off.
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state == BluetoothAdapter.STATE_ON) listenForCalls()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            node?.setStatus(readBattery(intent))
        }
    }

    // Wi-Fi drops discovery packets without this lock. It costs battery, so it is
    // held only while a paired device is missing.
    private val multicastLock = context.getSystemService(WifiManager::class.java)
        .createMulticastLock("EcoLink discovery")
        .apply { setReferenceCounted(false) }

    init {
        // One consumer keeps events in order and off the core's own threads.
        scope.launch { for (event in events) handle(event) }
        scope.launch {
            state.map { it.isSearching }.distinctUntilChanged().collect { searching ->
                if (searching) multicastLock.acquire() else multicastLock.release()
            }
        }
    }

    fun start() {
        scope.launch(inOrder) {
            lifecycle.withLock {
                if (node != null) return@withLock
                try {
                    startNode()
                } catch (e: Exception) {
                    Log.e(TAG, "The link could not start", e)
                    _state.update { it.copy(status = LinkStatus.Failed) }
                }
            }
        }
    }

    fun stop() {
        scope.launch(inOrder) {
            lifecycle.withLock {
                val stopping = node ?: return@withLock
                node = null
                connectivity.unregisterNetworkCallback(networkCallback)
                context.unregisterReceiver(batteryReceiver)
                context.unregisterReceiver(bluetoothReceiver)
                // Not closed: another thread may still hold it, and calls on a
                // stopped node are harmless. The garbage collector frees it.
                stopping.stop()
                _state.update { state ->
                    LinkState(devices = state.devices.map { LinkedDevice(it.peer) })
                }
            }
        }
    }

    suspend fun showCode(validForMs: Long): PairingCode =
        withNode { it.showCode(validForMs.toULong()) }

    fun hideCode() {
        node?.hideCode()
    }

    suspend fun pair(code: String): PeerRecord = withNode { it.pair(code) }

    suspend fun unpair(deviceId: String) = withNode { it.unpair(deviceId) }

    /** Makes another device ring, waking it up if necessary. */
    suspend fun wake(deviceId: String): WakeProgress {
        val call = withNode { it.wake(deviceId) }
        calling?.cancel()
        calling = scope.launch {
            val sending = launch { radio.call(call.advertisement) }
            if (!call.connected) {
                // Once connected, the core delivers the call itself.
                val arrived = launch {
                    state.first { s -> s.devices.any { it.peer.deviceId == deviceId && it.isConnected } }
                    sending.cancel()
                }
                sending.join()
                arrived.cancel()
            }
        }
        return when {
            call.connected -> WakeProgress.Connected
            radio.canCall -> WakeProgress.Calling
            else -> WakeProgress.BluetoothUnavailable
        }
    }

    /** Call after the Bluetooth permission was granted. */
    fun listenForCalls() {
        scope.launch { if (store.hasPeers) radio.listen() else radio.stopListening() }
    }

    private fun startNode() {
        val saved = store.load()
        val config = NodeConfig(
            device = describeThisDevice(),
            listenPort = PORT,
            bindAddress = "0.0.0.0",
            discovery = true,
            wakeMacs = emptyList(),
        )
        // Set before starting, because the first events can arrive immediately.
        _state.value = LinkState(LinkStatus.Running, saved.peers.map { LinkedDevice(it) })
        val listener = object : NodeListener {
            override fun onEvent(event: NodeEvent) {
                events.trySend(event)
            }
        }
        node = Node.start(config, saved.identity, saved.peers, listener)
        val localNetworks = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        connectivity.registerNetworkCallback(localNetworks, networkCallback)
        // Android repeats the latest battery state right after registering.
        context.registerReceiver(
            batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED,
        )
        context.registerReceiver(
            bluetoothReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            Context.RECEIVER_NOT_EXPORTED,
        )
        listenForCalls()
    }

    private fun handle(event: NodeEvent) {
        val before = _state.value.devices.map { it.peer }
        _state.update { it.after(event) }
        val after = _state.value.devices.map { it.peer }
        if (after != before) {
            try {
                store.savePeers(after)
            } catch (e: Exception) {
                Log.e(TAG, "The device list could not be saved", e)
            }
            if (after.isEmpty() != before.isEmpty()) listenForCalls()
        }
        when (event) {
            is NodeEvent.Paired -> _paired.tryEmit(event.peer)
            is NodeEvent.CodeClosed -> _codeClosed.tryEmit(Unit)
            is NodeEvent.WakeUp -> {
                val caller = after.find { it.deviceId == event.deviceId }
                if (caller != null) alert.ring(caller.deviceId, caller.name, overBluetooth = false)
            }
            else -> Unit
        }
    }

    private suspend fun <T> withNode(action: (Node) -> T): T = withContext(Dispatchers.IO) {
        // The user may have stopped the link from its notification. Only the open
        // app gets here, so starting the service is allowed.
        if (state.value.status == LinkStatus.Stopped) LinkService.start(context)
        state.first { it.status != LinkStatus.Stopped }
        val running = lifecycle.withLock { node } ?: throw CoreException.Stopped()
        action(running)
    }

    private fun readBattery(intent: Intent): DeviceStatus {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).toUByte() else null
        val charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return DeviceStatus(percent, charging)
    }

    private fun describeThisDevice() = DeviceInfo(
        name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?: Build.MODEL,
        kind = if (context.resources.configuration.smallestScreenWidthDp >= TABLET_WIDTH_DP) {
            DeviceKind.TABLET
        } else {
            DeviceKind.PHONE
        },
        model = "${Build.MANUFACTURER} ${Build.MODEL}",
        appVersion = BuildConfig.VERSION_NAME,
    )

    private companion object {
        const val TAG = "LinkManager"
        const val TABLET_WIDTH_DP = 600
        val PORT: UShort = 47800u
    }
}
