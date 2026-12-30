package ru.nios.mess.ui.chats

import java.net.URI

internal sealed interface ChatLink {
    data class User(val name: String) : ChatLink
    data class Invite(val slug: String) : ChatLink
    data class Message(val chatId: Long, val messageId: Long?) : ChatLink
}

private val usernameLink = Regex("[A-Za-z0-9_][A-Za-z0-9_.]{0,63}")
private val inviteLink = Regex("[+]?[a-zA-Z0-9_-]{1,256}")
private fun String.positiveId() = takeIf { it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0 }

/** Parse data only. No embedded intents, redirection or automatic join on receipt. */
internal fun parseChatLink(value: String): ChatLink? {
    if (value.length !in 1..2048) return null
    val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
    if (uri.rawUserInfo != null || uri.port != -1 || uri.isOpaque) return null
    val allowed = when (uri.scheme?.lowercase()) {
        "https" -> uri.rawAuthority?.lowercase() in setOf("ni-os.ru", "www.ni-os.ru")
        "niosmess" -> uri.rawAuthority == "w"
        else -> false
    }
    if (!allowed) return null
    val pieces = uri.rawPath.removePrefix("/").removeSuffix("/").split('/')
    if (pieces.size !in 2..3 || pieces.any { it.isBlank() || it == "." || it == ".." }) return null
    val (kind, slug) = pieces
    if (kind == "chat") {
        val chatId = slug.positiveId() ?: return null
        val ids = uri.rawQuery.orEmpty().split('&').filter { it.substringBefore('=') in setOf("message_id", "highlightMessageId") }
        val candidates = ids.map { it.substringAfter('=', "") } + pieces.drop(2)
        if (candidates.size > 1) return null
        val message = candidates.firstOrNull()?.let { it.positiveId() ?: return null }
        return ChatLink.Message(chatId, message)
    }
    if (pieces.size != 2) return null
    if (kind in setOf("join", "c") || kind == "u" && slug.startsWith('+')) {
        return slug.takeIf { inviteLink.matches(it) }?.let(ChatLink::Invite)
    }
    if (kind !in setOf("u", "profile")) return null
    val handle = slug.removePrefix("@")
    return handle.takeIf { usernameLink.matches(it) && ".." !in it && !it.endsWith('.') }?.let(ChatLink::User)
}
