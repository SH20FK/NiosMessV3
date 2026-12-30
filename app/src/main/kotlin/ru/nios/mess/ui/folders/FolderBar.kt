@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.folders

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.designsystem.NiosHaptic
import ru.nios.mess.core.designsystem.rememberNiosHaptics
import ru.nios.mess.core.designsystem.rememberReducedMotion
import ru.nios.mess.core.network.WsConnectionState

@Composable
fun AddFolderButton(owner: Long) {
    val vm: FolderViewModel = hiltViewModel()
    val connection by vm.connection.collectAsStateWithLifecycle()
    if (vm.active(owner) && vm.folders.isEmpty() && connection == WsConnectionState.Connected) {
        IconButton(vm::create, enabled = !vm.busy) {
            Icon(Icons.Rounded.CreateNewFolder, "Создать папку чатов")
        }
    }
}

@Composable
fun FolderBar(chats: List<ChatEntity>, owner: Long, onFilter: (Set<Long>?) -> Unit) {
    val vm: FolderViewModel = hiltViewModel()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val connected = connection == WsConnectionState.Connected
    LaunchedEffect(owner, connected) { vm.bind(owner) }
    val active = vm.active(owner)
    val selected = if (active) vm.folders.find { it.id == vm.selected } else null
    val ids = remember(chats, selected) {
        selected?.let { folder -> chats.asSequence().filter(folder::matches).map { it.id }.toSet() }
    }
    LaunchedEffect(owner, ids) { onFilter(ids) }
    if (!active) return
    val haptic = rememberNiosHaptics()
    val reduced = rememberReducedMotion()
    if (vm.folders.isNotEmpty()) {
        val scroll = rememberLazyListState()
        LaunchedEffect(selected?.id) {
            val index = vm.folders.indexOfFirst { it.id == selected?.id } + 1
            if (reduced) scroll.scrollToItem(index) else scroll.animateScrollToItem(index)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f), state = scroll, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FolderChip("Все", selected == null) { vm.select(null) }
                }
                items(vm.folders, key = { it.id }) { folder ->
                    FolderChip(folder.title, selected == folder, Modifier.animateItem(
                        placementSpec = if (reduced) null else MaterialTheme.motionScheme.defaultSpatialSpec(),
                    )) {
                        vm.select(folder.id.takeUnless { selected == folder })
                        haptic(NiosHaptic.Tick)
                    }
                }
            }
            if (selected != null) {
                IconButton({ vm.draft = selected }, enabled = !vm.busy) {
                    Icon(Icons.Rounded.Edit, "Изменить папку «${selected.title}»")
                }
            }
            if (vm.folders.size < 30) {
                IconButton(vm::create, enabled = !vm.busy && connected) {
                    Icon(Icons.Rounded.Add, "Создать папку чатов")
                }
            }
        }
    }
    val draft = vm.draft
    if (draft != null) {
        key(owner, draft.id) { FolderEditor(chats, draft, vm, connected) }
    } else if (connected && vm.error != null) {
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(vm.error.orEmpty(), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
            TextButton(vm::refresh) { Text("Повторить") }
        }
    }
}

@Composable
private fun FolderChip(title: String, selected: Boolean, modifier: Modifier = Modifier, click: () -> Unit) {
    FilterChip(
        selected = selected, onClick = click, modifier = modifier.widthIn(max = 220.dp),
        label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        shape = CircleShape,
        leadingIcon = if (selected) {{ Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) }} else null,
    )
}

private val folderTypes = mapOf("direct" to "Личные", "group" to "Группы", "channel" to "Каналы", "bot" to "Боты")

@Composable
private fun FolderEditor(chats: List<ChatEntity>, draft: ChatFolder, vm: FolderViewModel, connected: Boolean) {
    var query by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val existing = vm.folders.find { it.id == draft.id }
    val outdated = existing?.version != draft.version && (draft.version > 0 || existing != null)
    val available = remember(chats) { chats.mapTo(hashSetOf()) { it.id } }
    val missing = remember(available, draft.ids) { draft.ids.count { it !in available } }
    val results = remember(chats, query) {
        val term = query.trim().removePrefix("@")
        chats.filter { it.name.contains(term, true) || it.username.orEmpty().contains(term, true) }
    }
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val busy = vm.busy
    val writable = connected && !busy && !outdated
    val canClose by rememberUpdatedState(!busy)
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || canClose },
    )
    ModalBottomSheet(onDismissRequest = vm::dismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (existing == null) "Новая папка" else "Изменить папку",
                    Modifier.weight(1f), style = type.titleLarge)
                if (existing != null) {
                    IconButton({ confirm = true }, enabled = writable) {
                        Icon(Icons.Rounded.DeleteOutline, "Удалить папку", tint = colors.error)
                    }
                }
                IconButton(vm::dismiss, enabled = !busy) { Icon(Icons.Rounded.Close, "Закрыть") }
            }
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    val length = draft.title.trim().let { it.codePointCount(0, it.length) }
                    TextField(draft.title, { if (!busy && it.length <= 160) vm.draft = draft.copy(title = it) },
                        Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        label = { Text("Название") }, supportingText = { Text("$length / 40") },
                        isError = length > 40)
                    Text("Добавлять автоматически", style = type.titleSmall, color = colors.primary)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(folderTypes.keys.toList()) { kind ->
                            val checked = kind in draft.types
                            FolderChip(folderTypes.getValue(kind), checked) {
                                if (!busy) vm.draft = draft.copy(types = if (checked) draft.types - kind else draft.types + kind)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(draft.unread, enabled = !busy, role = Role.Switch,
                            onValueChange = { vm.draft = draft.copy(unread = it) }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Только непрочитанные", Modifier.weight(1f))
                        Switch(draft.unread, null)
                    }
                    Text("Выбрано вручную · ${draft.ids.size} / 500", style = type.titleSmall,
                        color = colors.primary, modifier = Modifier.padding(vertical = 8.dp))
                    if (missing > 0) Text("Чаты вне списка сохранятся ($missing).", style = type.bodySmall)
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Поиск чатов") }, leadingIcon = { Icon(Icons.Rounded.Search, null) })
                }
                if (results.isEmpty()) item {
                    Text(if (query.isBlank()) "Чатов пока нет" else "Чаты не найдены",
                        Modifier.padding(vertical = 16.dp), color = colors.onSurfaceVariant)
                }
                items(results, key = { it.id }) { chat ->
                    val selected = chat.id in draft.ids
                    val enabled = !busy && (selected || draft.ids.size < 500)
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .toggleable(selected, enabled = enabled, role = Role.Checkbox,
                            onValueChange = { vm.draft = draft.toggle(chat.id) }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(selected, null, enabled = enabled, modifier = Modifier.padding(horizontal = 12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(chat.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (chat.isArchived) Text("В архиве", style = type.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            val problem = when {
                !connected -> "Для сохранения подключитесь к сети."
                outdated -> "Папка изменилась. Откройте её заново."
                else -> vm.error
            }
            if (problem != null) Text(problem, color = colors.error, style = type.bodyMedium)
            else if (draft.ids.isEmpty() && draft.types.isEmpty()) {
                Text("Выберите тип или хотя бы один чат.", color = colors.onSurfaceVariant, style = type.bodySmall)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button({ vm.save(draft) }, Modifier.fillMaxWidth().padding(vertical = 12.dp),
                enabled = writable && draft.valid) { Text("Сохранить") }
        }
    }
    if (confirm && existing != null) {
        AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("Удалить папку «${existing.title}»?") },
            text = { Text("Все чаты и сообщения сохранятся.") },
            confirmButton = {
                TextButton({ confirm = false; vm.remove(draft) }, enabled = writable) {
                    Text("Удалить", color = colors.error)
                }
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } })
    }
}
