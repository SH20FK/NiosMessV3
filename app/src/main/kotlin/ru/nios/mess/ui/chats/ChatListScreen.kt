@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.chats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.navigationBarsPadding
import ru.nios.mess.core.designsystem.rememberReducedMotion
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.MoreVert
import ru.nios.mess.core.designsystem.groupedItemShape
import ru.nios.mess.ui.auth.WelcomeArt
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.designsystem.ConnectedFilterGroup
import ru.nios.mess.core.designsystem.DigitRoll
import ru.nios.mess.core.designsystem.NiosEntityKind
import ru.nios.mess.core.designsystem.ShapeMorphAvatar
import ru.nios.mess.core.network.WsConnectionState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun ChatListScreen(
    chats: List<ChatEntity>,
    connectionState: WsConnectionState,
    selectedFilter: ChatFilter,
    selectedChatId: Long?,
    isRefreshing: Boolean,
    error: String?,
    onSelectFilter: (ChatFilter) -> Unit,
    onChatClick: (Long) -> Unit,
    onTogglePin: (ChatEntity) -> Unit,
    onToggleArchive: (ChatEntity) -> Unit,
    onRefresh: () -> Unit,
    onNewChatClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val reduced = rememberReducedMotion()
    val filteredChats = remember(chats, selectedFilter) {
        when (selectedFilter) {
            ChatFilter.ALL -> chats.filterNot { it.isArchived }
            ChatFilter.DIRECT -> chats.filter { !it.isArchived && (it.chatType == "direct" || it.isSaved) }
            ChatFilter.GROUPS -> chats.filter { !it.isArchived && (it.chatType == "group" || it.chatType == "channel") }
            ChatFilter.ARCHIVE -> chats.filter { it.isArchived }
        }
    }

    val isOffline = connectionState is WsConnectionState.Reconnecting ||
        connectionState is WsConnectionState.Disconnected

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        // Branded top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Чаты",
                    style = MaterialTheme.typography.headlineLargeEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (isRefreshing || connectionState is WsConnectionState.Connecting || connectionState is WsConnectionState.Handshaking || connectionState is WsConnectionState.Authenticating) {
                if (reduced) Text("Загрузка…") else LoadingIndicator(modifier = Modifier.size(28.dp))
            } else {
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Обновить чаты",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Offline slim banner
        AnimatedVisibility(
            visible = isOffline,
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Нет сети. Показываем сохранённые чаты.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Connected M3E filter group
        ConnectedFilterGroup(
            items = ChatFilter.entries,
            selectedItem = selectedFilter,
            labelProvider = { it.label },
            onSelect = onSelectFilter,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .padding(bottom = 10.dp),
        )

        if (!error.isNullOrBlank() && filteredChats.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Не удалось загрузить чаты",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center,
                        )
                        FilledTonalButton(onClick = onRefresh) {
                            Text("Повторить")
                        }
                    }
                }
            }
        } else if (filteredChats.isEmpty() && (isRefreshing || (!isOffline && connectionState != WsConnectionState.Connected))) {
            // Subtle placeholder rows matching real list geometry
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(5) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp),
                    ) {}
                }
            }
        } else if (filteredChats.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    WelcomeArt(Modifier.fillMaxWidth().height(144.dp))
                    Text(when (selectedFilter) {
                        ChatFilter.ALL -> "Здесь будут ваши чаты"
                        ChatFilter.DIRECT -> "Пока нет личных чатов"
                        ChatFilter.GROUPS -> "Пока нет групп и каналов"
                        ChatFilter.ARCHIVE -> "Архив пуст"
                    }, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
                    if (selectedFilter == ChatFilter.ARCHIVE || selectedFilter == ChatFilter.GROUPS) {
                        Text(if (selectedFilter == ChatFilter.ARCHIVE) "В меню чата выберите «В архив»."
                            else "Здесь появятся группы и каналы, к которым вы присоединитесь.",
                            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        FilledTonalButton(onClick = onNewChatClick) { Text("Написать сообщение") }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = filteredChats,
                    key = { _, chat -> chat.id },
                    contentType = { _, _ -> "chat" },
                ) { index, chat ->
                    ChatRowItem(
                        shape = groupedItemShape(index, filteredChats.size),
                        chat = chat,
                        isSelected = chat.id == selectedChatId,
                        onClick = { onChatClick(chat.id) },
                        onTogglePin = { onTogglePin(chat) },
                        onToggleArchive = { onToggleArchive(chat) },
                        modifier = Modifier.animateItem(
                            fadeInSpec = motion.defaultEffectsSpec(),
                            placementSpec = if (reduced) null else motion.defaultSpatialSpec(),
                            fadeOutSpec = motion.fastEffectsSpec(),
                        ),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRowItem(
    shape: RoundedCornerShape,
    chat: ChatEntity,
    isSelected: Boolean,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val entityKind = when {
        chat.isSaved -> NiosEntityKind.SAVED
        chat.chatType == "group" -> NiosEntityKind.GROUP
        chat.chatType == "channel" -> NiosEntityKind.CHANNEL
        else -> NiosEntityKind.DIRECT
    }

    val rowBg by androidx.compose.animation.animateColorAsState(
        if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "selectedChat",
    )

    Box(modifier = modifier.fillMaxWidth()) {
        Surface(
            color = rowBg,
            shape = shape,
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuExpanded = true },
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShapeMorphAvatar(
                    displayName = chat.name,
                    avatarUrl = chat.avatarUrl,
                    entityKind = entityKind,
                    isSelected = isSelected,
                    isOnline = chat.isOnline,
                    size = 52.dp,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (chat.isSecret) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "Секретный чат",
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            Text(
                                text = chat.name,
                                style = if (chat.unreadCount > 0) {
                                    MaterialTheme.typography.titleMediumEmphasized
                                } else {
                                    MaterialTheme.typography.titleMedium
                                },
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = remember(chat.lastMessageTime) { formatShortTime(chat.lastMessageTime) },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = chat.lastMessagePreview.ifBlank { "Сообщений пока нет" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (chat.unreadCount > 0) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (chat.isPinned) {
                                Icon(
                                    imageVector = Icons.Rounded.PushPin,
                                    contentDescription = "Закреплён",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            if (chat.unreadCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    DigitRoll(
                                        text = if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                                        style = MaterialTheme.typography.labelSmallEmphasized,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Rounded.MoreVert, "Меню чата", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(if (chat.isPinned) "Открепить" else "Закрепить") },
                leadingIcon = { Icon(Icons.Rounded.PushPin, contentDescription = null) },
                onClick = {
                    menuExpanded = false
                    onTogglePin()
                },
            )
            DropdownMenuItem(
                text = { Text(if (chat.isArchived) "Из архива" else "В архив") },
                leadingIcon = {
                    Icon(
                        if (chat.isArchived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
                        contentDescription = null,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onToggleArchive()
                },
            )
        }
    }
}

private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

internal fun formatShortTime(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return runCatching {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).format(timeFormatter)
    }.getOrDefault("")
}
