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
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.ChatSecurityInfo
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.designsystem.NiosEntityKind
import ru.nios.mess.core.designsystem.NiosHaptic
import ru.nios.mess.core.designsystem.NiosThemeDefaults
import ru.nios.mess.core.designsystem.ShapeMorphAvatar
import ru.nios.mess.core.designsystem.rememberNiosHaptics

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
    onSendMessage: (String, Long?, (Boolean) -> Unit) -> Unit,
    onNotifyTyping: () -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onReact: (Long, String) -> Unit,
    onOpenSecurityInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberNiosHaptics()
    val reduced = rememberReducedMotion()
    val motion = MaterialTheme.motionScheme

    var draft by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val byId = remember(messages) { messages.associateBy { it.id } }
    var replyTo by remember { mutableStateOf<MessageEntity?>(null) }
    var showSecuritySheet by remember { mutableStateOf(false) }
    var lastTypingSentMs by remember { mutableLongStateOf(0L) }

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
            shape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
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
        if (messages.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (chat?.isSaved == true) "Сохраните здесь важное" else "Начните разговор",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                reverseLayout = true,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom),
            ) {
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
                    if (draft.isEmpty()) {
                        Text(
                            text = "Сообщение",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { value ->
                            draft = value
                            val now = System.currentTimeMillis()
                            if (value.isNotBlank() && now - lastTypingSentMs > 2_500L) {
                                lastTypingSentMs = now
                                onNotifyTyping()
                            }
                        },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Сообщение" },
                    )
                }
            }

            val canSend = draft.isNotBlank() && !sending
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
                        val textToSend = draft
                        val replyId = replyTo?.id
                        sending = true
                        onSendMessage(textToSend, replyId) { success ->
                            sending = false
                            if (success && draft == textToSend) draft = ""
                            if (success && replyTo?.id == replyId) replyTo = null
                        }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleItem(
    quoted: MessageEntity?,
    showSender: Boolean,
    message: MessageEntity,
    isOwn: Boolean,
    sameAsOlder: Boolean,
    sameAsNewer: Boolean,
    reactions: Map<String, Int>,
    onReply: () -> Unit,
    onReact: (String) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }

    val big = 20.dp
    val small = 4.dp
    val shape = if (isOwn) {
        RoundedCornerShape(
            topStart = big,
            bottomStart = big,
            topEnd = if (sameAsOlder) small else big,
            bottomEnd = if (sameAsNewer) small else big,
        )
    } else {
        RoundedCornerShape(
            topStart = if (sameAsOlder) small else big,
            bottomStart = if (sameAsNewer) small else big,
            topEnd = big,
            bottomEnd = big,
        )
    }

    val bubbleColor = if (isOwn) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val textColor = if (isOwn) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = if (isOwn) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box {
            Surface(
                color = bubbleColor,
                shape = shape,
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(shape)
                    .combinedClickable(
                        onClick = { menuOpen = true },
                        onLongClick = { menuOpen = true },
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showSender && message.senderDisplayName.isNotBlank()) {
                        Text(message.senderDisplayName, style = MaterialTheme.typography.labelLargeEmphasized,
                            color = MaterialTheme.colorScheme.secondary)
                    }
                    if (message.replyToId != null) {
                        Surface(color = textColor.copy(alpha = 0.12f), shape = MaterialTheme.shapes.medium) {
                            Text(quoted?.text ?: "Ответ на сообщение", Modifier.padding(8.dp),
                                style = MaterialTheme.typography.bodySmall, color = textColor,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = textColor,
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        if (message.isE2ee) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "Зашифровано",
                                tint = textColor.copy(alpha = 0.65f),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        Text(
                            text = remember(message.sentAt) { formatShortTime(message.sentAt) },
                            style = MaterialTheme.typography.labelSmall,
                            color = textColor.copy(alpha = 0.92f),
                        )
                    }

                    if (reactions.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            reactions.entries.take(4).forEach { (emoji, count) ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = CircleShape,
                                    onClick = { onReact(emoji) },
                                ) {
                                    Text(
                                        text = "$emoji $count",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("👍", "❤️", "🔥", "😂").forEach { emoji ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = CircleShape,
                            onClick = {
                                menuOpen = false
                                onReact(emoji)
                            },
                        ) {
                            Text(
                                text = emoji,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
                DropdownMenuItem(
                    text = { Text("Ответить") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onReply()
                    },
                )
                if (isOwn) {
                    DropdownMenuItem(
                        text = { Text("Удалить") },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

private fun messageDay(iso: String?): String? = iso?.let {
    runCatching { Instant.parse(it).atZone(ZoneId.systemDefault()).format(dateFormat) }.getOrNull()
}
