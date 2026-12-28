package com.example.ecolink.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.test.performScrollTo
import com.example.ecolink.link.Part
import com.example.ecolink.link.Problem
import com.example.ecolink.link.withLabels
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.example.ecolink.core.CommandInfo
import com.example.ecolink.core.NowPlayingInfo
import com.example.ecolink.core.PlayerInfo
import com.example.ecolink.core.SimInfo
import com.example.ecolink.core.SoundOutput
import com.example.ecolink.ui.device.CommandsPanel
import com.example.ecolink.ui.device.PlayerPanel
import com.example.ecolink.ui.devices.DeviceHelp
import com.example.ecolink.ui.devices.DeviceMap
import com.example.ecolink.ui.devices.ProblemNotice
import com.example.ecolink.ui.devices.Traffic
import com.example.ecolink.ui.pairing.CodeState
import com.example.ecolink.ui.pairing.ShownCode
import com.example.ecolink.ui.pairing.qrMatrix
import com.example.ecolink.ui.pairing.toBitmap
import com.example.ecolink.ui.remote.RemoteContent
import com.example.ecolink.ui.remote.RemotePage
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.calls.DialerValues
import com.example.ecolink.core.AppInfo
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallMember
import com.example.ecolink.core.CallRoute
import com.example.ecolink.core.CallsInfo
import com.example.ecolink.core.ContactInfo
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.DeviceStatus
import com.example.ecolink.core.FileEntry
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.core.RecentCallInfo
import com.example.ecolink.core.SmsMessage
import com.example.ecolink.core.SmsThread
import com.example.ecolink.core.StreamKind
import com.example.ecolink.core.StreamOptions
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import com.example.ecolink.files.SyncProgress
import com.example.ecolink.files.SyncedFolder
import com.example.ecolink.link.LinkState
import com.example.ecolink.link.LinkStatus
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.streams.StreamState
import com.example.ecolink.ui.apps.AppsContent
import com.example.ecolink.ui.browse.GalleryTile
import com.example.ecolink.ui.calls.CallScreen
import com.example.ecolink.ui.calls.DialerTools
import com.example.ecolink.ui.calls.PersonContent
import com.example.ecolink.ui.device.AppStrip
import com.example.ecolink.ui.device.ConnectButton
import com.example.ecolink.ui.device.ControlGroup
import com.example.ecolink.ui.device.ControlGroups
import com.example.ecolink.ui.device.ControlState
import com.example.ecolink.ui.device.ControlTiles
import com.example.ecolink.ui.device.DeviceHeader
import com.example.ecolink.ui.device.SoundPanel
import com.example.ecolink.ui.device.SyncedFolders
import com.example.ecolink.ui.device.controlsFor
import com.example.ecolink.ui.device.stream
import com.example.ecolink.ui.devices.DeviceActions
import com.example.ecolink.ui.devices.DevicesContent
import com.example.ecolink.ui.devices.Quick
import com.example.ecolink.ui.devices.quickActions
import com.example.ecolink.ui.messages.Conversation
import com.example.ecolink.ui.messages.MessagesContent
import com.example.ecolink.ui.settings.PartsContent
import com.example.ecolink.ui.settings.ReceiveFolderItem
import com.example.ecolink.ui.setup.SetupContent
import com.example.ecolink.ui.setup.SetupStep
import com.example.ecolink.ui.theme.EcolinkTheme
import com.example.ecolink.ui.transfers.TransferRow
import com.example.ecolink.ui.viewer.Viewer
import com.example.ecolink.files.Speed
import com.example.ecolink.ui.viewer.CameraSettings
import com.example.ecolink.ui.viewer.CameraRemote
import com.example.ecolink.ui.calls.CallBubble
import com.example.ecolink.streams.USUAL_CAMERA
import com.example.ecolink.core.CameraState
import com.example.ecolink.core.CameraLens
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Box
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "w412dp-h915dp-port-xhdpi"
private const val TABLET = "w1280dp-h800dp-land-mdpi"

/**
 * Every screen opens with real data. `recordRoborazziPlayDebug` also saves
 * pictures to app/build/outputs/roborazzi.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = PHONE)
open class ScreensTest {
    /** Where the pictures go, and how large the user wants texts. */
    protected open val folder = ""
    protected open val fontScale = 1f

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val now = System.currentTimeMillis()
    private val all = setOf("screen", "camera", "microphone", "system_audio", "speaker", "viewer")

    private fun device(id: String, name: String, kind: DeviceKind, status: DeviceStatus?, vararg features: String) =
        LinkedDevice(
            PeerRecord(id, name, kind, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList(), ByteArray(0)),
            address = status?.let { "192.168.1.5:47800" }, latencyMs = status?.let { 125 }, status = status,
            offered = features.toSet(),
        )

    private fun status(percent: Int, charging: Boolean = false) = DeviceStatus(
        percent.toUInt(), charging, 82_000_000_000u, 256_000_000_000u, "Galaxy Buds", emptyList(),
        "wifi", 3u, 4u, "normal", 60u, false, false, emptyList(),
    )

    private val phone = device(
        "p", "T2 Pro 5G", DeviceKind.PHONE, status(76), "files", "browse", "clipboard", "calls", "sms", "apps",
        "screen", "camera", "microphone", "system_audio", "speaker", "sound_settings", "do_not_disturb", "viewer",
    )
    private val pc = device("c", "Study PC", DeviceKind.PC, status(41, true), "files", "browse", "speaker")
    private val tablet = device("t", "Galaxy Tab S9 FE", DeviceKind.TABLET, null)

    private val apps = listOf("Calendar", "Camera", "Chrome", "Gallery", "Maps", "Music", "Notes", "Photos").map {
        AppInfo(it, it, icon(it))
    }

    private fun icon(name: String): ByteArray {
        val picture = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(picture).drawColor(Color.HSVToColor(floatArrayOf(name.hashCode().mod(360).toFloat(), 0.6f, 0.9f)))
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun picture(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                EcolinkTheme(dark, content)
            }
        }
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(500)
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/$folder$name.png")
        val problems = layoutProblems(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        assertEquals("$folder$name", emptyList<String>(), problems)
    }

    @Composable
    private fun Devices(devices: List<LinkedDevice>) = DevicesContent(
        LinkState(LinkStatus.Running, devices), DeviceKind.TABLET, SnackbarHostState(), {}, {}, {},
        DeviceActions(), if (devices.size == 3) listOf(Problem.StopsWhenLocked, Problem.BluetoothOff) else emptyList(),
        progress = if (devices.size == 2) 3 to 0.4f else 0 to 0f, onPhone = {},
    )

    @Test fun devices() = picture("devices") { Devices(listOf(phone, pc, tablet)) }
    @Test fun devicesDark() = picture("devices-dark", dark = true) { Devices(listOf(phone, pc.copy(isPaused = true, address = null, status = null))) }
    @Test fun welcome() = picture("welcome") { Devices(emptyList()) }
    @Test @Config(qualifiers = TABLET) fun devicesTablet() = picture("devices-tablet") { Devices(listOf(phone, pc, tablet)) }

    /** The largest supported group is this device and 14 others. */
    private val many = List(14) { index ->
        val name = listOf("Galaxy A56", "Living room tablet with a long name", "T2 Pro 5G")[index % 3]
        val one = when {
            index == 0 -> pc
            index % 5 == 4 -> tablet.copy(peer = tablet.peer.copy(name = name))
            else -> phone.copy(peer = phone.peer.copy(name = name))
        }
        one.copy(peer = one.peer.copy(deviceId = "d$index", pairedAtMs = index.toLong()))
    }.withLabels()

    @Test fun manyDevices() = picture("devices-many") { Devices(many) }
    @Test @Config(qualifiers = TABLET) fun manyDevicesTablet() = picture("devices-many-tablet") { Devices(many) }
    @Test fun fourDevices() = picture("devices-four") { Devices(many.take(4)) }
    @Test fun fiveDevices() = picture("devices-five") { Devices(many.take(5)) }

    @Test fun allDevicesCanBeReached() {
        rule.setContent { EcolinkTheme { Devices(many) } }
        rule.onNode(hasScrollToKeyAction()).performScrollToKey("d13")
        rule.onNode(hasText(many.last().label) and hasClickAction()).assertIsDisplayed()
    }

    @Test fun dialerWithManyPhones() = picture("dialer-many-phones") {
        Scaffold { insets ->
            CallScreen(
                quiet, book, "", {}, Modifier.fillMaxSize().padding(insets),
                phones = many.associate { it.peer.deviceId to it.label }, phone = "d9",
            )
        }
    }

    @Test fun callWithManyTakers() = picture("call-many") {
        Scaffold { insets ->
            CallScreen(
                talking, book, "", {}, Modifier.fillMaxSize().padding(insets),
                takers = many.associate { it.peer.deviceId to it.label },
            )
        }
    }

    @Composable
    private fun Panel() = Scaffold(topBar = { BackBar("", {}) { ConnectButton(false) {} } }) { insets ->
        Column(Modifier.padding(insets).verticalScroll(rememberScrollState()).pageWidth().padding(16.dp)) {
            val states = controlsFor(phone, all).map { control ->
                val key = control.stream?.let { StreamKey("p", it.first, it.second) }
                val options = StreamOptions(emptyList(), 1920u, 60u, 0u, null, 0u)
                ControlState(control, key?.kind == StreamKind.SYSTEM_AUDIO, key, key?.let { StreamState(options) })
            }
            DeviceHeader(phone)
            ControlTiles(states.filter { it.control.group == ControlGroup.Use }) {}
            AppStrip(apps, {}, {})
            SoundPanel(checkNotNull(phone.status), phone.features) { _, _ -> }
            val camera = SyncedFolder("p", "1", "Camera")
            SyncedFolders(
                listOf(camera to SyncProgress(true, 12), camera.copy(name = "Documents") to SyncProgress(false)), {}, {}, {},
            )
            ControlGroups(states.filter { it.control.group != ControlGroup.Use }, { _, _ -> }, {})
        }
    }

    @Test @Config(qualifiers = "w412dp-h2300dp-port-xhdpi") fun panel() = picture("panel") { Panel() }
    @Test fun panelDark() = picture("panel-dark", dark = true) { Panel() }
    @Test @Config(qualifiers = TABLET) fun panelTablet() = picture("panel-tablet") { Panel() }

    private val book = PhoneBookInfo(
        listOf(
            ContactInfo("Asha", listOf("+91 98765 43210", "080 5550 1234"), "1", true, listOf("Mobile", "Home")),
            ContactInfo("Ravi", listOf("+91 91234 56789"), "2", false, listOf("Mobile")),
        ),
        listOf(
            RecentCallInfo("Asha", "+91 98765 43210", now - 600_000, "missed", 0u, "1", "SIM 1"),
            RecentCallInfo("", "080 1234 5678", now - 7_200_000, "outgoing", 65u, "2", ""),
            RecentCallInfo("Ravi", "+91 91234 56789", now - 90_000_000, "incoming", 65u, "3", ""),
        ),
        emptyList(), blocked = emptyList(), canBlock = true, canEdit = true,
    )
    private val tools = DialerTools(DialerValues(listOf("On my way."), mapOf('2' to "+91 98765 43210")), message = { _, _ -> })
    private val ringing = CallsInfo(
        listOf(CallInfo("1", "+91 98765 43210", "Asha", "ringing", 0, false, false, emptyList())), false, emptyList(), true, "",
    )
    private val conference = CallsInfo(
        listOf(
            CallInfo(
                "1", "", "Conference", "active", now - 65_000, true, false,
                listOf(CallMember("2", "Asha", "1"), CallMember("3", "Ravi", "2")),
            )
        ),
        false, emptyList(), true, "",
    )
    private val talking = CallsInfo(
        listOf(CallInfo("1", "+91 98765 43210", "Asha", "active", now - 65_000, true, false, emptyList())), false,
        listOf(CallRoute("1", "Earpiece", "earpiece", true), CallRoute("2", "Speaker", "speaker", false)), true, "",
    )

    @Composable
    private fun Calls(calls: CallsInfo) = Scaffold { insets ->
        CallScreen(calls, book, "", {}, Modifier.fillMaxSize().padding(insets), mapOf("c" to "Study PC"), tools = tools)
    }

    @Test fun ringingPhone() = picture("ringing_phone") { Calls(ringing) }
    @Test fun conference() = picture("conference", dark = true) { Calls(conference) }
    @Test fun person() = picture("person") {
        Scaffold { insets ->
            Column(Modifier.padding(insets).padding(16.dp).verticalScroll(rememberScrollState())) {
                PersonContent("+91 98765 43210", book, tools, {}, {})
            }
        }
    }

    private val quiet = CallsInfo(emptyList(), false, emptyList(), false, "")

    @Test fun dialerWithTwoPhones() = picture("dialer-two-phones") {
        Scaffold { insets ->
            CallScreen(
                quiet, book, "", {}, Modifier.fillMaxSize().padding(insets),
                phones = mapOf("p" to "T2 Pro 5G", "q" to "T2 Pro 5G (2)"), phone = "p",
            )
        }
    }

    @Test fun quickActionsFitInOneRow() {
        assertEquals(listOf(Quick.Mirror, Quick.Calls, Quick.Files, Quick.Send), quickActions(phone))
        assertEquals(listOf(Quick.Files, Quick.Send, Quick.Ring), quickActions(pc))
        assertEquals(listOf(Quick.Wake, Quick.Send), quickActions(tablet))
        assertEquals(listOf(Quick.Connect), quickActions(tablet.copy(isPaused = true)))
        assertEquals(emptyList<Any>(), controlsFor(tablet.copy(isPaused = true), all))
        val asking = phone.copy(offered = setOf("calls_off"))
        assertEquals(listOf(Quick.Calls, Quick.Ring), quickActions(asking))
        // Turned off here: no files, neither now nor later. What is opened there would arrive as one.
        val off = setOf(Part.Files)
        assertEquals(listOf(Quick.Ring), quickActions(pc.copy(off = off)))
        assertEquals(listOf(Quick.Wake), quickActions(tablet.copy(off = off)))
    }

    @Test fun dialer() = picture("dialer") { Calls(quiet) }
    @Test fun dialerKeys() = picture("dialer-keys") {
        Scaffold { insets -> CallScreen(quiet, book, "98", {}, Modifier.fillMaxSize().padding(insets), tools = tools) }
    }
    @Test fun code() = picture("code") {
        Scaffold(topBar = { BackBar("Show code", {}) }) { insets ->
            Column(Modifier.padding(insets).verticalScroll(rememberScrollState()).pageWidth(480.dp).padding(16.dp)) {
                ShownCode(CodeState.Shown(qrMatrix("ecolink:" + "A1".repeat(120)).toBitmap().asImageBitmap(), 95))
            }
        }
    }
    @Test @Config(qualifiers = TABLET) fun dialerTablet() = picture("dialer-tablet", dark = true) { Calls(quiet) }
    @Test fun call() = picture("call") { Calls(talking) }
    @Test fun ringing() = picture("ringing", dark = true) {
        Calls(talking.copy(calls = talking.calls.map { it.copy(state = "ringing", connectedAtMs = 0) }))
    }

    private val threads = listOf(
        SmsThread("1", "Asha", listOf("+1"), "See you at six then!", now - 60_000, 2u),
        SmsThread("2", "", listOf("+91 80 1234"), "Your code is on its way", now - 9_000_000, 0u),
    )
    private val conversation = Conversation(
        "1", "Asha", "+1",
        listOf(
            SmsMessage("3", "See you at six then!", now - 60_000, false, "received", "", emptyList()),
            SmsMessage("2", "Yes, I will bring the tablet and the charger.", now - 120_000, true, "sent", "", emptyList()),
            SmsMessage("1", "Are you coming today?", now - 180_000, false, "received", "", emptyList()),
        ),
        sending = mapOf("4" to SmsMessage("4", "Great", now, true, "failed", "", emptyList())),
    )

    @Composable
    private fun Messages(open: Conversation?) =
        MessagesContent(
            threads, book, open, {}, { _, _ -> }, { _, _ -> }, {}, {}, {},
            sims = listOf(SimInfo("1", "Private"), SimInfo("2", "Work")),
        )

    @Test fun messages() = picture("messages") { Messages(null) }
    @Test fun conversation() = picture("conversation", dark = true) { Messages(conversation) }
    @Test @Config(qualifiers = TABLET) fun messagesTablet() = picture("messages-tablet") { Messages(conversation) }

    @Test
    fun gallery() = picture("gallery") {
        LazyVerticalGrid(GridCells.Adaptive(112.dp), contentPadding = PaddingValues(16.dp)) {
            items(9) {
                val type = if (it % 3 == 1) "video/mp4" else "image/jpeg"
                val photo = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366AA.toInt() + it * 900) }
                GalleryTile(FileEntry("$it", "a", false, 1u, 0, type), photo.asImageBitmap().takeIf { _ -> it != 5 }) {}
            }
        }
    }

    @Test fun touchpad() = picture("touchpad") { RemoteContent(true, {}, {}) }
    @Test fun slides() = picture("slides", dark = true) { RemoteContent(true, {}, {}, RemotePage.Slides) }
    @Test fun drawing() = picture("drawing") { RemoteContent(false, {}, {}, RemotePage.Drawing) }

    @Test fun pcPanels() = picture("pc-panels") {
        Scaffold { insets ->
            Column(Modifier.padding(insets).verticalScroll(rememberScrollState()).padding(16.dp)) {
                val outputs = listOf(SoundOutput("1", "Speakers", true), SoundOutput("2", "Headphones", false))
                SoundPanel(status(80).copy(ringer = "", muted = true, outputs = outputs), setOf("sound_settings"), { _, _ -> })
                val players = listOf(PlayerInfo("a", "Browser"), PlayerInfo("b", "Music"))
                PlayerPanel(NowPlayingInfo("Music", "A song", "Somebody", true, 60_000, 200_000, ByteArray(0), players, "b"), { _, _ -> })
                CommandsPanel(
                    listOf(
                        CommandInfo("1", "Lock", "lock", false), CommandInfo("2", "Shut down", "shut_down", true),
                        CommandInfo("3", "Start backup", "run", false),
                    ),
                ) {}
            }
        }
    }

    @Test fun aHeldKeyBelongsToTheNextLetterOnly() {
        val sent = mutableListOf<String>()
        rule.setContent { EcolinkTheme { RemoteContent(true, { sent += "${it.action} ${it.text}" }, {}) } }
        rule.onNodeWithText("Ctrl").performClick()
        val field = rule.onNode(hasSetTextAction())
        field.performTextInput("c")
        field.performTextInput("Hi")
        field.performTextReplacement("Ho")
        field.performImeAction()
        assertEquals(listOf("key ctrl+c", "text Hi", "key backspace", "text o", "key enter"), sent)
    }

    @Test fun tapsOnTheTouchpadAreClicks() {
        val sent = mutableListOf<String>()
        rule.setContent { EcolinkTheme { RemoteContent(true, { sent += it.action }, {}) } }
        val pad = rule.onNodeWithContentDescription("Touchpad")
        pad.performTouchInput { click() }
        assertEquals(listOf("click"), sent)
        sent.clear()
        pad.performTouchInput {
            advanceEventTime(1000)
            down(0, center); down(1, center + Offset(60f, 0f)); advanceEventTime(50); up(0); up(1)
        }
        assertEquals(listOf("right_click"), sent)
        sent.clear()
        pad.performTouchInput {
            advanceEventTime(1000)
            down(center); moveBy(Offset(100f, 0f)); moveBy(Offset(40f, 0f)); up()
        }
        assertEquals(setOf("move"), sent.toSet())
        sent.clear()
        // A tap, and at once a drag: something is moved.
        pad.performTouchInput {
            advanceEventTime(1000)
            down(center); advanceEventTime(30); up(); advanceEventTime(60)
            down(center); moveBy(Offset(100f, 0f)); up()
        }
        assertEquals(listOf("click", "button_down", "move", "button_up"), sent)
    }

    @Test fun parts() = picture("parts") { PartsContent(setOf(Part.Files, Part.Camera), {}) { _, _ -> } }

    @Test fun aSwitchTurnsAPartOff() {
        val changes = mutableListOf<Pair<Part, Boolean>>()
        rule.setContent { EcolinkTheme { PartsContent(setOf(Part.Files), {}) { part, on -> changes += part to on } } }
        rule.onNodeWithText("Clipboard").performScrollTo().performClick()
        rule.onNodeWithText("Send and receive files").performScrollTo().performClick()
        // Cannot be turned on without files.
        rule.onNodeWithText("Look through files").performScrollTo().performClick()
        assertEquals(listOf(Part.Clipboard to false, Part.Files to true), changes)
    }

    @Test fun apps() = picture("apps") { AppsContent(apps, {}, {}) }
    @Test fun cameraSettings() = picture("camera-settings", dark = true) {
        val lenses = listOf(CameraLens("0", "Back", "back", 0.6f, 8f, true), CameraLens("1", "Front", "front", 1f, 4f, false))
        val state = CameraState(
            lenses, "0", -4f, 4f, 0.5f, listOf("auto", "daylight", "cloudy", "incandescent", "fluorescent"), true, 65_000u,
            USUAL_CAMERA, "",
        )
        Surface { CameraSettings(CameraRemote(state, true, USUAL_CAMERA), true) {} }
    }

    @Test fun callBubble() = picture("call-bubble") {
        Box(Modifier.fillMaxSize().padding(24.dp)) { CallBubble(talking, talking.calls.first(), { _, _ -> }, {}, {}, {}, {}) }
    }

    @Test fun callOnAnotherPhone() = picture("call-elsewhere") {
        Scaffold { insets ->
            CallScreen(
                talking.copy(takenBy = "tablet"), book, "", {}, Modifier.fillMaxSize().padding(insets),
                mapOf("c" to "Study PC"), "p", "T2 Pro 5G", tools = tools,
            )
        }
    }

    @Test fun viewer() = picture("viewer", dark = true) { Viewer("T2 Pro 5G", null, true, true, null, {}, true, false, false, {}, {}, {}, {}) }
    @Test fun quiet() = picture("devices-quiet") { Devices(listOf(phone.copy(isQuiet = true))) }

    @Test fun through() = picture("devices-through") {
        val slow = phone.copy(peer = phone.peer.copy(deviceId = "slow"), address = "bluetooth:c", through = "Study PC")
        Devices(listOf(phone.copy(address = "relay:c", through = "Study PC"), slow, pc))
    }

    @Test fun mapThrough() = picture("map-through") {
        val far = phone.copy(address = "relay:${pc.peer.deviceId}", through = "Study PC")
        Maps(
            LinkState(LinkStatus.Running, listOf(far, pc)) to mapOf(far.peer.deviceId to Traffic(sends = true)),
            LinkState(LinkStatus.Running, listOf(phone.copy(address = "bluetooth"))) to emptyMap(),
            LinkState(LinkStatus.Running, listOf(phone)) to mapOf(phone.peer.deviceId to Traffic(true, true)),
        )
    }

    @Test fun mapGroups() = picture("map-groups") {
        val far = phone.copy(address = "bluetooth:${pc.peer.deviceId}", through = "Study PC")
        val third = phone.copy(peer = phone.peer.copy(deviceId = "third", name = "Old phone"), address = null)
        Maps(
            LinkState(LinkStatus.Running, listOf(far, pc, tablet)) to mapOf(far.peer.deviceId to Traffic(receives = true)),
            LinkState(LinkStatus.Running, listOf(far, pc, tablet.copy(address = "relay:${pc.peer.deviceId}"), third)) to emptyMap(),
        )
    }

    @Composable
    private fun Maps(vararg maps: Pair<LinkState, Map<String, Traffic>>) = Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp),
    ) { for ((state, traffic) in maps) DeviceMap(state, DeviceKind.TABLET, traffic = traffic) }

    @Test fun problems() = picture("problems") {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            for (problem in Problem.entries) ProblemNotice(problem, {}, {})
        }
    }

    @Test fun help() = picture("help") {
        val off = phone.copy(off = setOf(Part.Files, Part.Camera, Part.Messages))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            for (device in listOf(phone.copy(address = null), phone.copy(address = "bluetooth"), phone.copy(latencyMs = 900), off)) {
                DeviceHelp(device, {}, {})
            }
        }
    }

    @Test fun setup() = picture("setup") {
        SetupContent(
            listOf(
                SetupStep(R.drawable.ic_wifi, R.string.setup_network_title, R.string.setup_network_text, R.string.setup_allow, true) {},
                SetupStep(R.drawable.ic_bell, R.string.setup_notifications_title, R.string.setup_notifications_text, R.string.setup_allow, false) {},
                SetupStep(R.drawable.ic_bluetooth, R.string.setup_bluetooth_title, R.string.setup_bluetooth_text, R.string.setup_allow, false) {},
                SetupStep(R.drawable.ic_battery, R.string.setup_battery_title, R.string.setup_battery_text, R.string.setup_open, false) {},
            ),
            canContinue = true, onDone = {},
        )
    }

    @Test fun transfers() = picture("transfers") {
        Scaffold { insets ->
            Column(Modifier.padding(insets).verticalScroll(rememberScrollState()).padding(16.dp)) {
                Group(Modifier.padding(bottom = 16.dp)) { ReceiveFolderItem("From my devices", {}, {}) }
                TransferState.entries.forEachIndexed { index, state ->
                    ListRow(index, TransferState.entries.size) {
                        TransferRow(
                            Transfer("$index", "p", "Holiday video $index.mp4", index % 2 == 0, state, 90_000_000u, 40_000_000u, null, null),
                            "T2 Pro 5G", null, Speed(12_400_000, 4),
                        )
                    }
                }
            }
        }
    }
}
