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
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.example.ecolink.Settings as Choices
import com.example.ecolink.BuildConfig
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DeviceInfo
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.DisconnectReason
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeConfig
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.NodeListener
import com.example.ecolink.core.PairingCode
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.core.StreamAction
import com.example.ecolink.core.StreamKind
import com.example.ecolink.wake.WakeAlert
import com.example.ecolink.wake.WakeRadio
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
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
    private val bluetooth: BluetoothLink,
    private val alert: WakeAlert,
    private val ownStatus: OwnStatus,
    private val background: Background,
    private val choices: Choices,
    private val features: Provider<Set<@JvmSuppressWildcards Feature>>,
) {
    private val scope = backgroundScope(Dispatchers.IO, "LinkManager")
    private val lifecycle = Mutex()

    // Runs start and stop requests in the order they were made.
    private val inOrder = Dispatchers.IO.limitedParallelism(1)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val events = Channel<() -> Unit>(Channel.UNLIMITED)

    @Volatile
    private var node: Node? = null

    private val _state = MutableStateFlow(LinkState(off = choices.values.value.off))
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _shown = MutableStateFlow(_state.value)

    /** The same for the screen, which does not change when a connection is back within a few seconds. */
    val shown: StateFlow<LinkState> = _shown.asStateFlow()

    /** Connections that broke off and may come back at once: device and what happens if they do not. */
    private val lost = ConcurrentHashMap<String, Job>()

    /** Whether the connection to a device is gone, but only since a few seconds. */
    fun isJustLost(deviceId: String) = lost.containsKey(deviceId)

    private val _paired = MutableSharedFlow<PeerRecord>(extraBufferCapacity = 4)

    /** Emits every newly paired device. */
    val paired: SharedFlow<PeerRecord> = _paired.asSharedFlow()

    private val _codeClosed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the shown code was closed after too many wrong attempts. */
    val codeClosed: SharedFlow<Unit> = _codeClosed.asSharedFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = retryNow()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            localNetwork.found(network, properties)
            bluetooth.isUrgent = false
            chooseNetwork()
            retryNow()
        }

        override fun onLost(network: Network) {
            localNetwork.lost(network)
            chooseNetwork()
            bluetooth.isUrgent = localNetwork.isEmpty
            retryNow()
            bluetooth.retryNow()
        }

        private fun retryNow() {
            node?.networkChanged()
        }
    }

    private val localNetwork = LocalNetwork(connectivity)

    @Volatile
    private var isRefused = false

    /** Called often, because Android tells apps neither about its own hotspot nor about every change of the default. */
    private fun chooseNetwork() {
        val running = node ?: return
        try {
            running.useNetwork(localNetwork.choose()?.networkHandle?.toULong())
            isRefused = false
        } catch (e: CoreException) {
            // For example a VPN that forbids it. The next round tries again.
            if (!isRefused) Log.w(TAG, "The local network cannot be chosen: ${e.message}")
            isRefused = true
        }
    }

    private var calling: Job? = null

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Android forgets scans when Bluetooth is turned off.
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state == BluetoothAdapter.STATE_ON) {
                listenForCalls()
                bluetooth.retryNow()
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Waiting times that grew during the night are pointless now.
            node?.networkChanged()
        }
    }

    // Wi-Fi drops discovery packets without this lock. It costs battery, so it is
    // held only while a paired device is missing.
    private val multicastLock = context.getSystemService(WifiManager::class.java)
        .createMulticastLock("EcoLink discovery")
        .apply { setReferenceCounted(false) }

    init {
        // One consumer keeps events in order and off the core's own threads.
        scope.launch {
            for (event in events) {
                try {
                    event()
                } catch (e: Exception) {
                    // Without this, one bad event would silence the whole app.
                    Log.e(TAG, "An event could not be handled", e)
                }
                _shown.update { _state.value.steady(it, lost.keys) }
            }
        }
        scope.launch { state.collect { new -> _shown.update { new.steady(it, lost.keys) } } }
        scope.launch { watch() }
        scope.launch {
            choices.values.map { it.off }.distinctUntilChanged().collect { off ->
                val before = _state.getAndUpdate { it.withOff(off) }
                // At once, so that other devices no longer show it.
                if (node != null) refreshAbilities()
                val turnedOff = Part.entries.filter { it.isOn(before.off) && !it.isOn(off) }.toSet()
                val turnedOn = Part.entries.filter { !it.isOn(before.off) && it.isOn(off) }
                if (turnedOff.isNotEmpty()) everyFeature { it.onTurnedOff(turnedOff) }
                tellFeatures(before, _state.value)
                if (turnedOn.isNotEmpty()) connectedDevices().forEach { id -> everyFeature { it.onConnected(id) } }
            }
        }
        scope.launch { background.watch(onThawed = { node?.networkChanged() }) }
        scope.launch {
            state.map { it.isSearching }.distinctUntilChanged().collect { searching ->
                if (searching) multicastLock.acquire() else multicastLock.release()
            }
        }
    }

    /** When each device was last heard of. */
    private val heard = ConcurrentHashMap<String, Long>()

    /** Notices what nobody announces: devices that went away silently, permissions and free storage. */
    private suspend fun watch() {
        var round = 0
        while (true) {
            delay(WATCH_MS)
            if (node == null) continue
            // This clock stands still while the device sleeps, and nothing can arrive then.
            val now = SystemClock.uptimeMillis()
            val quiet = heard.filterValues { now - it > QUIET_MS }.keys
            _state.update { it.withQuiet(quiet) }
            chooseNetwork()
            if (++round % CHECK_ROUNDS != 0) continue
            ownStatus.refresh()
            everyFeature { it.onCheck() }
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
                lost.values.forEach(Job::cancel)
                lost.clear()
                bluetooth.stop()
                connectivity.unregisterNetworkCallback(networkCallback)
                localNetwork.clear()
                ownStatus.stop()
                context.unregisterReceiver(bluetoothReceiver)
                context.unregisterReceiver(screenReceiver)
                // Not closed: another thread may still hold it, and calls on a
                // stopped node are harmless. The garbage collector frees it.
                stopping.stop()
                _state.update { state ->
                    LinkState(devices = state.devices.map { LinkedDevice(it.peer) }, off = state.off).withPaused(state.paused)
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

    /** Disconnects a device, or connects it again. It stays paired, and the choice outlives a restart. */
    suspend fun setPaused(deviceId: String, paused: Boolean) {
        _state.update { it.withPaused(if (paused) it.paused + deviceId else it.paused - deviceId) }
        store.paused = _state.value.paused
        withNode {
            it.setPaused(deviceId, paused)
            if (!paused) it.networkChanged()
        }
        if (!paused) bluetooth.retryNow()
    }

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
        bluetooth.retryNow()
    }

    private fun startNode() {
        val saved = store.load()
        val config = NodeConfig(
            device = describeThisDevice(),
            listenPort = PORT,
            bindAddress = "0.0.0.0",
            discovery = true,
            wakeMacs = emptyList(),
            features = abilities(),
            receiveFolder = receiveFolder.path,
        )
        // Set before starting, because the first events can arrive immediately.
        _state.value = LinkState(
            LinkStatus.Running, saved.peers.map { LinkedDevice(it) }, off = choices.values.value.off,
        ).withPaused(store.paused)
        val listener = object : NodeListener {
            override fun onEvent(event: NodeEvent) {
                events.trySend { handle(event) }
            }
        }
        val started = Node.start(config, saved.identity, saved.peers, listener)
        store.paused.forEach { started.setPaused(it, true) }
        node = started
        features.get().forEach { it.onStart(started) }
        val localNetworks = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        connectivity.registerNetworkCallback(localNetworks, networkCallback)
        ownStatus.start(::abilities) { node?.setStatus(it) }
        context.registerReceiver(
            bluetoothReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            Context.RECEIVER_NOT_EXPORTED,
        )
        context.registerReceiver(
            screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED,
        )
        val missing = state.map { all -> all.devices.any { !it.isConnected && !it.isPaused } }.distinctUntilChanged()
        bluetooth.start(scope, started, missing) {
            state.value.devices.filter { !it.isConnected && !it.isPaused }.map { it.peer.name }.toSet()
        }
        listenForCalls()
    }

    private fun handle(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionUp -> heard[event.deviceId] = SystemClock.uptimeMillis()
            is NodeEvent.Latency -> heard[event.deviceId] = SystemClock.uptimeMillis()
            is NodeEvent.SessionDown -> {
                heard -= event.deviceId
                // Before the state changes, so that the screen never shows it as away in between.
                if (event.reason == DisconnectReason.LOST) waitFor(event) else lost.remove(event.deviceId)?.cancel()
            }
            else -> Unit
        }
        if (isTurnedOff(event)) return
        val old = _state.getAndUpdate { it.after(event) }
        val before = old.devices.map { it.peer }
        if (event is NodeEvent.Paired || event is NodeEvent.PeerRemoved) store.paused = _state.value.paused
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
        when (event) {
            is NodeEvent.SessionUp -> lost.remove(event.deviceId)?.cancel()
            is NodeEvent.PeerRemoved -> lost.remove(event.deviceId)?.cancel()
            is NodeEvent.SessionDown -> if (lost.containsKey(event.deviceId)) {
                // The others only hear of it if the device does not come back soon.
                everyFeature { it.onLost(event.deviceId) }
                return
            }
            else -> Unit
        }
        everyFeature { it.onEvent(event) }
        if (event is NodeEvent.SessionUp) everyFeature { it.onConnected(event.deviceId) }
        if (event is NodeEvent.SessionUp || event is NodeEvent.Status) tellFeatures(old, _state.value)
    }

    /** Reports later that the device is away, unless it is back by then. */
    private fun waitFor(event: NodeEvent.SessionDown) {
        val waiting = scope.launch {
            delay(LOST_MS)
            // Back in the queue, so that it cannot overtake a new connection.
            events.trySend { if (lost.remove(event.deviceId) != null) everyFeature { it.onEvent(event) } }
        }
        lost.put(event.deviceId, waiting)?.cancel()
    }

    private inline fun everyFeature(action: (Feature) -> Unit) {
        for (feature in features.get()) {
            try {
                action(feature)
            } catch (e: Exception) {
                // One broken feature must not stop the others.
                Log.e(TAG, "${feature.javaClass.simpleName} failed", e)
            }
        }
    }

    /** What connected devices can do together with this one has changed. */
    private fun tellFeatures(before: LinkState, after: LinkState) {
        after.lostSince(before).forEach { (id, gone) -> everyFeature { it.onGone(id, gone) } }
        after.gainedSince(before).keys.forEach { id -> everyFeature { it.onConnected(id) } }
    }

    fun isOn(part: Part): Boolean = part.isOn(choices.values.value.off)

    /** An older version, or a device that does not know yet, may still use what is turned off here. */
    private fun isTurnedOff(event: NodeEvent): Boolean = when (event) {
        is NodeEvent.Message -> event.message.partsHere.let { parts -> parts.isNotEmpty() && parts.none(::isOn) }
        is NodeEvent.StreamStarted -> !isOn(event.kind.part).also { on ->
            if (!on) node?.takeStream(event.streamId)?.stop()
        }
        is NodeEvent.StreamControl -> !isOn(event.kind.part).also { on ->
            if (!on && event.action is StreamAction.Request) refuse(event.deviceId, event.kind)
        }
        else -> false
    }

    private fun refuse(deviceId: String, kind: StreamKind) {
        try {
            node?.controlStream(deviceId, kind, StreamAction.Stop("declined"))
        } catch (e: CoreException) {
            Log.i(TAG, "The other device is gone: ${e.javaClass.simpleName}")
        }
    }

    /** Sends a message if the device is connected and the user has not turned it off. Never starts the link. */
    fun send(deviceId: String, message: FeatureMessage): Boolean = try {
        val running = node.takeIf { message.parts.isEmpty() || message.parts.any(::isOn) }
        running?.send(deviceId, message)
        running != null
    } catch (_: CoreException) {
        false
    }

    fun isPc(deviceId: String): Boolean =
        state.value.devices.any { it.peer.deviceId == deviceId && it.peer.kind == DeviceKind.PC }

    fun connectedPcs(): List<String> =
        state.value.devices.filter { it.isConnected && it.peer.kind == DeviceKind.PC }.map { it.peer.deviceId }

    fun connectedDevices(): List<String> =
        state.value.devices.filter { it.isConnected }.map { it.peer.deviceId }

    /** What this device can do now. */
    fun abilities() = usable(features.get().flatMap { it.abilities }, choices.values.value.off).sorted()

    /** Tells other devices what this one can do now, after the user allowed or forbade something. */
    fun refreshAbilities() = ownStatus.refresh()

    /** The running node, or null. Does not start anything. */
    val current: Node? get() = node

    /** Runs [action] in the background with the running node, starting the link if necessary. */
    suspend fun <T> withNode(action: (Node) -> T): T = withContext(Dispatchers.IO) {
        // The user may have stopped the link from its notification. Only the open
        // app gets here, so starting the service is allowed.
        if (state.value.status == LinkStatus.Stopped) LinkService.start(context)
        state.first { it.status != LinkStatus.Stopped }
        val running = lifecycle.withLock { node } ?: throw CoreException.Stopped()
        action(running)
    }

    val ownKind: DeviceKind
        get() = if (context.resources.configuration.smallestScreenWidthDp >= TABLET_WIDTH_DP) {
            DeviceKind.TABLET
        } else {
            DeviceKind.PHONE
        }

    /** Some brands leave a model number as the name, while the Bluetooth name is readable. */
    private fun ownName(): String {
        val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        if (!name.isNullOrBlank() && name != Build.MODEL) return name
        return bluetooth.ownName ?: Build.MODEL
    }

    private fun describeThisDevice() = DeviceInfo(
        name = ownName(),
        kind = ownKind,
        model = "${Build.MANUFACTURER} ${Build.MODEL}",
        appVersion = BuildConfig.VERSION_NAME,
    )

    private companion object {
        const val TAG = "LinkManager"
        const val TABLET_WIDTH_DP = 600
        const val WATCH_MS = 3_000L

        /** Devices send something every 4 seconds, and the core reports it every 3 seconds. */
        const val QUIET_MS = 12_000L
        const val CHECK_ROUNDS = 5

        /** Most connections that break off are back by then, for example after a change of the network. */
        const val LOST_MS = 4_000L
        val PORT: UShort = 47800u
    }
}
