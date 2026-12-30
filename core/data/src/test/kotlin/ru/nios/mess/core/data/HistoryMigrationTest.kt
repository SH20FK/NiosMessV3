package ru.nios.mess.core.data

import android.content.Context
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = android.app.Application::class)
class HistoryMigrationTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val name = "history-migration.db"
    private val marker = "HISTORY_TEST_917546"
    private val master = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun open() = NiosDatabase.open(context, name, HistoryStorage { master })

    private fun populateV1() {
        context.openOrCreateDatabase(name, Context.MODE_ENABLE_WRITE_AHEAD_LOGGING, null).use { db ->
            db.execSQL(
                """CREATE TABLE chats (
                    id INTEGER NOT NULL PRIMARY KEY, isSaved INTEGER NOT NULL, chatType TEXT NOT NULL,
                    name TEXT NOT NULL, username TEXT, avatarUrl TEXT, lastMessagePreview TEXT NOT NULL,
                    lastMessageTime TEXT, lastMessageTimestamp INTEGER NOT NULL, unreadCount INTEGER NOT NULL,
                    membersCount INTEGER NOT NULL, isSecret INTEGER NOT NULL, isPinned INTEGER NOT NULL,
                    pinnedAt TEXT, isArchived INTEGER NOT NULL, notificationsMuted INTEGER NOT NULL,
                    isOnline INTEGER NOT NULL, partnerUserId INTEGER)""",
            )
            db.execSQL(
                """CREATE TABLE messages (
                    id INTEGER NOT NULL PRIMARY KEY, chatId INTEGER NOT NULL, senderId INTEGER NOT NULL,
                    senderDisplayName TEXT NOT NULL, msgType TEXT NOT NULL, text TEXT NOT NULL,
                    isE2ee INTEGER NOT NULL, e2eeDecrypted INTEGER NOT NULL, replyToId INTEGER,
                    mediaUrl TEXT, reactionsJson TEXT NOT NULL, isDeleted INTEGER NOT NULL, sentAt TEXT,
                    editedAt TEXT)""",
            )
            db.execSQL(
                """CREATE TABLE peer_identities (userId INTEGER NOT NULL PRIMARY KEY, epoch TEXT NOT NULL,
                    dhPublicB64 TEXT NOT NULL, edPublicB64 TEXT NOT NULL, updatedAt INTEGER NOT NULL)""",
            )
            db.execSQL("INSERT INTO chats VALUES(42,0,'group','test',NULL,NULL,?,NULL,1,1,2,0,0,NULL,0,0,0,NULL)",
                arrayOf("preview-$marker"))
            for (id in 1..131) {
                db.execSQL("INSERT INTO messages VALUES(?,42,7,'test','text',?,1,1,NULL,?,'{}',?,NULL,NULL)",
                    arrayOf<Any>(id * 3, "text-$id-$marker", "media-$marker", if (id == 1) 1 else 0))
            }
            db.version = 1
        }
    }

    private fun checkFiles() {
        for (suffix in listOf("", "-wal", "-journal")) {
            val file = File(context.getDatabasePath(name).path + suffix)
            if (file.exists()) assertFalse(file.name, file.readBytes().decodeToString().contains(marker))
        }
    }

    @Test fun upgradeRewriteAndReopenOffline() = runBlocking(Dispatchers.IO) {
        populateV1()
        assertTrue(context.getDatabasePath(name).readBytes().decodeToString().contains(marker))
        val db = open()
        try {
            val messages = db.messageDao().observeByChat(42).first()
            assertEquals(130, messages.size)
            assertEquals("text-131-$marker", messages.first().text)
            assertEquals("media-$marker", messages.last().mediaUrl)
            assertEquals("", db.messageDao().range(42, 3, 3).single().text)
            val chat = db.chatDao().observeById(42).first()!!
            assertEquals("preview-$marker", chat.lastMessagePreview)
            checkFiles()
            db.messageDao().upsert(messages.first().copy(attachment = "attachment-$marker"))
            db.chatDao().upsertAll(listOf(chat.copy(lastMessagePreview = "new-$marker")))
            checkFiles()
        } finally {
            db.close()
        }
        val reopened = open()
        try {
            assertEquals("attachment-$marker", reopened.messageDao().observeByChat(42).first().first().attachment)
            assertEquals("new-$marker", reopened.chatDao().observeAll().first().single().lastMessagePreview)
            checkFiles()
        } finally {
            reopened.close()
        }
    }
}
