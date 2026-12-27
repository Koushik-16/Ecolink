package com.example.ecolink.remote

import com.example.ecolink.core.PointerInput

/** The messages for the mouse and the keyboard of a PC; see `PointerInput` in the protocol. */
object Inputs {
    fun move(x: Float, y: Float) = input("move", toX = x, toY = y)
    fun wheel(x: Float, y: Float) = input("wheel", toX = x, toY = y)
    fun press(action: String) = input(action)
    fun key(name: String) = input("key", text = name)
    fun text(text: String) = input("text", text = text)
    fun pen(action: String, x: Float, y: Float, pressure: Float) = input(action, x, y, pressure = pressure)

    private fun input(
        action: String, x: Float = 0f, y: Float = 0f, toX: Float = 0f, toY: Float = 0f,
        text: String = "", pressure: Float = 0f,
    ) = PointerInput(action, x, y, toX, toY, 0u, text, pressure)
}

/**
 * What has to be typed on the PC after a text field here went from [before] to [after]:
 * first so many backspaces, then the text. Keyboards also replace whole words.
 */
fun typed(before: String, after: String): Pair<Int, String> {
    var same = before.commonPrefixWith(after).length
    // Never cut a character that consists of two parts, such as an emoji.
    if (same > 0 && same < maxOf(before.length, after.length) && before[same - 1].isHighSurrogate()) same--
    return before.codePointCount(same, before.length) to after.substring(same)
}

/** The keys that are held while another one is pressed, in the order Windows users write them. */
enum class Modifier(val key: String) { Ctrl("ctrl"), Alt("alt"), Shift("shift"), Win("win") }

fun combination(held: Set<Modifier>, key: String): String =
    (Modifier.entries.filter { it in held }.map { it.key } + key).joinToString("+")
