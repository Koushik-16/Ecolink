package com.example.ecolink.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DeviceKind

/** Keeps lines readable on tablets. */
fun Modifier.pageWidth(max: Dp = 720.dp): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max).fillMaxWidth()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        actions = actions,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
            }
        },
    )
}

/** An icon on a coloured, rounded square. */
@Composable
fun IconBadge(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Box(modifier.size(size).background(container, RoundedCornerShape(size * 0.32f)), Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(size * 0.5f))
    }
}

/** Title above a [Group]. */
@Composable
fun SectionTitle(@StringRes title: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 8.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
    )
}

/** Things that belong together, on one card. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) { Column(Modifier.padding(vertical = 4.dp), content = content) }
}

/** The shape of one row in a long list, which together look like one card. */
fun rowShape(index: Int, count: Int): Shape {
    val top = if (index == 0) 24.dp else 6.dp
    val bottom = if (index == count - 1) 24.dp else 6.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

/** One row of a long list; see [rowShape]. */
@Composable
fun ListRow(index: Int, count: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(vertical = 1.dp),
        shape = rowShape(index, count),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

/** A line with a title and, if wanted, an icon, a second line and something at the end. */
@Composable
fun Item(
    title: String,
    modifier: Modifier = Modifier,
    text: String? = null,
    @DrawableRes icon: Int? = null,
    titleLines: Int = 2,
    titleOverflow: TextOverflow = TextOverflow.Ellipsis,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** In a narrow window it goes below the text instead of squeezing it. */
    isTrailingWide: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val narrow = isNarrow
    val gap = if (narrow) 12.dp else 16.dp
    val below = narrow && isTrailingWide
    Row(
        modifier = (if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(modifier).fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = gap, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) leading() else if (icon != null) IconBadge(icon, size = if (narrow) 40.dp else 44.dp)
        Column(Modifier.weight(1f)) {
            Text(
                title, style = MaterialTheme.typography.bodyLarge,
                maxLines = if (narrow && titleLines > 1) 3 else titleLines, overflow = titleOverflow,
            )
            if (!text.isNullOrEmpty()) {
                Text(
                    text, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (below && trailing != null) Box(Modifier.padding(top = 6.dp)) { trailing() }
        }
        if (!below) trailing?.invoke()
    }
}

/** Explains how to use a list. */
@Composable
fun Hint(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
    )
}

/** Fills a list that has nothing to show yet. */
@Composable
fun EmptyState(@DrawableRes icon: Int, @StringRes text: Int) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        IconBadge(
            icon, size = 88.dp,
            container = MaterialTheme.colorScheme.primaryContainer,
            content = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        Text(
            stringResource(text), textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A small coloured dot, for example in front of "Connected". */
@Composable
fun Dot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(modifier.size(size).background(color, CircleShape))
}

@get:DrawableRes
val DeviceKind.icon: Int
    get() = when (this) {
        DeviceKind.PHONE -> R.drawable.ic_phone
        DeviceKind.TABLET -> R.drawable.ic_tablet
        DeviceKind.PC -> R.drawable.ic_pc
    }

/** What the user can do about a failed pairing. */
@get:StringRes
val CoreException.explanation: Int
    get() = when (this) {
        is CoreException.InvalidCode -> R.string.error_invalid
        is CoreException.UnsupportedVersion -> R.string.error_version
        is CoreException.OwnCode -> R.string.error_own
        is CoreException.Unreachable -> R.string.error_unreachable
        is CoreException.CodeExpired -> R.string.error_expired
        is CoreException.Rejected -> R.string.error_rejected
        is CoreException.NoNetwork -> R.string.error_network
        is CoreException.SecondPc -> R.string.error_second_pc
        else -> R.string.error_other
    }
