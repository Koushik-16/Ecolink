package com.example.ecolink.calls

import android.content.Context
import androidx.core.content.edit
import com.example.ecolink.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What happens to callers without a number or a saved name. */
enum class UnknownCallers { Ring, Silence, Decline }

data class Reminder(val number: String, val name: String, val at: Long)

/** Personal settings of the dialer. They stay on this device. People are found by [numberKey]. */
data class DialerValues(
    /** Offered to decline a call with. */
    val replies: List<String> = emptyList(),
    /** Keys 2 to 9 to numbers. */
    val speedDial: Map<Char, String> = emptyMap(),
    /** The SIM card for a person: number to SimInfo.id. */
    val simFor: Map<String, String> = emptyMap(),
    val notes: Map<String, String> = emptyMap(),
    val reminders: List<Reminder> = emptyList(),
    val unknownCallers: UnknownCallers = UnknownCallers.Ring,
    val flipToSilence: Boolean = false,
    val vibrateOnAnswer: Boolean = false,
    val announceCaller: Boolean = false,
)

@Singleton
class DialerSettings @Inject constructor(@ApplicationContext private val context: Context) {
    private val preferences = context.getSharedPreferences("dialer", Context.MODE_PRIVATE)
    private val _values = MutableStateFlow(read())
    val values = _values.asStateFlow()

    @Synchronized
    fun update(change: (DialerValues) -> DialerValues) {
        val new = change(_values.value)
        if (new == _values.value) return
        preferences.edit { putString(ALL, new.toJson().toString()) }
        _values.value = new
    }

    private fun read(): DialerValues {
        val replies = context.resources.getStringArray(R.array.calls_replies).toList()
        val saved = preferences.getString(ALL, null) ?: return DialerValues(replies)
        return try {
            dialerValues(JSONObject(saved))
        } catch (_: JSONException) {
            DialerValues(replies)
        }
    }

    private companion object {
        const val ALL = "all"
    }
}

internal fun DialerValues.toJson() = JSONObject()
    .put("replies", JSONArray(replies))
    .put("speedDial", JSONObject(speedDial.mapKeys { "${it.key}" }))
    .put("simFor", JSONObject(simFor))
    .put("notes", JSONObject(notes))
    .put(
        "reminders",
        JSONArray(reminders.map { JSONObject().put("number", it.number).put("name", it.name).put("at", it.at) }),
    )
    .put("unknown", unknownCallers.name)
    .put("flip", flipToSilence)
    .put("vibrate", vibrateOnAnswer)
    .put("announce", announceCaller)

internal fun dialerValues(json: JSONObject): DialerValues {
    fun texts(name: String): Map<String, String> =
        json.optJSONObject(name)?.let { all -> all.keys().asSequence().associateWith(all::getString) }.orEmpty()
    val replies = json.getJSONArray("replies")
    val reminders = json.getJSONArray("reminders")
    return DialerValues(
        replies = List(replies.length(), replies::getString),
        speedDial = texts("speedDial").mapKeys { it.key.first() },
        simFor = texts("simFor"),
        notes = texts("notes"),
        reminders = List(reminders.length()) {
            val one = reminders.getJSONObject(it)
            Reminder(one.getString("number"), one.getString("name"), one.getLong("at"))
        },
        unknownCallers = UnknownCallers.entries.find { it.name == json.optString("unknown") } ?: UnknownCallers.Ring,
        flipToSilence = json.optBoolean("flip"),
        vibrateOnAnswer = json.optBoolean("vibrate"),
        announceCaller = json.optBoolean("announce"),
    )
}

/** The same for a number with and without its country. */
fun numberKey(number: String): String {
    val digits = number.filter(Char::isDigit)
    return if (digits.length < 7) number.filterNot(Char::isWhitespace) else digits.takeLast(9)
}
