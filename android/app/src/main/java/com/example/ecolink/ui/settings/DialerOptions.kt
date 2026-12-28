package com.example.ecolink.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.calls.DialerSettings
import com.example.ecolink.calls.UnknownCallers
import com.example.ecolink.calls.callInput
import com.example.ecolink.core.CallInput
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.Hint
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.SectionTitle
import com.example.ecolink.ui.isNarrow

/** Settings of the phone app. */
@Composable
internal fun DialerOptions(settings: DialerSettings, center: CallCenter) {
    val values by settings.values.collectAsStateWithLifecycle()
    val book by center.ownBook.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { center.loadOwnBook() }
    SectionTitle(R.string.dialer_section)
    if (!center.isPhoneApp) Hint(R.string.dialer_only_phone_app)
    Group {
        Item(stringResource(R.string.dialer_unknown), text = stringResource(R.string.dialer_unknown_text), icon = R.drawable.ic_person)
        FlowRow(
            Modifier.padding(start = if (isNarrow) 16.dp else 76.dp, end = 16.dp, bottom = 12.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            for ((rule, title) in listOf(
                UnknownCallers.Ring to R.string.dialer_unknown_ring,
                UnknownCallers.Silence to R.string.dialer_unknown_silence,
                UnknownCallers.Decline to R.string.dialer_unknown_decline,
            )) {
                FilterChip(
                    values.unknownCallers == rule, onClick = { settings.update { it.copy(unknownCallers = rule) } },
                    label = { Text(stringResource(title)) },
                )
            }
        }
        Toggle(R.drawable.ic_volume_off, R.string.dialer_flip, R.string.dialer_flip_text, values.flipToSilence) { on ->
            settings.update { it.copy(flipToSilence = on) }
        }
        Toggle(R.drawable.ic_vibrate, R.string.dialer_vibrate, R.string.dialer_vibrate_text, values.vibrateOnAnswer) { on ->
            settings.update { it.copy(vibrateOnAnswer = on) }
        }
        Toggle(R.drawable.ic_volume, R.string.dialer_announce, R.string.dialer_announce_text, values.announceCaller) { on ->
            settings.update { it.copy(announceCaller = on) }
        }
        var replies by rememberSaveable { mutableStateOf(values.replies.joinToString("\n")) }
        OutlinedTextField(
            value = replies,
            onValueChange = { text ->
                replies = text
                settings.update { it.copy(replies = text.lines().map(String::trim).filter(String::isNotEmpty)) }
            },
            label = { Text(stringResource(R.string.dialer_replies)) },
            supportingText = { Text(stringResource(R.string.dialer_replies_text)) },
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
        Item(
            stringResource(R.string.dialer_recordings), text = stringResource(R.string.dialer_recordings_text),
            icon = R.drawable.ic_mic,
        )
    }
    if (book?.canBlock != true) return
    SectionTitle(R.string.dialer_blocked)
    val blocked = book?.blocked.orEmpty()
    if (blocked.isEmpty()) return Hint(R.string.dialer_blocked_none)
    Group {
        for (number in blocked) {
            Item(
                number, icon = R.drawable.ic_block,
                trailing = {
                    TextButton(onClick = { center.run(callInput("unblock", "", number)) }) {
                        Text(stringResource(R.string.calls_unblock))
                    }
                },
            )
        }
    }
}
