package com.example.ecolink.ui.viewer

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.ecolink.R
import com.example.ecolink.core.CameraCapture
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.PointerInput
import com.example.ecolink.core.StreamAction
import com.example.ecolink.core.StreamKind
import com.example.ecolink.link.LinkManager
import com.example.ecolink.streams.Picture
import com.example.ecolink.streams.StreamCenter
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.streams.USUAL_CAMERA
import com.example.ecolink.streams.VideoPlayer
import com.example.ecolink.ui.FastWifi
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Shows the screen or camera of another device, and controls it where that device allows it. */
@AndroidEntryPoint
class ViewerActivity : ComponentActivity() {
    @Inject lateinit var streams: StreamCenter
    @Inject lateinit var link: LinkManager
    private lateinit var key: StreamKey

    /** Belongs to the picture, unless it was already playing before. */
    private var ownsSound = false

    /** Only the picture in a small window, while the user does something else. */
    private var isSmall by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kind = StreamKind.entries.getOrNull(intent.getIntExtra(KIND, -1))
        val device = intent.getStringExtra(DEVICE)
        if (kind == null || device == null) {
            finish()
            return
        }
        key = StreamKey(device, kind, incoming = true)
        enableEdgeToEdge(
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The other device has its own bars in the picture. A swipe from the edge shows these.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        ownsSound = savedInstanceState?.getBoolean(OWNS_SOUND) ?: false
        if (savedInstanceState == null && key !in streams.pictures.value) streams.request(key)
        addOnPictureInPictureModeChangedListener { isSmall = it.isInPictureInPictureMode }
        lifecycleScope.launch { watchForEnd() }
        lifecycleScope.launch { watchForRefusal() }
        if (kind == StreamKind.SCREEN && savedInstanceState == null) lifecycleScope.launch { addSound() }
        setContent {
            FastWifi(unbuffered = true)
            val pictures by streams.pictures.collectAsStateWithLifecycle()
            val state by link.shown.collectAsStateWithLifecycle()
            val running by streams.running.collectAsStateWithLifecycle()
            val cameras by streams.cameras.collectAsStateWithLifecycle()
            val other = state.devices.find { it.peer.deviceId == device }
            val camera = if (kind != StreamKind.CAMERA) null else rememberCameraRemote(
                cameras[device], isFull = "camera_control" in other?.features.orEmpty(),
                options = streams.initial(key).options.camera ?: USUAL_CAMERA,
            ) { streams.controlCamera(device, it) }
            EcolinkTheme(darkTheme = true) {
                Viewer(
                    name = other?.label.orEmpty(),
                    picture = pictures[key],
                    canTouch = kind == StreamKind.SCREEN && "input" in other?.features.orEmpty(),
                    isLive = "live_touch" in other?.features.orEmpty(),
                    camera = camera,
                    onCapture = { streams.tell(device, kind, StreamAction.Capture(it)) },
                    isScreen = kind == StreamKind.SCREEN,
                    isSmall = isSmall,
                    sound = (sound in running).takeIf { "system_audio" in other?.features.orEmpty() },
                    onSound = {
                        ownsSound = sound !in running
                        if (sound in running) streams.stop(sound) else streams.listenTo(device, sound.kind)
                    },
                    onInput = { link.send(device, FeatureMessage.PointerInput(it)) },
                    onKeyFrame = { streams.tell(device, kind, StreamAction.KeyFrame(true)) },
                    onClose = ::finish,
                )
            }
        }
    }

    private val sound get() = StreamKey(key.deviceId, StreamKind.SYSTEM_AUDIO, incoming = true)

    /** A mirrored device is also heard, as soon as its user has allowed the picture. */
    private suspend fun addSound() {
        streams.pictures.first { key in it }
        val other = link.state.value.devices.find { it.peer.deviceId == key.deviceId }
        if (sound in streams.running.value || "system_audio" !in other?.features.orEmpty()) return
        ownsSound = true
        streams.listenTo(key.deviceId, sound.kind)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(OWNS_SOUND, ownsSound)
    }

    private suspend fun watchForEnd() {
        var wasShown = false
        streams.pictures.collect { pictures ->
            val isShown = key in pictures
            if (wasShown && !isShown) {
                // The connection is lost: the picture goes on by itself if it comes back soon.
                val isBack = streams.mayComeBack(key.deviceId) &&
                    withTimeoutOrNull(COME_BACK_MS) { streams.pictures.first { key in it } } != null
                if (!isBack) finish()
            }
            wasShown = isShown
        }
    }

    private suspend fun watchForRefusal() {
        streams.refused.collect {
            if (it != key || key in streams.pictures.value) return@collect
            Toast.makeText(this@ViewerActivity, R.string.viewer_refused, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    /** The picture goes on in a small window, so that everything else can be used at the same time. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val info = streams.pictures.value[key]?.info ?: return
        if (isInPictureInPictureMode || !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val turned = info.rotation == 90u || info.rotation == 270u
        val (width, height) = if (turned) info.height to info.width else info.width to info.height
        val shape = Rational(width.toInt(), height.toInt())
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(if (shape > WIDEST) WIDEST else if (shape < NARROWEST) NARROWEST else shape)
            .build()
        try {
            enterPictureInPictureMode(params)
        } catch (e: IllegalStateException) {
            // The user can forbid it in the settings. Then the picture ends in onStop.
            Log.i("Viewer", "No small window", e)
        }
    }

    /** Nobody looks any more, so nothing is sent any more. */
    override fun onStop() {
        super.onStop()
        val isSeen = isInPictureInPictureMode && getSystemService(PowerManager::class.java).isInteractive
        if (!isChangingConfigurations && !isSeen) finish()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // The small window was closed, not made large again.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!::key.isInitialized || !isFinishing) return
        streams.stop(key)
        if (ownsSound) streams.stop(sound)
    }

    companion object {
        private const val DEVICE = "device"
        private const val KIND = "kind"
        private const val OWNS_SOUND = "owns_sound"
        private const val COME_BACK_MS = 20_000L

        // What Android accepts for a small window.
        private val WIDEST = Rational(239, 100)
        private val NARROWEST = Rational(100, 239)

        fun intent(context: Context, deviceId: String, kind: StreamKind): Intent =
            Intent(context, ViewerActivity::class.java)
                // Each picture has a window of its own, so that several can be seen at once.
                .setData(Uri.fromParts("ecolink-view", "$deviceId/$kind", null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .putExtra(DEVICE, deviceId).putExtra(KIND, kind.ordinal)
    }
}

private fun input(action: String, from: Offset = Offset.Zero, to: Offset = from, ms: Long = 0, text: String = "") =
    PointerInput(action, from.x, from.y, to.x, to.y, ms.toUInt(), text, 0f)

/** [sound] is null when the device cannot share it. */
@Composable
internal fun Viewer(
    name: String,
    picture: Picture?,
    canTouch: Boolean,
    /** The device follows the finger, and does not wait until it is lifted. */
    isLive: Boolean,
    camera: CameraRemote?,
    onCapture: (CameraCapture) -> Unit,
    isScreen: Boolean,
    /** Without any buttons, because a small window cannot be touched. */
    isSmall: Boolean,
    sound: Boolean?,
    onSound: () -> Unit,
    onInput: (PointerInput) -> Unit,
    onKeyFrame: () -> Unit,
    onClose: () -> Unit,
) {
    var typing by remember { mutableStateOf(false) }
    var isFull by rememberSaveable { mutableStateOf(false) }
    var isAdjusting by rememberSaveable { mutableStateOf(false) }
    var hasVideoSound by rememberSaveable { mutableStateOf(true) }
    val short = isShort
    val context = LocalContext.current
    val problem = camera?.state?.problem.orEmpty()
    LaunchedEffect(camera?.state) {
        if (problem.isNotEmpty()) Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
    }
    val video: @Composable (Modifier) -> Unit = { size ->
        Box(size, Alignment.Center) {
            if (picture == null) Waiting(name) else key(picture.id) {
                val touch = when {
                    canTouch && isLive -> Modifier.pointerInput(picture.id) { liveTouches(onInput) }
                    canTouch -> Modifier.pointerInput(picture.id) { touches(onInput) }
                    camera != null -> Modifier.cameraTouches(camera)
                    else -> Modifier
                }
                Video(picture, onKeyFrame, touch)
            }
            if (isFull && !isSmall) {
                // Small and see-through: it lies over the picture.
                FilledIconButton(
                    onClick = { isFull = false },
                    modifier = Modifier.align(Alignment.CenterEnd).padding(4.dp).alpha(0.45f),
                ) { Icon(painterResource(R.drawable.ic_controls), stringResource(R.string.viewer_controls)) }
            }
        }
    }
    val typingBar: @Composable () -> Unit = {
        if (typing) TypingBar(onInput) { typing = false }
        if (camera != null && isAdjusting) CameraSettings(camera, hasVideoSound) { hasVideoSound = it }
        camera?.let { recordingTime(it.state) }?.let { time ->
            Text(
                "● $time", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(4.dp),
            )
        }
        if (isScreen && picture != null && !canTouch) {
            Text(
                stringResource(R.string.viewer_watch_only), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.75f),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
    val buttons: @Composable () -> Unit = {
        if (canTouch) {
            BarButton(R.drawable.ic_back, R.string.viewer_back) { onInput(input("back")) }
            BarButton(R.drawable.ic_home, R.string.viewer_home) { onInput(input("home")) }
            BarButton(R.drawable.ic_recents, R.string.viewer_recents) { onInput(input("recents")) }
            BarButton(R.drawable.ic_keyboard, R.string.viewer_type, typing) { typing = !typing }
        }
        if (camera != null && picture != null) {
            val isRecording = camera.state.recordingMs != null
            if (camera.state.cameras.size > 1 && !isRecording) {
                BarButton(R.drawable.ic_sync, R.string.camera_switch) { camera.switch() }
            }
            if (camera.lens?.torch == true) {
                BarButton(R.drawable.ic_light, R.string.option_light, camera.wish.torch) {
                    camera.wish = camera.wish.copy(torch = !camera.wish.torch)
                }
            }
            if (camera.canCapture) {
                BarButton(R.drawable.ic_shutter, R.string.camera_photo) {
                    onCapture(CameraCapture("photo", false))
                    Toast.makeText(context, R.string.camera_photo_sent, Toast.LENGTH_SHORT).show()
                }
            }
            if (camera.canCapture && camera.state.canRecord) {
                val icon = if (isRecording) R.drawable.ic_stop else R.drawable.ic_record
                val title = if (isRecording) R.string.camera_video_stop else R.string.camera_video
                BarButton(icon, title, isRecording) {
                    onCapture(CameraCapture(if (isRecording) "stop_video" else "start_video", hasVideoSound))
                    if (isRecording) Toast.makeText(context, R.string.camera_video_sent, Toast.LENGTH_SHORT).show()
                }
            }
            BarButton(R.drawable.ic_controls, R.string.camera_settings, isAdjusting) { isAdjusting = !isAdjusting }
        }
        if (sound != null) BarButton(R.drawable.ic_volume, R.string.streams_sound, sound, onSound)
        if (picture != null) {
            BarButton(R.drawable.ic_fullscreen, R.string.viewer_full) {
                typing = false
                isFull = true
            }
        }
        BarButton(R.drawable.ic_close, R.string.viewer_close, onClick = onClose)
    }
    val page = Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()
        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).imePadding()
    // The buttons are where they take the least from the picture. Nothing else says that the page is dark.
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        if (short) {
            Row(page) {
                Column(Modifier.weight(1f)) {
                    video(Modifier.weight(1f).fillMaxWidth())
                    if (!isFull && !isSmall) typingBar()
                }
                if (!isFull && !isSmall) {
                    Column(
                        Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                        Arrangement.Center,
                    ) { buttons() }
                }
            }
        } else {
            Column(page) {
                video(Modifier.weight(1f).fillMaxWidth())
                if (isFull || isSmall) return@Column
                typingBar()
                FlowRow(Modifier.fillMaxWidth().padding(8.dp), Arrangement.SpaceEvenly) { buttons() }
            }
        }
    }
}

@Composable
private fun BarButton(
    @DrawableRes icon: Int,
    @StringRes title: Int,
    isOn: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = if (isOn) IconButtonDefaults.filledIconButtonColors() else IconButtonDefaults.iconButtonColors()
    IconButton(onClick = onClick, colors = colors) { Icon(painterResource(icon), stringResource(title)) }
}

@Composable
private fun Waiting(name: String) {
    Column(
        Modifier.widthIn(max = 420.dp).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        CircularProgressIndicator()
        Text(
            stringResource(R.string.viewer_waiting, name), style = MaterialTheme.typography.titleMedium,
            color = Color.White, textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.viewer_waiting_text), textAlign = TextAlign.Center,
            color = Color.White.copy(alpha = 0.75f),
        )
    }
}

@Composable
private fun Video(picture: Picture, onKeyFrame: () -> Unit, touch: Modifier) {
    val info = picture.info
    val turned = info.rotation == 90u || info.rotation == 270u
    val shape = info.width.toFloat() / info.height.toFloat().coerceAtLeast(1f)
    AndroidExternalSurface(Modifier.aspectRatio(if (turned) 1 / shape else shape).then(touch)) {
        onSurface { surface, _, _ ->
            val player = try {
                VideoPlayer(picture, surface, onKeyFrame)
            } catch (e: RuntimeException) {
                Log.w("Viewer", "This picture cannot be shown", e)
                return@onSurface
            }
            onKeyFrame()
            try {
                awaitCancellation()
            } finally {
                player.stop()
            }
        }
    }
}

/** Sends every movement of the finger at once, but no more often than a screen shows it. */
private suspend fun PointerInputScope.liveTouches(onInput: (PointerInput) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    var last = down
    var sent = down.uptimeMillis
    fun send(action: String) {
        val at = Offset(
            (last.position.x / size.width).coerceIn(0f, 1f), (last.position.y / size.height).coerceIn(0f, 1f),
        )
        sent = last.uptimeMillis
        onInput(input(action, at, ms = last.uptimeMillis - down.uptimeMillis))
    }
    send("touch_down")
    try {
        while (true) {
            val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
            last = change
            change.consume()
            if (!change.pressed) break
            if (change.uptimeMillis - sent >= LIVE_MS) send("touch_move")
        }
    } finally {
        // Also when the picture is gone: the finger must not stay on the other screen.
        send("touch_up")
    }
}

private const val LIVE_MS = 8L

/** Turns each touch into a tap, a long press or a swipe, with positions from 0 to 1. */
private suspend fun PointerInputScope.touches(onInput: (PointerInput) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    val start = SystemClock.uptimeMillis()
    var last = down.position
    do {
        val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
        last = change.position
        change.consume()
    } while (change.pressed)
    fun Offset.relative() = Offset((x / size.width).coerceIn(0f, 1f), (y / size.height).coerceIn(0f, 1f))
    val time = SystemClock.uptimeMillis() - start
    val action = when {
        (last - down.position).getDistance() > viewConfiguration.touchSlop -> "swipe"
        time >= viewConfiguration.longPressTimeoutMillis -> "long_press"
        else -> "tap"
    }
    onInput(input(action, down.position.relative(), last.relative(), time))
}

/** Text goes to the field that is active on the other device. */
@Composable
private fun TypingBar(onInput: (PointerInput) -> Unit, onDone: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun send() {
        onInput(input("text", text = text.ifEmpty { "\n" }))
        text = ""
    }
    TextField(
        value = text, onValueChange = { text = it }, singleLine = true,
        placeholder = { Text(stringResource(R.string.viewer_type_hint)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
        leadingIcon = {
            IconButton(onClick = onDone) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.viewer_close)) }
        },
        trailingIcon = {
            IconButton(onClick = { onInput(input("text", text = "\b")) }) {
                Icon(painterResource(R.drawable.ic_backspace), stringResource(R.string.delete))
            }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).focusRequester(focus),
    )
}
