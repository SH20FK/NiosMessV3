@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateDpAsState
import ru.nios.mess.core.designsystem.statePulse
import ru.nios.mess.core.designsystem.rememberReducedMotion
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.crypto.PendingMessage
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.ChatSecurityInfo
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.designsystem.NiosEntityKind
import ru.nios.mess.core.designsystem.NiosHaptic
import ru.nios.mess.core.designsystem.NiosThemeDefaults
import ru.nios.mess.core.designsystem.ShapeMorphAvatar
import ru.nios.mess.core.designsystem.rememberNiosHaptics

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun ChatDetailScreen(
    chat: ChatEntity?,
    messages: List<MessageEntity>,
    ownUserId: Long?,
    isTyping: Boolean,
    securityInfo: ChatSecurityInfo?,
    showBackButton: Boolean,
    parseReactions: (String) -> Map<String, Int>,
    onBack: () -> Unit,
    onSendMessage: (String, Long?) -> Unit,
    onNotifyTyping: () -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onReact: (Long, String) -> Unit,
    onOpenSecurityInfo: () -> Unit,
    pending: List<PendingMessage> = emptyList(),
    onRetry: (PendingMessage) -> Unit = {},
    onDiscard: (PendingMessage) -> Unit = {},
    history: HistoryState = HistoryState.READY,
    retryHistory: () -> Unit = {},
    onRead: () -> Unit = {},
    targetId: Long? = null,
    findMessage: suspend (Long) -> Boolean = { false },
    missingMessage: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val haptics = rememberNiosHaptics()
    val reduced = rememberReducedMotion()
    val motion = MaterialTheme.motionScheme

    val draft = rememberTextFieldState()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(messages)
    val queueSize by rememberUpdatedState(pending.size)
    var highlight by remember { mutableStateOf<Long?>(null) }
    var jump by rememberSaveable(targetId) { mutableStateOf(targetId) }
    LaunchedEffect(jump, history) {
        val id = jump ?: return@LaunchedEffect
        if (history == HistoryState.LOADING) return@LaunchedEffect
        if (current.none { it.id == id } && findMessage(id)) {
            withTimeoutOrNull(1500) { snapshotFlow { current.any { it.id == id } }.first { it } }
        }
        val index = current.indexOfFirst { it.id == id }
        if (index >= 0) {
            if (reduced) list.scrollToItem(index + queueSize) else list.animateScrollToItem(index + queueSize)
            highlight = id
            kotlinx.coroutines.delay(1250)
            highlight = null
        } else missingMessage()
        jump = null
    }
    LaunchedEffect(history, messages.firstOrNull()?.id, jump, pending.size) {
        if (history == HistoryState.READY && jump == null && messages.isNotEmpty()) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.any { it.key == messages.first().id } }.first { it }
            onRead()
        }
    }
    val byId = remember(messages) { messages.associateBy { it.id } }
    var replyTo by remember { mutableStateOf<MessageEntity?>(null) }
    var showSecuritySheet by remember { mutableStateOf(false) }
    val typingCallback by rememberUpdatedState(onNotifyTyping)
    LaunchedEffect(draft) {
        var lastSent = -2500L
        snapshotFlow { draft.text.toString() }.collect { text ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (text.isNotBlank() && now - lastSent >= 2500L) {
                lastSent = now
                typingCallback()
            }
        }
    }

    LaunchedEffect(chat?.id) {
        replyTo = null
    }

    val entityKind = when {
        chat?.isSaved == true -> NiosEntityKind.SAVED
        chat?.chatType == "group" -> NiosEntityKind.GROUP
        chat?.chatType == "channel" -> NiosEntityKind.CHANNEL
        else -> NiosEntityKind.DIRECT
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .statusBarsPadding()
            .imePadding(),
    ) {
        // Top app bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            shape = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (showBackButton) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Назад",
                        )
                    }
                } else {
                    Spacer(Modifier.size(8.dp))
                }

                ShapeMorphAvatar(
                    displayName = chat?.name ?: "Чат",
                    avatarUrl = chat?.avatarUrl,
                    entityKind = entityKind,
                    isOnline = chat?.isOnline == true,
                    size = 42.dp,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = chat?.name ?: "Чат",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            isTyping -> "печатает…"
                            chat?.isSaved == true -> "Личное облако"
                            chat?.isOnline == true -> "в сети"
                            chat?.chatType == "group" && chat.membersCount > 0 -> "${chat.membersCount} участн."
                            else -> chat?.username?.let { "@$it" } ?: "не в сети"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isTyping || chat?.isOnline == true) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }

                Surface(
                    color = if (securityInfo?.required == true || chat?.isSecret == true) {
                        NiosThemeDefaults.extendedColors.secureContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    shape = CircleShape,
                    onClick = {
                        onOpenSecurityInfo()
                        showSecuritySheet = true
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "Информация о шифровании",
                            tint = if (securityInfo?.required == true || chat?.isSecret == true) {
                                NiosThemeDefaults.extendedColors.onSecureContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        // Messages list
        if (history == HistoryState.FAILED) {
            TextButton(onClick = retryHistory, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("История недоступна · Повторить", color = MaterialTheme.colorScheme.error)
            }
        }
        if (messages.isEmpty() && pending.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (history == HistoryState.LOADING) LoadingIndicator()
                if (history == HistoryState.READY) Text(
                    text = if (chat?.isSaved == true) "Сохраните здесь важное" else "Начните разговор",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = list,
                reverseLayout = true,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom),
            ) {
                items(pending, key = { it.id }, contentType = { "pending" }) { item ->
                    Column(Modifier.fillMaxWidth().animateItem(motion.defaultEffectsSpec(),
                        if (reduced) null else motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
                        horizontalAlignment = Alignment.End) {
                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                            Column(Modifier.widthIn(max = 300.dp).padding(12.dp, 8.dp)) {
                                item.replyTo?.let { Text(byId[it]?.text ?: "Ответ", maxLines = 1,
                                    style = MaterialTheme.typography.labelSmall, overflow = TextOverflow.Ellipsis) }
                                Text(item.text)
                                Text(if (item.failed) "Нет подтверждения" else "Отправляется…",
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (item.failed) FlowRow {
                            TextButton({ onDiscard(item) }) { Text("Убрать") }
                            TextButton({ onRetry(item) }) { Text("Повторить") }
                        }
                    }
                }
                itemsIndexed(
                    items = messages,
                    key = { _, msg -> msg.id },
                    contentType = { _, msg -> msg.msgType },
                ) { index, msg ->
                    val isOwn = ownUserId != null && msg.senderId == ownUserId
                    val olderMsg = messages.getOrNull(index + 1)
                    val newerMsg = messages.getOrNull(index - 1)
                    val day = remember(msg.sentAt) { messageDay(msg.sentAt) }
                    val dayStart = day != remember(olderMsg?.sentAt) { messageDay(olderMsg?.sentAt) }
                    val sameAsOlder = !dayStart && olderMsg?.senderId == msg.senderId
                    val sameAsNewer = newerMsg?.senderId == msg.senderId && day == remember(newerMsg.sentAt) { messageDay(newerMsg.sentAt) }

                    Column(Modifier.fillMaxWidth().animateItem(
                        fadeInSpec = motion.defaultEffectsSpec(),
                        placementSpec = if (reduced) null else motion.defaultSpatialSpec(),
                        fadeOutSpec = motion.fastEffectsSpec(),
                    )) {
                        if (dayStart && day != null) {
                            Surface(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp),
                                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Text(day, Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        MessageBubbleItem(
                            message = msg,
                            quoted = msg.replyToId?.let(byId::get),
                            onQuote = { jump = msg.replyToId },
                            highlighted = highlight == msg.id,
                            showTime = !sameAsNewer || formatShortTime(msg.sentAt) != formatShortTime(newerMsg.sentAt),
                            showSender = chat?.chatType == "group" && !isOwn && !sameAsOlder,
                            isOwn = isOwn,
                            sameAsOlder = sameAsOlder,
                            sameAsNewer = sameAsNewer,
                            reactions = remember(msg.reactionsJson) { parseReactions(msg.reactionsJson) },
                            onReply = { replyTo = msg },
                            onReact = { emoji -> onReact(msg.id, emoji) },
                            onDelete = { onDeleteMessage(msg.id) },
                            modifier = Modifier.padding(top = if (sameAsOlder) 0.dp else 8.dp),
                        )
                    }
                }
            }
        }

        // Reply bar
        AnimatedVisibility(
            visible = replyTo != null,
            enter = if (reduced) fadeIn(motion.fastEffectsSpec()) else
                expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = if (reduced) fadeOut(motion.fastEffectsSpec()) else
                shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            val target = replyTo
            if (target != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Reply,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = target.senderDisplayName.ifBlank { "Ответ" },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                            Text(
                                text = target.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { replyTo = null }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Отменить ответ",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        // Floating pill composer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.text.isEmpty()) {
                        Text(
                            text = "Сообщение",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        state = draft,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Сообщение" },
                    )
                }
            }

            val canSend = draft.text.isNotBlank() && ownUserId != null
            val radius by animateDpAsState(if (canSend) 16.dp else 26.dp, motion.fastSpatialSpec(), label = "sendCorner")
            val sendBg by animateColorAsState(
                targetValue = if (canSend) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "sendBg",
            )
            val sendFg by animateColorAsState(
                targetValue = if (canSend) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "sendFg",
            )

            Surface(
                enabled = canSend,
                color = sendBg,
                shape = RoundedCornerShape(radius),
                onClick = {
                    if (canSend) {
                        haptics(NiosHaptic.Tap)
                        val textToSend = draft.text.toString()
                        val replyId = replyTo?.id
                        onSendMessage(textToSend, replyId)
                        draft.clearText()
                        replyTo = null
                        scope.launch { list.scrollToItem(0) }
                    }
                },
                modifier = Modifier.size(52.dp).statePulse(canSend),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Отправить",
                        tint = sendFg,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }

    if (showSecuritySheet) {
        ModalBottomSheet(
            onDismissRequest = { showSecuritySheet = false },
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Защита чата",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (securityInfo?.required == true || chat?.isSecret == true) {
                        "Для этого чата требуется сквозное шифрование. Сравните отпечатки ключей с собеседником."
                    } else {
                        "Сквозное шифрование не подтверждено. Соединение с сервером зашифровано."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val ownFingerprint = securityInfo?.ownFingerprint
                if (ownFingerprint != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Ваш ключ устройства",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = ownFingerprint,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                val peerFingerprint = securityInfo?.peerFingerprint
                if (peerFingerprint != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Ключ собеседника",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            Text(
                                text = peerFingerprint,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

private fun messageDay(iso: String?): String? = iso?.let {
    runCatching {
        val day = Instant.parse(it).atZone(ZoneId.systemDefault()).toLocalDate()
        val today = java.time.LocalDate.now()
        when (day) {
            today -> "Сегодня"
            today.minusDays(1) -> "Вчера"
            else -> day.format(dateFormat)
        }
    }.getOrNull()
}
