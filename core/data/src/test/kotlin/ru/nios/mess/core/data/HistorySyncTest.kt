package ru.nios.mess.core.data

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = android.app.Application::class)
class HistorySyncTest {
    private fun test(block: suspend (MessageDao, HistorySync) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), NiosDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            runBlocking { block(db.messageDao(), HistorySync(db)) }
        } finally { db.close() }
    }

    private fun row(id: Long) = MessageEntity(
        id, 42L, 7L, "Test", "text", "message-$id", false, false,
        null, null, "{}", false, "2026-01-01T00:00:00Z", null
    )

    @Test fun reconnectAndScrollBridgeHoles() = test { dao, sync ->
        for (missed in listOf(0, 79, 80, 81, 401)) {
            dao.clearAll()
            dao.clearBoundaries()
            val remote = (1..100 + missed).map { row(it * 3L) }.reversed()
            dao.upsertAll(remote.drop(missed).take(80))
            dao.saveBoundary(HistoryBoundary(42, 300))
            suspend fun load(before: Long?) = sync.load(42, before, 80, {}) { cursor ->
                remote.filter { cursor == null || it.id < cursor }.take(80)
            }
            load(null)
            load(dao.observeByChat(42).first().last().id)
            assertEquals(remote, dao.observeByChat(42).first())
            assertEquals(HistoryBoundary(42, remote.first().id), dao.boundary(42))
        }
    }

    @Test fun readingCachedPageReconcilesOldEditsAndDeletionsWhileOffline() = test { dao, sync ->
        val original = (250L downTo 1).map { row(it * 3) }
        dao.upsertAll(original)
        dao.saveBoundary(HistoryBoundary(42, original.first().id))
        val remote = original.filterNot { it.id == 420L }.map {
            if (it.id == 450L) it.copy(text = "corrected", editedAt = "2026-01-03T00:00:00Z") else it
        }
        suspend fun load(before: Long?) = sync.load(42, before, 80, {}) { cursor ->
            remote.filter { cursor == null || it.id < cursor }.take(80)
        }
        load(null)
        assertEquals(original, dao.observeByChat(42).first())
        load(original[59].id)
        assertEquals(remote, dao.observeByChat(42).first())
        assertEquals(HistoryBoundary(42, original.first().id), dao.boundary(42))
    }

    @Test fun restartDuringCatchupAndReceiveMore() = test { dao, sync ->
        val remote = (1..581).map { row(it * 3L) }.reversed()
        dao.upsertAll(remote.takeLast(100))
        val failed = runCatching {
            sync.load(42, null, 80, {}) { cursor ->
                if (cursor != null) error("offline")
                remote.drop(80).take(80)
            }
        }
        assertTrue(failed.isFailure)
        val resume = checkNotNull(dao.boundary(42)?.resumeBefore)
        val seen = mutableListOf<Long?>()
        sync.load(42, null, 80, {}) { cursor ->
            seen += cursor
            remote.filter { cursor == null || it.id < cursor }.take(80)
        }
        assertEquals(resume, seen.first())
        assertTrue(null in seen)
        assertEquals(remote, dao.observeByChat(42).first())
    }

    @Test fun latePagesCannotUndoEvents() = test { dao, sync ->
        val original = listOf(row(1), row(2), row(3), row(4))
        dao.upsertAll(original)
        val edited = row(2).copy(text = "edited", editedAt = "2026-01-02T00:00:00Z")
        sync.load(42, null, 80, {}) {
            dao.markDeleted(1)
            dao.upsert(edited)
            dao.updateReactions(3, """{"🔥":1}""")
            sync.changed(42, 3)
            dao.upsert(row(5))
            sync.changed(42, 5)
            original.dropLast(1)
        }
        assertEquals(listOf(row(5), row(3).copy(reactionsJson = """{"🔥":1}"""), edited),
            dao.observeByChat(42).first())
    }

    @Test fun invalidPageAndAccountChangeDoNotMutateCache() = test { dao, sync ->
        dao.upsert(row(1))
        assertTrue(runCatching { sync.load(42, null, 80, {}) { listOf(row(5).copy(chatId = 12)) } }.isFailure)
        var valid = true
        assertTrue(runCatching {
            sync.load(42, null, 80, { check(valid) }) { valid = false; listOf(row(2)) }
        }.isFailure)
        assertNull(dao.boundary(42))
        assertEquals(listOf(row(1)), dao.observeByChat(42).first())
    }
}
