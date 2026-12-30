@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.data.legacyDisplayText
import ru.nios.mess.core.designsystem.*

internal enum class TextAction { Edit, Forward, Save }

internal fun MessageEntity.hasActionableText(): Boolean =
    id > 0 && chatId > 0 && !isDeleted && msgType == "text" && mediaUrl == null && attachment == null &&
        (!isE2ee || e2eeDecrypted) && text.isNotBlank() && legacyDisplayText(text) == text

// Channel posting rights are not available in the local list. Saved messages have their own action.
internal fun ChatEntity.canReceiveForward(sourceId: Long): Boolean =
    id > 0 && id != sourceId && !isSecret && !isSaved && (chatType == "direct" || chatType == "group")

@Composable
internal fun MessageTextActionSheet(
    action: TextAction,
    message: MessageEntity,
    chats: List<ChatEntity>,
    close: () -> Unit,
    onEdit: suspend (String) -> Boolean,
    onForward: suspend (Long?) -> Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = rememberNiosHaptics()
    val reduced = rememberReducedMotion()
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    // Keep decrypted edits in memory, separate from the composer's draft and Android saved state.
    val original = remember { message.text }
    var draft by remember { mutableStateOf(TextFieldValue(original, TextRange(original.length))) }
    var query by remember { mutableStateOf("") }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val target = selectedId?.let { id ->
        chats.firstOrNull { it.id == id && it.canReceiveForward(message.chatId) }
    }
    val editing = action == TextAction.Edit
    val saving = action == TextAction.Save
    val choosing = action == TextAction.Forward && selectedId == null
    val changed = original != message.text
    val unavailable = when (action) {
        TextAction.Edit -> false
        TextAction.Forward -> target == null
        TextAction.Save -> chats.any { it.isSaved && (it.id == message.chatId || it.isSecret || it.id <= 0) }
    }
    val edited = draft.text.trim()
    val unsupported = editing && legacyDisplayText(edited) != edited
    val valid = !changed && !unavailable && !unsupported && (!editing || (edited.isNotBlank() && edited != original.trim()))
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || !busy },
    )
    fun submit() {
        if (busy || !valid) return
        val destination = target?.id
        busy = true
        failed = false
        scope.launch {
            val ok = try {
                when (action) {
                    TextAction.Edit -> onEdit(edited)
                    TextAction.Forward -> onForward(requireNotNull(destination))
                    TextAction.Save -> onForward(null)
                }
            } catch (_: Exception) {
                false
            }
            currentCoroutineContext().ensureActive()
            haptic(if (ok) NiosHaptic.Confirm else NiosHaptic.Reject)
            if (!ok) {
                busy = false
                failed = true
                return@launch
            }
            val result = when (action) {
                TextAction.Edit -> "Сообщение изменено"
                TextAction.Forward -> "Сообщение в очереди на отправку"
                TextAction.Save -> "В очереди на отправку в Избранное"
            }
            Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
            close()
        }
    }
    ModalBottomSheet(onDismissRequest = { if (!busy) close() }, sheetState = sheet) {
        val content = Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp)
        if (choosing) {
            val options = remember(chats, query, message.chatId) {
                val term = query.trim().removePrefix("@")
                chats.filter { it.canReceiveForward(message.chatId) &&
                    (it.name.contains(term, true) || it.username.orEmpty().contains(term, true)) }
            }
            LazyColumn(content, contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                item {
                    ActionHeading("Кому переслать?", true, close)
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        label = { Text("Название или имя пользователя") },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        singleLine = true, shape = MaterialTheme.shapes.large)
                }
                if (options.isEmpty()) item {
                    Text(if (query.isBlank()) "Нет доступных личных чатов или групп." else "Чаты не найдены.",
                        color = colors.onSurfaceVariant)
                }
                itemsIndexed(options, key = { _, chat -> chat.id }) { index, chat ->
                    GroupedSettingsCard(index, options.size, onClick = { selectedId = chat.id }) {
                        Recipient(chat)
                    }
                }
            }
        } else {
            Column(content.verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionHeading(when (action) {
                    TextAction.Edit -> "Изменить сообщение"
                    TextAction.Forward -> "Переслать текст?"
                    TextAction.Save -> "Сохранить в Избранное?"
                }, !busy, close)
                if (editing) {
                    OutlinedTextField(draft, { draft = it; failed = false }, Modifier.fillMaxWidth(),
                        label = { Text("Текст сообщения") }, minLines = 3, maxLines = 8, readOnly = busy,
                        shape = MaterialTheme.shapes.large, isError = failed || changed || unsupported)
                } else {
                    if (target != null) GroupedSettingsCard(0, 1, color = colors.secondaryContainer) {
                        Recipient(target)
                    }
                    Text(original, style = type.bodyLarge)
                    Text(when {
                        saving -> "В Избранное попадёт копия текста со всеми цитатами."
                        message.isE2ee -> "Исходное сообщение защищено сквозным шифрованием. В другом чате текст и цитаты увидят все его участники. Там сквозного шифрования может не быть."
                        else -> "Все участники чата увидят текст и цитаты. Ссылка на исходное сообщение не передаётся."
                    }, style = type.bodyMedium, color = colors.onSurfaceVariant)
                }
                val error = when {
                    busy -> null
                    changed -> "Сообщение уже изменилось. Откройте его заново."
                    unavailable -> "Этот чат больше недоступен."
                    unsupported -> "Удалите служебные данные карточки. Можно сохранить только текст."
                    failed && editing -> "Не удалось сохранить изменения. Проверьте соединение и попробуйте ещё раз."
                    failed -> "Не удалось добавить текст в очередь. Попробуйте ещё раз."
                    else -> null
                }
                if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = type.bodyMedium, color = colors.error)
                if (busy) {
                    if (reduced) Text("Сохраняем…", style = type.bodyMedium)
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                ExpressivePrimaryButton(
                    text = if (action == TextAction.Forward) "Переслать" else "Сохранить",
                    enabled = !busy && valid, onClick = ::submit,
                )
                if (action == TextAction.Forward) TextButton(
                    { selectedId = null; failed = false }, Modifier.align(Alignment.CenterHorizontally),
                    enabled = !busy,
                ) { Text("Выбрать другой чат") }
            }
        }
    }
}

@Composable
private fun ActionHeading(title: String, enabled: Boolean, close: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
        IconButton(onClick = close, enabled = enabled) { Icon(Icons.Rounded.Close, "Закрыть") }
    }
}

@Composable
private fun RowScope.Recipient(chat: ChatEntity) {
    ShapeMorphAvatar(chat.name, chat.avatarUrl, chat.kind, size = 40.dp)
    Column(Modifier.weight(1f)) {
        Text(chat.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val kind = if (chat.chatType == "group") "Группа" else "Личный чат"
        val username = chat.username.orEmpty().removePrefix("@")
        val detail = if (username.isBlank()) "$kind · #${chat.id}" else "$kind · @$username"
        Text(detail, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
