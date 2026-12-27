package com.example.ecolink.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The window counts, not the device: apps can share the screen of a tablet.

val windowWidth: Dp
    @Composable get() = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }

val windowHeight: Dp
    @Composable get() = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }

/** How much larger than normal the user wants texts. */
val textScale: Float
    @Composable get() = LocalDensity.current.fontScale.coerceAtLeast(1f)

/** The width in units of normal text: with larger texts, less fits next to each other. */
val textWidth: Dp
    @Composable get() = windowWidth / textScale

/** A small phone, large texts, or a small part of a shared screen. */
val isNarrow: Boolean
    @Composable get() = textWidth < 360.dp

/** A phone on its side. Then things belong next to each other. */
val isShort: Boolean
    @Composable get() = windowHeight < 480.dp

/** Keeps everything away from a camera hole at the side of the screen. */
@Composable
fun BesideCutout(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
    ) { content() }
}
