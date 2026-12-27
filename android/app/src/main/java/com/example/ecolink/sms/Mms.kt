package com.example.ecolink.sms

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony.Mms
import android.util.LruCache
import com.example.ecolink.core.SmsAttachment

/** The parts of multimedia messages: texts, pictures and other files. */
object MmsParts {
    val URI: Uri = Uri.parse("content://mms/part")

    /** Before the number of a part in the ids that other devices get. */
    const val PREFIX = "mms:"

    fun nameOf(resolver: ContentResolver, part: Uri): String {
        val (type, name) = resolver.query(part, arrayOf("ct", "name", "cl"), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0).orEmpty() to (it.getString(1) ?: it.getString(2)).orEmpty() else null
        } ?: ("" to "")
        return name.ifEmpty { "Message ${part.lastPathSegment}.${type.substringAfter('/', "bin")}" }
    }
}

/** One multimedia message. [box] is one of the `Mms.MESSAGE_BOX` numbers. */
class MmsRow(val id: Long, val thread: Long, val at: Long, val unread: Boolean, val box: Int)

class MmsContent(val text: String, val attachments: List<SmsAttachment>, val number: String)

/** Reads multimedia messages. Every one needs several questions, so their contents are kept. */
class MmsStore(private val resolver: ContentResolver) {
    private val contents = LruCache<Long, MmsContent>(300)

    fun rows(where: String?, values: Array<String>, limit: Int): List<MmsRow> {
        val filter = listOfNotNull(
            "${Mms.MESSAGE_BOX} != ${Mms.MESSAGE_BOX_DRAFTS}",
            // Not the announcements of messages that have not been downloaded.
            "${Mms.MESSAGE_TYPE} IN (128, 132)", where,
        ).joinToString(" AND ")
        val columns = arrayOf(Mms._ID, Mms.THREAD_ID, Mms.DATE, Mms.READ, Mms.MESSAGE_BOX)
        return read(Mms.CONTENT_URI, columns, filter, values, "${Mms.DATE} DESC LIMIT $limit") {
            val box = it.getInt(4)
            val unread = it.getInt(3) == 0 && box == Mms.MESSAGE_BOX_INBOX
            MmsRow(it.getLong(0), it.getLong(1), it.getLong(2) * 1000, unread, box)
        }
    }

    fun content(row: MmsRow): MmsContent = contents[row.id] ?: load(row).also { contents.put(row.id, it) }

    private fun load(row: MmsRow): MmsContent {
        val texts = mutableListOf<String>()
        val attachments = mutableListOf<SmsAttachment>()
        read(MmsParts.URI, arrayOf("_id", "ct", "text", "name", "cl"), "mid = ?", arrayOf("${row.id}"), null) {
            val type = it.getString(1).orEmpty()
            when {
                type == "text/plain" -> texts += it.getString(2).orEmpty()
                type.substringBefore('/') in FILES -> {
                    val name = (it.getString(3) ?: it.getString(4)).orEmpty()
                    attachments += SmsAttachment(MmsParts.PREFIX + it.getLong(0), type, name)
                }
            }
        }
        val kind = if (row.box == Mms.MESSAGE_BOX_INBOX) FROM else TO
        val numbers = read(
            Mms.CONTENT_URI.buildUpon().appendPath("${row.id}").appendPath("addr").build(),
            arrayOf("address"), "type = $kind", emptyArray(), null,
        ) { it.getString(0).orEmpty() }
        return MmsContent(texts.joinToString("\n"), attachments, numbers.firstOrNull { it != SELF }.orEmpty())
    }

    private fun <T> read(
        uri: Uri, columns: Array<String>, where: String, values: Array<String>, order: String?, row: (Cursor) -> T,
    ): List<T> = resolver.query(uri, columns, where, values, order)?.use { rows ->
        buildList { while (rows.moveToNext()) add(row(rows)) }
    }.orEmpty()

    private companion object {
        val FILES = setOf("image", "video", "audio")

        // Numbers of the MMS standard.
        const val FROM = 137
        const val TO = 151
        const val SELF = "insert-address-token"
    }
}
