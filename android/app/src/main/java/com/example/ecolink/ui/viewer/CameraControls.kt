package com.example.ecolink.ui.viewer

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.core.CameraLens
import com.example.ecolink.core.CameraOptions
import com.example.ecolink.core.CameraPoint
import com.example.ecolink.core.CameraState
import com.example.ecolink.streams.USUAL_CAMERA
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop

/** What the user here wants from the camera of another device. Changes are sent at once, but not too often. */
internal class CameraRemote(val state: CameraState, val canCapture: Boolean, start: CameraOptions) {
    var wish by mutableStateOf(start)

    val lens: CameraLens? = state.cameras.find { it.id == state.cameraId }

    /** The next camera, on the other side if there is one. */
    fun switch() {
        val others = state.cameras.filter { it.id != state.cameraId }
        val next = others.find { it.facing != lens?.facing } ?: others.firstOrNull() ?: return
        choose(next)
    }

    fun choose(next: CameraLens) {
        // The settings of one camera do not fit another one.
        wish = USUAL_CAMERA.copy(front = next.facing == "front", cameraId = next.id, flash = wish.flash)
    }

    fun zoomBy(factor: Float) {
        val lens = lens ?: return
        wish = wish.copy(zoom = (wish.zoom * factor).coerceIn(lens.minZoom, lens.maxZoom))
    }

    fun focus(x: Float, y: Float) {
        wish = wish.copy(focus = CameraPoint(x, y))
    }
}

/** Older versions tell nothing about their cameras. Both sides, zoom and light work there too. */
private fun olderCameras(options: CameraOptions): CameraState {
    val sides = listOf("back", "front").map { CameraLens(it, "", it, 1f, 8f, it == "back") }
    return CameraState(
        sides, if (options.front) "front" else "back", 0f, 0f, 0f, emptyList(), false, null, options, "",
    )
}

/** [isFull] is false for older versions. */
@Composable
internal fun rememberCameraRemote(
    state: CameraState?,
    isFull: Boolean,
    options: CameraOptions,
    onWish: (CameraOptions) -> Unit,
): CameraRemote? {
    if (isFull && state == null) return null
    val known = state ?: olderCameras(options)
    val send by rememberUpdatedState(onWish)
    // The wishes stay while the other device only confirms them, and start again with another camera.
    var last by remember { mutableStateOf<CameraRemote?>(null) }
    val remote = remember(known, isFull) {
        val before = last?.takeIf { it.state.cameraId == known.cameraId && known.problem.isEmpty() }
        CameraRemote(known, isFull, before?.wish ?: known.options ?: options).also { last = it }
    }
    LaunchedEffect(remote) {
        snapshotFlow { remote.wish }.drop(1).conflate().collect {
            // The names of older ones are only known here.
            send(if (isFull) it else it.copy(cameraId = ""))
            delay(50)
        }
    }
    return remote
}

/** A tap sets the focus, two fingers zoom. */
internal fun Modifier.cameraTouches(remote: CameraRemote): Modifier = this
    .pointerInput(remote.state.cameraId, remote) {
        detectTapGestures { remote.focus(it.x / size.width, it.y / size.height) }
    }
    .pointerInput(remote.state.cameraId, remote) {
        detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) remote.zoomBy(zoom) }
    }

/** How long the video is. The other device only tells it from time to time. */
@Composable
internal fun recordingTime(state: CameraState): String? {
    val known = state.recordingMs?.toLong() ?: return null
    var ms by remember(state) { mutableLongStateOf(known) }
    LaunchedEffect(state) {
        val start = System.currentTimeMillis()
        while (true) {
            ms = known + System.currentTimeMillis() - start
            delay(500)
        }
    }
    return DateUtils.formatElapsedTime(ms / 1000)
}

private val FLASHES = listOf("off" to R.string.off, "on" to R.string.on, "auto" to R.string.camera_auto)
private val COLOURS = mapOf(
    "auto" to R.string.camera_auto, "daylight" to R.string.camera_daylight, "cloudy" to R.string.camera_cloudy,
    "incandescent" to R.string.camera_incandescent, "fluorescent" to R.string.camera_fluorescent,
)

/** Everything that needs more than one button. */
@Composable
internal fun CameraSettings(remote: CameraRemote, hasSound: Boolean, onSound: (Boolean) -> Unit) {
    val state = remote.state
    val lens = remote.lens
    val wish = remote.wish
    Column(
        Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        if (remote.canCapture && state.cameras.size > 1) {
            Chips(R.string.option_camera, state.cameras.map { it to it.name }, lens) { remote.choose(it) }
        }
        if (lens != null && lens.maxZoom > lens.minZoom) {
            Title(stringResource(R.string.option_zoom, wish.zoom))
            Slider(
                wish.zoom.coerceIn(lens.minZoom, lens.maxZoom), { remote.wish = wish.copy(zoom = it) },
                valueRange = lens.minZoom..lens.maxZoom,
            )
        }
        if (state.maxExposure > state.minExposure) {
            Title(stringResource(R.string.camera_exposure, wish.exposure))
            Slider(
                wish.exposure.coerceIn(state.minExposure, state.maxExposure), { remote.wish = wish.copy(exposure = it) },
                valueRange = state.minExposure..state.maxExposure,
            )
        }
        if (!remote.canCapture) return@Column
        if (lens?.torch == true) {
            Chips(R.string.camera_flash, FLASHES.map { (id, name) -> id to stringResource(name) }, wish.flash.ifEmpty { "off" }) {
                remote.wish = wish.copy(flash = it)
            }
        }
        if (state.whiteBalances.size > 1) {
            val known = state.whiteBalances.mapNotNull { id -> COLOURS[id]?.let { id to stringResource(it) } }
            Chips(R.string.camera_white, known, wish.whiteBalance.ifEmpty { "auto" }) {
                remote.wish = wish.copy(whiteBalance = it)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(wish.focus == null, { remote.wish = wish.copy(focus = null) }, { Text(stringResource(R.string.camera_focus_auto)) })
            if (state.canRecord) {
                FilterChip(hasSound, { onSound(!hasSound) }, { Text(stringResource(R.string.camera_video_sound)) })
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.labelLarge)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(@StringRes title: Int, options: List<Pair<T, String>>, chosen: T?, onChoose: (T) -> Unit) {
    Title(stringResource(title))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, name) in options) FilterChip(value == chosen, { onChoose(value) }, { Text(name) })
    }
}
