package com.example.ecolink.history

import android.content.Context
import com.example.ecolink.link.KeystoreBox
import com.example.ecolink.link.SecretFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/** The app's database, encrypted with SQLCipher. Its random key is sealed by the Keystore. */
@Singleton
class Database @Inject constructor(
    @ApplicationContext private val context: Context,
    private val box: KeystoreBox,
) {
    private val helper by lazy { Helper(context, key()) }

    /** Opens the database on first use, which takes a moment. Not for the main thread. */
    fun get(): SQLiteDatabase = helper.writableDatabase

    private fun key(): ByteArray {
        val file = SecretFile(context, box, "database-key")
        val raw = file.read() ?: ByteArray(32).also {
            // Without its key an old database is unreadable for good.
            context.deleteDatabase(NAME)
            SecureRandom().nextBytes(it)
            file.write(it)
        }
        // This form tells SQLCipher to use the bytes directly instead of a password.
        return "x'${raw.toHexString()}'".toByteArray()
    }

    private class Helper(context: Context, key: ByteArray) :
        SQLiteOpenHelper(context, NAME, key, null, 1, 0, null, null, true) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE activity(id INTEGER PRIMARY KEY, at INTEGER NOT NULL, kind TEXT NOT NULL, " +
                    "device TEXT NOT NULL, bytes INTEGER NOT NULL, seconds INTEGER NOT NULL)"
            )
            db.execSQL("CREATE INDEX activity_at ON activity(at)")
            db.execSQL(
                "CREATE TABLE clips(id INTEGER PRIMARY KEY, at INTEGER NOT NULL, source TEXT NOT NULL, " +
                    "text TEXT NOT NULL UNIQUE, html TEXT NOT NULL)"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit
    }

    private companion object {
        const val NAME = "ecolink.db"

        init {
            System.loadLibrary("sqlcipher")
        }
    }
}
