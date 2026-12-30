package ru.nios.mess.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.nios.mess.MainActivity
import ru.nios.mess.R
import java.util.UUID

private const val NORMAL = "nios_messages"
private const val SILENT = "nios_messages_quiet"
private const val TAG = "nios.push."

internal fun discardKey(owner: Long, chat: Long, message: Long) =
    "discard.$owner.${messageKey(chat, message)}"

@Serializable
internal data class Tap(
    val nonce: String,
    val owner: Long,
    val chat: Long,
    val message: Long,
    val expires: Long,
    val created: Long = expires - ROUTE_TTL,
    val messages: List<Long> = listOf(message),
    val hasPreview: Boolean = false,
) {
    fun route(token: String, account: Long, now: Long): PushRoute? =
        if (nonce == token && owner == account && chat > 0 && message > 0 && now < expires)
            PushRoute(chat, message)
        else null

    fun earlierDeadline(event: PushEvent): Long? =
        event.deadline?.takeIf { event.owner == owner && event.chatId == chat &&
            event.messageId in messages && it < expires }
}

internal class PreviewLine(val message: Long, val text: String, val expires: Long)

internal fun previewLines(previous: List<PreviewLine>, event: PushEvent, body: String, now: Long): List<PreviewLine> =
    if (event.secret || event.expires <= now) emptyList()
    else (previous.filter { it.expires > now } + PreviewLine(event.messageId, body, event.expires)).takeLast(8)

/** Only ids are persisted. Neither a notification's text nor the incoming Intent supplies its route. */
internal class PushCards(private val context: Context) {
    private val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private val store = context.getSharedPreferences("push_cards", Context.MODE_PRIVATE)
    private val lines = mutableMapOf<String, List<PreviewLine>>()
    private var nextCleanup = 0L

    fun permitted(): Boolean = runCatching {
        manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }.getOrDefault(false)

    fun clear(keepHistory: Boolean = false) {
        val edit = store.edit()
        if (keepHistory) store.all.keys.filter { it.startsWith(TAG) }.forEach { edit.remove(it) }
        else edit.clear()
        edit.apply()
        lines.clear()
        runCatching {
            manager.activeNotifications.filter { it.tag?.startsWith(TAG) == true }
                .forEach { manager.cancel(it.tag, it.id) }
        }
    }

    // Keep edits and deletions outside the rolling duplicate window. FCM may arrive much later.
    fun discard(owner: Long, chat: Long, message: Long) {
        val now = System.currentTimeMillis()
        val edit = store.edit()
        if (now >= nextCleanup) {
            for ((key, value) in store.all) {
                if (key.startsWith("discard.") && value is Long && value <= now) edit.remove(key)
            }
            nextCleanup = now + 60 * 60_000L
        }
        edit.putLong(discardKey(owner, chat, message), now + ROUTE_TTL).apply()
        cancel(owner, chat)
    }

    fun discarded(event: PushEvent): Boolean =
        store.getLong(discardKey(event.owner, event.chatId, event.messageId), 0L) > System.currentTimeMillis()

    private fun tap(tag: String) = store.getString(tag, null)?.let {
        runCatching { Json.decodeFromString<Tap>(it) }.getOrNull()
    }

    // A second transport may carry a shorter lifetime. Do not ring again or revive a dismissed card.
    private fun restrictDuplicate(tag: String, event: PushEvent) {
        val shown = tap(tag) ?: return
        if (event.secret && shown.hasPreview && event.messageId in shown.messages) {
            cancel(event.owner, event.chatId)
            return
        }
        val explicit = event.deadline ?: return
        lines[tag]?.let { previous ->
            lines[tag] = previous.map {
                if (it.message == event.messageId && explicit < it.expires) {
                    PreviewLine(it.message, it.text, explicit)
                } else it
            }
        }
        val deadline = shown.earlierDeadline(event) ?: return
        val card = manager.activeNotifications.firstOrNull { it.tag == tag }?.notification
        val timeout = deadline - System.currentTimeMillis()
        if (card == null || timeout <= 0L || !permitted()) {
            cancel(event.owner, event.chatId)
            return
        }
        store.edit().putString(tag, Json.encodeToString(shown.copy(expires = deadline))).apply()
        try {
            val updated = Notification.Builder.recoverBuilder(context, card)
                .setOnlyAlertOnce(true).setTimeoutAfter(timeout).build()
            manager.notify(tag, 1, updated)
        } catch (_: RuntimeException) {
            cancel(event.owner, event.chatId)
        }
    }

    fun cancel(owner: Long, chat: Long, readAt: Long? = null, keepTap: Boolean = false) {
        val tag = "$TAG$owner.$chat"
        if (readAt != null) {
            val receipt = "read.$owner.$chat"
            if (readAt < store.getLong(receipt, 0)) return
            store.edit().putLong(receipt, readAt).apply()
            val latest = tap(tag)
            if (latest != null && latest.created > readAt) return
        }
        lines.remove(tag)
        if (!store.contains(tag)) return
        // Resuming an already selected conversation may happen before onNewIntent is consumed.
        if (!keepTap) store.edit().remove(tag).apply()
        manager.cancel(tag, 1)
    }

    fun consume(intent: Intent, owner: Long): PushRoute? {
        if (intent.action != PushController.ACTION_OPEN) return null
        val uri = intent.data?.takeIf { it.scheme == "nios-push" } ?: return null
        val token = uri.schemeSpecificPart?.takeIf { it.length == 36 } ?: return null
        val now = System.currentTimeMillis()
        for ((key, value) in store.all) {
            if (!key.startsWith("$TAG$owner.") || value !is String) continue
            val tap = runCatching { Json.decodeFromString<Tap>(value) }.getOrNull() ?: continue
            val route = tap.route(token, owner, now) ?: continue
            store.edit().remove(key).apply()
            lines.remove(key)
            return route
        }
        return null
    }

    fun deliver(event: PushEvent, allowed: Boolean, sound: Boolean, preview: String?) {
        val owner = event.owner
        val chat = event.chatId
        val tag = "$TAG$owner.$chat"
        // An edit may have arrived while the other transport was decrypting a preview.
        if (discarded(event)) return
        val historyKey = "recent.$owner"
        val recent = runCatching {
            Json.decodeFromString<List<String>>(store.getString(historyKey, null) ?: "[]")
        }.getOrDefault(emptyList())
        if (event.key in recent) {
            restrictDuplicate(tag, event)
            return
        }
        // Remember suppressed events too, so a delayed copy cannot alert after leaving the chat.
        store.edit().putString(historyKey, Json.encodeToString((recent + event.key).takeLast(256))).apply()
        if (!allowed || event.expires <= System.currentTimeMillis() || !permitted() ||
            event.created <= store.getLong("read.$owner.$chat", 0L)) return

        val channel = if (sound && event.sound) NORMAL else SILENT
        manager.createNotificationChannels(listOf(
            NotificationChannel(NORMAL, "Сообщения", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(SILENT, "Без звука", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
            },
        ))
        val generic = if (event.activityId != null) "Новая активность" else "Новое сообщение"
        val safePreview = preview.takeUnless { event.secret }
        val body = safePreview?.take(240)?.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")?.trim()
            ?.takeIf { it.isNotBlank() } ?: generic
        val active = manager.activeNotifications.mapNotNull { it.tag }.toSet()
        lines.keys.retainAll(active)
        val now = System.currentTimeMillis()
        val text = if (safePreview != null) previewLines(lines[tag].orEmpty(), event, body, now) else emptyList()
        val expires = text.minOfOrNull { it.expires } ?: event.expires
        if (expires <= now) return
        val nonce = UUID.randomUUID().toString()
        val tap = Tap(nonce, owner, chat, event.messageId, expires, event.created,
            text.map { it.message }.ifEmpty { listOf(event.messageId) }, hasPreview = text.isNotEmpty())
        val target = Intent(context, MainActivity::class.java).apply {
            action = PushController.ACTION_OPEN
            data = Uri.fromParts("nios-push", nonce, null)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val open = PendingIntent.getActivity(context, 0, target,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        val public = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_push_message)
            .setContentTitle("NiosMess").setContentText(generic).build()
        val card = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_push_message)
            .setContentTitle("NiosMess").setContentText(body)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true).setContentIntent(open)
        val edit = store.edit()
        for ((key, value) in store.all) {
            if (key.startsWith(TAG) && key !in active && value is String) {
                val expiry = runCatching { Json.decodeFromString<Tap>(value).expires }.getOrDefault(0L)
                if (expiry <= now) edit.remove(key)
            }
            if (key.startsWith("read.") && value is Long && value < now - ROUTE_TTL) edit.remove(key)
            if (key.startsWith("discard.") && value is Long && value <= now) edit.remove(key)
        }
        val timeout = expires - System.currentTimeMillis()
        if (timeout <= 0L) return
        card.setTimeoutAfter(timeout)
        if (chat > 0) edit.putString(tag, Json.encodeToString(tap))
        edit.apply()
        if (text.isNotEmpty()) {
            lines[tag] = text
            val inbox = Notification.InboxStyle()
            text.forEach { inbox.addLine(it.text) }
            card.setStyle(inbox)
        } else lines.remove(tag)
        try {
            manager.notify(tag, 1, card.build())
        } catch (_: SecurityException) {
            cancel(owner, chat)
        }
    }
}
