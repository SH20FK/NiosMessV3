@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.search

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.SearchResults
import ru.nios.mess.ui.chats.kind

@Composable
fun SearchScreen(
    query: String,
    results: SearchResults,
    chats: List<ChatEntity>,
    isSearching: Boolean,
    failed: Boolean,
    onQueryChange: (String) -> Unit,
    onUserClick: (String) -> Unit,
    onOpen: (Long, Long?) -> Unit,
    onSaved: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val focus = remember { FocusRequester() }
    val term = ru.nios.mess.ui.chats.searchTerm(query)
    val recent = remember(chats, term) {
        chats.filter { chat ->
            if (term.isEmpty()) !chat.isSaved && !chat.isArchived
            else chat.name.contains(term, ignoreCase = true) || chat.username?.contains(term, ignoreCase = true) == true
        }.sortedByDescending { it.lastMessageTimestamp }.take(if (term.isEmpty()) 8 else 100)
    }
    val combined = remember(recent, results) {
        val known = recent.mapTo(mutableSetOf()) { it.id }
        val partners = recent.mapNotNullTo(mutableSetOf()) { it.partnerUserId }
        results.copy(chats = results.chats.filterNot { it.id in known }.distinctBy { it.id },
            users = results.users.filterNot { it.id in partners }.distinctBy { it.id })
    }
    val byId = remember(chats) { chats.associateBy { it.id } }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxSize().background(colors.surface).statusBarsPadding().navigationBarsPadding().imePadding()
        .wrapContentWidth().widthIn(max = 680.dp).fillMaxWidth().padding(16.dp, 12.dp)) {
        TextField(query, onQueryChange, Modifier.fillMaxWidth().focusRequester(focus),
            singleLine = true, placeholder = { Text("Люди, чаты, сообщения", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            shape = CircleShape, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = if (query.isNotEmpty()) {{
                IconButton({ onQueryChange("") }) { Icon(Icons.Rounded.Close, "Очистить") }
            }} else null,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                focusedContainerColor = colors.surfaceContainerHigh,
                unfocusedContainerColor = colors.surfaceContainerHigh,
            ))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp)) {
            if (term.isEmpty()) item(key = "saved") {
                SearchRow("Избранное", "Сообщения для себя", null, NiosEntityKind.SAVED, onSaved)
            }
            if (recent.isNotEmpty()) item { Heading(if (term.isBlank()) "Недавние" else "На устройстве") }
            items(recent, key = { "local${it.id}" }, contentType = { "row" }) {
                val label = if (it.isArchived) "В архиве · " else ""
                SearchRow(it.name, label + it.lastMessagePreview, it.avatarUrl, it.kind) { onOpen(it.id, null) }
            }
            if (term.length < 2 || failed || isSearching) {
                if (term.length == 1) item { Heading("Введите ещё один символ") }
                if (isSearching) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (failed) item {
                    Text("Поиск недоступен", Modifier.padding(top = 12.dp))
                    TextButton({ onQueryChange(query) }) { Text("Повторить") }
                }
            } else {
                if (combined.users.isNotEmpty()) item { Heading("Люди") }
                items(combined.users, key = { "user${it.id}" }, contentType = { "row" }) {
                    SearchRow(it.name, "@${it.username}", it.avatarUrl, NiosEntityKind.DIRECT) {
                        it.username?.let(onUserClick)
                    }
                }
                if (combined.chats.isNotEmpty()) item { Heading("Чаты") }
                items(combined.chats, key = { "chat${it.id}" }, contentType = { "row" }) {
                    SearchRow(it.name, it.username?.let { name -> "@$name" }.orEmpty(), it.avatarUrl,
                        if (it.chatType == "channel") NiosEntityKind.CHANNEL else NiosEntityKind.GROUP) { onOpen(it.id, null) }
                }
                if (results.messages.isNotEmpty()) item { Heading("Сообщения") }
                items(results.messages, key = { "message${it.id}" }, contentType = { "row" }) {
                    val chat = byId[it.chatId]
                    SearchRow(chat?.name ?: it.title.ifBlank { "Сообщение" }, it.text, chat?.avatarUrl,
                        chat?.kind ?: NiosEntityKind.DIRECT) { onOpen(it.chatId, it.id) }
                }
                if (recent.isEmpty() && results == SearchResults()) item {
                    Text("Ничего не найдено", Modifier.padding(vertical = 18.dp), style = type.titleLarge)
                }
                item {
                    Text("Серверный поиск пропускает сообщения со сквозным шифрованием.",
                        Modifier.padding(vertical = 14.dp), style = type.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Heading(label: String) {
    Text(label, Modifier.padding(4.dp, 12.dp), style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SearchRow(name: String, description: String, avatar: String?, kind: NiosEntityKind, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(onClick = open).padding(6.dp, 9.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        ShapeMorphAvatar(name, avatar, kind, size = 48.dp)
        Column {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
