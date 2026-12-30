package ru.nios.mess.core.data

import android.database.Cursor
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private const val KEY_ALIAS = "nios_history_master_v1"

@Synchronized
private fun historyMasterKey(create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = store.getKey(KEY_ALIAS, null)
    if (existing != null) return existing as SecretKey
    // Never replace a missing wrapping key on an existing, encrypted database.
    check(create) { "Ключ локальной истории недоступен" }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(
        KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build(),
    )
    return generator.generateKey()
}

internal class HistoryStorage(
    private val masterKey: (create: Boolean) -> SecretKey = ::historyMasterKey,
) : RoomDatabase.Callback() {
    lateinit var cipher: HistoryCipher
        private set

    override fun onCreate(db: SupportSQLiteDatabase) {
        initialize(db, cleanup = false)
    }

    // This metadata is outside the account tables, so clearAllTables cannot discard the
    // wrapped key. SQLite commits the key and the encrypted contents in the same transaction.
    private fun initialize(db: SupportSQLiteDatabase, cleanup: Boolean): HistoryCipher {
        val key = HistoryCipher.random()
        val wrapped = key.wrap(masterKey(true))
        db.execSQL("CREATE TABLE history_storage (wrapped BLOB NOT NULL, cleanup INTEGER NOT NULL)")
        db.execSQL(
            "INSERT INTO history_storage(wrapped, cleanup) VALUES (?, ?)",
            arrayOf(wrapped, if (cleanup) 1 else 0),
        )
        return key
    }

    override fun onOpen(db: SupportSQLiteDatabase) {
        val cleanup = db.query("SELECT wrapped, cleanup FROM history_storage").use {
            check(it.moveToFirst())
            cipher = HistoryCipher.unwrap(masterKey(false), it.getBlob(0))
            it.getInt(1) != 0
        }
        if (cleanup) {
            // VACUUM cannot run inside a migration transaction. Keep the marker until both
            // discarded SQLite pages and any pre-upgrade WAL frames have been removed.
            db.execSQL("VACUUM")
            db.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.moveToFirst() && it.getInt(0) == 0)
            }
            db.execSQL("UPDATE history_storage SET cleanup = 0")
        }
    }

    val encryptHistory = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            val key = initialize(db, cleanup = true)
            db.query("PRAGMA secure_delete = ON").use { check(it.moveToFirst() && it.getInt(0) == 1) }
            db.execSQL("UPDATE messages SET text = '', attachment = NULL, mediaUrl = NULL WHERE isDeleted = 1")
            rewrite(
                db,
                "SELECT id, chatId, text, attachment, mediaUrl FROM messages WHERE isDeleted = 0",
                "UPDATE messages SET text = ?, attachment = ?, mediaUrl = ? WHERE id = ?",
            ) { row ->
                val id = row.getLong(0)
                val fields = key.sealFields(id = id, chatId = row.getLong(1), text = row.getString(2),
                    attachment = row.getString(3), mediaUrl = row.getString(4))
                arrayOf(fields.text, fields.attachment, fields.mediaUrl, id)
            }
            rewrite(
                db,
                "SELECT id, lastMessagePreview FROM chats WHERE 1",
                "UPDATE chats SET lastMessagePreview = ? WHERE id = ?",
            ) { row ->
                val id = row.getLong(0)
                arrayOf(key.sealPreview(id, row.getString(1)), id)
            }
        }
    }

    // Don't update a table while iterating a CursorWindow over it. Bound memory, and
    // advance by the primary key so sparse IDs and changes in row length are harmless.
    private fun rewrite(
        db: SupportSQLiteDatabase,
        select: String,
        update: String,
        encode: (Cursor) -> Array<Any?>,
    ) {
        var from = Long.MIN_VALUE
        while (true) {
            val batch = mutableListOf<Array<Any?>>()
            var last = from
            db.query("$select AND id >= ? ORDER BY id LIMIT 64", arrayOf(from)).use { cursor ->
                while (cursor.moveToNext()) {
                    last = cursor.getLong(0)
                    batch.add(encode(cursor))
                }
            }
            for (args in batch) db.execSQL(update, args)
            if (batch.size < 64 || last == Long.MAX_VALUE) return
            from = last + 1
        }
    }
}
