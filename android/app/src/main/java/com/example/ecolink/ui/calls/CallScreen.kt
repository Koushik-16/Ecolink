package com.example.ecolink.ui.calls

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.calls.callInput
import com.example.ecolink.calls.numberKey
import com.example.ecolink.calls.routeTo
import com.example.ecolink.calls.title
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.CallMember
import com.example.ecolink.core.CallRoute
import com.example.ecolink.core.CallsInfo
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.core.SimInfo
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.isNarrow
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.textScale
import com.example.ecolink.ui.theme.BrandAccent
import kotlinx.coroutines.delay

/** Running calls, or a dial pad with contacts. Works for this device and for others. */
@Composable
fun CallScreen(
    calls: CallsInfo,
    book: PhoneBookInfo?,
    initialNumber: String,
    onInput: (CallInput) -> Unit,
    modifier: Modifier = Modifier,
    /** Devices that can take over the call, by id. */
    takers: Map<String, String> = emptyMap(),
    /** The phone with the call, if it is another device. */
    phoneId: String = "",
    phoneName: String = "",
    /** Phones to choose from, by id, and the one that will make the call. */
    phones: Map<String, String> = emptyMap(),
    phone: String? = null,
    onPhone: (String) -> Unit = {},
    tools: DialerTools = DialerTools(),
) {
    // One more call, while another one runs.
    var isAdding by rememberSaveable(calls.calls.size) { mutableStateOf(false) }
    BackHandler(isAdding) { isAdding = false }
    var choosingSimFor by rememberSaveable { mutableStateOf<String?>(null) }
    val sims = book?.sims.orEmpty()
    fun dial(number: String, sim: String) = onInput(callInput("dial", sim, number))
    if (calls.calls.isEmpty() || isAdding) {
        val onDial = { number: String ->
            val usual = sims.find { it.id == tools.values.simFor[numberKey(number)] }
            if (sims.size > 1 && usual == null) choosingSimFor = number else dial(number, usual?.id.orEmpty())
        }
        Column(modifier) {
            if (phones.size > 1) Phones(phones, phone, onPhone)
            Dialer(book, initialNumber, tools, onInput, onDial, Modifier.weight(1f).fillMaxWidth())
        }
    } else {
        RunningCalls(calls, takers, phoneId, phoneName, tools.values.replies, onInput, { isAdding = true }, modifier)
    }
    choosingSimFor?.let { number ->
        SimDialog(sims, onDismiss = { choosingSimFor = null }) {
            choosingSimFor = null
            dial(number, it.id)
        }
    }
}

/** Which of several connected phones makes the call. */
@Composable
private fun Phones(phones: Map<String, String>, chosen: String?, onChoose: (String) -> Unit) {
    Text(
        stringResource(R.string.calls_call_with), style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 24.dp, top = 12.dp),
    )
    val list = rememberLazyListState()
    // With many phones the chosen one may be far to the right.
    LaunchedEffect(chosen) { list.scrollToItem(phones.keys.indexOf(chosen).coerceAtLeast(0)) }
    LazyRow(
        state = list, contentPadding = PaddingValues(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(phones.toList(), key = { it.first }) { (id, name) ->
            FilterChip(
                id == chosen, onClick = { onChoose(id) },
                label = { Text(name, Modifier.widthIn(max = 240.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
private fun SimDialog(sims: List<SimInfo>, onDismiss: () -> Unit, onChoose: (SimInfo) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calls_choose_sim)) },
        text = {
            Column {
                for (sim in sims) Item(sim.name, icon = R.drawable.ic_call, onClick = { onChoose(sim) })
            }
        },
        confirmButton = {},
    )
}

/** The first letter of a name, or a symbol for a bare number. */
@Composable
internal fun Avatar(name: String, size: Dp) {
    Box(Modifier.size(size).background(BrandAccent, CircleShape), Alignment.Center) {
        val letter = name.trim().firstOrNull()?.takeIf(Char::isLetter)?.uppercase()
        if (letter != null) {
            val style = if (size > 60.dp) MaterialTheme.typography.displayMedium else MaterialTheme.typography.titleMedium
            Text(letter, style = style, color = Color.White)
        } else {
            Icon(painterResource(R.drawable.ic_person), null, Modifier.size(size * 0.55f), tint = Color.White)
        }
    }
}

/** A round button with its name below. */
@Composable
internal fun RoundButton(
    @DrawableRes icon: Int,
    title: String,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
    turn: Float = 0f,
    modifier: Modifier = Modifier.width(80.dp * textScale.coerceAtMost(1.3f)),
    onClick: () -> Unit,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(onClick = onClick, shape = CircleShape, color = container, contentColor = content) {
            Box(Modifier.size(64.dp), Alignment.Center) {
                Icon(painterResource(icon), title, Modifier.size(28.dp).rotate(turn))
            }
        }
        Text(
            title, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RunningCalls(
    calls: CallsInfo,
    takers: Map<String, String>,
    phoneId: String,
    phoneName: String,
    replies: List<String>,
    onInput: (CallInput) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier,
) {
    var showKeys by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.verticalScroll(rememberScrollState()).pageWidth(if (isShort) 840.dp else 560.dp)
            .padding(if (isShort || isNarrow) 12.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isShort) 12.dp else 20.dp),
    ) {
        for (call in calls.calls) CallCard(call, calls.fullControl, replies, onInput)
        if (calls.calls.all { it.state == "ringing" }) return@Column
        // Nobody should wonder why the voice is not here.
        val isAtPhone = calls.takenBy.isEmpty() || calls.takenBy == phoneId
        if (phoneName.isNotEmpty() && calls.takenBy !in takers && !(calls.fullControl && isAtPhone)) {
            val text = if (calls.fullControl) R.string.calls_talk_there else R.string.calls_talk_there_only
            Text(
                stringResource(text, phoneName), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!calls.fullControl) {
            Takers(calls, takers, phoneId, phoneName, onInput)
            return@Column
        }
        val spacing = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
        val on = MaterialTheme.colorScheme.primary
        val onContent = MaterialTheme.colorScheme.onPrimary
        FlowRow(Modifier.fillMaxWidth(), spacing, Arrangement.spacedBy(16.dp)) {
            val idle = MaterialTheme.colorScheme.surfaceContainerHigh
            val idleContent = MaterialTheme.colorScheme.onSurface
            RoundButton(
                R.drawable.ic_mic, stringResource(R.string.calls_mute),
                if (calls.muted) on else idle, if (calls.muted) onContent else idleContent,
            ) { onInput(callInput(if (calls.muted) "unmute" else "mute", "", "")) }
            RoundButton(
                R.drawable.ic_dialpad, stringResource(R.string.calls_keypad),
                if (showKeys) on else idle, if (showKeys) onContent else idleContent,
            ) { showKeys = !showKeys }
            RoundButton(R.drawable.ic_add, stringResource(R.string.calls_add), onClick = onAdd)
            calls.calls.find { it.canMerge }?.let {
                RoundButton(R.drawable.ic_link, stringResource(R.string.calls_merge)) {
                    onInput(callInput("merge", it.id, ""))
                }
            }
            if (calls.calls.size > 1) {
                RoundButton(R.drawable.ic_transfers, stringResource(R.string.calls_swap)) {
                    onInput(callInput("swap", "", ""))
                }
            }
        }
        if (showKeys) {
            val active = calls.calls.find { it.state == "active" }?.id.orEmpty()
            Keypad { onInput(callInput("tone", active, "$it")) }
        }
        Takers(calls, takers, phoneId, phoneName, onInput)
    }
}

/** Where the call can be heard: speaker and headsets of the phone, and other devices. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Takers(
    calls: CallsInfo,
    takers: Map<String, String>,
    phoneId: String,
    phoneName: String,
    onInput: (CallInput) -> Unit,
) {
    // Those that are connected already are among the routes.
    val others = takers.filterValues { routeTo(it, calls.routes) == null }
    val canGoBack = calls.routes.isEmpty() && phoneId.isNotEmpty() && calls.takenBy in takers
    if (calls.routes.size < 2 && others.isEmpty() && !canGoBack) return
    Text(stringResource(R.string.calls_audio), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
        for (route in calls.routes) {
            FilterChip(
                selected = route.active,
                onClick = { onInput(callInput("route", value = route.id)) },
                label = { Text(route.name) },
                leadingIcon = { Icon(painterResource(route.icon), null, Modifier.size(18.dp)) },
            )
        }
        val devices = if (canGoBack) mapOf(phoneId to phoneName) + others else others
        for ((id, name) in devices) {
            FilterChip(
                selected = id == calls.takenBy,
                onClick = { onInput(callInput("transfer", value = id)) },
                label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = {
                    Icon(painterResource(if (id == phoneId) R.drawable.ic_phone else R.drawable.ic_pc), null, Modifier.size(18.dp))
                },
            )
        }
    }
}

private val CallRoute.icon: Int
    get() = when (kind) {
        "speaker" -> R.drawable.ic_volume
        "bluetooth" -> R.drawable.ic_bluetooth
        "wired" -> R.drawable.ic_headphones
        else -> R.drawable.ic_phone
    }

@Composable
private fun CallCard(
    call: CallInfo,
    fullControl: Boolean,
    replies: List<String>,
    onInput: (CallInput) -> Unit,
) {
    fun send(action: String) = onInput(callInput(action, call.id))
    val about: @Composable () -> Unit = {
        Avatar(call.name, if (isShort) 72.dp else 112.dp)
        Text(
            call.title(LocalContext.current), style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = if (isShort) 0.dp else 12.dp),
        )
        if (call.name.isNotEmpty() && call.number.isNotEmpty()) {
            Text(call.number, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            when (call.state) {
                "ringing" -> stringResource(R.string.calls_incoming)
                "dialing" -> stringResource(R.string.calls_dialing)
                "holding" -> stringResource(R.string.calls_on_hold)
                else -> callTime(call.connectedAtMs)
            },
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.tertiary,
        )
    }
    val buttons: @Composable () -> Unit = {
        Row(Modifier.padding(top = if (isShort) 0.dp else 20.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            val colors = MaterialTheme.colorScheme
            val ringing = call.state == "ringing"
            // The receiver of the icon points down, as for hanging up.
            RoundButton(
                R.drawable.ic_call, stringResource(if (ringing) R.string.calls_reject else R.string.calls_hang_up),
                colors.error, colors.onError, turn = 135f,
            ) { send(if (ringing) "reject" else "hang_up") }
            if (ringing) {
                RoundButton(
                    R.drawable.ic_call, stringResource(R.string.calls_answer), colors.tertiary, colors.onTertiary,
                ) { send("answer") }
            } else if (fullControl && call.state == "holding") {
                RoundButton(R.drawable.ic_play, stringResource(R.string.resume)) { send("resume") }
            } else if (fullControl && call.canHold) {
                RoundButton(R.drawable.ic_pause, stringResource(R.string.calls_hold)) { send("hold") }
            }
        }
        if (fullControl && call.state == "ringing") RingingExtras(call, replies, onInput)
    }
    val middle = Alignment.CenterHorizontally
    val space = Arrangement.spacedBy(8.dp)
    // Answering must not need scrolling, however the phone is held.
    if (isShort) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), space, middle) { about() }
            Column(Modifier.weight(1f), space, middle) { buttons() }
        }
        for (member in call.members) Member(member, onInput)
        return
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), space, middle) {
        about()
        buttons()
        for (member in call.members) Member(member, onInput)
    }
}

/** Silence the phone, or decline with a message. */
@Composable
private fun RingingExtras(call: CallInfo, replies: List<String>, onInput: (CallInput) -> Unit) {
    var isReplying by rememberSaveable(call.id) { mutableStateOf(false) }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTonalButton(onClick = { onInput(callInput("silence", call.id, "")) }) {
            Text(stringResource(R.string.calls_silence))
        }
        if (call.number.isNotEmpty()) {
            FilledTonalButton(onClick = { isReplying = true }) { Text(stringResource(R.string.calls_message)) }
        }
    }
    if (!isReplying) return
    var own by rememberSaveable { mutableStateOf("") }
    fun reply(text: String) {
        isReplying = false
        onInput(callInput("reject_text", call.id, text))
    }
    AlertDialog(
        onDismissRequest = { isReplying = false },
        title = { Text(stringResource(R.string.calls_reply_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (text in replies) Item(text, onClick = { reply(text) })
                OutlinedTextField(own, { own = it }, label = { Text(stringResource(R.string.calls_reply_own)) })
            }
        },
        confirmButton = {
            TextButton(onClick = { reply(own.trim()) }, enabled = own.isNotBlank()) {
                Text(stringResource(R.string.calls_send))
            }
        },
        dismissButton = { TextButton(onClick = { isReplying = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** One person in a conference. */
@Composable
private fun Member(member: CallMember, onInput: (CallInput) -> Unit) = Item(
    member.name.ifEmpty { member.number }, leading = { Avatar(member.name, 40.dp) }, isTrailingWide = true,
    trailing = {
        Row {
            TextButton(onClick = { onInput(callInput("split", member.id, "")) }) {
                Text(stringResource(R.string.calls_split))
            }
            IconButton(onClick = { onInput(callInput("hang_up", member.id, "")) }) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.calls_hang_up))
            }
        }
    },
)

@Composable
internal fun callTime(since: Long): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    return if (since > 0) DateUtils.formatElapsedTime((now - since).coerceAtLeast(0) / 1000) else ""
}
