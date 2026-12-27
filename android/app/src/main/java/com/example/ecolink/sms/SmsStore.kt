package com.example.ecolink.sms

import android.content.Context
import android.database.Cursor
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import com.example.ecolink.R
import com.example.ecolink.core.SmsMessage
import com.example.ecolink.core.SmsPage
import com.example.ecolink.core.SmsRequest
import com.example.ecolink.core.SmsThread
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** One stored message, as far as the list of conversations needs it. */
data class SmsRow(val thread: Long, val number: String, val text: String, val at: Long, val unread: Boolean)

/** Puts two lists of messages, each newest first, into one in the same order. */
fun newestFirst(first: Sequence<SmsRow>, second: Sequence<SmsRow>): Sequence<SmsRow> = sequence {
    val a = first.iterator()
    val b = second.iterator()
    var nextA = if (a.hasNext()) a.next() else null
    var nextB = if (b.hasNext()) b.next() else null
    while (true) {
        val rowA = nextA
        val rowB = nextB
        if (rowA != null && (rowB == null || rowA.at >= rowB.at)) {
            yield(rowA)
            nextA = if (a.hasNext()) a.next() else null
        } else if (rowB != null) {
            yield(rowB)
            nextB = if (b.hasNext()) b.next() else null
        } else {
            return@sequence
        }
    }
}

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
class SmsStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val resolver = context.contentResolver
    private val mms = MmsStore(resolver)

    fun threads(nameOf: (String) -> String): List<SmsThread> {
        val withFiles = mms.rows(null, emptyArray(), MAX_MMS).asSequence().map {
            val content = mms.content(it)
            val text = content.text.ifEmpty { context.getString(R.string.sms_attachment) }
            SmsRow(it.thread, content.number, text, it.at, it.unread)
        }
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
            conversations(newestFirst(sequence, withFiles), MAX_THREADS, nameOf)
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
                            attachments = emptyList(),
                        )
                    )
                }
            }
        }
        val withFiles = mms.rows(
            "${Mms.THREAD_ID} = ? AND ${Mms.DATE} * 1000 < ?", arrayOf(request.threadId, "$before"), limit + 1,
        ).map {
            val content = mms.content(it)
            val state = when (it.box) {
                Mms.MESSAGE_BOX_INBOX -> "received"
                Mms.MESSAGE_BOX_SENT -> "sent"
                Mms.MESSAGE_BOX_FAILED -> "failed"
                else -> "sending"
            }
            SmsMessage(
                "mms${it.id}", content.text, it.at, outgoing = it.box != Mms.MESSAGE_BOX_INBOX, state = state,
                sender = "", attachments = content.attachments,
            )
        }
        val all = (found + withFiles).sortedByDescending { it.atMs }
        return SmsPage(request.threadId, all.take(limit), all.size > limit, request.beforeMs)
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
        const val MAX_MMS = 200
    }
}
