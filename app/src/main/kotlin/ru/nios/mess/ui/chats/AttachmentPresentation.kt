package ru.nios.mess.ui.chats

import ru.nios.mess.core.data.ChatAttachment
import ru.nios.mess.core.data.MediaTransport
import ru.nios.mess.core.data.MessageEntity
import java.util.Locale

internal enum class AttachmentKind(val label: String) {
    Image("Фото"), Voice("Голосовое сообщение"), Audio("Аудио"),
    Video("Видео"), Circle("Видеосообщение"), File("Файл"),
}

private val mediaTypes = setOf("media", "file", "image", "photo", "voice", "audio", "video", "circle")

internal fun MessageEntity.hasMediaAttachment(): Boolean =
    !isDeleted && msgType != "sticker" && (attachment != null || msgType in mediaTypes || !mediaUrl.isNullOrBlank())

internal fun MessageEntity.attachmentProblem(file: ChatAttachment?): String? = when {
    isDeleted -> "Файл недоступен"
    isE2ee && (file == null || !e2eeDecrypted) -> "Нет ключа для вложения"
    mediaUrl.isNullOrBlank() || file == null -> "Файл недоступен"
    (file.size ?: 0L) > MediaTransport.MAX_FILE_BYTES ->
        "Лимит ${MediaTransport.MAX_FILE_BYTES / (1024 * 1024)} МиБ"
    (file.size ?: 1L) <= 0L -> "Файл пуст"
    else -> null
}

internal fun ChatAttachment?.previewKind(messageType: String): AttachmentKind {
    val type = this?.kind?.takeUnless { it == "media" } ?: messageType
    val mime = this?.mime?.lowercase()?.substringBefore(';')
    val extension = this?.name?.substringAfterLast('.', "")?.lowercase()
    return when {
        type == "voice" -> AttachmentKind.Voice
        type == "circle" -> AttachmentKind.Circle
        type == "video" || mime?.startsWith("video/") == true -> AttachmentKind.Video
        type == "audio" || mime?.startsWith("audio/") == true -> AttachmentKind.Audio
        type == "image" || type == "photo" || mime?.startsWith("image/") == true -> AttachmentKind.Image
        extension in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "avif", "bmp") -> AttachmentKind.Image
        extension in setOf("m4a", "aac", "mp3", "oga", "opus", "ogg", "wav", "flac") -> AttachmentKind.Audio
        extension in setOf("mp4", "webm", "mov", "m4v", "mkv", "3gp") -> AttachmentKind.Video
        else -> AttachmentKind.File
    }
}

internal fun attachmentSize(bytes: Long?): String = when {
    bytes == null || bytes < 0L -> "Размер неизвестен"
    bytes < 1024 -> "$bytes Б"
    bytes < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f КиБ", bytes / 1024.0)
    else -> String.format(Locale.getDefault(), "%.1f МиБ", bytes / (1024.0 * 1024))
}
