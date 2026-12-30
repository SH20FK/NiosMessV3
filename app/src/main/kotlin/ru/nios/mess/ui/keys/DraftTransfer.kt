@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.keys

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.nios.mess.core.crypto.ChatDraft
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.RemoteDraft
import ru.nios.mess.ui.chats.WorkspaceViewModel

@Composable
internal fun DraftTransferCard(owner: Long, chats: List<ChatEntity>, model: WorkspaceViewModel) {
    var open by remember(owner) { mutableStateOf(false) }
    Surface({ open = true }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Rounded.EditNote, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("Черновики", style = MaterialTheme.typography.titleMediumEmphasized)
                Text("Сравнить с другими устройствами", style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
        }
    }
    if (open) key(owner) { DraftSheet(owner, chats, model) { open = false } }
}

private class Choice(val chat: ChatEntity, val local: ChatDraft?, val remote: RemoteDraft?, val publish: Boolean)

@Composable
private fun DraftSheet(owner: Long, chats: List<ChatEntity>, model: WorkspaceViewModel, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val local by model.drafts.collectAsStateWithLifecycle()
    var remote by remember { mutableStateOf<Map<Long, RemoteDraft>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf<String?>(null) }
    var choice by remember { mutableStateOf<Choice?>(null) }
    val rows = remember(local, remote, chats) {
        chats.filter { chat ->
            !chat.isSecret && (local[chat.id]?.text?.isNotBlank() == true || remote?.get(chat.id)?.let {
                it.text == null || !it.text.isNullOrBlank()
            } == true)
        }.sortedBy { local[it.id]?.text == remote?.get(it.id)?.text }
    }
    val newDrafts = remember(rows, local, remote) {
        rows.mapNotNull { chat ->
            remote?.get(chat.id)?.text?.takeIf { it.isNotBlank() && local[chat.id] == null }?.let { chat.id to it }
        }.toMap()
    }
    LaunchedEffect(revision) {
        busy = true
        notice = null
        remote = null
        try {
            remote = model.draftExchange.load(owner)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { notice = "Проверьте соединение и подключите ключи переписки." }
        finally { busy = false }
    }
    fun perform(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            notice = try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { "Не удалось подтвердить запись. Обновите список и сравните версии." }
            finally { busy = false }
        }
    }
    ModalBottomSheet(onDismissRequest = { if (!busy) close() },
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text("Черновики", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text("Между устройствами передаётся только зашифрованный текст. Цитата и адресат ответа остаются на этом телефоне.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                notice?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                FlowRow {
                    if (newDrafts.isNotEmpty()) FilledTonalButton({
                        val snapshot = local
                        perform {
                            model.importDrafts(owner, snapshot, newDrafts)
                            "Перенесено на телефон — ${newDrafts.size}"
                        }
                    }, enabled = !busy) { Text("Перенести новые (${newDrafts.size})") }
                    TextButton({ revision++ }, enabled = !busy) { Text("Обновить") }
                    TextButton(close) { Text("Закрыть") }
                }
            }
            if (remote != null && rows.isEmpty()) item { Text("В обычных чатах нет черновиков.") }
            if (remote != null) items(rows, key = { it.id }) { chat ->
                val phone = local[chat.id]
                val other = remote?.get(chat.id)
                val locked = other != null && other.text == null
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(chat.name, style = MaterialTheme.typography.titleMediumEmphasized)
                        when {
                            locked -> Text("Для чтения нужен прежний ключ. Черновик сохранён на сервере.")
                            phone?.text == other?.text -> Text("Текст совпадает", color = MaterialTheme.colorScheme.primary)
                            else -> {
                                if (phone != null) DraftPreview("На телефоне", phone.text.ifBlank { "Выбран ответ" })
                                if (!other?.text.isNullOrBlank()) DraftPreview("На других устройствах", other.text.orEmpty())
                                FlowRow {
                                    if (!other?.text.isNullOrBlank()) FilledTonalButton(
                                        { choice = Choice(chat, phone, other, false) }, enabled = !busy
                                    ) { Text("На телефон") }
                                    if (!phone?.text.isNullOrBlank()) TextButton(
                                        { choice = Choice(chat, phone, other, true) }, enabled = !busy
                                    ) { Text("На другие устройства") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    choice?.let { selected ->
        AlertDialog(onDismissRequest = { choice = null },
            title = { Text(selected.chat.name) },
            text = { Text(if (selected.publish) "Сохранить текст с телефона для других устройств? Он заменит прежний текст в облаке."
                else "Использовать текст с другого устройства? Локальный черновик и выбранный ответ будут заменены.") },
            confirmButton = { TextButton({
                choice = null
                val id = selected.chat.id
                val snapshot = local
                perform {
                    check(snapshot[id] == selected.local)
                    if (selected.publish) {
                        val item = model.draftExchange.publish(owner, id, checkNotNull(selected.local).text, selected.remote)
                        remote = remote.orEmpty() + (id to item)
                        "Черновик доступен на других устройствах"
                    } else {
                        model.importDrafts(owner, snapshot, mapOf(id to checkNotNull(selected.remote?.text)))
                        "Черновик перенесён на телефон"
                    }
                }
            }) { Text("Сохранить") } },
            dismissButton = { TextButton({ choice = null }) { Text("Отмена") } },
            properties = androidx.compose.ui.window.DialogProperties(securePolicy = SecureFlagPolicy.SecureOn))
    }
}

@Composable
private fun DraftPreview(label: String, text: String) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis)
}
