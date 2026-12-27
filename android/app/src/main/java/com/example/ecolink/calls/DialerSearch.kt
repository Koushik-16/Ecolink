package com.example.ecolink.calls

import com.example.ecolink.core.ContactInfo
import com.example.ecolink.core.RecentCallInfo
import java.text.Normalizer

/** Calls in a row with the same person and result. The newest comes first. */
class CallGroup(val calls: List<RecentCallInfo>) {
    val latest get() = calls.first()
}

fun groupCalls(calls: List<RecentCallInfo>): List<CallGroup> {
    val groups = mutableListOf<MutableList<RecentCallInfo>>()
    for (call in calls) {
        val last = groups.lastOrNull()?.last()
        if (last != null && last.kind == call.kind && numberKey(last.number) == numberKey(call.number)) {
            groups.last() += call
        } else {
            groups += mutableListOf(call)
        }
    }
    return groups.map(::CallGroup)
}

/** Whether what was typed fits: part of a name, part of a number, or a name typed on the number keys. */
fun ContactInfo.matches(text: String): Boolean {
    val wanted = text.trim()
    if (wanted.isEmpty()) return true
    if (wanted.any(Char::isLetter)) return plain(name).contains(plain(wanted))
    val digits = wanted.filter(Char::isDigit)
    if (digits.isEmpty()) return false
    return numbers.any { digits in it.filter(Char::isDigit) } || fitsKeys(name, digits)
}

/** Finds "Asha Rao" with 27 (AR), 2742 (ASHA) and 726 (RAO). */
internal fun fitsKeys(name: String, digits: String): Boolean {
    val words = plain(name).split(' ', '-', '.', '(', ')').filter(String::isNotEmpty)
        .map { word -> word.map(::keyOf).joinToString("") }
    if (words.map { it.first() }.joinToString("").startsWith(digits)) return true
    return words.indices.any { words.drop(it).joinToString("").startsWith(digits) }
}

private fun keyOf(letter: Char): Char = when (letter) {
    in 'a'..'c' -> '2'
    in 'd'..'f' -> '3'
    in 'g'..'i' -> '4'
    in 'j'..'l' -> '5'
    in 'm'..'o' -> '6'
    in 'p'..'s' -> '7'
    in 't'..'v' -> '8'
    in 'w'..'z' -> '9'
    else -> letter
}

/** Lower case and without accents. */
private fun plain(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).filter { it.category != CharCategory.NON_SPACING_MARK }.lowercase()
