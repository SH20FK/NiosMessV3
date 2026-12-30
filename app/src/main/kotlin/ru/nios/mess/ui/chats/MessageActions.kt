@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.Forward
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.designsystem.*
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits

@Composable
internal fun MessageActions(
    message: MessageEntity,
    ownId: Long?,
    close: () -> Unit,
    reply: (String?) -> Unit,
    react: (String) -> Unit,
    delete: () -> Unit,
    chats: List<ChatEntity>,
    secret: Boolean,
    onEdit: suspend (String) -> Boolean,
    onForward: suspend (Long?) -> Boolean,
) {
    val source = chats.firstOrNull { it.id == message.chatId }
    if (secret || source == null || source.isSecret || message.isDeleted || message.id <= 0 ||
        ownId == null || ownId <= 0) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val textAvailable = remember(message) { message.hasActionableText() }
    var action by remember(ownId, message.chatId, message.id) { mutableStateOf<TextAction?>(null) }
    var reporting by remember(ownId, message.chatId, message.id) { mutableStateOf(false) }
    val reportable = message.canReport(ownId, source)
    if (reporting) {
        if (reportable) MessageReportSheet(message, ownId, close)
        else LaunchedEffect(Unit) { close() }
        return
    }
    val current = action
    if (current != null) {
        if (!textAvailable || (current == TextAction.Edit && ownId != message.senderId)) {
            LaunchedEffect(Unit) { close() }
        } else {
            MessageTextActionSheet(current, message, chats, close, onEdit, onForward)
        }
        return
    }
    MessageActionMenu(message, ownId, close, reply, react, delete, textAvailable,
        canSave = !source.isSaved && chats.none { it.isSaved && (it.isSecret || it.id <= 0) },
        report = if (reportable) ({ reporting = true }) else null,
        choose = { action = it })
}

@Composable
private fun MessageActionMenu(
    message: MessageEntity,
    ownId: Long,
    close: () -> Unit,
    reply: (String?) -> Unit,
    react: (String) -> Unit,
    delete: () -> Unit,
    textAvailable: Boolean,
    canSave: Boolean,
    report: (() -> Unit)?,
    choose: (TextAction) -> Unit,
) {
    var selecting by remember(message.text, textAvailable) { mutableStateOf(false) }
    var confirm by remember(message.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val color = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val motion = MaterialTheme.motionScheme
    val copyable = message.text.isNotBlank() && (!message.isE2ee || message.e2eeDecrypted)
    if (confirm) {
        AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("Удалить сообщение?") },
            text = { Text("Оно исчезнет у всех участников чата.") },
            confirmButton = {
                TextButton({ close(); delete() }) { Text("Удалить", color = color.error) }
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } })
        return
    }
    ModalBottomSheet(onDismissRequest = close) {
        AnimatedContent(selecting, transitionSpec = {
            fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
        }, label = "quoteSelection") { choosing ->
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)
                .padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (choosing && copyable) {
                    val value = remember(message.text) { TextFieldState(message.text, TextRange(0, message.text.length)) }
                    val fragment = value.text.substring(value.selection.min, value.selection.max).trim()
                    Text("Выделите фрагмент", style = type.headlineSmall)
                    Text("Удерживайте текст и перемещайте границы выделения.",
                        color = color.onSurfaceVariant, style = type.bodyMedium)
                    BasicTextField(value, readOnly = true, lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 10),
                        textStyle = type.bodyLarge.copy(color = color.onSurface),
                        modifier = Modifier.fillMaxWidth().background(color.surfaceContainerHighest, MaterialTheme.shapes.large)
                            .padding(16.dp))
                    Text("${fragment.length} / $MAX_QUOTE", style = type.bodySmall,
                        color = if (fragment.length > MAX_QUOTE) color.error else color.onSurfaceVariant)
                    ExpressivePrimaryButton(text = "Ответить с цитатой", enabled = fragment.length in 1..MAX_QUOTE,
                        onClick = { close(); reply(fragment) })
                    TextButton({ selecting = false }) { Text("Назад") }
                } else {
                    Text(message.author(ownId) + "  ·  " + formatShortTime(message.sentAt),
                        style = type.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(message.snippet(), maxLines = 2, overflow = TextOverflow.Ellipsis, color = color.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .background(color.surfaceContainerLowest, CircleShape).padding(4.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly) {
                        listOf("❤️", "👍", "🔥", "😂", "😮", "😢").forEach { emoji ->
                            IconButton({ close(); react(emoji) }) { Text(emoji, style = type.headlineSmall) }
                        }
                    }
                    DropdownMenuItem({ Text("Ответить") }, { close(); reply(null) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Reply, null) })
                    if (textAvailable) {
                        if (ownId == message.senderId) DropdownMenuItem(
                            { Text("Изменить") }, { choose(TextAction.Edit) },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                        DropdownMenuItem({ Text("Переслать") }, { choose(TextAction.Forward) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Forward, null) })
                        if (canSave) DropdownMenuItem(
                            { Text("Сохранить в Избранное") }, { choose(TextAction.Save) },
                            leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, null) })
                    }
                    if (copyable) {
                        DropdownMenuItem({ Text("Цитировать фрагмент") }, { selecting = true },
                            leadingIcon = { Icon(Icons.Rounded.FormatQuote, null) })
                        DropdownMenuItem({ Text("Копировать") }, {
                            val clip = ClipData.newPlainText("NiosMess", message.text)
                            if (Build.VERSION.SDK_INT >= 33 && message.isE2ee) {
                                clip.description.extras = android.os.PersistableBundle().apply {
                                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Скопировано", Toast.LENGTH_SHORT).show()
                            close()
                        }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
                    }
                    if (report != null) DropdownMenuItem(
                        { Text("Пожаловаться на сообщение") }, report,
                        leadingIcon = { Icon(Icons.Rounded.Flag, null) })
                    if (ownId == message.senderId) DropdownMenuItem(
                        { Text("Удалить", color = color.error) }, { confirm = true },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = color.error) })
                }
            }
        }
    }
}
