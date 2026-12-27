package com.example.ecolink.ui.messages

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.core.SimInfo
import com.example.ecolink.core.SmsAttachment
import com.example.ecolink.core.SmsMessage
import com.example.ecolink.core.SmsPage
import com.example.ecolink.core.SmsThread
import com.example.ecolink.link.LinkManager
import com.example.ecolink.sms.SmsCenter
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.ListRow
import com.example.ecolink.ui.calls.Avatar
import com.example.ecolink.ui.clockTime
import com.example.ecolink.ui.dayName
import com.example.ecolink.ui.daysAgo
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.rememberPicture
import com.example.ecolink.ui.shortTime
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The open conversation. Without a [threadId] it is a new one. */
data class Conversation(
    val threadId: String?,
    val title: String,
    val number: String,
    /** Newest first. */
    val messages: List<SmsMessage> = emptyList(),
    val hasMore: Boolean = false,
    /** Not in the phone's list yet, by the id of the request. */
    val sending: Map<String, SmsMessage> = emptyMap(),
) {
    /** Adds a page from the phone. It replaces older versions of the same messages. */
    fun with(page: SmsPage): Conversation {
        if (page.threadId != threadId) return this
        return copy(
            messages = (page.messages + messages).distinctBy { it.id }.sortedByDescending { it.atMs },
            // The latest page says nothing about the oldest messages that are already here.
            hasMore = if (page.beforeMs != 0L || messages.isEmpty()) page.hasMore else hasMore,
        )
    }
}

@HiltViewModel
class MessagesViewModel @Inject constructor(
    private val center: SmsCenter,
    private val link: LinkManager,
    calls: CallCenter,
    saved: SavedStateHandle,
) : ViewModel() {
    private val deviceId: String = checkNotNull(saved["id"])
    val threads = center.others.map { it[deviceId] }
    val book = calls.books.map { it[deviceId] }
    private val _open = MutableStateFlow<Conversation?>(null)
    val open = _open.asStateFlow()

    init {
        val number: String? = saved["number"]
        if (!number.isNullOrEmpty()) start(saved.get<String>("name").orEmpty(), number)
        viewModelScope.launch {
            center.pages.collect { (from, page) -> if (from == deviceId) _open.update { it?.with(page) } }
        }
        viewModelScope.launch {
            // Something is new: the open conversation may have it.
            threads.collect { all ->
                val current = _open.value ?: return@collect
                val id = current.threadId ?: all?.find { sameNumber(it.numbers.singleOrNull(), current.number) }?.id
                if (id == null) return@collect
                _open.update { it?.copy(threadId = id) }
                center.load(deviceId, id, 0)
            }
        }
        viewModelScope.launch {
            center.results.collect { result ->
                _open.update { current ->
                    val message = current?.sending?.get(result.sendId) ?: return@update current
                    val sending = if (result.sent) current.sending - result.sendId
                    else current.sending + (result.sendId to message.copy(state = "failed"))
                    current.copy(sending = sending)
                }
            }
        }
    }

    fun show(thread: SmsThread) {
        val number = thread.numbers.firstOrNull().orEmpty()
        _open.value = Conversation(thread.id, thread.name.ifEmpty { number }, number)
        center.load(deviceId, thread.id, 0)
    }

    fun start(name: String, number: String) {
        val existing = center.others.value[deviceId]?.find { sameNumber(it.numbers.singleOrNull(), number) }
        if (existing != null) show(existing) else _open.value = Conversation(null, name.ifEmpty { number }, number)
    }

    fun close() {
        _open.value = null
    }

    fun loadOlder() {
        val current = _open.value ?: return
        val oldest = current.messages.lastOrNull() ?: return
        if (current.hasMore && current.threadId != null) center.load(deviceId, current.threadId, oldest.atMs)
    }

    val sims = center.sims.map { it[deviceId].orEmpty() }

    val attachments = AttachmentActions(
        load = { id ->
            try {
                link.withNode { node ->
                    val data = node.thumbnail(deviceId, id, 640u)
                    BitmapFactory.decodeByteArray(data, 0, data.size)
                }
            } catch (_: CoreException) {
                null
            }
        },
        // It arrives like every other file.
        open = { id ->
            viewModelScope.launch {
                try {
                    link.withNode { it.fetchFile(deviceId, id) }
                } catch (_: CoreException) {
                    // The phone is away; the picture stays in the conversation.
                }
            }
        },
    )

    fun send(text: String, simId: String) {
        val current = _open.value ?: return
        val id = center.sendThrough(deviceId, current.number, text, simId)
        val message = SmsMessage(
            id ?: "local", text, System.currentTimeMillis(), outgoing = true,
            state = if (id == null) "failed" else "sending", sender = "", attachments = emptyList(),
        )
        _open.update { it?.copy(sending = it.sending + (message.id to message)) }
    }
}

/** Loads a small picture of an attachment, and gets the whole file. */
class AttachmentActions(val load: suspend (String) -> Bitmap?, val open: (String) -> Unit)

/** Numbers are stored with and without the country, so the last digits decide. */
fun sameNumber(first: String?, second: String): Boolean {
    val a = first.orEmpty().filter(Char::isDigit)
    val b = second.filter(Char::isDigit)
    if (a.length < 7 || b.length < 7) return a.isNotEmpty() && a == b
    return a.takeLast(9) == b.takeLast(9) || a.endsWith(b) || b.endsWith(a)
}

/** Text messages of a connected phone. */
@Composable
fun MessagesScreen(onClose: () -> Unit, model: MessagesViewModel = hiltViewModel()) {
    val threads by model.threads.collectAsStateWithLifecycle(null)
    val book by model.book.collectAsStateWithLifecycle(null)
    val open by model.open.collectAsStateWithLifecycle()
    val sims by model.sims.collectAsStateWithLifecycle(emptyList())
    MessagesContent(
        threads, book, open, model::show, model::start, model::send, model::loadOlder, model::close, onClose,
        sims, model.attachments,
    )
}

@Composable
internal fun MessagesContent(
    threads: List<SmsThread>?,
    book: PhoneBookInfo?,
    open: Conversation?,
    onShow: (SmsThread) -> Unit,
    onStart: (String, String) -> Unit,
    onSend: (String, String) -> Unit,
    onOlder: () -> Unit,
    onCloseConversation: () -> Unit,
    onClose: () -> Unit,
    sims: List<SimInfo> = emptyList(),
    attachments: AttachmentActions = AttachmentActions({ null }, {}),
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val back = {
        when {
            choosing -> choosing = false
            open != null -> onCloseConversation()
            else -> onClose()
        }
    }
    BackHandler(choosing || open != null, back)
    val start = { name: String, number: String ->
        choosing = false
        onStart(name, number)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 700.dp
        val listWidth = if (maxWidth < 800.dp) 280.dp else 340.dp
        val title = when {
            choosing -> stringResource(R.string.messages_new)
            open != null && !isWide -> open.title
            else -> stringResource(R.string.control_messages)
        }
        Scaffold(
            topBar = { BackBar(title, back) },
            floatingActionButton = {
                if (!choosing && (open == null)) {
                    ExtendedFloatingActionButton(
                        onClick = { choosing = true },
                        icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
                        text = { Text(stringResource(R.string.messages_new)) },
                    )
                }
            },
        ) { insets ->
            val page = Modifier.fillMaxSize().padding(insets)
            when {
                choosing -> Recipients(book, start, page.pageWidth())
                isWide -> Row(page.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                    Threads(threads, open?.threadId, onShow, Modifier.width(listWidth))
                    if (open != null) {
                        Messages(open, sims, attachments, onSend, onOlder, Modifier.weight(1f))
                    } else {
                        Box(Modifier.weight(1f)) { EmptyState(R.drawable.ic_chat, R.string.messages_choose) }
                    }
                }
                open != null -> Messages(open, sims, attachments, onSend, onOlder, page.padding(horizontal = 16.dp))
                else -> Threads(threads, null, onShow, page.pageWidth().padding(horizontal = 16.dp))
            }
        }
    }
}

@Composable
private fun Threads(all: List<SmsThread>?, openId: String?, onShow: (SmsThread) -> Unit, modifier: Modifier) {
    val threads = all.orEmpty()
    LazyColumn(modifier, contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp)) {
        if (threads.isEmpty()) {
            item { EmptyState(R.drawable.ic_chat, if (all == null) R.string.messages_away else R.string.messages_none) }
        }
        itemsIndexed(threads, key = { _, it -> it.id }) { index, thread ->
            ListRow(index, threads.size) {
                val name = thread.name.ifEmpty { thread.numbers.joinToString() }
                Surface(
                    color = if (thread.id == openId) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Item(
                        name, titleLines = 1, text = thread.lastText.lineSequence().first().take(80),
                        leading = { Avatar(thread.name, 44.dp) },
                        trailing = {
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    shortTime(thread.atMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (thread.unread > 0u) Badge { Text("${thread.unread}") }
                            }
                        },
                        onClick = { onShow(thread) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Messages(
    open: Conversation,
    sims: List<SimInfo>,
    attachments: AttachmentActions,
    onSend: (String, String) -> Unit,
    onOlder: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier.imePadding()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), reverseLayout = true,
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
        ) {
            items(open.sending.values.sortedByDescending { it.atMs }, key = { it.id }) { Bubble(it, attachments) }
            itemsIndexed(open.messages, key = { _, it -> it.id }) { index, message ->
                Column {
                    // The list runs from new to old.
                    val older = open.messages.getOrNull(index + 1)
                    if (older == null || daysAgo(older.atMs, message.atMs) != 0L) Day(message.atMs)
                    Bubble(message, attachments)
                }
            }
            // Reached by scrolling up to the oldest one.
            if (open.hasMore) item { LaunchedEffect(open.messages.size) { onOlder() } }
        }
        var text by rememberSaveable(open.number) { mutableStateOf("") }
        var simId by rememberSaveable { mutableStateOf("") }
        if (sims.size > 1) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                for (sim in sims) {
                    // Without a choice the phone takes its usual one.
                    FilterChip(
                        selected = sim.id == simId, label = { Text(sim.name, maxLines = 1) },
                        onClick = { simId = if (sim.id == simId) "" else sim.id },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, maxLines = 5, shape = RoundedCornerShape(28.dp),
                placeholder = { Text(stringResource(R.string.messages_write)) }, modifier = Modifier.weight(1f),
            )
            FilledIconButton(
                onClick = {
                    onSend(text.trim(), simId)
                    text = ""
                },
                enabled = text.isNotBlank(),
            ) { Icon(painterResource(R.drawable.ic_send), stringResource(R.string.devices_send)) }
        }
    }
}

@Composable
private fun Day(atMs: Long) {
    Text(
        dayName(LocalContext.current, atMs), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
    )
}

@Composable
private fun Bubble(message: SmsMessage, attachments: AttachmentActions) {
    val colors = MaterialTheme.colorScheme
    val failed = message.state == "failed"
    Column(
        Modifier.fillMaxWidth(), horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
    ) {
        for (attachment in message.attachments) Attachment(attachment, attachments)
        if (message.text.isNotEmpty()) Surface(
            shape = RoundedCornerShape(
                20.dp, 20.dp, if (message.outgoing) 6.dp else 20.dp, if (message.outgoing) 20.dp else 6.dp,
            ),
            color = when {
                failed -> colors.errorContainer
                message.outgoing -> colors.primary
                else -> colors.surfaceContainerHigh
            },
            modifier = Modifier.widthIn(max = 420.dp).padding(
                start = if (message.outgoing) 48.dp else 0.dp, end = if (message.outgoing) 0.dp else 48.dp,
            ),
        ) {
            // Codes and addresses are often copied.
            SelectionContainer { Text(message.text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) }
        }
        val time = clockTime(LocalContext.current, message.atMs)
        Text(
            when (message.state) {
                "sending" -> stringResource(R.string.messages_sending)
                "failed" -> stringResource(R.string.messages_failed)
                else -> time
            },
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (failed) FontWeight.Bold else null,
            color = if (failed) colors.error else colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** A picture, or the name of another file. A tap gets the whole file. */
@Composable
private fun Attachment(attachment: SmsAttachment, actions: AttachmentActions) {
    val isPicture = attachment.mimeType.startsWith("image/")
    val picture = rememberPicture("sms/${attachment.id}/${attachment.name}".takeIf { isPicture }) {
        actions.load(attachment.id)
    }
    val label = stringResource(R.string.browse_download)
    if (picture != null) {
        Image(
            picture, attachment.name, contentScale = ContentScale.Fit,
            modifier = Modifier.padding(bottom = 4.dp).widthIn(max = 260.dp).heightIn(max = 320.dp)
                .clip(RoundedCornerShape(20.dp)).clickable(onClickLabel = label) { actions.open(attachment.id) },
        )
    } else {
        AssistChip(
            onClick = { actions.open(attachment.id) },
            label = { Text(attachment.name.ifEmpty { stringResource(R.string.sms_attachment) }, maxLines = 1) },
            leadingIcon = { Icon(painterResource(if (isPicture) R.drawable.ic_photo else R.drawable.ic_file), label) },
        )
    }
}

/** Chooses whom to write to, by name or number. */
@Composable
private fun Recipients(book: PhoneBookInfo?, onChoose: (String, String) -> Unit, modifier: Modifier) {
    var text by rememberSaveable { mutableStateOf("") }
    val number = text.filter { it.isDigit() || it == '+' }
    val isNumber = number.length >= 3 && text.none(Char::isLetter)
    val matches = book?.contacts.orEmpty().asSequence()
        .flatMap { contact -> contact.numbers.map { contact.name to it } }
        .filter { (name, saved) ->
            name.contains(text.trim(), true) || isNumber && number in saved.filter { it.isDigit() || it == '+' }
        }
        .take(100).toList()
    Column(modifier.padding(horizontal = 16.dp).imePadding()) {
        OutlinedTextField(
            value = text, onValueChange = { text = it }, singleLine = true, shape = RoundedCornerShape(28.dp),
            placeholder = { Text(stringResource(R.string.calls_number)) }, modifier = Modifier.fillMaxWidth(),
        )
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
            if (isNumber) {
                item {
                    Item(
                        stringResource(R.string.messages_to, text.trim()), icon = R.drawable.ic_chat,
                        onClick = { onChoose("", number) },
                    )
                }
            }
            itemsIndexed(matches) { index, (name, saved) ->
                ListRow(index, matches.size) {
                    Item(name, text = saved, leading = { Avatar(name, 44.dp) }, onClick = { onChoose(name, saved) })
                }
            }
        }
    }
}
