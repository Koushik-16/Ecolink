package com.example.ecolink.history

import android.os.SystemClock
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.TransferState
import com.example.ecolink.link.DeviceStore
import com.example.ecolink.link.Feature
import com.example.ecolink.link.backgroundScope
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** The names are stored and exported, so they must not change. */
enum class ActivityKind {
    PAIRED, UNPAIRED, CONNECTED, DISCONNECTED, FILE_SENT, FILE_RECEIVED, FILE_FAILED,
    WAKE_UP, CALL, STREAM,
}

data class Activity(
    val id: Long,
    val at: Instant,
    val kind: ActivityKind,
    val device: String,
    val bytes: Long,
    val seconds: Long,
)

/** What happened between the devices, without any personal content such as file names. */
@Singleton
class ActivityLog @Inject constructor(private val database: Database, store: DeviceStore) : Feature {
    private val scope = backgroundScope(Dispatchers.IO.limitedParallelism(1), "ActivityLog")
    private val changes = MutableStateFlow(0)
    private val names = mutableMapOf<String, String>()
    private val connectedSince = mutableMapOf<String, Long>()

    init {
        scope.launch {
            store.load().peers.forEach { names.putIfAbsent(it.deviceId, it.name) }
            database.get().delete("activity", "at < ?", arrayOf(System.currentTimeMillis() - KEEP_MS))
        }
    }

    val recent: Flow<List<Activity>> = changes.map { read("LIMIT $SHOWN") }.flowOn(Dispatchers.IO)

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.PeerUpdated -> scope.launch { names[event.peer.deviceId] = event.peer.name }
            is NodeEvent.Paired -> {
                scope.launch { names[event.peer.deviceId] = event.peer.name }
                add(ActivityKind.PAIRED, event.peer.deviceId)
            }
            is NodeEvent.PeerRemoved -> add(ActivityKind.UNPAIRED, event.deviceId)
            is NodeEvent.SessionUp -> {
                // Otherwise it was connected before, and only the way has changed.
                val before = connectedSince.putIfAbsent(event.deviceId, SystemClock.elapsedRealtime())
                if (before == null) add(ActivityKind.CONNECTED, event.deviceId)
            }
            is NodeEvent.SessionDown -> {
                val since = connectedSince.remove(event.deviceId) ?: SystemClock.elapsedRealtime()
                val seconds = (SystemClock.elapsedRealtime() - since) / 1000
                add(ActivityKind.DISCONNECTED, event.deviceId, seconds = seconds)
            }
            is NodeEvent.WakeUp -> add(ActivityKind.WAKE_UP, event.deviceId)
            is NodeEvent.Transfer -> {
                val transfer = event.transfer
                val kind = when {
                    transfer.state == TransferState.FAILED -> ActivityKind.FILE_FAILED
                    transfer.state != TransferState.DONE -> return
                    transfer.outgoing -> ActivityKind.FILE_SENT
                    else -> ActivityKind.FILE_RECEIVED
                }
                add(kind, transfer.deviceId, bytes = transfer.size.toLong())
            }
            else -> Unit
        }
    }

    fun add(kind: ActivityKind, deviceId: String, bytes: Long = 0, seconds: Long = 0) {
        val at = System.currentTimeMillis()
        scope.launch {
            database.get().execSQL(
                "INSERT INTO activity(at, kind, device, bytes, seconds) VALUES(?, ?, ?, ?, ?)",
                arrayOf<Any>(at, kind.name, names[deviceId].orEmpty(), bytes, seconds),
            )
            changes.update { it + 1 }
        }
    }

    fun clear() {
        scope.launch {
            database.get().delete("activity", null, null)
            changes.update { it + 1 }
        }
    }

    /** Reads everything. Not for the main thread. */
    fun exportCsv(): String = buildString {
        append("time,event,device,bytes,seconds\r\n")
        for (activity in read("")) {
            val fields = listOf(
                activity.at, activity.kind.name.lowercase(), activity.device, activity.bytes, activity.seconds,
            )
            fields.joinTo(this, ",") { csvField(it.toString()) }
            append("\r\n")
        }
    }

    private fun read(limit: String): List<Activity> {
        val db: SQLiteDatabase = database.get()
        val columns = "id, at, kind, device, bytes, seconds"
        return db.rawQuery("SELECT $columns FROM activity ORDER BY id DESC $limit").use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val kind = ActivityKind.entries.find { it.name == rows.getString(2) } ?: continue
                    val at = Instant.ofEpochMilli(rows.getLong(1))
                    add(Activity(rows.getLong(0), at, kind, rows.getString(3), rows.getLong(4), rows.getLong(5)))
                }
            }
        }
    }

    private companion object {
        const val KEEP_MS = 90L * 24 * 60 * 60 * 1000
        const val SHOWN = 500
    }
}

/** Quotes a field, and stops spreadsheets from running a device name as a formula. */
fun csvField(value: String): String {
    val safe = if (value.firstOrNull() in listOf('=', '+', '-', '@', '\t', '\r')) "'$value" else value
    return if (safe.any { it in "\",\r\n" }) "\"${safe.replace("\"", "\"\"")}\"" else safe
}
