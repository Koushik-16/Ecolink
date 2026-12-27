package com.example.ecolink.ui.device

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.core.NowPlayingInfo
import kotlinx.coroutines.delay

/** What plays on the other device, with everything needed to control it. */
@Composable
internal fun PlayerPanel(info: NowPlayingInfo, onAction: (String, Long) -> Unit, onChoose: (String) -> Unit = {}) {
    val artwork = remember(info.artworkJpeg) {
        BitmapFactory.decodeByteArray(info.artworkJpeg, 0, info.artworkJpeg.size)?.asImageBitmap()
    }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        if (info.players.size > 1) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                Arrangement.spacedBy(8.dp),
            ) {
                for (player in info.players) {
                    FilterChip(
                        selected = player.id == info.playerId, onClick = { onChoose(player.id) },
                        label = { Text(player.name, maxLines = 1) },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (artwork != null) {
                Image(
                    artwork, null, Modifier.size(84.dp).clip(RoundedCornerShape(16.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    info.appName, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    info.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    info.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (info.durationMs > 0) Position(info) { onAction("seek", it) }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onAction("previous", 0) }) {
                Icon(painterResource(R.drawable.ic_previous), stringResource(R.string.player_previous))
            }
            FilledIconButton(
                onClick = { onAction(if (info.playing) "pause" else "play", 0) }, modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    painterResource(if (info.playing) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (info.playing) R.string.player_pause else R.string.player_play),
                )
            }
            IconButton(onClick = { onAction("next", 0) }) {
                Icon(painterResource(R.drawable.ic_next), stringResource(R.string.player_next))
            }
        }
    }
}

@Composable
private fun Position(info: NowPlayingInfo, onSeek: (Long) -> Unit) {
    val duration = info.durationMs.toFloat()
    var position by remember(info) { mutableFloatStateOf(info.positionMs.toFloat().coerceAtMost(duration)) }
    var isDragging by remember { mutableStateOf(false) }
    // The other device only reports changes, so the time runs on here.
    LaunchedEffect(info) {
        while (info.playing) {
            delay(500)
            if (!isDragging) position = (position + 500).coerceAtMost(duration)
        }
    }
    Slider(
        value = position,
        onValueChange = {
            isDragging = true
            position = it
        },
        onValueChangeFinished = {
            isDragging = false
            onSeek(position.toLong())
        },
        valueRange = 0f..duration,
    )
    Row(Modifier.fillMaxWidth()) {
        Text(DateUtils.formatElapsedTime(position.toLong() / 1000), style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.weight(1f))
        Text(DateUtils.formatElapsedTime(info.durationMs / 1000), style = MaterialTheme.typography.labelSmall)
    }
}
