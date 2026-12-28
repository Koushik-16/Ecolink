package com.example.ecolink.ui.remote

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.core.PointerInput
import com.example.ecolink.remote.Inputs
import com.example.ecolink.remote.Modifier as HeldKey
import com.example.ecolink.remote.combination
import com.example.ecolink.remote.typed
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.FastWifi
import com.example.ecolink.ui.device.deviceViewModel
import com.example.ecolink.ui.isNarrow
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.textWidth
import com.example.ecolink.ui.windowHeight
import com.example.ecolink.ui.windowWidth

internal enum class RemotePage(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    Touchpad(R.string.remote_touchpad, R.drawable.ic_mouse),
    Slides(R.string.remote_slides, R.drawable.ic_slides),
    Drawing(R.string.remote_drawing, R.drawable.ic_draw),
}

/** Makes this device the touchpad, keyboard, slide remote and drawing pad of a PC. */
@Composable
fun RemoteScreen(id: String, onClose: () -> Unit) {
    val model = deviceViewModel(id)
    val device by model.device.collectAsStateWithLifecycle(null)
    val view = LocalView.current
    FastWifi()
    DisposableEffect(view) {
        // During a talk nobody touches the screen for minutes.
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    RemoteContent(device?.isConnected != false, model::sendInput, onClose)
}

@Composable
internal fun RemoteContent(
    isConnected: Boolean,
    send: (PointerInput) -> Unit,
    onClose: () -> Unit,
    first: RemotePage = RemotePage.Touchpad,
) {
    var page by rememberSaveable { mutableStateOf(first) }
    // On its side, the pad would have no height left below everything else.
    val short = isShort
    val isTablet = windowWidth >= 600.dp && windowHeight >= 700.dp
    Scaffold(topBar = { BackBar(stringResource(R.string.control_remote), onClose) }) { insets ->
        val lines = remember { mutableStateListOf<List<Offset>>() }
        val choice: @Composable () -> Unit = {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                RemotePage.entries.forEachIndexed { index, it ->
                    SegmentedButton(
                        selected = page == it, onClick = { page = it },
                        shape = SegmentedButtonDefaults.itemShape(index, RemotePage.entries.size),
                        icon = { if (textWidth >= 380.dp && !short) Icon(painterResource(it.icon), contentDescription = null) },
                    ) {
                        val small = isNarrow || short
                        Text(
                            stringResource(it.title), maxLines = 1, softWrap = false,
                            style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
            Text(
                stringResource(if (isConnected) R.string.remote_confirm else R.string.control_offline),
                style = MaterialTheme.typography.bodySmall,
                color = if (isConnected) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
        }
        val surface: @Composable (Modifier) -> Unit = { size ->
            when (page) {
                RemotePage.Touchpad -> Pad(R.string.remote_pad_hint, send, size)
                RemotePage.Slides -> Slides(send, size)
                RemotePage.Drawing -> Drawing(lines, send, size)
            }
        }
        val tools: @Composable () -> Unit = {
            when (page) {
                RemotePage.Touchpad -> TouchpadTools(send, showAllKeys = short || isTablet)
                RemotePage.Slides -> SlideTools(send)
                RemotePage.Drawing -> DrawingTools(lines::clear)
            }
        }
        val all = Modifier.fillMaxSize().padding(insets).imePadding().pageWidth(960.dp)
        if (short) {
            Row(all.padding(horizontal = 12.dp).padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
                surface(Modifier.weight(1f).fillMaxHeight())
                Column(
                    Modifier.width(300.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                    Arrangement.spacedBy(8.dp),
                ) {
                    choice()
                    tools()
                }
            }
        } else {
            Column(all.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                choice()
                // The buttons of a mouse are below the pad, and those for slides are above.
                if (page == RemotePage.Slides) tools()
                surface(Modifier.weight(1f).fillMaxWidth())
                if (page != RemotePage.Slides) tools()
            }
        }
    }
}

// ---- Touchpad and keyboard ----

@Composable
private fun TouchpadTools(send: (PointerInput) -> Unit, showAllKeys: Boolean) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        MouseButton(R.string.remote_left, "button_down", "button_up", "click", send, Modifier.weight(1f))
        MouseButton(R.string.remote_right, null, "right_click", "right_click", send, Modifier.weight(1f))
    }
    Keyboard(send, showAllKeys)
}

@Composable
private fun Pad(@StringRes hint: Int, send: (PointerInput) -> Unit, modifier: Modifier) {
    val description = stringResource(R.string.remote_touchpad)
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.clip(MaterialTheme.shapes.large).background(colors.surfaceContainerHigh)
            .semantics { contentDescription = description }
            .pointerInput(send) { touchpad(send) },
        Alignment.Center,
    ) {
        Text(
            stringResource(hint), textAlign = TextAlign.Center, color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp),
        )
    }
}

private const val TAP_MS = 220L

/**
 * One finger moves the pointer and taps. A tap followed by a drag holds the button. Two fingers
 * scroll, or tap for the right button; three tap for the middle one.
 */
private suspend fun PointerInputScope.touchpad(send: (PointerInput) -> Unit) {
    var lastTap = 0L
    awaitEachGesture {
        val down = awaitFirstDown()
        val start = down.uptimeMillis
        val isSecond = start - lastTap < TAP_MS
        var fingers = 1
        var way = 0f
        var isMoving = false
        var isHolding = false
        var last = start
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            last = event.changes.maxOf { it.uptimeMillis }
            fingers = maxOf(fingers, pressed.size)
            if (pressed.isEmpty()) break
            // The middle of all fingers that were already there.
            val old = pressed.filter { it.previousPressed }
            val step = if (old.isEmpty()) Offset.Zero
            else old.fold(Offset.Zero) { sum, it -> sum + it.position - it.previousPosition } / old.size.toFloat()
            event.changes.forEach { it.consume() }
            way += step.getDistance()
            if (!isMoving && way < viewConfiguration.touchSlop) continue
            if (!isMoving) {
                isMoving = true
                if (isSecond && fingers == 1) {
                    isHolding = true
                    send(Inputs.press("button_down"))
                }
            }
            if (step == Offset.Zero) continue
            val (x, y) = step.x.toDp().value to step.y.toDp().value
            // A finger that is left over after scrolling does not move the pointer.
            if (fingers == 1) send(Inputs.move(x, y)) else if (pressed.size > 1) send(Inputs.wheel(x, y))
        }
        if (isHolding) send(Inputs.press("button_up"))
        if (isMoving || last - start > TAP_MS + 80) return@awaitEachGesture
        send(Inputs.press(when (fingers) { 1 -> "click"; 2 -> "right_click"; else -> "middle_click" }))
        lastTap = if (fingers == 1) last else 0L
    }
}

/** [down] is sent while the button is held, so that things can be dragged with another finger. */
@Composable
private fun MouseButton(
    @StringRes title: Int, down: String?, up: String, click: String,
    send: (PointerInput) -> Unit, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var isPressed by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier.height(52.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick { send(Inputs.press(click)); true }
            }
            .pointerInput(send) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    isPressed = true
                    if (down != null) send(Inputs.press(down))
                    val released = waitForUpOrCancellation()
                    isPressed = false
                    // A held button is always let go.
                    if (released != null || down != null) send(Inputs.press(up))
                }
            },
        shape = MaterialTheme.shapes.medium,
        color = if (isPressed) colors.primary else colors.secondaryContainer,
    ) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { Text(stringResource(title)) }
    }
}

private val KEYS = listOf(
    "Esc" to "escape", "Tab" to "tab", "⌫" to "backspace", "←" to "left", "↑" to "up", "↓" to "down", "→" to "right",
    "Home" to "home", "End" to "end", "PgUp" to "page_up", "PgDn" to "page_down", "Del" to "delete",
    "F5" to "f5", "F11" to "f11",
)

@Composable
private fun Keyboard(send: (PointerInput) -> Unit, showAllKeys: Boolean) {
    var held by remember { mutableStateOf(emptySet<HeldKey>()) }
    fun key(name: String) {
        send(Inputs.key(combination(held, name)))
        held = emptySet()
    }
    val keys: @Composable () -> Unit = {
        for (modifier in HeldKey.entries) {
            FilterChip(
                selected = modifier in held, label = { Text(modifier.name) },
                onClick = { held = if (modifier in held) held - modifier else held + modifier },
            )
        }
        for ((label, name) in KEYS) TextButton(onClick = { key(name) }) { Text(label) }
    }
    if (showAllKeys) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) { keys() }
    } else {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) { keys() }
    }
    var text by remember { mutableStateOf("") }
    OutlinedTextField(
        value = text,
        onValueChange = { new ->
            val (removed, added) = typed(text, new)
            if (held.isNotEmpty() && added.length == 1) {
                // Ctrl and C is a command, not a letter.
                key(added.lowercase())
                return@OutlinedTextField
            }
            repeat(removed) { send(Inputs.key("backspace")) }
            if (added.isNotEmpty()) send(Inputs.text(added))
            text = new
        },
        singleLine = true, placeholder = { Text(stringResource(R.string.remote_type)) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = {
            key("enter")
            text = ""
        }),
        modifier = Modifier.fillMaxWidth(),
    )
}

// ---- Presentation ----

@Composable
private fun SlideTools(send: (PointerInput) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        for ((name, title) in listOf("f5" to R.string.remote_start, "b" to R.string.remote_black, "escape" to R.string.remote_end)) {
            FilledTonalButton(
                { send(Inputs.key(name)) }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp),
            ) { Text(stringResource(title), maxLines = 1) }
        }
    }
    TextButton({ send(Inputs.key("ctrl+l")) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.remote_laser)) }
}

@Composable
private fun Slides(send: (PointerInput) -> Unit, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(12.dp)) {
    fun key(name: String): () -> Unit = { send(Inputs.key(name)) }
    Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(key("page_up"), Modifier.weight(1f).fillMaxSize(), shape = MaterialTheme.shapes.large) {
            Icon(painterResource(R.drawable.ic_back), stringResource(R.string.remote_previous))
        }
        Button(key("page_down"), Modifier.weight(2f).fillMaxSize(), shape = MaterialTheme.shapes.large) {
            Icon(painterResource(R.drawable.ic_forward), stringResource(R.string.remote_next))
        }
    }
    Pad(R.string.remote_laser_hint, send, Modifier.weight(1f).fillMaxWidth())
}

// ---- Drawing pad ----

@Composable
private fun Drawing(lines: SnapshotStateList<List<Offset>>, send: (PointerInput) -> Unit, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val description = stringResource(R.string.remote_drawing)
    Canvas(
        modifier.clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .semantics { contentDescription = description }
            .pointerInput(send) {
                awaitEachGesture {
                    fun pen(action: String, at: Offset, pressure: Float) = send(
                        Inputs.pen(
                            action, (at.x / size.width).coerceIn(0f, 1f), (at.y / size.height).coerceIn(0f, 1f),
                            pressure.coerceIn(0f, 1f),
                        )
                    )
                    val down = awaitFirstDown()
                    down.consume()
                    lines += listOf(down.position)
                    pen("pen_down", down.position, down.pressure)
                    var end = down.position
                    while (true) {
                        val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                        end = change.position
                        change.consume()
                        if (!change.pressed) break
                        // Pens report more positions than there are pictures.
                        for (old in change.historical) pen("pen_move", old.position, change.pressure)
                        lines[lines.lastIndex] = lines.last() + change.historical.map { it.position } + end
                        pen("pen_move", end, change.pressure)
                    }
                    pen("pen_up", end, 0f)
                }
            },
    ) {
        for (line in lines) {
            val path = Path().apply {
                moveTo(line[0].x, line[0].y)
                line.forEach { lineTo(it.x, it.y) }
            }
            drawPath(path, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun DrawingTools(onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(
            stringResource(R.string.remote_drawing_hint), Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onClear) { Text(stringResource(R.string.remote_clear)) }
    }
}
