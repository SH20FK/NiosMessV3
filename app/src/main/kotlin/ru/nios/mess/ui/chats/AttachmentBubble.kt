package ru.nios.mess.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nios.mess.core.data.ChatAttachment
import ru.nios.mess.core.data.MediaTransport
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.designsystem.statePulse

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AttachmentBubble(
    message: MessageEntity,
    file: ChatAttachment?,
    signedIn: Boolean,
    foreground: Color,
    accent: Color,
    onActions: () -> Unit,
    onDownload: suspend (MessageEntity, (Float) -> Unit) -> ByteArray,
) {
    val kind = remember(file, message.msgType) { file.previewKind(message.msgType) }
    val problem = if (signedIn) message.attachmentProblem(file) else "Файл недоступен"
    val title = when (kind) {
        AttachmentKind.Voice, AttachmentKind.Circle -> kind.label
        else -> file?.name?.takeUnless { it.isBlank() || it == "Вложение" } ?: kind.label
    }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<ByteArray?>(null) }
    val progress = remember { MutableStateFlow(0f) }
    val fraction by progress.collectAsState()
    val loading = job != null
    val error = problem ?: failure
    val action = when {
        loading -> "Отменить загрузку"
        failure != null -> "Повторить загрузку"
        else -> "Скачать и открыть"
    }
    fun toggleDownload() {
        job?.let { it.cancel(); return }
        if (problem != null || preview != null) return
        failure = null
        progress.value = 0f
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            job = coroutineContext[Job]
            try {
                val data = withContext(Dispatchers.IO) {
                    onDownload(message) { if (it.isFinite()) progress.value = it.coerceIn(0f, 1f) }
                }
                ensureActive()
                when {
                    data.isEmpty() -> failure = "Файл пуст"
                    data.size > MediaTransport.MAX_FILE_BYTES -> failure = "Файл слишком большой"
                    else -> preview = data
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                failure = when (e.message) {
                    "Файл недоступен", "Сеанс истёк. Войдите снова", "Файл больше 16 МиБ",
                    "Слишком много запросов. Повторите позже", "Некорректный адрес вложения" -> e.message
                    else -> "Не удалось открыть. Повторить"
                }
            } finally {
                job = null
            }
        }
    }

    val interactive = if (problem == null) Modifier.combinedClickable(
        role = Role.Button, onClickLabel = action, onLongClickLabel = "Действия с сообщением",
        onClick = ::toggleDownload, onLongClick = onActions,
    ) else Modifier
    Column(
        Modifier.widthIn(min = 248.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .background(accent.copy(alpha = .09f)).then(interactive).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(40.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
                val symbol = when (kind) {
                    AttachmentKind.Image -> Icons.Rounded.Image
                    AttachmentKind.Audio -> Icons.Rounded.MusicNote
                    AttachmentKind.Voice -> Icons.Rounded.Mic
                    AttachmentKind.Video -> Icons.Rounded.Movie
                    AttachmentKind.Circle -> Icons.Rounded.Videocam
                    AttachmentKind.File -> Icons.Rounded.Description
                }
                Icon(symbol, kind.label.takeUnless { title == it }, tint = MaterialTheme.colorScheme.surface)
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLargeEmphasized, color = foreground,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val size = attachmentSize(file?.size)
                val detail = when {
                    !loading -> size
                    fraction <= 0f -> "$size · Загрузка…"
                    else -> "$size · ${(fraction * 100).toInt()} %"
                }
                Text(detail,
                    style = MaterialTheme.typography.bodySmall, color = foreground)
            }
            val icon = when {
                loading -> Icons.Rounded.Close
                problem != null -> Icons.Rounded.Block
                failure != null -> Icons.Rounded.Refresh
                else -> Icons.Rounded.Download
            }
            Icon(icon, null, Modifier.statePulse(icon).size(24.dp), tint = accent)
        }
        if (loading) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(),
            color = accent, trackColor = accent.copy(alpha = .18f))
        if (error != null) Text(error, style = MaterialTheme.typography.labelMedium, color = foreground)
    }
    if (file != null && problem == null) preview?.let { bytes ->
        AttachmentPreview(file, kind, bytes) { preview = null }
    }
}
