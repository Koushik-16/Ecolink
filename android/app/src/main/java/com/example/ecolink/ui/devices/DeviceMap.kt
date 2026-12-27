package com.example.ecolink.ui.devices

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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

/**
 * Where devices are drawn, as a part of the width and height: first this device,
 * then the others, half of them on each side.
 */
internal fun mapPositions(others: Int): List<Offset> {
    if (others == 1) return listOf(Offset(0.72f, MIDDLE), Offset(0.28f, MIDDLE))
    val left = others / 2
    fun side(x: Float, count: Int) = List(count) { Offset(x, (it + MIDDLE) / count) }
    return listOf(Offset(0.5f, MIDDLE)) + side(0.15f, left) + side(0.85f, others - left)
}

/** A little higher than the centre, because the names are below. */
private const val MIDDLE = 0.42f

/** All devices at a glance: light travels along the links that work now. */
@Composable
internal fun DeviceMap(state: LinkState, ownKind: DeviceKind, modifier: Modifier = Modifier) {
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
    val links: @Composable () -> Unit = { Links(state.devices, ownKind, Modifier.clearAndSetSemantics {}) }
    if (isShort) {
        Row(card, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(2f), Arrangement.spacedBy(2.dp)) { texts() }
            Box(Modifier.weight(3f)) { links() }
        }
    } else {
        Column(card, Arrangement.spacedBy(2.dp)) {
            texts()
            links()
        }
    }
}

@Composable
private fun Links(devices: List<LinkedDevice>, ownKind: DeviceKind, modifier: Modifier) {
    val all = mapPositions(devices.size)
    val own = all.first()
    val positions = all.drop(1)
    val rows = (devices.size + 1) / 2
    val travel by rememberInfiniteTransition("links").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), "travel",
    )
    BoxWithConstraints(
        modifier.fillMaxWidth().height(if (rows > 1) 92.dp * rows else 116.dp).drawBehind {
            val middle = Offset(size.width * own.x, size.height * own.y)
            for ((device, position) in devices.zip(positions)) {
                val end = Offset(size.width * position.x, size.height * position.y)
                if (!device.isConnected) {
                    val dashes = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 7.dp.toPx()))
                    drawLine(Color.White.copy(alpha = 0.4f), middle, end, 2.dp.toPx(), StrokeCap.Round, dashes)
                    continue
                }
                drawLine(Color.White.copy(alpha = 0.55f), middle, end, 3.dp.toPx(), StrokeCap.Round)
                for (part in listOf(travel, (travel + 0.5f) % 1f)) {
                    val at = lerp(middle, end, part)
                    drawCircle(Color.White.copy(alpha = 0.25f), 7.dp.toPx(), at)
                    drawCircle(Color.White, 3.dp.toPx(), at)
                }
            }
        },
    ) {
        val width = maxWidth
        val height = maxHeight
        @Composable
        fun Place(position: Offset, name: String, content: @Composable () -> Unit) {
            Column(
                Modifier.width(LABEL).offset(width * position.x - LABEL / 2, height * position.y - 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                content()
                Text(
                    name, style = MaterialTheme.typography.labelMedium, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        for ((device, position) in devices.zip(positions)) {
            Place(position, device.label) {
                val solid = device.isConnected
                Box {
                    IconBadge(
                        device.peer.kind.icon, size = 48.dp,
                        container = if (solid) Color.White else Color(0xFF2E68B8),
                        content = if (solid) Color(0xFF0B5FA0) else Color.White.copy(alpha = 0.8f),
                    )
                }
            }
        }
        Place(own, stringResource(R.string.map_this_device)) {
            IconBadge(ownKind.icon, size = 48.dp, container = Color(0xFF0B1F4B), content = Color.White)
        }
        Box(Modifier.fillMaxSize())
    }
}

private val LABEL = 104.dp
