package com.example.ecolink.sms

import android.content.Context
import android.database.Cursor
import android.provider.Telephony.Sms
import com.example.ecolink.core.SmsMessage
import com.example.ecolink.core.SmsPage
import com.example.ecolink.core.SmsRequest
import com.example.ecolink.core.SmsThread
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** One stored message, as far as the list of conversations needs it. */
data class SmsRow(val thread: Long, val number: String, val text: String, val at: Long, val unread: Boolean)

/** Groups messages, newest first, into conversations in the same order. */
fun conversations(rows: Sequence<SmsRow>, limit: Int, nameOf: (String) -> String): List<SmsThread> {
    val groups = LinkedHashMap<Long, MutableList<SmsRow>>()
    for (row in rows) {
        val group = groups[row.thread] ?: if (groups.size < limit) {
            mutableListOf<SmsRow>().also { groups[row.thread] = it }
        } else {
            continue
        }
        // Only the newest message and the unread ones matter.
        if (group.isEmpty() || row.unread) group += row
    }
    return groups.map { (id, group) ->
        val latest = group.first()
        SmsThread(
            id = "$id",
            name = nameOf(latest.number),
            numbers = listOf(latest.number),
            lastText = latest.text.take(200),
            atMs = latest.at,
            unread = group.count { it.unread }.toUInt(),
        )
    }
}

/** Reads the text messages on this phone. Needs READ_SMS. Not for the main thread. */
class SmsStore @Inject constructor(@ApplicationContext context: Context) {
    private val resolver = context.contentResolver

    fun threads(nameOf: (String) -> String): List<SmsThread> {
        val columns = arrayOf(Sms.THREAD_ID, Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.READ, Sms.TYPE)
        return query(columns, null, emptyArray(), MAX_ROWS) { rows ->
            val sequence = generateSequence { rows.takeIf(Cursor::moveToNext) }.map {
                SmsRow(
                    thread = it.getLong(0),
                    number = it.getString(1).orEmpty(),
                    text = it.getString(2).orEmpty(),
                    at = it.getLong(3),
                    unread = it.getInt(4) == 0 && it.getInt(5) == Sms.MESSAGE_TYPE_INBOX,
                )
            }
            conversations(sequence, MAX_THREADS, nameOf)
        }
    }

    fun page(request: SmsRequest): SmsPage {
        val limit = request.limit.toInt().coerceIn(1, 200)
        val before = if (request.beforeMs > 0) request.beforeMs else Long.MAX_VALUE
        val columns = arrayOf(Sms._ID, Sms.BODY, Sms.DATE, Sms.TYPE)
        val found = query(
            columns, "${Sms.THREAD_ID} = ? AND ${Sms.DATE} < ?", arrayOf(request.threadId, "$before"), limit + 1,
        ) { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val type = rows.getInt(3)
                    val state = when (type) {
                        Sms.MESSAGE_TYPE_INBOX -> "received"
                        Sms.MESSAGE_TYPE_SENT -> "sent"
                        Sms.MESSAGE_TYPE_FAILED -> "failed"
                        else -> "sending"
                    }
                    add(
                        SmsMessage(
                            rows.getString(0), rows.getString(1).orEmpty(), rows.getLong(2),
                            outgoing = type != Sms.MESSAGE_TYPE_INBOX, state = state, sender = "",
                        )
                    )
                }
            }
        }
        return SmsPage(request.threadId, found.take(limit), found.size > limit, request.beforeMs)
    }

    private fun <T> query(
        columns: Array<String>,
        where: String?,
        values: Array<String>,
        limit: Int,
        read: (Cursor) -> T,
    ): T {
        // Drafts belong to the SMS app.
        val filter = listOfNotNull("${Sms.TYPE} != ${Sms.MESSAGE_TYPE_DRAFT}", where).joinToString(" AND ")
        val order = "${Sms.DATE} DESC LIMIT $limit"
        return checkNotNull(resolver.query(Sms.CONTENT_URI, columns, filter, values, order)).use(read)
    }

    private companion object {
        const val MAX_THREADS = 100
        const val MAX_ROWS = 5000
    }
}
