package com.example.ecolink.ui.devices

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.link.LinkState
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.icon
import com.example.ecolink.ui.isNarrow
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.theme.BrandGradient
import kotlin.math.abs

/**
 * All devices at a glance, connected as they really are: through other devices, over the
 * network or Bluetooth. Light travels in the direction in which something is sent.
 */
@Composable
internal fun DeviceMap(
    state: LinkState,
    ownKind: DeviceKind,
    modifier: Modifier = Modifier,
    traffic: Map<String, Traffic> = emptyMap(),
) {
    val card = modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(BrandGradient)
        .padding(if (isNarrow) 16.dp else 20.dp)
    val texts: @Composable () -> Unit = {
        val count = state.connectedCount
        Text(
            if (count == 0) stringResource(R.string.map_searching)
            else pluralStringResource(R.plurals.link_connected, count, count),
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
        )
        Text(
            stringResource(if (count == 0) R.string.map_searching_text else R.string.map_connected_text),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.85f),
        )
    }
    // The cards below say the same in words.
    val links: @Composable () -> Unit = { Links(state.devices, ownKind, traffic, Modifier.clearAndSetSemantics {}) }
    if (isShort) {
        Row(card, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(2f), Arrangement.spacedBy(2.dp)) { texts() }
            Box(Modifier.weight(3f)) { links() }
        }
    } else {
        Column(card, Arrangement.spacedBy(2.dp)) {
            texts()
            Box(Modifier.fillMaxWidth(), Alignment.Center) { links() }
        }
    }
}

/** A step of a connection, from one device to the next one. */
private class Leg(val start: Offset, val end: Offset, val bend: Float) {
    /** The point at [part] of the way. */
    fun at(part: Float): Offset {
        val straight = lerp(start, end, part)
        return if (bend == 0f) straight else straight.copy(x = straight.x + 3 * bend * part * (1 - part))
    }
}

@Composable
private fun Links(devices: List<LinkedDevice>, ownKind: DeviceKind, traffic: Map<String, Traffic>, modifier: Modifier) {
    val places = remember(devices) { mapPlaces(devices) }
    val hasNames = devices.size <= MOST_WITH_NAMES
    val badge = if (hasNames) 48.dp else (504 / devices.size).coerceIn(20, 40).dp
    val above = if (hasNames) 0.dp else badge / 2
    val hasMotion = remember { ValueAnimator.areAnimatorsEnabled() }
    val travel by rememberInfiniteTransition("links").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), "travel",
    )
    val height = when {
        !hasNames -> 224.dp
        places.rows > 1 -> 92.dp * places.rows
        else -> 116.dp
    }
    BoxWithConstraints(
        modifier.padding(top = if (hasNames) 0.dp else 16.dp).widthIn(max = if (hasNames) Dp.Infinity else 560.dp)
            .fillMaxWidth().height(height),
    ) {
        val density = LocalDensity.current
        val width = maxWidth
        // What a device needs on each side of its middle. Three names have to fit on a narrow phone.
        val besides = if (hasNames) minOf(LABEL, width / 3) / 2 else badge / 2
        val high = maxHeight
        /** In pixels. */
        fun place(position: Offset) = with(density) {
            Offset(
                inside(position.x, width.toPx(), besides.toPx()), inside(position.y, high.toPx(), above.toPx()),
            )
        }
        val middle = place(places.own)
        /** The last step to a device. One between two devices above each other goes around the name. */
        fun legTo(device: LinkedDevice): Leg {
            val end = place(places.others.getValue(device.peer.deviceId))
            val hub = wayTo(device, devices).dropLast(1).lastOrNull() ?: return Leg(middle, end, 0f)
            val start = place(places.others.getValue(hub.peer.deviceId))
            // Half way to this device at most, which is in the middle.
            val bend = minOf(with(density) { 85.dp.toPx() }, abs(end.x - middle.x) * 0.64f)
            return Leg(start, end, if (!hasNames || start.x != end.x) 0f else if (middle.x < end.x) -bend else bend)
        }
        val connected = devices.filter { it.isConnected }
        val legs = connected.associate { it.peer.deviceId to legTo(it) }
        Canvas(Modifier.fillMaxSize()) {
            for (device in connected) {
                val leg = legs.getValue(device.peer.deviceId)
                val line = Path().apply {
                    moveTo(leg.start.x, leg.start.y)
                    cubicTo(
                        leg.at(0f).x + (leg.end.x - leg.start.x) / 3 + leg.bend, lerp(leg.start, leg.end, 1 / 3f).y,
                        leg.at(1f).x - (leg.end.x - leg.start.x) / 3 + leg.bend, lerp(leg.start, leg.end, 2 / 3f).y,
                        leg.end.x, leg.end.y,
                    )
                }
                val isSlow = isLastStepOverBluetooth(device, devices)
                val dots = PathEffect.dashPathEffect(floatArrayOf(0.1f, 8.dp.toPx())).takeIf { isSlow }
                val stroke = Stroke(if (isSlow) 4.dp.toPx() else 3.dp.toPx(), cap = StrokeCap.Round, pathEffect = dots)
                drawPath(line, Color.White.copy(alpha = if (isSlow) 0.7f else 0.5f), style = stroke)
            }
            if (!hasMotion) return@Canvas
            for (device in connected) {
                val way = wayTo(device, devices).map { legs.getValue(it.peer.deviceId) }
                /** A light at [part] of the whole way. [lane] keeps the two directions apart. */
                fun light(part: Float, lane: Float, radius: Dp, alpha: Float) {
                    val step = (part * way.size).toInt().coerceAtMost(way.size - 1)
                    val at = way[step].at(part * way.size - step) + Offset(0f, lane * 4.dp.toPx())
                    drawCircle(Color.White.copy(alpha = alpha / 4), radius.toPx() * 2.2f, at)
                    drawCircle(Color.White.copy(alpha = alpha), radius.toPx(), at)
                }
                val now = traffic[device.peer.deviceId] ?: Traffic()
                if (!now.sends && !now.receives) {
                    // Idle, but open in both directions. A way through others already shows it on their lines.
                    val part = (travel + 0.3f) % 1f
                    if (way.size == 1) {
                        light(part, -0.5f, 2.dp, 0.6f)
                        light(1 - part, 0.5f, 2.dp, 0.6f)
                    }
                    continue
                }
                for (number in 0 until LIGHTS) {
                    val part = (travel + 0.15f + number.toFloat() / LIGHTS) % 1f
                    if (now.sends) light(part, -1f, 3.5.dp, 1f)
                    if (now.receives) light(1 - part, 1f, 3.5.dp, 1f)
                }
            }
        }

        @Composable
        fun Place(position: Offset, name: String, content: @Composable () -> Unit) {
            val at = place(position)
            Column(
                Modifier.width(besides * 2)
                    .offset(with(density) { at.x.toDp() } - besides, with(density) { at.y.toDp() } - badge / 2),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                content()
                if (hasNames) Text(
                    name, style = MaterialTheme.typography.labelMedium, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        for (device in devices) {
            Place(places.others.getValue(device.peer.deviceId), device.label) {
                val solid = device.isConnected
                IconBadge(
                    device.peer.kind.icon, size = badge,
                    container = if (solid) Color.White else Color(0xFF2E68B8),
                    content = if (solid) Color(0xFF0B5FA0) else Color.White.copy(alpha = 0.8f),
                )
            }
        }
        Place(places.own, stringResource(R.string.map_this_device)) {
            IconBadge(ownKind.icon, size = badge, container = Color(0xFF0B1F4B), content = Color.White)
        }
        // How each step works. Without names there is no room, but the lines still differ.
        if (hasNames) for (device in connected) {
            val at = legs.getValue(device.peer.deviceId).at(0.5f)
            val isSlow = isLastStepOverBluetooth(device, devices)
            Box(Modifier.offset(with(density) { at.x.toDp() } - 11.dp, with(density) { at.y.toDp() } - 11.dp)) {
                IconBadge(
                    if (isSlow) R.drawable.ic_bluetooth else R.drawable.ic_wifi, size = 22.dp,
                    container = Color(0xFF1B4FA8), content = Color.White,
                )
            }
        }
    }
}

private val LABEL = 104.dp

/** Lights on a way at the same time and in the same direction while something is sent. */
private const val LIGHTS = 4

/** The place for [part] of [length] that keeps [edge] free at both ends. */
private fun inside(part: Float, length: Float, edge: Float): Float =
    if (length <= 2 * edge) length / 2 else (length * part).coerceIn(edge, length - edge)
