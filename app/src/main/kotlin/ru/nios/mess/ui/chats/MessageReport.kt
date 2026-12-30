@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.data.NiosDatabase
import ru.nios.mess.core.data.legacyDisplayText
import ru.nios.mess.core.designsystem.*
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.ui.people.ReportReason
import javax.inject.Inject

internal fun MessageEntity.canReport(owner: Long, chat: ChatEntity, now: Long = System.currentTimeMillis()) =
    owner > 0 && senderId > 0 && owner != senderId && id > 0 && chatId > 0 && chatId == chat.id &&
        !chat.isSecret && !chat.isSaved && !isDeleted && (expiresAtMs?.let { it > now } != false)

// For ordinary messages the server supplies its own copy. Never attach a local placeholder,
// a serialized card, a file descriptor, or an excerpt silently shortened to fit the server limit.
internal fun MessageEntity.reportCopy(): String? = text.takeIf {
    isE2ee && e2eeDecrypted && hasActionableText() && it.codePointCount(0, it.length) <= 64_000
}

internal fun reportRequest(
    owner: Long,
    chat: ChatEntity,
    reviewed: MessageEntity,
    stored: MessageEntity,
    reason: ReportReason,
    approvedText: String?,
): JsonObject? {
    if (!stored.canReport(owner, chat) || reviewed != stored.copy(reactionsJson = reviewed.reactionsJson)) return null
    if (approvedText != null && approvedText != stored.reportCopy()) return null
    return buildJsonObject {
        put("chat_id", stored.chatId)
        put("reported_user_id", stored.senderId)
        put("reason", reason.code)
        putJsonArray("message_ids") { add(JsonPrimitive(stored.id)) }
        if (approvedText != null) putJsonArray("message_evidence") {
            add(buildJsonObject {
                put("message_id", stored.id)
                put("content", approvedText)
            })
        }
    }
}

internal fun JsonElement.reportConfirmed(): Boolean = this is JsonObject &&
    (get("status") as? JsonPrimitive)?.contentOrNull == "success" &&
    ((get("report_id") as? JsonPrimitive)?.longOrNull ?: 0L) > 0L

private const val CHANGED = "Сообщение или чат изменились. Откройте сообщение заново."
private const val UNCONFIRMED = "Сервер не подтвердил отправку. Жалоба могла быть принята."
private const val OFFLINE = "Нет соединения. Дождитесь подключения к серверу."

@HiltViewModel
internal class MessageReportViewModel @Inject constructor(
    private val ws: NiosWsClient,
    private val db: NiosDatabase,
) : ViewModel() {
    val connection = ws.connectionState

    // User approval is scoped to one foreground attempt. Never save a copy or queue a retry.
    suspend fun send(owner: Long, reviewed: MessageEntity, reason: ReportReason, approvedText: String?): String? =
        withContext(Dispatchers.IO) {
            try {
                val session = ws.getCurrentSession()
                if (session?.userId != owner || connection.value != WsConnectionState.Connected) {
                    return@withContext OFFLINE
                }
                val chat = db.chatDao().observeById(reviewed.chatId).first() ?: return@withContext CHANGED
                val stored = db.messageDao().range(chat.id, reviewed.id, reviewed.id).singleOrNull()
                    ?: return@withContext CHANGED
                val payload = reportRequest(owner, chat, reviewed, stored, reason, approvedText)
                    ?: return@withContext CHANGED
                currentCoroutineContext().ensureActive()
                if (session !== ws.getCurrentSession() || connection.value != WsConnectionState.Connected) {
                    return@withContext OFFLINE
                }
                val reply = ws.request("report", payload)
                if (session !== ws.getCurrentSession()) return@withContext UNCONFIRMED
                if (reply.getOrNull()?.reportConfirmed() == true) return@withContext null
                val error = reply.exceptionOrNull()?.message.orEmpty()
                when {
                    "temporarily blocked from sending reports" in error -> "Отправка жалоб временно ограничена."
                    "system accounts cannot be reported" in error -> "На этот системный аккаунт нельзя пожаловаться."
                    "secret chat" in error -> "На сообщения в секретном чате нельзя пожаловаться."
                    "reported message must belong" in error || "Invalid chat" in error -> CHANGED
                    else -> UNCONFIRMED
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { UNCONFIRMED }
        }
}

@Composable
internal fun MessageReportSheet(message: MessageEntity, owner: Long, close: () -> Unit) {
    val model = hiltViewModel<MessageReportViewModel>()
    val connection by model.connection.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = rememberNiosHaptics()
    val reduced = rememberReducedMotion()
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val reviewed = remember(owner, message.chatId, message.id) { message }
    val copy = remember(reviewed) { reviewed.reportCopy() }
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var includeText by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val changed = reviewed != message.copy(reactionsJson = reviewed.reactionsJson)
    val online = connection == WsConnectionState.Connected
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || !busy },
    )
    fun submit() {
        val selected = reason ?: return
        if (busy || changed || !online || error != null) return
        val evidence = if (includeText) (copy ?: return) else null
        busy = true
        scope.launch {
            val failure = model.send(owner, reviewed, selected, evidence)
            currentCoroutineContext().ensureActive()
            busy = false
            haptic(if (failure == null) NiosHaptic.Confirm else NiosHaptic.Reject)
            if (failure == null) {
                Toast.makeText(context, "Жалоба отправлена", Toast.LENGTH_SHORT).show()
                close()
            } else error = failure
        }
    }
    ModalBottomSheet(onDismissRequest = { if (!busy) close() }, sheetState = sheet) {
        val selected = reason
        key(selected) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (selected == null) "Причина жалобы" else "Отправить жалобу?",
                        Modifier.weight(1f).semantics { heading() }, style = type.headlineSmallEmphasized)
                    IconButton(onClick = close, enabled = !busy) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                if (changed) {
                    Text(CHANGED, color = colors.error)
                    TextButton(onClick = close, enabled = !busy) { Text("Закрыть") }
                } else if (selected == null) {
                    Text("Перед отправкой вы сможете проверить данные.", color = colors.onSurfaceVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        ReportReason.entries.forEachIndexed { index, option ->
                            GroupedSettingsCard(index, ReportReason.entries.size, onClick = {
                                haptic(NiosHaptic.Tap)
                                reason = option
                            }) { Text(option.label, style = type.titleMedium) }
                        }
                    }
                } else {
                    GroupedSettingsCard(0, 1, color = colors.secondaryContainer) {
                        Column {
                            Text(selected.label, style = type.titleMedium, color = colors.onSecondaryContainer)
                            Text("${reviewed.author(owner)} · Сообщение №${reviewed.id}",
                                style = type.bodyMedium, color = colors.onSecondaryContainer)
                        }
                    }
                    Text("Администрация увидит ваш логин, автора, чат, номер сообщения и причину жалобы. " +
                        "Она может просмотреть до 100 сообщений из доступной серверу истории.",
                        style = type.bodyMedium)
                    Text("Возможна автоматическая проверка с помощью Gemini. " +
                        "Приложение не прикрепит файлы или ключи.", style = type.bodyMedium,
                        color = colors.onSurfaceVariant)
                    if (!reviewed.isE2ee) {
                        Text("Сервер сам добавит текст сообщения к жалобе.", style = type.titleSmall)
                        if (reviewed.text.isNotBlank()) ReportPreview(legacyDisplayText(reviewed.text))
                    } else if (copy == null) {
                        Text("Копия расшифрованного текста недоступна. В жалобе будут только причина и идентификаторы.",
                            style = type.bodyMedium)
                    } else {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(includeText, enabled = !busy && error == null, role = Role.Checkbox,
                                onValueChange = { includeText = it }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Checkbox(includeText, onCheckedChange = null, enabled = !busy && error == null)
                            Text("Передать модераторам расшифрованный текст вместе с цитатами",
                                style = type.titleSmall)
                        }
                        if (includeText) ReportPreview(copy)
                        else Text("Текст защищён сквозным шифрованием. Без вашего согласия копия не отправится.",
                            style = type.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    val warning = error ?: if (!online && !busy) OFFLINE else null
                    if (warning != null) Text(warning, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = type.bodyMedium, color = colors.error)
                    if (busy) {
                        if (reduced) Text("Отправляем жалобу…") else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (error == null) {
                        ExpressivePrimaryButton(if (includeText) "Отправить с текстом" else "Отправить жалобу",
                            onClick = ::submit, enabled = online && !busy)
                        TextButton(onClick = { reason = null; includeText = false }, enabled = !busy,
                            modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Изменить причину") }
                    } else TextButton(onClick = close) { Text("Закрыть") }
                }
            }
        }
    }
}

@Composable
private fun ReportPreview(text: String) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(text, Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())
            .padding(16.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
