package com.example.ecolink.ui.calls

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.calls.title
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.CallsInfo
import com.example.ecolink.core.PhoneBookInfo
import kotlinx.coroutines.delay

/** Running calls, or a dial pad with contacts. Works for this device and for others. */
@Composable
fun CallScreen(
    calls: CallsInfo,
    book: PhoneBookInfo?,
    initialNumber: String,
    onInput: (CallInput) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (calls.calls.isEmpty()) {
        Dialer(book, initialNumber, onDial = { onInput(CallInput("dial", "", it)) }, modifier)
    } else {
        RunningCalls(calls, onInput, modifier)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RunningCalls(calls: CallsInfo, onInput: (CallInput) -> Unit, modifier: Modifier) {
    var showKeys by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        for (call in calls.calls) CallCard(call, calls.fullControl, onInput)
        if (!calls.fullControl || calls.calls.all { it.state == "ringing" }) return@Column
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth(),
        ) {
            FilterChip(
                selected = calls.muted,
                onClick = { onInput(CallInput(if (calls.muted) "unmute" else "mute", "", "")) },
                label = { Text(stringResource(R.string.calls_mute)) },
            )
            FilterChip(
                selected = showKeys,
                onClick = { showKeys = !showKeys },
                label = { Text(stringResource(R.string.calls_keypad)) },
            )
            if (calls.calls.any { it.canMerge }) {
                val merging = calls.calls.first { it.canMerge }.id
                OutlinedButton(onClick = { onInput(CallInput("merge", merging, "")) }) {
                    Text(stringResource(R.string.calls_merge))
                }
            }
            if (calls.calls.size > 1) {
                OutlinedButton(onClick = { onInput(CallInput("swap", "", "")) }) {
                    Text(stringResource(R.string.calls_swap))
                }
            }
        }
        if (calls.routes.size > 1) {
            Text(stringResource(R.string.calls_audio), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                for (route in calls.routes) {
                    FilterChip(
                        selected = route.active,
                        onClick = { onInput(CallInput("route", "", route.id)) },
                        label = { Text(route.name) },
                    )
                }
            }
        }
        if (showKeys) {
            val active = calls.calls.find { it.state == "active" }?.id.orEmpty()
            Keypad { onInput(CallInput("tone", active, it)) }
        }
    }
}

@Composable
private fun CallCard(call: CallInfo, fullControl: Boolean, onInput: (CallInput) -> Unit) {
    fun send(action: String) = onInput(CallInput(action, call.id, ""))
    Column(
        Modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(call.title(LocalContext.current), style = MaterialTheme.typography.headlineMedium)
        if (call.name.isNotEmpty() && call.number.isNotEmpty()) Text(call.number)
        Text(
            when (call.state) {
                "ringing" -> stringResource(R.string.calls_incoming)
                "dialing" -> stringResource(R.string.calls_dialing)
                "holding" -> stringResource(R.string.calls_on_hold)
                else -> callTime(call.connectedAtMs)
            },
            style = MaterialTheme.typography.titleMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val ending = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            )
            if (call.state == "ringing") {
                Button(onClick = { send("reject") }, colors = ending) {
                    Text(stringResource(R.string.calls_reject))
                }
                Button(onClick = { send("answer") }) { Text(stringResource(R.string.calls_answer)) }
            } else {
                Button(onClick = { send("hang_up") }, colors = ending) {
                    Text(stringResource(R.string.calls_hang_up))
                }
                if (fullControl && call.state == "holding") {
                    OutlinedButton(onClick = { send("resume") }) { Text(stringResource(R.string.resume)) }
                } else if (fullControl && call.canHold) {
                    OutlinedButton(onClick = { send("hold") }) { Text(stringResource(R.string.calls_hold)) }
                }
            }
        }
    }
}

@Composable
private fun callTime(since: Long): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    return if (since > 0) DateUtils.formatElapsedTime((now - since).coerceAtLeast(0) / 1000) else ""
}

@Composable
private fun Keypad(onKey: (String) -> Unit) {
    Column(Modifier.widthIn(max = 320.dp)) {
        for (row in listOf("123", "456", "789", "*0#")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (key in row) {
                    TextButton(onClick = { onKey("$key") }, modifier = Modifier.weight(1f)) {
                        Text("$key", style = MaterialTheme.typography.headlineSmall)
                    }
                }
            }
        }
    }
}

/** A name or number that can be called. */
private class Callable(val title: String, val number: String, val detail: String)

@Composable
private fun Dialer(
    book: PhoneBookInfo?,
    initialNumber: String,
    onDial: (String) -> Unit,
    modifier: Modifier,
) {
    var text by rememberSaveable(initialNumber) { mutableStateOf(initialNumber) }
    val matches = remember(book, text) { search(book, text) }
    Column(modifier.padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.calls_number)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(matches) { match ->
                val time = match.detail.toLongOrNull()?.let { DateUtils.getRelativeTimeSpanString(it).toString() }
                ListItem(
                    headlineContent = { Text(match.title.ifEmpty { match.number }) },
                    supportingContent = { Text(listOfNotNull(match.number, time).joinToString(" · ")) },
                    modifier = Modifier.clickable { text = match.number },
                )
            }
        }
        Keypad { text += it }
        val number = text.filter { it.isDigit() || it in "+*#" }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(16.dp)) {
            OutlinedButton(onClick = { text = text.dropLast(1) }, enabled = text.isNotEmpty()) {
                Text(stringResource(R.string.delete))
            }
            Button(onClick = { onDial(number) }, enabled = number.isNotEmpty()) {
                Text(stringResource(R.string.calls_call))
            }
        }
    }
}

/** Recent calls while nothing is typed; afterwards contacts by name or number. */
private fun search(book: PhoneBookInfo?, text: String): List<Callable> {
    if (book == null) return emptyList()
    if (text.isBlank()) {
        return book.recentCalls.map { Callable(it.name, it.number, "${it.atMs}") }.distinctBy { it.number }.take(30)
    }
    val digits = text.filter(Char::isDigit)
    val byNumber = digits.isNotEmpty() && text.none(Char::isLetter)
    return book.contacts.asSequence().flatMap { contact ->
        contact.numbers.asSequence()
            .filter { number ->
                if (byNumber) digits in number.filter(Char::isDigit) else contact.name.contains(text.trim(), true)
            }
            .map { Callable(contact.name, it, "") }
    }.take(50).toList()
}
