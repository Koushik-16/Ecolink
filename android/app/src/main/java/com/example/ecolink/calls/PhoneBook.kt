package com.example.ecolink.calls

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.provider.BlockedNumberContract
import android.provider.BlockedNumberContract.BlockedNumbers
import android.provider.CallLog
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.PhoneLookup
import android.telecom.TelecomManager
import android.util.Log
import com.example.ecolink.core.ContactInfo
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.core.RecentCallInfo
import com.example.ecolink.core.SimInfo
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Contacts and recent calls, as far as the user allows. Not for the main thread. */
class PhoneBook @Inject constructor(@ApplicationContext private val context: Context) {
    private val resolver = context.contentResolver

    /** [accounts] has the names of the SIM cards by id, if there are several. */
    fun read(sims: List<SimInfo>, accounts: Map<String, String>): PhoneBookInfo {
        val canBlock = canBlock
        return PhoneBookInfo(
            contacts(), recentCalls(accounts), sims, if (canBlock) blocked() else emptyList(), canBlock,
            canEdit = EDITING.all(context::isGranted),
        )
    }

    /** Android gives the list of blocked numbers only to the phone app. */
    private val canBlock: Boolean
        get() = try {
            BlockedNumberContract.canCurrentUserBlockNumbers(context) &&
                context.getSystemService(TelecomManager::class.java).defaultDialerPackage == context.packageName
        } catch (_: RuntimeException) {
            false
        }

    private fun blocked(): List<String> = query(
        BlockedNumbers.CONTENT_URI, arrayOf(BlockedNumbers.COLUMN_ORIGINAL_NUMBER), null,
    ) { it.getString(0).orEmpty() }.filter(String::isNotEmpty)

    /** Changes contacts, the list of calls or blocked numbers. The names are those of the protocol. */
    fun edit(action: String, value: String) {
        if (value.isBlank()) return
        try {
            when (action) {
                "star", "unstar" -> resolver.update(
                    Uri.withAppendedPath(Contacts.CONTENT_URI, value.toLong().toString()),
                    ContentValues().apply { put(Contacts.STARRED, if (action == "star") 1 else 0) }, null, null,
                )
                "block" -> resolver.insert(
                    BlockedNumbers.CONTENT_URI,
                    ContentValues().apply { put(BlockedNumbers.COLUMN_ORIGINAL_NUMBER, value) },
                )
                "unblock" -> BlockedNumberContract.unblock(context, value)
                "delete_call" -> deleteCalls(listOf(value.toLong()))
                "delete_calls_with" -> deleteCalls(
                    query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER), null) {
                        it.getLong(0) to it.getString(1).orEmpty()
                    }.filter { numberKey(it.second) == numberKey(value) }.map { it.first }
                )
            }
        } catch (e: RuntimeException) {
            // Not allowed, or not a valid id.
            Log.w("PhoneBook", "Could not $action", e)
        }
    }

    private fun deleteCalls(ids: List<Long>) {
        for (some in ids.chunked(500)) {
            resolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls._ID} IN (${some.joinToString()})", null)
        }
    }

    /** Reports changes of contacts and recent calls, as far as they are allowed. Returns whether all are. */
    fun watch(observer: ContentObserver): Boolean {
        resolver.unregisterContentObserver(observer)
        val contacts = context.isGranted(Manifest.permission.READ_CONTACTS)
        val calls = context.isGranted(Manifest.permission.READ_CALL_LOG)
        if (contacts) resolver.registerContentObserver(Phone.CONTENT_URI, true, observer)
        if (calls) resolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
        return contacts && calls
    }

    /** The name saved for a number, or an empty text. */
    fun nameOf(number: String): String {
        if (number.isEmpty() || !context.isGranted(Manifest.permission.READ_CONTACTS)) return ""
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null) { it.getString(0) }.firstOrNull().orEmpty()
    }

    private fun contacts(): List<ContactInfo> {
        if (!context.isGranted(Manifest.permission.READ_CONTACTS)) return emptyList()
        class Row(val id: Long, val name: String, val number: String, val starred: Boolean, val label: String)
        val columns = arrayOf(
            Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.STARRED, Phone.TYPE, Phone.LABEL,
        )
        return query(Phone.CONTENT_URI, columns, Phone.SORT_KEY_PRIMARY) {
            Row(
                it.getLong(0), it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getInt(3) != 0,
                Phone.getTypeLabel(context.resources, it.getInt(4), it.getString(5)).toString(),
            )
        }.groupBy { it.id }.values.take(MAX_CONTACTS).map { rows ->
            // The same number is often stored with and without spaces.
            val own = rows.distinctBy { row -> row.number.filter { it.isDigit() || it == '+' } }
            val first = rows.first()
            ContactInfo(first.name, own.map { it.number }, "${first.id}", first.starred, own.map { it.label })
        }
    }

    private fun recentCalls(accounts: Map<String, String>): List<RecentCallInfo> {
        if (!context.isGranted(Manifest.permission.READ_CALL_LOG)) return emptyList()
        val columns = arrayOf(
            CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.DATE,
            CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls._ID, CallLog.Calls.PHONE_ACCOUNT_ID,
        )
        val uri = CallLog.Calls.CONTENT_URI.buildUpon()
            .appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "$MAX_RECENT").build()
        return query(uri, columns, "${CallLog.Calls.DATE} DESC") {
            val kind = when (it.getInt(3)) {
                CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "incoming"
                CallLog.Calls.REJECTED_TYPE -> "rejected"
                CallLog.Calls.BLOCKED_TYPE -> "blocked"
                CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
                else -> "missed"
            }
            RecentCallInfo(
                it.getString(0).orEmpty(), it.getString(1).orEmpty(), it.getLong(2), kind,
                it.getInt(4).coerceAtLeast(0).toUInt(), "${it.getLong(5)}", accounts[it.getString(6)].orEmpty(),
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

    companion object {
        /** The phone app gets them from Android. See also `asks_for_recent_calls`. */
        val RECENT_CALLS = listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)
        val EDITING = listOf(Manifest.permission.WRITE_CONTACTS, Manifest.permission.WRITE_CALL_LOG)
        private const val MAX_CONTACTS = 5000
        private const val MAX_RECENT = 300
    }
}
