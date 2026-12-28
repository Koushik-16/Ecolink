package com.example.ecolink.ui.calls

import android.text.format.DateUtils
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.calls.CallGroup
import com.example.ecolink.calls.CallReminders
import com.example.ecolink.calls.DialerSettings
import com.example.ecolink.calls.DialerValues
import com.example.ecolink.calls.groupCalls
import com.example.ecolink.calls.matches
import com.example.ecolink.calls.callInput
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.ContactInfo
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.ui.Hint
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.ListRow
import com.example.ecolink.ui.SectionTitle
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.shortTime
import com.example.ecolink.ui.textScale
import com.example.ecolink.ui.windowHeight

/** What the dialer remembers and can do besides calls. */
class DialerTools(
    val values: DialerValues = DialerValues(),
    val update: ((DialerValues) -> DialerValues) -> Unit = {},
    /** Number, name and time in milliseconds; no time removes the reminder. */
    val remind: (String, String, Long?) -> Unit = { _, _, _ -> },
    /** Opens a conversation, if this is possible: name and number. */
    val message: ((String, String) -> Unit)? = null,
)

fun dialerTools(
    values: DialerValues,
    settings: DialerSettings,
    reminders: CallReminders,
    message: ((String, String) -> Unit)?,
) = DialerTools(
    values, settings::update,
    remind = { number, name, at -> if (at == null) reminders.remove(number) else reminders.add(number, name, at) },
    message = message,
)

private enum class DialerTab(@param:StringRes val title: Int) {
    Recent(R.string.calls_recent), Favourites(R.string.calls_favourites), Contacts(R.string.calls_contacts)
}

private enum class CallFilter(@param:StringRes val title: Int, val kinds: Set<String>) {
    All(R.string.calls_all, emptySet()),
    Missed(R.string.calls_missed, setOf("missed", "rejected", "voicemail")),
    Incoming(R.string.calls_kind_incoming, setOf("incoming")),
    Outgoing(R.string.calls_kind_outgoing, setOf("outgoing")),
}

/** Recent calls, contacts and the number keys. */
@Composable
internal fun Dialer(
    book: PhoneBookInfo?,
    initialNumber: String,
    tools: DialerTools,
    onInput: (CallInput) -> Unit,
    onDial: (String) -> Unit,
    modifier: Modifier,
) {
    var text by rememberSaveable(initialNumber) { mutableStateOf(initialNumber) }
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    // On a small screen the keys would hide the list. A button shows them.
    val hasRoom = windowHeight / textScale >= 640.dp
    var hasKeys by rememberSaveable { mutableStateOf(hasRoom || initialNumber.isNotEmpty()) }
    val context = LocalContext.current
    val noNumber = stringResource(R.string.calls_speed_dial_free)
    val pad: @Composable (Boolean) -> Unit = { canHide ->
        Pad(
            text, onChange = { text = it }, onDial, onHide = if (canHide) ({ hasKeys = false }) else null,
            onHold = { key ->
                val number = tools.values.speedDial[key]
                when {
                    key == '0' -> text += "+"
                    text.isNotEmpty() -> text += key
                    key == '1' -> onInput(callInput("voicemail", "", ""))
                    number != null -> onDial(number)
                    key in '2'..'9' -> Toast.makeText(context, noNumber.format(key), Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
    BoxWithConstraints(modifier) {
        // A tablet has room for both next to each other.
        if (maxWidth >= 700.dp) {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(if (isShort) 16.dp else 24.dp)) {
                People(book, text, { shown = it }, onDial, Modifier.weight(1f))
                Column(
                    Modifier.width(if (isShort) 320.dp else 360.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center,
                ) { pad(false) }
            }
            return@BoxWithConstraints
        }
        Column {
            People(book, text, { shown = it }, onDial, Modifier.weight(1f).padding(horizontal = 16.dp))
            if (hasKeys) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) {
                    Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) { pad(true) }
                }
            }
        }
        if (!hasKeys) {
            FloatingActionButton(onClick = { hasKeys = true }, Modifier.align(Alignment.BottomEnd).padding(20.dp)) {
                Icon(painterResource(R.drawable.ic_dialpad), stringResource(R.string.calls_keypad))
            }
        }
    }
    shown?.let { PersonSheet(it, book, tools, onInput, onDial, onClose = { shown = null }) }
}

@Composable
private fun People(
    book: PhoneBookInfo?,
    text: String,
    onShow: (String) -> Unit,
    onDial: (String) -> Unit,
    modifier: Modifier,
) {
    var tab by rememberSaveable { mutableStateOf(DialerTab.Recent) }
    var filter by rememberSaveable { mutableStateOf(CallFilter.All) }
    val calls = remember(book?.recentCalls, filter) {
        groupCalls(book?.recentCalls.orEmpty().filter { filter == CallFilter.All || it.kind in filter.kinds })
    }
    val contacts = remember(book?.contacts, text, tab) {
        val all = book?.contacts.orEmpty().filter { it.numbers.isNotEmpty() }
        when {
            text.isNotBlank() -> all.filter { it.matches(text) }.take(50)
            tab == DialerTab.Favourites -> all.filter { it.starred }
            else -> all
        }
    }
    Column(modifier) {
        val searching = text.isNotBlank()
        if (!searching) {
            val tabs: @Composable () -> Unit = {
                for (one in DialerTab.entries) {
                    Tab(tab == one, onClick = { tab = one }, text = { Text(stringResource(one.title), maxLines = 1) })
                }
            }
            BoxWithConstraints {
                // Otherwise the names would not fit into three equal parts.
                if (maxWidth / textScale < 370.dp) {
                    PrimaryScrollableTabRow(tab.ordinal, containerColor = Color.Transparent, edgePadding = 0.dp, tabs = tabs)
                } else {
                    PrimaryTabRow(tab.ordinal, containerColor = Color.Transparent, tabs = tabs)
                }
            }
        }
        if (!searching && tab == DialerTab.Recent) {
            LazyRow(
                contentPadding = PaddingValues(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(CallFilter.entries) {
                    FilterChip(it == filter, onClick = { filter = it }, label = { Text(stringResource(it.title)) })
                }
            }
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            if (!searching && tab == DialerTab.Recent) {
                if (calls.isEmpty()) item {
                    val nothing = book?.recentCalls.isNullOrEmpty()
                    Hint(if (nothing) R.string.calls_none_known else R.string.calls_no_calls)
                }
                itemsIndexed(calls) { index, group -> ListRow(index, calls.size) { CallRow(group, onShow, onDial) } }
                return@LazyColumn
            }
            if (searching) item { SectionTitle(R.string.calls_contacts) }
            if (contacts.isEmpty()) {
                item {
                    val isEmptyList = !searching && tab == DialerTab.Favourites
                    Hint(if (isEmptyList) R.string.calls_no_favourites else R.string.calls_nobody)
                }
            }
            itemsIndexed(contacts) { index, contact ->
                ListRow(index, contacts.size) { ContactRow(contact, onShow, onDial) }
            }
        }
    }
}

@Composable
private fun CallRow(group: CallGroup, onShow: (String) -> Unit, onDial: (String) -> Unit) {
    val call = group.latest
    val length = if (call.durationS > 0u) DateUtils.formatElapsedTime(call.durationS.toLong()) else null
    val count = if (group.calls.size > 1) " (${group.calls.size})" else ""
    Item(
        call.name.ifEmpty { call.number }.ifEmpty { stringResource(R.string.calls_unknown) } + count, titleLines = 1,
        text = listOfNotNull(stringResource(kindTitle(call.kind)), shortTime(call.atMs), length, call.sim.ifEmpty { null })
            .joinToString(" · "),
        leading = { Avatar(call.name, 44.dp) },
        trailing = { if (call.number.isNotEmpty()) CallButton { onDial(call.number) } },
        onClick = { if (call.number.isNotEmpty()) onShow(call.number) },
    )
}

@Composable
private fun ContactRow(contact: ContactInfo, onShow: (String) -> Unit, onDial: (String) -> Unit) {
    val number = contact.numbers.first()
    val more = if (contact.numbers.size > 1) " +${contact.numbers.size - 1}" else ""
    Item(
        contact.name.ifEmpty { number }, titleLines = 1, text = number + more,
        leading = { Avatar(contact.name, 44.dp) },
        // With several numbers, the page of the contact lets the user choose.
        trailing = { CallButton { if (more.isEmpty()) onDial(number) else onShow(number) } },
        onClick = { onShow(number) },
    )
}

@Composable
private fun CallButton(onClick: () -> Unit) {
    IconButton(onClick) {
        Icon(
            painterResource(R.drawable.ic_call), stringResource(R.string.calls_call),
            tint = MaterialTheme.colorScheme.tertiary,
        )
    }
}

@StringRes
internal fun kindTitle(kind: String): Int = when (kind) {
    "incoming" -> R.string.calls_kind_incoming
    "outgoing" -> R.string.calls_kind_outgoing
    "rejected" -> R.string.calls_rejected
    "blocked" -> R.string.calls_blocked
    "voicemail" -> R.string.calls_voicemail
    else -> R.string.calls_missed
}

@Composable
private fun Pad(
    text: String,
    onChange: (String) -> Unit,
    onDial: (String) -> Unit,
    onHide: (() -> Unit)?,
    onHold: (Char) -> Unit,
) {
    Column(
        Modifier.widthIn(max = 340.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (isShort) 6.dp else 10.dp),
    ) {
        TextField(
            value = text, onValueChange = onChange, singleLine = true, shape = CircleShape,
            placeholder = { Text(stringResource(R.string.calls_number)) },
            textStyle = MaterialTheme.typography.titleLarge,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            ),
            trailingIcon = {
                if (text.isNotEmpty()) {
                    IconButton(onClick = { onChange(text.dropLast(1)) }) {
                        Icon(painterResource(R.drawable.ic_backspace), stringResource(R.string.delete))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Keypad(onHold) { onChange(text + it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DialButton(text.filter { it.isDigit() || it in "+*#" }, onDial, Modifier.weight(1f))
            if (onHide != null) {
                FilledTonalIconButton(onHide, Modifier.size(56.dp)) {
                    Icon(painterResource(R.drawable.ic_dialpad), stringResource(R.string.calls_hide_keypad))
                }
            }
        }
    }
}

@Composable
private fun DialButton(number: String, onDial: (String) -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { onDial(number) }, enabled = number.isNotEmpty(), modifier = modifier.height(56.dp),
        shape = CircleShape, color = if (number.isEmpty()) colors.surfaceContainerHigh else colors.tertiary,
        contentColor = if (number.isEmpty()) colors.outline else colors.onTertiary,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_call), contentDescription = null)
            Text(stringResource(R.string.calls_call), style = MaterialTheme.typography.titleMedium)
        }
    }
}

private val LETTERS = mapOf(
    '2' to "ABC", '3' to "DEF", '4' to "GHI", '5' to "JKL", '6' to "MNO", '7' to "PQRS", '8' to "TUV", '9' to "WXYZ",
    '0' to "+",
)

/** The number keys. Holding one can do something else. */
@Composable
internal fun Keypad(onHold: ((Char) -> Unit)? = null, onKey: (Char) -> Unit) {
    val feedback = LocalHapticFeedback.current
    val short = isShort
    val height = (if (short) 40.dp else 52.dp) * textScale.coerceAtMost(1.5f)
    Column(Modifier.widthIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in listOf("123", "456", "789", "*0#")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (key in row) {
                    Surface(
                        Modifier.weight(1f).height(height).clip(CircleShape).combinedClickable(
                            onLongClick = onHold?.let { hold ->
                                {
                                    feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                    hold(key)
                                }
                            },
                        ) {
                            feedback.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                            onKey(key)
                        },
                        shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        val content: @Composable () -> Unit = {
                            Text("$key", style = MaterialTheme.typography.titleLarge)
                            LETTERS[key]?.let {
                                Text(
                                    it, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (short) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) { content() }
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) { content() }
                        }
                    }
                }
            }
        }
    }
}
