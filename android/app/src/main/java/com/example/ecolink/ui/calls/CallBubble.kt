package com.example.ecolink.ui.calls

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.calls.callInput
import com.example.ecolink.calls.title
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.CallsInfo

/** The running call in a small card that can be moved around. A tap opens the whole call. */
@Composable
internal fun CallBubble(
    calls: CallsInfo,
    call: CallInfo,
    onMove: (Float, Float) -> Unit,
    onMoved: () -> Unit,
    onInput: (CallInput) -> Unit,
    onOpen: () -> Unit,
    onClose: () -> Unit,
) {
    val move by rememberUpdatedState(onMove)
    val moved by rememberUpdatedState(onMoved)
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.pointerInput(Unit) {
            detectDragGestures(onDragEnd = { moved() }, onDragCancel = { moved() }) { change, by ->
                change.consume()
                move(by.x, by.y)
            }
        },
        shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerHigh, shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
        ) {
            Row(Modifier.clickable(onClick = onOpen), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Avatar(call.name, 40.dp)
                Column(Modifier.widthIn(min = 72.dp, max = 160.dp)) {
                    Text(
                        call.title(LocalContext.current), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when (call.state) {
                            "dialing" -> stringResource(R.string.calls_dialing)
                            "holding" -> stringResource(R.string.calls_on_hold)
                            else -> callTime(call.connectedAtMs)
                        },
                        style = MaterialTheme.typography.labelMedium, color = colors.tertiary, maxLines = 1,
                    )
                }
            }
            if (calls.fullControl) {
                val look =
                    if (calls.muted) IconButtonDefaults.filledIconButtonColors() else IconButtonDefaults.iconButtonColors()
                IconButton(onClick = { onInput(callInput(if (calls.muted) "unmute" else "mute")) }, colors = look) {
                    Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.calls_mute))
                }
            }
            FilledIconButton(
                onClick = { onInput(callInput("hang_up", call.id)) },
                colors = IconButtonDefaults.filledIconButtonColors(colors.error, colors.onError),
            ) { Icon(painterResource(R.drawable.ic_call), stringResource(R.string.calls_hang_up), Modifier.rotate(135f)) }
            IconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.calls_hide_card), Modifier.size(18.dp))
            }
        }
    }
}
