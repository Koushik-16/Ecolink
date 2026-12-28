package com.example.ecolink.ui.device

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.core.StreamKind
import com.example.ecolink.core.StreamOptions
import com.example.ecolink.streams.SoundRoute
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.streams.StreamState
import com.example.ecolink.streams.USUAL_CAMERA
import com.example.ecolink.ui.isNarrow
import kotlin.math.roundToInt

/** Longest side in pixels; 0 keeps the size of the source. */
private val SIZES = listOf(1280u to R.string.size_hd, 1920u to R.string.size_full_hd, 0u to R.string.size_original)
private val RATES = listOf(30u to R.string.rate_30, 60u to R.string.rate_60)

/** In kbit/s; 0 follows the picture size. The bitrate falls by itself on a slow network. */
private val QUALITIES =
    listOf(2_500u to R.string.quality_saver, 0u to R.string.quality_auto, 25_000u to R.string.quality_best)

/** The details of one live stream. Changes apply at once if it is running. */
@Composable
internal fun StreamOptionsPanel(
    key: StreamKey,
    state: StreamState,
    running: Boolean,
    onChange: (StreamState) -> Unit,
) {
    val options = state.options
    fun change(new: StreamOptions) = onChange(state.copy(options = new))
    Column(
        Modifier.fillMaxWidth().padding(start = if (isNarrow) 16.dp else 76.dp, end = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (key.kind) {
            StreamKind.SCREEN -> {
                Choice(R.string.option_size, SIZES, options.maxSize) { change(options.copy(maxSize = it)) }
                Choice(R.string.option_rate, RATES, options.maxFps) { change(options.copy(maxFps = it)) }
                Choice(R.string.option_quality, QUALITIES, options.bitrateKbps) {
                    change(options.copy(bitrateKbps = it))
                }
            }
            StreamKind.CAMERA -> {
                val camera = options.camera ?: USUAL_CAMERA
                Choice(
                    R.string.option_camera, listOf(false to R.string.camera_back, true to R.string.camera_front),
                    camera.front,
                ) { change(options.copy(camera = USUAL_CAMERA.copy(front = it))) }
                Choice(R.string.option_size, SIZES.dropLast(1), options.maxSize) {
                    change(options.copy(maxSize = it))
                }
                Choice(R.string.option_quality, QUALITIES, options.bitrateKbps) {
                    change(options.copy(bitrateKbps = it))
                }
                if (running) {
                    Choice(
                        R.string.option_light, listOf(false to R.string.off, true to R.string.on), camera.torch,
                    ) { change(options.copy(camera = camera.copy(torch = it))) }
                    val zoom = camera.zoom.coerceAtLeast(1f)
                    Label(stringResource(R.string.option_zoom, (zoom * 10).roundToInt() / 10f))
                    Slider(zoom, { change(options.copy(camera = camera.copy(zoom = it))) }, valueRange = 1f..8f)
                }
            }
            StreamKind.SYSTEM_AUDIO, StreamKind.MICROPHONE -> {
                if (key.incoming) {
                    Label(stringResource(R.string.option_volume, (state.volume * 100).roundToInt()))
                    Slider(state.volume, { onChange(state.copy(volume = it)) })
                }
                Choice(
                    R.string.option_sound, listOf(false to R.string.on, true to R.string.muted), state.muted,
                ) { onChange(state.copy(muted = it)) }
                if (!key.incoming) {
                    Choice(
                        R.string.option_quality, listOf(false to R.string.quality_best, true to R.string.quality_saver),
                        state.savesData,
                    ) { onChange(state.copy(savesData = it)) }
                }
                if (!key.incoming && key.kind == StreamKind.SYSTEM_AUDIO) {
                    Choice(
                        R.string.option_play_here, listOf(false to R.string.off, true to R.string.on), state.playHere,
                    ) { onChange(state.copy(playHere = it)) }
                    val ignoresMute by SoundRoute.ignoresMute.collectAsStateWithLifecycle()
                    if (running && ignoresMute) {
                        Text(stringResource(R.string.sound_press_volume), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(@StringRes title: Int, options: List<Pair<T, Int>>, chosen: T, onChoose: (T) -> Unit) {
    Column {
        Label(stringResource(title))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, name) in options) {
                FilterChip(value == chosen, onClick = { onChoose(value) }, label = { Text(stringResource(name)) })
            }
        }
    }
}
