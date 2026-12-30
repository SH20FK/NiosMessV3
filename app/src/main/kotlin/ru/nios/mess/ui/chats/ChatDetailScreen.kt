@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.designsystem.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.runtime.saveable.rememberSaveable
import ru.nios.mess.core.crypto.PendingMessage
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.ChatSecurityInfo
import java.time.ZoneId
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import ru.nios.mess.core.crypto.ChatDraft
import ru.nios.mess.core.data.KeyTransferRepository
import ru.nios.mess.ui.keys.KeyTransferDialog
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun ChatDetailScreen(
    chat: ChatEntity?,
    chats: List<ChatEntity>,
    onEdit: suspend (MessageEntity, String) -> Boolean,
    onForward: suspend (MessageEntity, Long?) -> Boolean,
    messages: List<MessageEntity>,
    ownUserId: Long?,
    isTyping: Boolean,
    securityInfo: ChatSecurityInfo?,
    showBackButton: Boolean,
    parseReactions: (String) -> Map<String, Int>,
    onBack: () -> Unit,
    onUpload: suspend (Long?, ByteArray, String, String?, String, String, (Float) -> Unit) -> Boolean,
    onDownload: suspend (MessageEntity, (Float) -> Unit) -> ByteArray,
    onSendMessage: (String, Long?, (Boolean) -> Unit) -> Unit,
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
    palette: Palette = Palette.NIOS,
    modifier: Modifier = Modifier,
    initialDraft: ChatDraft? = null,
    onDraft: (ChatDraft) -> Unit = {},
    loadEarlier: (suspend (Long) -> Result<Long?>)? = null,
    transfer: KeyTransferRepository? = null,
    onImported: () -> Unit = {},
    openPerson: (String) -> Unit = {},
    loadStickers: (suspend () -> Result<List<ru.nios.mess.core.data.StickerPack>>)? = null,
    onSticker: suspend (Long?, ru.nios.mess.core.data.ChatSticker) -> Boolean = { _, _ -> false },
) {
    val draft = remember { androidx.compose.foundation.text.input.TextFieldState(initialDraft?.text.orEmpty()) }
    val reduced = rememberReducedMotion()
    val motion = MaterialTheme.motionScheme

    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    val zone = ZoneId.systemDefault()
    val times = remember(zone) { MessageTimes(zone) }
    val scope = rememberCoroutineScope()
    val byId = remember(messages) { messages.associateBy { it.id } }
    val current by rememberUpdatedState(messages)
    val queueSize by rememberUpdatedState(pending.size)
    var highlight by remember { mutableStateOf<Long?>(null) }
    var jump by rememberSaveable(targetId) { mutableStateOf(targetId) }
    var replyId by remember { mutableStateOf(initialDraft?.replyId) }
    var excerpt by remember { mutableStateOf(initialDraft?.excerpt) }
    val saveDraft by rememberUpdatedState(onDraft)
    fun value() = ChatDraft(draft.text.toString(), replyId, excerpt)
    LaunchedEffect(draft) {
        snapshotFlow { value() }.collectLatest { item ->
            if (item.text.isNotEmpty()) kotlinx.coroutines.delay(600)
            saveDraft(item)
        }
    }
    DisposableEffect(draft) { onDispose { saveDraft(value()) } }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { saveDraft(value()) }
    var showCommunity by remember(chat?.id) { mutableStateOf(false) }
    var schedule by remember(chat?.id) { mutableStateOf(false) }
    val posting = rememberPostingAccess(chat, ownUserId)
    LaunchedEffect(posting.allowed) { if (!posting.allowed) schedule = false }
    var showTransfer by remember { mutableStateOf(false) }
    var earlierFailed by remember { mutableStateOf(false) }
    var loadingEarlier by remember { mutableStateOf(false) }
    var exhausted by remember(history) { mutableStateOf(false) }
    var retryPage by remember { mutableIntStateOf(0) }
    // A reconnect only guarantees a fresh head. Reconcile cached pages as the reader
    // reaches them so edits and removals during a long offline period become visible.
    LaunchedEffect(history, chat?.id) {
        if (loadEarlier == null || history != HistoryState.READY || chat == null) return@LaunchedEffect
        val verified = mutableSetOf<Long>()
        snapshotFlow {
            val item = list.layoutInfo.visibleItemsInfo.lastOrNull { it.key is Long }
            val index = item?.index?.minus(queueSize) ?: -1
            if (index < 60) null else current.getOrNull((index / 60) * 60 - 1)?.id
        }.collectLatest { before ->
            if (before == null || before in verified) return@collectLatest
            kotlinx.coroutines.delay(240)
            if (loadEarlier(before).isSuccess) verified += before
        }
    }
    val oldest = messages.lastOrNull()?.id
    LaunchedEffect(history, oldest, retryPage, jump) {
        if (loadEarlier == null || oldest == null || exhausted || jump != null || history != HistoryState.READY) return@LaunchedEffect
        snapshotFlow {
            val info = list.layoutInfo
            info.visibleItemsInfo.isNotEmpty() && (list.firstVisibleItemIndex > 0 || !list.canScrollForward) &&
                info.visibleItemsInfo.last().index >= info.totalItemsCount - 5
        }.first { it }
        loadingEarlier = true
        earlierFailed = false
        try {
            loadEarlier(oldest)
                .onSuccess { exhausted = it == null || it >= oldest }
                .onFailure { earlierFailed = true }
        } finally { loadingEarlier = false }
    }
    var actions by remember { mutableStateOf<Long?>(null) }
    var showSecuritySheet by remember { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var term by rememberSaveable { mutableStateOf("") }
    var selection by rememberSaveable { mutableIntStateOf(0) }
    val results = remember(messages, term) {
        if (term.isBlank()) emptyList() else messages.filter { it.text.contains(term.trim(), ignoreCase = true) }
    }
    fun closeSearch() { searching = false; term = ""; selection = 0 }
    fun stopReply() { replyId = null; excerpt = null }
    fun startReply(message: MessageEntity, part: String?) {
        closeSearch()
        excerpt = part
        replyId = message.id
    }
    fun latest() {
        jump = null
        scope.launch { if (reduced) list.scrollToItem(0) else list.animateScrollToItem(0) }
    }
    val source = replyId?.let(byId::get)
    LaunchedEffect(results, selection) {
        if (selection > results.lastIndex) selection = 0
        results.getOrNull(selection)?.let { jump = it.id }
    }
    LaunchedEffect(jump, history) {
        val id = jump ?: return@LaunchedEffect
        if (history == HistoryState.LOADING) return@LaunchedEffect
        if (current.none { it.id == id } && findMessage(id)) {
            withTimeoutOrNull(1500) { snapshotFlow { current.any { it.id == id } }.first { it } }
        }
        val index = current.indexOfFirst { it.id == id }
        if (index >= 0) {
            val position = index + queueSize
            val offset = -list.layoutInfo.viewportSize.height / 3
            if (reduced) list.scrollToItem(position, offset) else list.animateScrollToItem(position, offset)
            highlight = id
        } else missingMessage()
        jump = null
    }
    LaunchedEffect(highlight) {
        if (highlight != null) {
            kotlinx.coroutines.delay(1350)
            highlight = null
        }
    }
    LaunchedEffect(history, messages.firstOrNull()?.id, jump, pending.size) {
        if (history == HistoryState.READY && jump == null && messages.isNotEmpty()) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.any { it.key == messages.first().id } }.first { it }
            onRead()
        }
    }
    val showLatest by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    Box(modifier.fillMaxSize().background(colors.surface)) {
        NiosMesh(palette, Modifier.matchParentSize(), wallpaper = true)
        Column(Modifier.fillMaxSize().imePadding()) {
            Surface(color = colors.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.statusBarsPadding().padding(horizontal = 6.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (showBackButton || searching) IconButton(if (searching) ::closeSearch else onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад")
                    } else Spacer(Modifier.width(10.dp))
                    if (searching) {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        TextField(term, { term = it; selection = 0 }, singleLine = true,
                            modifier = Modifier.weight(1f).focusRequester(focus),
                            shape = MaterialTheme.shapes.extraLarge,
                            placeholder = { Text("Поиск в чате", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent))
                        IconButton({ selection = (selection + 1) % results.size }, enabled = results.isNotEmpty()) {
                            Icon(Icons.Rounded.KeyboardArrowUp, "Старше")
                        }
                        IconButton({ selection = Math.floorMod(selection - 1, results.size) }, enabled = results.isNotEmpty()) {
                            Icon(Icons.Rounded.KeyboardArrowDown, "Новее")
                        }
                    } else {
                        ShapeMorphAvatar(chat?.name ?: "Чат", chat?.avatarUrl, chat?.kind ?: NiosEntityKind.DIRECT,
                            size = 42.dp, isOnline = chat?.isOnline == true)
                        val person = chat?.takeIf { it.chatType == "direct" && !it.isSaved && !it.isSecret }
                            ?.username?.takeIf(String::isNotBlank)
                        val community = chat?.chatType in setOf("group", "channel")
                        Column(Modifier.weight(1f).heightIn(min = 48.dp)
                            .clickable(enabled = person != null || community, onClickLabel = "Открыть профиль") {
                                if (community) showCommunity = true else person?.let(openPerson)
                            }.padding(horizontal = 10.dp), verticalArrangement = Arrangement.Center) {
                            Text(chat?.name ?: "Чат", style = MaterialTheme.typography.titleMediumEmphasized,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(when {
                                isTyping -> "печатает…"
                                chat?.isSaved == true -> "Только для вас"
                                chat?.isOnline == true -> "в сети"
                                chat?.chatType == "group" && chat.membersCount > 0 -> "Участники · ${chat.membersCount}"
                                else -> chat?.username?.let { "@$it" } ?: "не в сети"
                            }, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (isTyping || chat?.isOnline == true) colors.secondary else colors.onSurfaceVariant)
                        }
                        IconButton({ searching = true }) { Icon(Icons.Rounded.Search, "Поиск по переписке") }
                        val secure = securityInfo?.required == true || chat?.isSecret == true
                        IconButton({ onOpenSecurityInfo(); showSecuritySheet = true }) {
                            Icon(if (secure) Icons.Rounded.Lock else Icons.Rounded.Info,
                                "Защита чата", tint = if (secure) colors.secondary else colors.onSurfaceVariant)
                        }
                    }
                }
            }
            if (searching) Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainerLowest) {
                Text(when {
                    term.isBlank() -> "Поиск в загруженных сообщениях"
                    results.isEmpty() -> "В загруженных сообщениях ничего нет"
                    else -> "${selection + 1} из ${results.size}"
                }, Modifier.padding(12.dp, 5.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            }
            val locked = remember(messages) { messages.any { it.isE2ee && !it.e2eeDecrypted } }
            if (transfer != null && locked && chat?.isSecret != true && !searching) {
                FilledTonalButton({ showTransfer = true }, Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp)) {
                    Icon(Icons.Rounded.PhonelinkLock, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Восстановить ключи переписки")
                }
            }
            if (history == HistoryState.FAILED) Surface(
                onClick = retryHistory, shape = CircleShape, color = colors.surface,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)) {
                Text("Не удалось обновить · Повторить", Modifier.padding(12.dp, 6.dp),
                    style = MaterialTheme.typography.labelMedium, color = colors.error)
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (messages.isEmpty() && pending.isEmpty()) {
                    if (history == HistoryState.LOADING) LoadingIndicator(Modifier.align(Alignment.Center))
                    if (history == HistoryState.READY) Surface(
                        Modifier.align(Alignment.Center), shape = MaterialTheme.shapes.extraLarge, color = colors.surface) {
                        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            NiosLogoMark(Modifier.size(62.dp), colors.primary)
                            Spacer(Modifier.height(8.dp))
                            Text(if (chat?.isSaved == true) "Сохраните здесь важное" else "Начните разговор",
                                style = MaterialTheme.typography.titleMedium)
                        }
                    }
                } else LazyColumn(state = list, reverseLayout = true, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.Bottom)) {
                    items(pending, key = { it.id }, contentType = { "pending" }) { item ->
                        val original = item.replyTo?.let(byId::get)
                        val parts = remember(item.text, original) { splitReply(item.text, original) }
                        Column(Modifier.fillMaxWidth().animateItem(motion.defaultEffectsSpec(),
                            if (reduced) null else motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
                            horizontalAlignment = Alignment.End) {
                            Surface(color = colors.primaryContainer, shape = MaterialTheme.shapes.large) {
                                Column(Modifier.widthIn(max = 300.dp).padding(12.dp, 8.dp)) {
                                    if (item.replyTo != null) ReplyStrip(original, ownUserId, parts.excerpt,
                                        { jump = item.replyTo }, Modifier.width(IntrinsicSize.Max),
                                        colors.onPrimaryContainer, colors.onPrimaryContainer)
                                    Text(parts.body.ifBlank { if (item.sticker != null) "Стикер" else if (item.attachment != null) "Вложение" else "" })
                                    Text(if (item.failed) "Нет подтверждения" else "Отправляется…",
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (item.failed) Surface(shape = CircleShape, color = colors.surface) {
                                Row {
                                    TextButton({ onDiscard(item) }) { Text("Убрать") }
                                    TextButton({
                                        scope.launch { if (posting.verify()) onRetry(item) }
                                    }, enabled = posting.allowed) { Text("Повторить") }
                                }
                            }
                        }
                    }
                    itemsIndexed(messages, key = { _, m -> m.id }, contentType = { _, m -> m.msgType }) { index, msg ->
                        val older = messages.getOrNull(index + 1)
                        val newer = messages.getOrNull(index - 1)
                        val time = times[msg.sentAt]
                        val before = times[older?.sentAt]
                        val after = times[newer?.sentAt]
                        val day = time.day
                        val first = day != before.day
                        val above = !first && consecutive(msg, older, time.instant, before.instant)
                        val below = day == after.day && consecutive(msg, newer, time.instant, after.instant)
                        Column(Modifier.fillMaxWidth().animateItem(motion.defaultEffectsSpec(),
                            if (reduced) null else motion.defaultSpatialSpec(), motion.fastEffectsSpec())) {
                            if (first && day != null) Surface(
                                Modifier.align(Alignment.CenterHorizontally).padding(vertical = 9.dp),
                                shape = CircleShape, color = colors.surfaceContainerLowest) {
                                Text(messageDay(day), Modifier.padding(13.dp, 5.dp), style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant)
                            }
                            MessageBubbleItem(msg, msg.replyToId?.let(byId::get), ownUserId,
                                isGroup = chat?.chatType == "group",
                                sameAsOlder = above, sameAsNewer = below,
                                time = time.label, showTime = !below || time.label != after.label,
                                highlighted = highlight == msg.id || (searching && results.getOrNull(selection)?.id == msg.id),
                                reactions = remember(msg.reactionsJson) { parseReactions(msg.reactionsJson) },
                                onDownload = onDownload,
                                onActions = { actions = msg.id }, onQuote = { jump = msg.replyToId },
                                onReply = { startReply(msg, null) }, onReact = { onReact(msg.id, it) },
                                modifier = Modifier.padding(top = if (above || first) 0.dp else 7.dp))
                        }
                    }
                    if (loadingEarlier || earlierFailed) item(key = "history-page", contentType = "page") {
                        Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                            if (earlierFailed) FilledTonalButton({ retryPage++ }) { Text("Загрузить предыдущие сообщения") }
                            else LoadingIndicator()
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(showLatest,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    enter = if (reduced) fadeIn() else scaleIn(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
                    exit = fadeOut(motion.fastEffectsSpec())) {
                    FloatingActionButton(onClick = ::latest, shape = CircleShape, modifier = Modifier.size(48.dp),
                        containerColor = colors.surfaceContainerLowest, contentColor = colors.primary) {
                        Icon(Icons.Rounded.KeyboardArrowDown, "К последним сообщениям")
                    }
                }
            }
            if (chat?.isSecret == true && !searching) {
                Text("Для отправки в секретный чат откройте его на исходном устройстве.",
                    modifier = Modifier.navigationBarsPadding().padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            } else if (!searching && !posting.allowed) {
                PostingNotice(posting)
            } else if (!searching) ChatComposer(draft, ownUserId, source, excerpt.takeIf { source != null },
                ::stopReply, { jump = replyId }, onNotifyTyping,
                loadStickers = loadStickers,
                onSticker = { sticker ->
                    val original = replyId
                    (posting.verify() && onSticker(source?.id, sticker)).also { queued ->
                        if (queued) {
                            if (original == replyId) stopReply()
                            latest()
                        }
                    }
                },
                onSchedule = { scope.launch { if (posting.verify()) schedule = true } },
                onUpload = { bytes, name, mime, kind, caption, progress ->
                    posting.verify() &&
                        onUpload(source?.id, bytes, name, mime, kind, caption, progress).also { if (it) latest() }
                }) { body, complete ->
                val selected = replyId
                saveDraft(value())
                scope.launch {
                    if (!posting.verify()) {
                        complete(false)
                        return@launch
                    }
                    onSendMessage(body, source?.id) { saved ->
                        complete(saved)
                        if (saved && replyId == selected) {
                            stopReply()
                            latest()
                        }
                    }
                }
            } else Spacer(Modifier.navigationBarsPadding())
        }
    }
    if (showCommunity && chat != null) {
        ru.nios.mess.ui.groups.CommunitySheet(chat, close = { showCommunity = false }) {
            showCommunity = false
            onBack()
        }
    }
    if (schedule && posting.allowed && chat != null && !chat.isSecret && ownUserId != null) {
        val original = remember(chat.id) { value() }
        ScheduleSheet(chat.id, ownUserId, original, { schedule = false }) {
            if (value() == original) {
                draft.edit { replace(0, length, "") }
                stopReply()
                saveDraft(ChatDraft(""))
            }
            schedule = false
        }
    }
    BackHandler(searching) { closeSearch() }
    actions?.let(byId::get)?.let { message ->
        val rights = postingViewModel()
        MessageActions(message, ownUserId, { actions = null },
            { startReply(message, it) }, { onReact(message.id, it) }, { onDeleteMessage(message.id) },
            chats = chats, secret = chat?.isSecret != false,
            onEdit = { text -> onEdit(message, text) }, onForward = { target ->
                val destination = chats.firstOrNull { it.id == target }
                val allowed = target == null || (destination != null && ownUserId != null &&
                    rights.canForward(destination, ownUserId))
                allowed && onForward(message, target)
            })
    }

    if (showTransfer && transfer != null) KeyTransferDialog(transfer, { showTransfer = false }, onImported)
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

private fun messageDay(day: LocalDate): String {
    val today = LocalDate.now()
    return when (day) {
        today -> "Сегодня"
        today.minusDays(1) -> "Вчера"
        else -> day.format(dateFormat)
    }
}
