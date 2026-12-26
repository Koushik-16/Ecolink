package com.example.ecolink.clipboard

import com.example.ecolink.history.Database
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [source] is the name of the device the text came from, or empty for this one. */
data class Clip(val id: Long, val at: Instant, val source: String, val text: String, val html: String)

/** The last texts that were sent or received, in the encrypted database. */
@Singleton
class ClipHistory @Inject constructor(private val database: Database) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val changes = MutableStateFlow(0)

    val clips: Flow<List<Clip>> = changes.map { read() }.flowOn(Dispatchers.IO)

    fun add(source: String, text: String, html: String) = change {
        // A row must fit into Android's 2 MB cursor window.
        if (text.isBlank() || text.length + html.length > MAX_LENGTH) return@change
        val values = arrayOf<Any>(System.currentTimeMillis(), source, text, html)
        execSQL("INSERT OR REPLACE INTO clips(at, source, text, html) VALUES(?, ?, ?, ?)", values)
        execSQL("DELETE FROM clips WHERE id NOT IN (SELECT id FROM clips ORDER BY id DESC LIMIT $KEPT)")
    }

    fun delete(id: Long) = change { delete("clips", "id = ?", arrayOf(id)) }

    fun clear() = change { delete("clips", null, null) }

    private fun change(action: net.zetetic.database.sqlcipher.SQLiteDatabase.() -> Unit) {
        scope.launch {
            database.get().action()
            changes.update { it + 1 }
        }
    }

    private fun read(): List<Clip> =
        database.get().rawQuery("SELECT id, at, source, text, html FROM clips ORDER BY id DESC").use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val at = Instant.ofEpochMilli(rows.getLong(1))
                    add(Clip(rows.getLong(0), at, rows.getString(2), rows.getString(3), rows.getString(4)))
                }
            }
        }

    private companion object {
        const val KEPT = 100
        const val MAX_LENGTH = 200_000
    }
}
