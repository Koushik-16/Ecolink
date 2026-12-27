package com.example.ecolink.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.robolectric.annotation.Config

// The same screens and tests as in ScreensTest, on other devices.

@Config(application = Application::class, sdk = [36], qualifiers = "w320dp-h568dp-port-xhdpi")
class SmallPhoneTest : ScreensTest() {
    override val folder = "small/"
}

@Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h740dp-port-xhdpi")
class LargeTextTest : ScreensTest() {
    override val folder = "large-text/"
    override val fontScale = 1.3f
}

@Config(application = Application::class, sdk = [36], qualifiers = "w740dp-h360dp-land-xhdpi")
class LandscapeTest : ScreensTest() {
    override val folder = "landscape/"
}

@Config(application = Application::class, sdk = [36], qualifiers = "w600dp-h960dp-port-hdpi")
class SmallTabletTest : ScreensTest() {
    override val folder = "small-tablet/"
}

@Config(application = Application::class, sdk = [36], qualifiers = "w823dp-h1317dp-port-hdpi")
class UprightTabletTest : ScreensTest() {
    override val folder = "upright-tablet/"
}

/** Words that are broken in the middle, texts of which little is left, and things without enough room. */
internal fun layoutProblems(root: SemanticsNode): List<String> {
    val problems = mutableListOf<String>()
    fun check(node: SemanticsNode, text: String, canScroll: Boolean) {
        val bounds = node.boundsInRoot
        val isCut = bounds.width < node.size.width - 1 || bounds.height < node.size.height - 1
        if (!canScroll && (isCut || node.size.height == 0)) problems += "no room: $text"
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        for (layout in results) {
            val shown = layout.layoutInput.text.text
            for (line in 0 until layout.lineCount) {
                if (layout.isLineEllipsized(line)) {
                    val left = layout.getLineEnd(line, visibleEnd = true)
                    if (left < 10) problems += "shortened: $shown"
                    continue
                }
                val end = layout.getLineEnd(line)
                if (end in 1 until shown.length && shown[end - 1].isLetter() && shown[end].isLetter()) {
                    problems += "broken word: $shown"
                }
            }
            val isShortened = (0 until layout.lineCount).any(layout::isLineEllipsized)
            if (layout.didOverflowHeight && !isShortened) problems += "cut off: $shown"
        }
    }
    fun visit(node: SemanticsNode, parentScrolls: Boolean) {
        val canScroll = parentScrolls || SemanticsProperties.HorizontalScrollAxisRange in node.config ||
            SemanticsProperties.VerticalScrollAxisRange in node.config
        val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ").orEmpty()
        if (text.isNotBlank()) check(node, text, canScroll)
        node.children.forEach { visit(it, canScroll) }
    }
    visit(root, false)
    return problems.distinct()
}
