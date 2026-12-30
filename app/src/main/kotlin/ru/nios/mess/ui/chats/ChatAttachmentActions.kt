package ru.nios.mess.ui.chats

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import ru.nios.mess.core.designsystem.DigitRoll
import ru.nios.mess.core.designsystem.NiosHaptic
import ru.nios.mess.core.designsystem.rememberNiosHaptics

internal typealias ChatUpload = suspend (
    bytes: ByteArray, name: String, mime: String?, kind: String, caption: String, progress: (Float) -> Unit,
) -> Boolean

private enum class MicPrompt { Explain, Settings }

@Composable
internal fun ChatAttachmentActions(
    enabled: Boolean,
    showMic: Boolean,
    draft: TextFieldState,
    excerpt: String?,
    replying: Boolean,
    onOpen: () -> Unit,
    onSchedule: () -> Unit,
    onUpload: ChatUpload,
    onQueued: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val haptic = rememberNiosHaptics()
    var expanded by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<MicPrompt?>(null) }
    var selected by remember { mutableStateOf<Uri?>(null) }
    var recording by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var preview by remember { mutableStateOf<AttachmentInput?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val photoPicker = rememberLauncherForActivityResult(PickVisualMedia()) { selected = it }
    val documentPicker = rememberLauncherForActivityResult(OpenDocument()) { selected = it }
    fun explain() = activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true
    val microphone = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted && context.canRecordVoice()) recording = CompletableDeferred()
        else if (!explain()) prompt = MicPrompt.Settings
        else error = "Без доступа к микрофону записать голосовое сообщение не получится."
    }
    fun requestMic() {
        runCatching { microphone.launch(Manifest.permission.RECORD_AUDIO) }
            .onFailure { error = "Не удалось запросить доступ к микрофону." }
    }
    fun voice() {
        expanded = false
        onOpen()
        when {
            context.canRecordVoice() -> recording = CompletableDeferred()
            explain() -> prompt = MicPrompt.Explain
            else -> requestMic()
        }
    }

    Box {
        IconButton(onClick = { onOpen(); expanded = true }, enabled = enabled) {
            Icon(Icons.Rounded.AttachFile, "Прикрепить файл")
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Фото и видео") },
                leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, null) }, onClick = {
                    expanded = false
                    runCatching { photoPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) }
                        .onFailure { error = "Не удалось открыть галерею. Попробуйте выбрать файл." }
                })
            DropdownMenuItem(text = { Text("Файл") },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, null) }, onClick = {
                    expanded = false
                    runCatching { documentPicker.launch(arrayOf("*/*")) }
                        .onFailure { error = "Не удалось открыть системный выбор файлов." }
                })
            DropdownMenuItem(text = { Text("Отложенные сообщения") },
                leadingIcon = { Icon(Icons.Rounded.Schedule, null) }, onClick = {
                    expanded = false
                    onSchedule()
                })
            if (!showMic) DropdownMenuItem(text = { Text("Голосовое сообщение") },
                leadingIcon = { Icon(Icons.Rounded.Mic, null) }, onClick = ::voice)
        }
    }
    if (showMic) FilledTonalIconButton(onClick = ::voice, enabled = enabled) {
        Icon(Icons.Rounded.Mic, "Записать голосовое сообщение")
    }

    prompt?.let { reason ->
        val settings = reason == MicPrompt.Settings
        AlertDialog(onDismissRequest = { prompt = null },
            title = { Text("Доступ к микрофону") },
            text = { Text(if (settings) "Чтобы записать голосовое сообщение, разрешите доступ к микрофону в настройках приложения."
                else "Микрофон нужен для записи голосового сообщения. Перед отправкой запись можно прослушать или удалить.") },
            confirmButton = {
                TextButton({
                    prompt = null
                    if (settings) runCatching {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)))
                    }.onFailure { error = "Не удалось открыть настройки приложения." }
                    else requestMic()
                }) { Text(if (settings) "Настройки" else "Продолжить") }
            },
            dismissButton = { TextButton({ prompt = null }) { Text("Отмена") } })
    }

    val stop = recording
    val uri = selected
    if (stop != null || uri != null) {
        var started by remember(stop) { mutableStateOf<Long?>(null) }
        fun cancel() {
            stop?.cancel()
            recording = null
            selected = null
        }
        if (stop != null) LifecycleEventEffect(Lifecycle.Event.ON_STOP) { cancel() }
        LaunchedEffect(stop, uri) {
            try {
                preview = if (stop != null) {
                    lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
                    recordChatVoice(context, stop) { time ->
                        started = time
                        haptic(NiosHaptic.Tap)
                    }
                } else context.contentResolver.readChatFile(checkNotNull(uri))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when (e) {
                    is AttachmentTooLarge -> "Вложение больше 16 МиБ. Выберите файл поменьше или сократите запись."
                    is EmptyAttachment -> "Вложение пустое. Выберите другой файл или повторите запись."
                    else -> if (stop != null) "Не удалось записать сообщение. Проверьте доступ к микрофону и повторите запись."
                        else "Не удалось прочитать файл. Выберите его заново."
                }
                haptic(NiosHaptic.Reject)
            } finally {
                if (recording === stop) recording = null
                if (selected == uri) selected = null
            }
        }
        AlertDialog(onDismissRequest = ::cancel,
            title = { Text(if (stop == null) "Читаем файл" else "Запись голосового сообщения") },
            text = {
                val start = started
                if (start == null) LinearProgressIndicator()
                else {
                    val seconds by produceState(0L, start) {
                        while (true) {
                            value = (SystemClock.elapsedRealtime() - start) / 1000
                            delay(250)
                        }
                    }
                    DigitRoll(DateUtils.formatElapsedTime(seconds), MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.primary)
                }
            },
            confirmButton = {
                if (stop != null) Button({ stop.complete(Unit) }, enabled = started != null) { Text("Остановить") }
            },
            dismissButton = { TextButton(::cancel) { Text("Отменить") } })
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, text = { Text(message) },
            confirmButton = { TextButton({ error = null }) { Text("Закрыть") } })
    }
    preview?.let { item ->
        val original = remember(item) { draft.text.toString() }
        val caption = withExcerpt(original.trim(), excerpt).trimEnd()
        ChatAttachmentPreview(item, caption, replying, onUpload, onDismiss = { preview = null }) { sentCaption ->
            preview = null
            if ((sentCaption || original.isBlank()) && draft.text.toString() == original) draft.clearText()
            onQueued()
        }
    }
}
