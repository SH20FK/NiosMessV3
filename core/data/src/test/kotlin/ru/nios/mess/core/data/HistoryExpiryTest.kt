package ru.nios.mess.core.data

import androidx.room.Room
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = android.app.Application::class)
class HistoryExpiryTest {
    private val chat = ChatEntity(
        42, false, "direct", "Иван", null, null, "Превью", null,
        10, 1, 2, false, false, null, false, false, true, 7,
    )
    private val message = MessageEntity(
        12, 42, 7, "Иван", "file", "Сообщение", true, true, 4,
        "https://example.test/media", """{"👍":1}""", false, null, null, "Вложение",
    )

    private fun open() = Room.inMemoryDatabaseBuilder(
        RuntimeEnvironment.getApplication(), NiosDatabase::class.java,
    ).allowMainThreadQueries().build()

    private fun assertErased(db: NiosDatabase) {
        db.openHelper.readableDatabase.query(
            "SELECT isDeleted, text, mediaUrl, attachment, reactionsJson, expiresAtMs FROM messages WHERE id = 12",
        ).use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals("", it.getString(1))
            assertTrue(it.isNull(2))
            assertTrue(it.isNull(3))
            assertEquals("{}", it.getString(4))
            assertTrue(it.isNull(5))
        }
    }

    @Test fun expiredResponsesNeverEnterCacheEvenBeforeCleanerStarts() = runBlocking {
        val db = open()
        try {
            db.chatDao().upsertAll(listOf(chat.copy(previewExpiresAtMs = 0)))
            db.messageDao().upsert(message.copy(expiresAtMs = 0))
            assertTrue(db.messageDao().observeByChat(42).first().isEmpty())
            val deleted = db.messageDao().range(42, 12, 12).single()
            assertTrue(deleted.isDeleted)
            assertTrue(!acceptHistory(deleted, message))
            assertErased(db)
            val preview = db.chatDao().observeAll().first().single()
            assertEquals("", preview.lastMessagePreview)
            assertNull(preview.previewExpiresAtMs)
        } finally {
            db.close()
        }
    }

    @Test fun offlineCollectorsReceiveExpiryWithoutFurtherWrites() = runBlocking {
        val db = open()
        val cleaner = db.observeExpiry(this)
        try {
            val permanent = message.copy(id = 1)
            db.messageDao().upsert(permanent)
            val deadline = System.currentTimeMillis() + 1_500
            db.chatDao().upsertAll(listOf(chat.copy(previewExpiresAtMs = deadline)))
            db.messageDao().upsert(message.copy(expiresAtMs = deadline))
            withTimeout(10_000) {
                val events = async { db.messageDao().observeByChat(42).take(2).toList() }
                val previews = db.chatDao().observeById(42).take(2).toList()
                assertEquals(chat.lastMessagePreview, previews.first()?.lastMessagePreview)
                assertEquals("", previews.last()?.lastMessagePreview)
                assertEquals(2, events.await().first().size)
                assertEquals(listOf(permanent), events.await().last())
            }
            assertErased(db)
            assertNull(db.chatDao().nextPreviewExpiry().first())
        } finally {
            cleaner.cancelAndJoin()
            db.close()
        }
    }

    @Test fun startupCleanupSkipsReplacedPreviewAndHidesExpiredRowsImmediately() = runBlocking {
        val db = open()
        try {
            db.chatDao().upsertAll(listOf(chat.copy(previewExpiresAtMs = Long.MAX_VALUE)))
            db.messageDao().upsert(message.copy(expiresAtMs = Long.MAX_VALUE))
            db.chatDao().upsertAll(listOf(chat.copy(lastMessagePreview = "Позже")))
            // Simulate reopening an offline cache whose deadline passed during shutdown.
            db.openHelper.writableDatabase.execSQL("UPDATE messages SET expiresAtMs = 1")
            assertTrue(db.messageDao().observeByChat(42).first().isEmpty())
            assertTrue(db.messageDao().range(42, 12, 12).single().isDeleted)
            val cleaner = db.observeExpiry(this)
            try {
                withTimeout(10_000) { db.messageDao().nextMessageExpiry().first { it == null } }
            } finally {
                cleaner.cancelAndJoin()
            }
            assertErased(db)
            assertEquals("Позже", db.chatDao().observeById(42).first()?.lastMessagePreview)
        } finally {
            db.close()
        }
    }
}
