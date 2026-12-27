package com.example.ecolink.link

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.example.ecolink.R
import com.example.ecolink.core.DisconnectReason
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Something on this device that keeps EcoLink from working well, with what the user can do about it. */
enum class Problem(@param:StringRes val title: Int, @param:StringRes val text: Int, @param:StringRes val fix: Int) {
    NoNetwork(R.string.problem_network, R.string.problem_network_text, R.string.problem_network_fix),
    StopsWhenLocked(R.string.background_title, R.string.background_text, R.string.background_fix),
    BluetoothNotAllowed(R.string.problem_nearby, R.string.problem_nearby_text, R.string.setup_allow),
    BluetoothOff(R.string.problem_bluetooth, R.string.problem_bluetooth_text, R.string.problem_bluetooth_fix),
    Unstable(R.string.problem_unstable, R.string.problem_unstable_text, R.string.problem_unstable_fix),
    Vpn(R.string.problem_vpn, R.string.problem_vpn_text, R.string.problem_vpn_fix),
    StorageFull(R.string.problem_storage, R.string.problem_storage_text, R.string.problem_storage_fix),
    NoNotifications(R.string.problem_notifications, R.string.problem_notifications_text, R.string.setup_allow),
}

/** What the state of this device is, as far as it matters here. */
data class Conditions(
    val hasDevices: Boolean = true,
    /** A paired device that the user wants is not connected. */
    val isMissingOne: Boolean = false,
    val hasNetwork: Boolean = true,
    val staysOnline: Boolean = true,
    val isBluetoothOn: Boolean = true,
    val isBluetoothAllowed: Boolean = true,
    val hasVpn: Boolean = false,
    val freeBytes: Long = Long.MAX_VALUE,
    val showsNotifications: Boolean = true,
    /** How often a connection was lost lately. */
    val drops: Int = 0,
)

/** Only what is certain, and only while it matters. A device that is just away is not a problem. */
fun problemsIn(now: Conditions): List<Problem> = if (!now.hasDevices) emptyList() else buildList {
    val needsBluetooth = now.isMissingOne || !now.hasNetwork
    if (!now.hasNetwork) add(Problem.NoNetwork)
    if (!now.staysOnline) add(Problem.StopsWhenLocked)
    if (needsBluetooth && !now.isBluetoothOn) add(Problem.BluetoothOff)
    if (needsBluetooth && now.isBluetoothOn && !now.isBluetoothAllowed) add(Problem.BluetoothNotAllowed)
    if (now.drops >= MANY_DROPS) add(Problem.Unstable)
    if (now.hasVpn && now.isMissingOne) add(Problem.Vpn)
    if (now.freeBytes < LITTLE_STORAGE) add(Problem.StorageFull)
    if (!now.showsNotifications) add(Problem.NoNotifications)
}

private const val MANY_DROPS = 3
private const val LITTLE_STORAGE = 500_000_000L

/** Looks for [Problem]s while the link runs. */
@Singleton
class ProblemFinder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val background: Background,
) : Feature {
    private val preferences = context.getSharedPreferences("problems", Context.MODE_PRIVATE)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val notifications = context.getSystemService(NotificationManager::class.java)

    /** When connections were lost: device and time. */
    private val drops = ArrayDeque<Pair<String, Long>>()

    private val _problems = MutableStateFlow(emptyList<Problem>())

    /** Without those that the user has hidden. */
    val problems = _problems.asStateFlow()

    override fun onCheck() = check()

    override fun onEvent(event: NodeEvent) {
        // The network of this device being gone is another problem.
        if (event is NodeEvent.SessionDown && event.reason == DisconnectReason.LOST && hasLocalNetwork()) {
            synchronized(drops) { drops += event.deviceId to SystemClock.elapsedRealtime() }
        }
        if (event is NodeEvent.SessionDown || event is NodeEvent.SessionUp || event is NodeEvent.PeerRemoved) check()
    }

    /** The user does not want to see it. It comes back if it was solved and happens again. */
    fun hide(problem: Problem) {
        hidden = hidden + problem.name
        check()
    }

    @Synchronized
    fun check() {
        val all = problemsIn(conditions())
        val names = all.map { it.name }.toSet()
        if (hidden.any { it !in names }) hidden = hidden.intersect(names)
        _problems.value = all.filter { it.name !in hidden }
    }

    private var hidden: Set<String>
        get() = preferences.getStringSet(HIDDEN, null).orEmpty().toSet()
        set(names) = preferences.edit { putStringSet(HIDDEN, names) }

    private fun conditions(): Conditions {
        val devices = link.state.value.devices
        val since = SystemClock.elapsedRealtime() - LATELY_MS
        val worst = synchronized(drops) {
            while (drops.isNotEmpty() && drops.first().second < since) drops.removeFirst()
            drops.groupingBy { it.first }.eachCount().values.maxOrNull() ?: 0
        }
        val active = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        return Conditions(
            hasDevices = devices.isNotEmpty(),
            isMissingOne = devices.any { !it.isConnected && !it.isPaused },
            hasNetwork = hasLocalNetwork(),
            // Allowed but frozen all the same: some brands have a second switch.
            staysOnline = background.isAllowed && !background.wasFrozen.value,
            isBluetoothOn = bluetooth == null || bluetooth.isEnabled,
            isBluetoothAllowed = bluetooth == null || context.isGranted(Manifest.permission.BLUETOOTH_CONNECT),
            hasVpn = active?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
            freeBytes = StatFs(Environment.getDataDirectory().path).availableBytes,
            showsNotifications = notifications.areNotificationsEnabled(),
            drops = worst,
        )
    }

    private companion object {
        const val HIDDEN = "hidden"
        const val LATELY_MS = 10 * 60_000L
    }
}
