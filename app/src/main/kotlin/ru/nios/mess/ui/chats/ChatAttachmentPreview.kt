package ru.nios.mess.ui.chats

import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import ru.nios.mess.core.data.ChatAttachment
import ru.nios.mess.core.designsystem.NiosHaptic
import ru.nios.mess.core.designsystem.rememberNiosHaptics

@Composable
internal fun ChatAttachmentPreview(
    item: AttachmentInput,
    caption: String,
    replying: Boolean,
    onUpload: ChatUpload,
    onDismiss: () -> Unit,
    onQueued: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptic = rememberNiosHaptics()
    val colors = MaterialTheme.colorScheme
    val kind = remember(item) { ChatAttachment(item.name, item.mime, kind = item.kind).previewKind(item.kind) }
    var includeCaption by remember(item, caption) { mutableStateOf(false) }
    var upload by remember { mutableStateOf<Job?>(null) }
    var failed by remember { mutableStateOf(false) }
    val progressUpdates = remember { MutableStateFlow(0f) }
    val progress by progressUpdates.collectAsState()
    val sending = upload != null
    fun cancel() {
        upload?.cancel()
        onDismiss()
    }
    fun send() {
        if (upload != null) return
        val confirmed = includeCaption
        val text = if (confirmed) caption else ""
        failed = false
        progressUpdates.value = 0f
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                onUpload(item.bytes, item.name, item.mime, item.kind, text) { value ->
                    if (value.isFinite()) progressUpdates.value = value.coerceIn(0f, 1f)
                }
            } catch (_: Exception) {
                false
            }
            currentCoroutineContext().ensureActive()
            upload = null
            if (result) onQueued(confirmed)
            else {
                failed = true
                haptic(NiosHaptic.Reject)
            }
        }
        upload = job
        job.start()
    }

    AlertDialog(
        onDismissRequest = { if (!sending) cancel() },
        title = { Text(if (replying) "Отправить в ответ?" else "Отправить вложение?") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (sending) {
                    Text(if (progress >= 1f) "Ждём подтверждения" else "Загрузка · " + (progress * 100).toInt() + " %")
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    UploadPreviewContent(item, kind)
                }
                Column {
                    Text(if (kind == AttachmentKind.Voice) kind.label else item.name,
                        style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    val detail = item.seconds?.let { DateUtils.formatElapsedTime(it) } ?: kind.label
                    Text(detail + " · " + attachmentSize(item.bytes.size.toLong()),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                if (failed) Text("Не удалось отправить вложение. Проверьте соединение и повторите попытку.",
                    color = colors.error)
                if (caption.isNotBlank()) {
                    Surface(color = colors.surfaceContainerHighest, shape = MaterialTheme.shapes.large) {
                        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                            .toggleable(value = includeCaption, enabled = !sending, role = Role.Checkbox,
                                onValueChange = { includeCaption = it })
                            .padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Checkbox(checked = includeCaption, onCheckedChange = null, enabled = !sending)
                                Text("Добавить подпись", style = MaterialTheme.typography.labelLarge)
                            }
                            Text(caption, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!sending) Button(::send) { Text(if (failed) "Повторить" else "Отправить") }
        },
        dismissButton = { TextButton(::cancel) { Text(if (sending) "Отменить загрузку" else "Отмена") } },
    )
}

@Composable
private fun UploadPreviewContent(item: AttachmentInput, kind: AttachmentKind) {
    val modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
    when (kind) {
        AttachmentKind.File -> Unit
        AttachmentKind.Image -> {
            val context = LocalContext.current
            val request = remember(item, context) {
                ImageRequest.Builder(context).data(item.bytes)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
            }
            var unreadable by remember(item) { mutableStateOf(false) }
            if (unreadable) Text("Не удалось показать фото. Файл можно отправить без предпросмотра.")
            else AsyncImage(model = request, contentDescription = "Предпросмотр фото",
                modifier = modifier.height(192.dp), onError = { unreadable = true })
        }
        AttachmentKind.Voice, AttachmentKind.Audio -> AttachmentPlayer(item.bytes, kind, modifier)
        AttachmentKind.Video, AttachmentKind.Circle -> AttachmentPlayer(item.bytes, kind, modifier.height(280.dp))
    }
}
