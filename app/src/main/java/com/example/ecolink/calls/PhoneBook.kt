package com.example.ecolink.calls

import android.Manifest
import android.content.Context
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.util.Log
import com.example.ecolink.core.ContactInfo
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.core.RecentCallInfo
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Contacts and recent calls, as far as the user allows. Not for the main thread. */
class PhoneBook @Inject constructor(@ApplicationContext private val context: Context) {
    private val resolver = context.contentResolver

    fun read() = PhoneBookInfo(contacts(), recentCalls())

    /** The name saved for a number, or an empty text. */
    fun nameOf(number: String): String {
        if (number.isEmpty() || !context.isGranted(Manifest.permission.READ_CONTACTS)) return ""
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null) { it.getString(0) }.firstOrNull().orEmpty()
    }

    private fun contacts(): List<ContactInfo> {
        if (!context.isGranted(Manifest.permission.READ_CONTACTS)) return emptyList()
        val columns = arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER)
        return query(Phone.CONTENT_URI, columns, Phone.SORT_KEY_PRIMARY) {
            Triple(it.getLong(0), it.getString(1).orEmpty(), it.getString(2).orEmpty())
        }.groupBy { it.first }.values.take(MAX_CONTACTS).map { rows ->
            // The same number is often stored with and without spaces.
            val numbers = rows.map { it.third }.distinctBy { number -> number.filter { it.isDigit() || it == '+' } }
            ContactInfo(rows.first().second, numbers)
        }
    }

    private fun recentCalls(): List<RecentCallInfo> {
        // Google Play allows this permission only for the phone app, so only then it is asked for.
        if (!context.isGranted(Manifest.permission.READ_CALL_LOG)) return emptyList()
        val columns = arrayOf(
            CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.DATE,
            CallLog.Calls.TYPE, CallLog.Calls.DURATION,
        )
        val uri = CallLog.Calls.CONTENT_URI.buildUpon()
            .appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "$MAX_RECENT").build()
        return query(uri, columns, "${CallLog.Calls.DATE} DESC") {
            val kind = when (it.getInt(3)) {
                CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "incoming"
                else -> "missed"
            }
            RecentCallInfo(
                it.getString(0).orEmpty(), it.getString(1).orEmpty(), it.getLong(2), kind,
                it.getInt(4).coerceAtLeast(0).toUInt(),
            )
        }
    }

    private fun <T> query(
        uri: Uri,
        columns: Array<String>,
        order: String?,
        row: (android.database.Cursor) -> T,
    ): List<T> = try {
        resolver.query(uri, columns, null, null, order)?.use { rows ->
            buildList { while (rows.moveToNext()) add(row(rows)) }
        }.orEmpty()
    } catch (e: RuntimeException) {
        // Providers differ between brands; a broken one must not stop calls.
        Log.w("PhoneBook", "Could not read ${uri.authority}", e)
        emptyList()
    }

    private companion object {
        const val MAX_CONTACTS = 5000
        const val MAX_RECENT = 100
    }
}
