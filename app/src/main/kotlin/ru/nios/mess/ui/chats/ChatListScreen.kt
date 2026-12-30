@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.semantics.*
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.network.WsConnectionState

internal val ChatEntity.kind get() = when {
    isSaved -> NiosEntityKind.SAVED
    chatType == "group" -> NiosEntityKind.GROUP
    chatType == "channel" -> NiosEntityKind.CHANNEL
    else -> NiosEntityKind.DIRECT
}

enum class ChatBulkAction { PIN, MUTE, ARCHIVE, UNREAD }

@Composable
fun ChatListScreen(
    chats: List<ChatEntity>,
    owner: Long?,
    connectionState: WsConnectionState,
    selectedFilter: ChatFilter,
    selectedChatId: Long?,
    isRefreshing: Boolean,
    error: String?,
    onSelectFilter: (ChatFilter) -> Unit,
    onChatClick: (Long) -> Unit,
    onBulk: (List<ChatEntity>, ChatBulkAction, Boolean) -> Unit,
    onTogglePin: (ChatEntity) -> Unit,
    onToggleArchive: (ChatEntity) -> Unit,
    onRefresh: () -> Unit,
    onNewChatClick: () -> Unit,
    onSearch: () -> Unit = onNewChatClick,
    onToggleMute: (ChatEntity) -> Unit = {},
    drafts: Map<Long, ru.nios.mess.core.crypto.ChatDraft> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val motion = MaterialTheme.motionScheme
    val reduced = rememberReducedMotion()
    val haptic = rememberNiosHaptics()
    var folderIds by remember(owner) { mutableStateOf<Set<Long>?>(null) }
    val filtered = remember(chats, selectedFilter, folderIds) {
        chats.filter { chat ->
            if (selectedFilter != ChatFilter.ARCHIVE && folderIds?.contains(chat.id) == false) return@filter false
            when (selectedFilter) {
                ChatFilter.ARCHIVE -> chat.isArchived
                ChatFilter.ALL -> !chat.isArchived
                ChatFilter.UNREAD -> !chat.isArchived && (chat.unreadCount > 0 || chat.markedUnread)
                ChatFilter.DIRECT -> !chat.isArchived && chat.chatType == "direct"
                ChatFilter.GROUPS -> !chat.isArchived && chat.chatType in listOf("group","channel")
            }
        }
    }
    val archived = remember(chats) { chats.count { it.isArchived } }
    val unread = remember(chats) { chats.count { !it.isArchived && (it.unreadCount > 0 || it.markedUnread) } }
    val offline = connectionState is WsConnectionState.Disconnected || connectionState is WsConnectionState.Reconnecting
    var menu by remember { mutableStateOf(false) }
    var selecting by remember(selectedFilter, folderIds) { mutableStateOf(false) }
    var ids by remember(selectedFilter, folderIds) { mutableStateOf(emptySet<Long>()) }
    val chosen = remember(filtered, ids) { filtered.filter { it.id in ids && !it.isSaved } }
    fun clear() { selecting = false; ids = emptySet() }
    fun toggle(chat: ChatEntity) {
        if (chat.isSaved) return
        ids = if (chat.id in ids) ids - chat.id else ids + chat.id
        selecting = ids.isNotEmpty()
    }
    BackHandler(selectedFilter == ChatFilter.ARCHIVE && !selecting) { onSelectFilter(ChatFilter.ALL) }
    BackHandler(selecting) { clear() }
    Column(modifier.fillMaxSize().background(colors.surface).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = if (selecting) 4.dp else 20.dp, end = 6.dp)
            .heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                IconButton({ clear() }) { Icon(Icons.Rounded.Close, "Снять выделение") }
                Text(if (chosen.isEmpty()) "Выберите чаты" else "${chosen.size}",
                    Modifier.weight(1f), style = type.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val unpin = chosen.all { it.isPinned }
                IconButton({
                    onBulk(chosen, ChatBulkAction.PIN, !unpin)
                    clear()
                }, enabled = chosen.isNotEmpty()) {
                    Icon(Icons.Rounded.PushPin, if (unpin) "Открепить" else "Закрепить",
                        tint = if (unpin && chosen.isNotEmpty()) colors.primary else LocalContentColor.current)
                }
                val unmute = chosen.all { it.notificationsMuted }
                IconButton({
                    onBulk(chosen, ChatBulkAction.MUTE, !unmute)
                    clear()
                }, enabled = chosen.isNotEmpty()) {
                    Icon(if (unmute) Icons.Rounded.Notifications else Icons.Rounded.NotificationsOff,
                        if (unmute) "Включить уведомления" else "Выключить уведомления")
                }
                val mark = chosen.any { !it.markedUnread && it.unreadCount == 0 }
                IconButton({ onBulk(chosen, ChatBulkAction.UNREAD, mark); clear() }, enabled = chosen.isNotEmpty()) {
                    Icon(if (mark) Icons.Rounded.MarkChatUnread else Icons.Rounded.DoneAll,
                        if (mark) "Отметить непрочитанными" else "Снять отметку")
                }
                IconButton({ onBulk(chosen, ChatBulkAction.ARCHIVE, selectedFilter != ChatFilter.ARCHIVE); clear() }, enabled = chosen.isNotEmpty()) {
                    if (selectedFilter == ChatFilter.ARCHIVE) Icon(Icons.Rounded.Unarchive, "Вернуть")
                    else Icon(Icons.Rounded.Archive, "В архив")
                }
            } else {
                Column(Modifier.weight(1f)) {
                    Text(if (selectedFilter == ChatFilter.ARCHIVE) "Архив" else "Чаты", style = type.headlineLargeEmphasized)
                    val status = when {
                        offline -> "Нет сети"
                        isRefreshing -> "Обновление…"
                        connectionState != WsConnectionState.Connected -> "Подключение…"
                        else -> null
                    }
                    if (status != null) Text(status, style = type.bodySmall,
                        color = if (offline) colors.error else colors.onSurfaceVariant)
                }
                if (owner != null && selectedFilter != ChatFilter.ARCHIVE) ru.nios.mess.ui.folders.AddFolderButton(owner)
                IconButton(onSearch) { Icon(Icons.Rounded.Search, "Поиск") }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Действия") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Новый диалог") }, { menu = false; onNewChatClick() },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                        DropdownMenuItem({ Text("Выбрать чаты") }, { menu = false; selecting = true },
                            enabled = filtered.isNotEmpty(), leadingIcon = { Icon(Icons.Rounded.CheckCircle, null) })
                        DropdownMenuItem({ Text("Обновить") }, { menu = false; onRefresh() },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
                    }
                }
            }
        }
        val compact = LocalDensity.current.fontScale > 1.15f || androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 360
        val tabs = remember(chats, selectedFilter, compact) {
            ChatFilter.entries.filter { filter ->
                when (filter) {
                    ChatFilter.ARCHIVE -> false
                    ChatFilter.GROUPS -> selectedFilter == filter || chats.any { it.chatType in listOf("group", "channel") }
                    ChatFilter.DIRECT -> selectedFilter == filter || !compact && chats.any { it.chatType != "direct" }
                    else -> true
                }
            }
        }
        if (selectedFilter == ChatFilter.ARCHIVE) {
            TextButton({ onSelectFilter(ChatFilter.ALL) }, Modifier.padding(start = 10.dp)) {
                Text("Вернуться ко всем чатам")
            }
        } else Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
            tabs.forEach { tab ->
                val selected = selectedFilter == tab
                val color by animateColorAsState(if (selected) colors.primary else colors.onSurfaceVariant,
                    motion.fastEffectsSpec(), label = "tab")
                val line by animateDpAsState(if (selected) 28.dp else 0.dp, motion.fastSpatialSpec(), label = "indicator")
                Box(Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
                    .semantics { this.selected = selected; role = Role.Tab }
                    .clickable { clear(); onSelectFilter(tab); haptic(NiosHaptic.Tick) }.padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tab.label, color = color, style = type.labelLarge)
                        if (tab == ChatFilter.UNREAD && unread > 0) {
                            Spacer(Modifier.width(5.dp))
                            Surface(shape = CircleShape, color = colors.primary) {
                                DigitRoll("$unread", type.labelSmall, Modifier.padding(6.dp, 1.dp))
                            }
                        }
                    }
                    Spacer(Modifier.align(Alignment.BottomCenter).width(line.coerceAtLeast(0.dp)).height(3.dp)
                        .background(color, CircleShape))
                }
            }
        }
        if (owner != null && selectedFilter != ChatFilter.ARCHIVE) {
            ru.nios.mess.ui.folders.FolderBar(chats, owner) { folderIds = it }
        }
        if (filtered.isEmpty() && !(selectedFilter == ChatFilter.ALL && archived > 0)) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (isRefreshing || (!offline && connectionState != WsConnectionState.Connected)) LoadingIndicator()
                else {
                    NiosLogoMark(Modifier.size(76.dp), colors.primary)
                    Spacer(Modifier.height(16.dp))
                    Text(when {
                        chats.isEmpty() && (offline || error != null) -> "Не удалось загрузить чаты"
                        folderIds != null -> "В папке нет подходящих чатов"
                        selectedFilter == ChatFilter.UNREAD -> "Всё прочитано"
                        selectedFilter == ChatFilter.ARCHIVE -> "Архив пуст"
                        selectedFilter == ChatFilter.GROUPS -> "Пока нет групп"
                        else -> "Пока нет диалогов"
                    }, style = type.titleLarge)
                    Spacer(Modifier.height(14.dp))
                    if (offline || error != null) Button(onRefresh) { Text("Повторить") }
                    else if (selectedFilter == ChatFilter.ALL) Button(onNewChatClick) { Text("Начать диалог") }
                    else TextButton({ onSelectFilter(ChatFilter.ALL) }) { Text("Все чаты") }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 90.dp)) {
                if (archived > 0 && selectedFilter == ChatFilter.ALL) item(key = "archive", contentType = "archive") {
                    Row(Modifier.fillMaxWidth().clickable { onSelectFilter(ChatFilter.ARCHIVE) }
                        .padding(16.dp, 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(54.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Archive, null, tint = colors.onSurfaceVariant)
                        }
                        Text("Архив", Modifier.padding(start = 12.dp).weight(1f), style = type.titleMedium)
                        Text("$archived", color = colors.onSurfaceVariant)
                    }
                }
                items(filtered, key = { it.id }, contentType = { "chat" }) { chat ->
                    val picked = chat.id in ids
                    ChatRow(chat, picked, chat.id == selectedChatId, drafts[chat.id]?.text,
                        Modifier.animateItem(motion.defaultEffectsSpec(), if (reduced) null else motion.defaultSpatialSpec(),
                            motion.fastEffectsSpec()).semantics {
                            if (selecting) selected = picked
                            customActions = if (chat.isSaved) emptyList() else listOf(
                                CustomAccessibilityAction(if (chat.notificationsMuted) "Включить уведомления" else "Выключить уведомления") { onToggleMute(chat); true },
                                CustomAccessibilityAction(if (chat.isPinned) "Открепить" else "Закрепить") { onTogglePin(chat); true },
                                CustomAccessibilityAction(if (chat.isArchived) "Вернуть" else "В архив") { onToggleArchive(chat); true },
                            )
                        }.combinedClickable(
                            onClick = { if (selecting) toggle(chat) else onChatClick(chat.id) },
                            onLongClickLabel = if (chat.isSaved) null else "Выбрать", onLongClick = if (chat.isSaved) null else ({ toggle(chat) }),
                        ))
                }
            }
        }
    }
}

@Composable
private fun ChatRow(chat: ChatEntity, picked: Boolean, active: Boolean, draft: String?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val large = LocalDensity.current.fontScale > 1.35f
    val bg by animateColorAsState(if (picked || active) colors.primaryContainer else colors.surface,
        MaterialTheme.motionScheme.fastEffectsSpec(), label = "row")
    val time = remember(chat.lastMessageTime) { formatShortTime(chat.lastMessageTime) }
    Row(modifier.fillMaxWidth().drawBehind { drawRect(bg) }.padding(16.dp, 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Crossfade(picked, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), label = "selected") {
            if (it) Box(Modifier.size(54.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, tint = colors.onPrimary)
            } else ShapeMorphAvatar(chat.name, chat.avatarUrl, chat.kind, size = 54.dp, isOnline = chat.isOnline)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.name, Modifier.weight(1f, fill = false), style = type.titleMediumEmphasized,
                    maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (chat.isPinned) Icon(Icons.Rounded.PushPin, "Закреплён", Modifier.padding(start = 4.dp).size(14.dp),
                    tint = colors.onSurfaceVariant)
                if (chat.isSecret) Icon(Icons.Rounded.Lock, "Секретный чат", Modifier.size(16.dp), tint = colors.secondary)
                if (chat.notificationsMuted) Icon(Icons.Rounded.NotificationsOff, "Без звука", Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
            Text(if (draft == null) chat.lastMessagePreview.ifBlank { "Нет сообщений" }
                else "Черновик · ${draft.ifBlank { "Ответ" }}", style = type.bodyMedium,
                color = if (draft != null) colors.tertiary else colors.onSurfaceVariant, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (large) Text(time, style = type.labelSmall, color = colors.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!large) Text(time, style = type.bodySmall,
                color = if (chat.unreadCount > 0) colors.primary else colors.onSurfaceVariant)
            if (chat.unreadCount > 0) Surface(shape = CircleShape,
                color = if (chat.notificationsMuted) colors.surfaceContainerHighest else colors.primary) {
                DigitRoll(if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                    type.labelMedium, Modifier.padding(8.dp, 3.dp), contentDescription = "Непрочитанных: ${chat.unreadCount}")
            } else if (chat.markedUnread) {
                Icon(Icons.Rounded.Circle, "Отмечено непрочитанным", Modifier.size(12.dp), tint = colors.primary)
            } else if (!large) Spacer(Modifier.height(22.dp))
        }
    }
}
