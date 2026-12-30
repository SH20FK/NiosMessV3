package ru.nios.mess.core.data

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Guard reads too: on cold start an observer may run before the first cleanup transaction.
internal fun Long?.isDue(): Boolean = this != null && this <= System.currentTimeMillis()

internal fun ChatEntity.withoutPreview() = copy(lastMessagePreview = "", previewExpiresAtMs = null)

// Leave a tombstone so a history response already in flight cannot restore expired content.
internal fun MessageEntity.expireIfDue(): MessageEntity =
    if (!expiresAtMs.isDue()) this else copy(
        isDeleted = true,
        text = "",
        mediaUrl = null,
        attachment = null,
        reactionsJson = "{}",
        expiresAtMs = null,
    )

/** One timer per database, rescheduled on earlier deadlines, replacement and account changes. */
internal fun NiosDatabase.observeExpiry(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
    val messages = messageDao()
    val chats = chatDao()
    val deadlines = combine(messages.nextMessageExpiry(), chats.nextPreviewExpiry()) { message, preview ->
        when {
            message == null -> preview
            preview == null -> message
            else -> minOf(message, preview)
        }
    }.distinctUntilChanged { old, new -> old == new && !new.isDue() }

    while (isActive) {
        try {
            deadlines.collectLatest { deadline ->
                if (deadline == null) return@collectLatest
                while (true) {
                    val now = System.currentTimeMillis()
                    if (deadline <= now) {
                        withTransaction {
                            messages.expireMessages(now)
                            chats.expirePreviews(now)
                        }
                        break
                    }
                    // Recheck the wall clock after sleep or a manual clock change.
                    delay(minOf(deadline - now, 30_000L))
                }
            }
            break
        } catch (_: SQLiteException) {
            // A transient database failure must not permanently stop future expiry.
            delay(5_000)
        }
    }
}
