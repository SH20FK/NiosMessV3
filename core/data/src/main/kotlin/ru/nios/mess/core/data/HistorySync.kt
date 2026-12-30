package ru.nios.mess.core.data

import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/**
 * A push can arrive while a history page is downloading or being decrypted.
 * Record changes inside the same Room transaction as the event. Only keep IDs while
 * there's an outstanding request. No lock is held by the database during network IO.
 */
internal class HistorySync(private val db: NiosDatabase) {
    private val dao = db.messageDao()
    private val lanes = Array(16) { Mutex() }
    private val active = java.util.concurrent.ConcurrentHashMap<Long, MutableSet<Long>>()

    fun changed(chat: Long, id: Long) {
        active[chat]?.add(id)
    }

    suspend fun load(
        chat: Long,
        before: Long?,
        size: Int,
        ensureOwner: suspend () -> Unit,
        fetch: suspend (Long?) -> List<MessageEntity>,
    ): Long? = lanes[Math.floorMod(chat, lanes.size.toLong()).toInt()].withLock {
        require(size in 1..100)
        ensureOwner()
        // On upgrading a database with no checkpoint, also repair older gaps left by V2.
        val known = dao.boundary(chat)
        var state = if (before == null) known ?: HistoryBoundary(chat, dao.firstCachedId(chat) ?: 0L) else null
        var cursor = before ?: state?.resumeBefore
        var head = state?.pendingHead
        var resuming = cursor != null && before == null
        var oldest: Long?
        do {
            val changed = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
            active[chat] = changed
            try {
                ensureOwner()
                val upper = cursor
                val page = fetch(upper).sortedByDescending { it.id }
                check(page.size <= size && page.all { it.chatId == chat && it.id > 0 && (upper == null || it.id < upper) })
                check(page.zipWithNext().all { (first, second) -> first.id > second.id })
                oldest = page.lastOrNull()?.id
                if (head == null) head = page.firstOrNull()?.id
                val next = state?.let { advanceHistory(it, head, oldest, page.size, size) }
                db.withTransaction {
                    ensureOwner()
                    // Only reconcile a fully decoded, covered interval. Global IDs are sparse.
                    val low = if (page.size < size) 1L else checkNotNull(oldest)
                    val high = upper?.minus(1) ?: Long.MAX_VALUE
                    val cached = dao.range(chat, low, high).associateBy { it.id }
                    val ids = page.mapTo(hashSetOf()) { it.id }
                    for ((id, row) in cached) {
                        if (!row.isDeleted && id !in ids && id !in changed) dao.markDeleted(id)
                    }
                    val updates = page.filter { it.id !in changed && acceptHistory(cached[it.id], it) }
                    if (updates.isNotEmpty()) dao.upsertAll(updates)
                    if (next != null) dao.saveBoundary(next)
                    ensureOwner()
                }
                state = next
                cursor = next?.resumeBefore
                if (cursor == null && resuming) {
                    // New traffic may have arrived while the checkpoint was incomplete.
                    resuming = false
                    head = null
                    continue
                }
                if (cursor == null) break
            } finally {
                active.remove(chat, changed)
            }
        } while (true)
        oldest
    }
}

internal fun advanceHistory(
    state: HistoryBoundary, head: Long?, oldest: Long?, count: Int, size: Int,
): HistoryBoundary {
    val more = count == size && oldest != null && state.throughId > 0 && oldest > state.throughId
    return if (more) state.copy(resumeBefore = oldest, pendingHead = head)
    else HistoryBoundary(state.chatId, head ?: 0)
}

internal fun acceptHistory(old: MessageEntity?, incoming: MessageEntity): Boolean {
    if (old == null) return true
    if (old.isDeleted) return false
    if (incoming.isDeleted) return true
    if (old.editedAt != null && old.editedAt != incoming.editedAt) {
        if (incoming.editedAt == null) return false
        return runCatching { Instant.parse(incoming.editedAt) > Instant.parse(old.editedAt) }
            .getOrDefault(incoming.editedAt > old.editedAt)
    }
    return !(old.e2eeDecrypted && incoming.isE2ee && !incoming.e2eeDecrypted)
}
