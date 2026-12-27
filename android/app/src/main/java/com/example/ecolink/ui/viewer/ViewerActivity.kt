package com.example.ecolink.ui.viewer

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.ecolink.R
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.PointerInput
import com.example.ecolink.core.StreamAction
import com.example.ecolink.core.StreamKind
import com.example.ecolink.link.LinkManager
import com.example.ecolink.streams.Picture
import com.example.ecolink.streams.StreamCenter
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.streams.VideoPlayer
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Shows the screen or camera of another device, and controls it where that device allows it. */
@AndroidEntryPoint
class ViewerActivity : ComponentActivity() {
    @Inject lateinit var streams: StreamCenter
    @Inject lateinit var link: LinkManager
    private lateinit var key: StreamKey

    /** Belongs to the picture, unless it was already playing before. */
    private var ownsSound = false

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
        lifecycleScope.launch { watchForEnd() }
        lifecycleScope.launch { watchForRefusal() }
        if (kind == StreamKind.SCREEN && savedInstanceState == null) lifecycleScope.launch { addSound() }
        setContent {
            val pictures by streams.pictures.collectAsStateWithLifecycle()
            val state by link.state.collectAsStateWithLifecycle()
            val running by streams.running.collectAsStateWithLifecycle()
            val other = state.devices.find { it.peer.deviceId == device }
            EcolinkTheme(darkTheme = true) {
                Viewer(
                    name = other?.label.orEmpty(),
                    picture = pictures[key],
                    canTouch = kind == StreamKind.SCREEN && "input" in other?.features.orEmpty(),
                    isScreen = kind == StreamKind.SCREEN,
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
            if (wasShown && !isShown) finish()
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

    /** Nobody looks any more, so nothing is sent any more. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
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

        fun intent(context: Context, deviceId: String, kind: StreamKind): Intent =
            Intent(context, ViewerActivity::class.java)
                .setAction("$deviceId/$kind") // Makes each one a separate PendingIntent.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
    isScreen: Boolean,
    sound: Boolean?,
    onSound: () -> Unit,
    onInput: (PointerInput) -> Unit,
    onKeyFrame: () -> Unit,
    onClose: () -> Unit,
) {
    var typing by remember { mutableStateOf(false) }
    var isFull by rememberSaveable { mutableStateOf(false) }
    val short = isShort
    val video: @Composable (Modifier) -> Unit = { size ->
        Box(size, Alignment.Center) {
            if (picture == null) Waiting(name) else key(picture.id) {
                Video(picture, onKeyFrame, if (canTouch) onInput else null)
            }
            if (isFull) {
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
                    if (!isFull) typingBar()
                }
                if (!isFull) {
                    Column(
                        Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                        Arrangement.Center,
                    ) { buttons() }
                }
            }
        } else {
            Column(page) {
                video(Modifier.weight(1f).fillMaxWidth())
                if (isFull) return@Column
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
private fun Video(picture: Picture, onKeyFrame: () -> Unit, onInput: ((PointerInput) -> Unit)?) {
    val info = picture.info
    val turned = info.rotation == 90u || info.rotation == 270u
    val shape = info.width.toFloat() / info.height.toFloat().coerceAtLeast(1f)
    val touch = if (onInput == null) Modifier else Modifier.pointerInput(picture.id) { touches(onInput) }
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
