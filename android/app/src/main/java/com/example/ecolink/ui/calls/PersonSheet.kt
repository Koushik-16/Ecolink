package com.example.ecolink.ui.calls

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.calls.callInput
import com.example.ecolink.calls.numberKey
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.ContactInfo
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.core.RecentCallInfo
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.SectionTitle
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.shortTime
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Everything about one person: actions, numbers, a note, a reminder and past calls. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PersonSheet(
    number: String,
    book: PhoneBookInfo?,
    tools: DialerTools,
    onInput: (CallInput) -> Unit,
    onDial: (String) -> Unit,
    onClose: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).pageWidth(560.dp).padding(horizontal = 16.dp)) {
            PersonContent(number, book, tools, onInput) {
                onClose()
                onDial(it)
            }
        }
    }
}

@Composable
internal fun PersonContent(
    number: String,
    book: PhoneBookInfo?,
    tools: DialerTools,
    onInput: (CallInput) -> Unit,
    onDial: (String) -> Unit,
) {
    val key = numberKey(number)
    val contact = book?.contacts?.find { it.numbers.any { one -> numberKey(one) == key } }
    val keys = contact?.numbers?.map(::numberKey)?.toSet() ?: setOf(key)
    val calls = book?.recentCalls.orEmpty().filter { numberKey(it.number) in keys }
    val name = contact?.name ?: calls.firstOrNull()?.name.orEmpty()
    var question by rememberSaveable { mutableStateOf<String?>(null) }
    fun send(action: String, value: String) = onInput(callInput(action, "", value))

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(name, 80.dp)
        Text(name.ifEmpty { number }, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineSmall)
        if (name.isNotEmpty()) Text(number, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        val colors = MaterialTheme.colorScheme
        // All of them fit next to each other on every screen.
        val each = Modifier.weight(1f)
        RoundButton(R.drawable.ic_call, stringResource(R.string.calls_call), colors.tertiary, colors.onTertiary, modifier = each) {
            onDial(number)
        }
        tools.message?.let { open ->
            RoundButton(R.drawable.ic_chat, stringResource(R.string.calls_message), modifier = each) { open(name, number) }
        }
        if (contact != null && book.canEdit) {
            val on = contact.starred
            RoundButton(
                R.drawable.ic_star, stringResource(R.string.calls_favourite),
                if (on) colors.primary else colors.surfaceContainerHigh, if (on) colors.onPrimary else colors.onSurface,
                modifier = each,
            ) { send(if (on) "unstar" else "star", contact.id) }
        }
        if (book?.canBlock == true) {
            val isBlocked = book.blocked.any { numberKey(it) == key }
            val title = if (isBlocked) R.string.calls_unblock else R.string.calls_block
            RoundButton(R.drawable.ic_block, stringResource(title), modifier = each) {
                if (isBlocked) send("unblock", number) else question = "block"
            }
        }
    }
    if (contact != null && contact.numbers.size > 1) Numbers(contact, onDial)
    NoteAndReminder(number, name, tools)
    Choices(number, book, tools)
    if (calls.isNotEmpty()) {
        History(calls, book?.canEdit == true, onDelete = { send("delete_call", it) }) { question = "delete_calls_with" }
    }
    question?.let { action ->
        val text = if (action == "block") R.string.calls_block_question else R.string.calls_delete_question
        val confirm = if (action == "block") R.string.calls_block else R.string.delete
        Question(stringResource(text, name.ifEmpty { number }), confirm, onDismiss = { question = null }) {
            question = null
            send(action, number)
        }
    }
}

@Composable
private fun Question(text: String, @StringRes confirm: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, text = { Text(text) },
        confirmButton = { TextButton(onConfirm) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Numbers(contact: ContactInfo, onDial: (String) -> Unit) = Group {
    contact.numbers.forEachIndexed { index, number ->
        Item(
            number, text = contact.labels.getOrNull(index)?.ifEmpty { null }, icon = R.drawable.ic_call,
            onClick = { onDial(number) },
        )
    }
}

@Composable
private fun NoteAndReminder(number: String, name: String, tools: DialerTools) {
    val key = numberKey(number)
    var note by rememberSaveable(key) { mutableStateOf(tools.values.notes[key].orEmpty()) }
    OutlinedTextField(
        value = note,
        onValueChange = { new ->
            note = new
            tools.update { it.copy(notes = if (new.isBlank()) it.notes - key else it.notes + (key to new)) }
        },
        label = { Text(stringResource(R.string.calls_note)) },
        supportingText = { Text(stringResource(R.string.calls_note_hint)) },
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
    )
    SectionTitle(R.string.calls_remind)
    val reminder = tools.values.reminders.find { numberKey(it.number) == key }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (reminder != null) {
            AssistChip(
                onClick = { tools.remind(reminder.number, "", null) },
                label = { Text(stringResource(R.string.calls_remind_at, shortTime(reminder.at))) },
            )
            return@Row
        }
        @Composable
        fun Choice(@StringRes title: Int, at: () -> Long) =
            AssistChip(onClick = { tools.remind(number, name, at()) }, label = { Text(stringResource(title)) })
        Choice(R.string.calls_remind_1) { System.currentTimeMillis() + DateUtils.HOUR_IN_MILLIS }
        Choice(R.string.calls_remind_3) { System.currentTimeMillis() + 3 * DateUtils.HOUR_IN_MILLIS }
        Choice(R.string.calls_remind_day) {
            LocalDate.now().plusDays(1).atTime(LocalTime.of(9, 0)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
    }
}

/** Speed dial and SIM card. */
@Composable
private fun Choices(number: String, book: PhoneBookInfo?, tools: DialerTools) {
    val key = numberKey(number)
    SectionTitle(R.string.calls_speed_dial)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (digit in '2'..'9') {
            val isOwn = tools.values.speedDial[digit]?.let(::numberKey) == key
            FilterChip(
                isOwn, label = { Text("$digit") },
                onClick = {
                    tools.update {
                        val others = it.speedDial.filterValues { one -> numberKey(one) != key }
                        it.copy(speedDial = if (isOwn) others else others + (digit to number))
                    }
                },
            )
        }
    }
    val sims = book?.sims.orEmpty()
    if (sims.size < 2) return
    SectionTitle(R.string.calls_sim_for)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val chosen = tools.values.simFor[key]
        FilterChip(
            chosen == null, onClick = { tools.update { it.copy(simFor = it.simFor - key) } },
            label = { Text(stringResource(R.string.calls_sim_ask)) },
        )
        for (sim in sims) {
            FilterChip(
                chosen == sim.id, onClick = { tools.update { it.copy(simFor = it.simFor + (key to sim.id)) } },
                label = { Text(sim.name) },
            )
        }
    }
}

@Composable
private fun History(calls: List<RecentCallInfo>, canEdit: Boolean, onDelete: (String) -> Unit, onDeleteAll: () -> Unit) {
    SectionTitle(R.string.calls_history)
    Group(Modifier.padding(bottom = 24.dp)) {
        for (call in calls.take(30)) {
            val length = if (call.durationS > 0u) DateUtils.formatElapsedTime(call.durationS.toLong()) else null
            Item(
                stringResource(kindTitle(call.kind)),
                text = listOfNotNull(shortTime(call.atMs), length, call.sim.ifEmpty { null }).joinToString(" · "),
                trailing = {
                    if (canEdit) {
                        IconButton(onClick = { onDelete(call.id) }) {
                            Icon(
                                painterResource(R.drawable.ic_delete), stringResource(R.string.delete),
                                tint = MaterialTheme.colorScheme.outline,
                            )
                        }
                    }
                },
            )
        }
        if (canEdit) Item(stringResource(R.string.calls_delete_all), icon = R.drawable.ic_delete, onClick = onDeleteAll)
    }
}
