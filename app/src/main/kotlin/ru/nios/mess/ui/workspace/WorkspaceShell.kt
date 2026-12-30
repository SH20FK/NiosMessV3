@file:OptIn(
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalMaterial3AdaptiveApi::class,
    ExperimentalMaterial3Api::class,
)

package ru.nios.mess.ui.workspace

import androidx.compose.animation.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import ru.nios.mess.core.designsystem.rememberReducedMotion
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import ru.nios.mess.core.data.AppearanceSettings
import ru.nios.mess.core.designsystem.NiosHaptic
import ru.nios.mess.core.designsystem.NiosLogoMark
import ru.nios.mess.core.designsystem.ThemeMode
import ru.nios.mess.core.designsystem.rememberNiosHaptics
import ru.nios.mess.ui.chats.ChatDetailScreen
import ru.nios.mess.ui.chats.ChatListScreen
import ru.nios.mess.ui.chats.WorkspaceViewModel
import ru.nios.mess.ui.profile.*
import ru.nios.mess.core.designsystem.Palette
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.platform.LocalDensity
import ru.nios.mess.ui.search.SearchScreen

@Serializable
data object ChatsKey : NavKey

@Serializable
data class ChatDetailKey(val chatId: Long, val messageId: Long? = null) : NavKey

@Serializable
data object SearchKey : NavKey

@Serializable
data object ProfileKey : NavKey

@Serializable
data object SettingsKey : NavKey

@Serializable
data object AppearanceKey : NavKey

@Composable
fun WorkspaceShell(
    viewModel: WorkspaceViewModel,
    incoming: android.content.Intent?,
    consumed: () -> Unit,
    appearance: AppearanceSettings,
    onSetPalette: (Palette) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAmoledBlack: (Boolean) -> Unit,
    onLoggedOut: () -> Unit,
    onMeshMotion: (Boolean) -> Unit = {},
) {
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val currentUserId by viewModel.currentUserId.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val typingByChat by viewModel.typingByChat.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val me by viewModel.me.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val deviceFingerprint by viewModel.deviceFingerprint.collectAsStateWithLifecycle()
    val chatSecurity by viewModel.chatSecurity.collectAsStateWithLifecycle()

    val backStack = rememberNavBackStack(ChatsKey)
    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val directive = remember(windowAdaptiveInfo) {
        calculatePaneScaffoldDirective(windowAdaptiveInfo)
            .copy(horizontalPartitionSpacerSize = 0.dp)
    }
    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(directive = directive)

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = rememberNiosHaptics()

    val activeKey = backStack.lastOrNull()
    val selectedChatId = (activeKey as? ChatDetailKey)?.chatId
    val accessLost by viewModel.accessLost.collectAsStateWithLifecycle()
    LaunchedEffect(accessLost, selectedChatId) {
        if (selectedChatId != null && selectedChatId in accessLost) {
            backStack.removeLastOrNull()
            if (backStack.isEmpty()) backStack.add(ChatsKey)
            scope.launch { snackbarHostState.showSnackbar("У вас больше нет доступа к чату") }
        }
    }
    val showDock = activeKey is ChatsKey || activeKey is SearchKey || activeKey is ProfileKey || activeKey is SettingsKey

    LaunchedEffect(error) {
        if (!error.isNullOrBlank()) {
            snackbarHostState.showSnackbar(error.orEmpty())
            viewModel.clearError()
        }
    }

    fun switchTopLevel(key: NavKey) {
        if (backStack.lastOrNull() == key) return
        haptics(NiosHaptic.Tap)
        backStack.clear()
        backStack.add(key)
    }

    fun openChat(chatId: Long, messageId: Long? = null) {
        val existingIndex = backStack.indexOfLast { it is ChatDetailKey }
        if (existingIndex >= 0) {
            backStack[existingIndex] = ChatDetailKey(chatId, messageId)
        } else {
            backStack.add(ChatDetailKey(chatId, messageId))
        }
    }

    var person by remember(currentUserId) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    person?.let { name ->
        ru.nios.mess.ui.people.PersonSheet(name, close = { person = null }) { username ->
            person = null
            val existing = chats.firstOrNull {
                it.chatType == "direct" && !it.isSecret && it.username?.equals(username, ignoreCase = true) == true
            }
            if (existing != null) {
                if (selectedChatId != existing.id) openChat(existing.id)
            } else viewModel.openDirect(username, { openChat(it) }) { msg ->
                scope.launch { snackbarHostState.showSnackbar(msg) }
            }
        }
    }

    var composeOpen by androidx.compose.runtime.saveable.rememberSaveable(currentUserId) { androidx.compose.runtime.mutableStateOf(false) }
    var invite by remember(currentUserId) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    fun search() {
        viewModel.onSearchQueryChange("")
        switchTopLevel(SearchKey)
    }
    fun pick() {
        invite = null
        composeOpen = true
    }
    if (composeOpen) ru.nios.mess.ui.groups.NewConversationSheet(
        onDirect = { composeOpen = false; search() },
        onCreated = { id ->
            composeOpen = false
            switchTopLevel(ChatsKey)
            openChat(id)
        },
        close = { composeOpen = false },
        invite = invite,
    )

    currentUserId?.let { owner ->
        MigrationPrompt(viewModel, me, owner,
            connectionState == ru.nios.mess.core.network.WsConnectionState.Connected, activeKey is SettingsKey)
        androidx.lifecycle.compose.LifecycleResumeEffect(owner, selectedChatId) {
            viewModel.push.refreshPermission()
            viewModel.push.visibleChat(owner, selectedChatId)
            onPauseOrDispose { viewModel.push.visibleChat(owner, null) }
        }
        LaunchedEffect(incoming, owner, connectionState) {
            val intent = incoming ?: return@LaunchedEffect
            if (connectionState != ru.nios.mess.core.network.WsConnectionState.Connected) return@LaunchedEffect
            val push = viewModel.push.consumeRoute(intent, owner)
            val link = if (push != null) ru.nios.mess.ui.chats.ChatLink.Message(push.chatId, push.messageId)
                else if (intent.action == android.content.Intent.ACTION_VIEW) {
                    intent.dataString?.let { ru.nios.mess.ui.chats.parseChatLink(it) }
                } else null
            when (link) {
                is ru.nios.mess.ui.chats.ChatLink.Message -> {
                    if (viewModel.canOpenChat(link.chatId, owner)) {
                        switchTopLevel(ChatsKey)
                        openChat(link.chatId, link.messageId)
                    } else scope.launch { snackbarHostState.showSnackbar("Чат недоступен") }
                }
                is ru.nios.mess.ui.chats.ChatLink.Invite -> {
                    invite = link.slug
                    composeOpen = true
                }
                is ru.nios.mess.ui.chats.ChatLink.User -> {
                    person = link.name
                }
                null -> Unit
            }
            consumed()
        }
    }

    fun saved() {
        val existing = chats.firstOrNull { it.isSaved }
        if (existing != null) openChat(existing.id)
        else viewModel.openSavedMessages({ openChat(it) }) { msg ->
            scope.launch { snackbarHostState.showSnackbar(msg) }
        }
    }

    val motion = MaterialTheme.motionScheme
    val reduced = rememberReducedMotion()
    val spatial = motion.slowSpatialSpec<IntOffset>()
    val effects = motion.slowEffectsSpec<Float>()
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val exitEffects = motion.fastEffectsSpec<Float>()
    val dissolve = fadeIn(effects) togetherWith fadeOut(exitEffects)
    val forward = if (reduced) dissolve else
        slideInHorizontally(spatial) { direction * it } togetherWith ExitTransition.None
    val backward = if (reduced) dissolve else
        (EnterTransition.None togetherWith slideOutHorizontally(spatial) { direction * it })
            .apply { targetContentZIndex = -1f }
    val tabChange = if (reduced) dissolve else
        (fadeIn(effects) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.97f)) togetherWith fadeOut(exitEffects)

    val width = LocalConfiguration.current.screenWidthDp
    val rail = width >= 600
    val hideLabels = LocalDensity.current.fontScale > 1.22f || width < 360
    val split = directive.maxHorizontalPartitions > 1 && backStack.firstOrNull() is ChatsKey
    val tabs = listOf(
        Triple(ChatsKey, "Чаты", Icons.Rounded.ChatBubble),
        Triple(SearchKey, "Поиск", Icons.Rounded.Search),
        Triple(ProfileKey, "Профиль", Icons.Rounded.Person),
        Triple(SettingsKey, "Настройки", Icons.Rounded.Settings),
    )
    val selectedTab = backStack.firstOrNull()
    val composeButton: @Composable () -> Unit = {
        FloatingActionButton(
            onClick = ::pick,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ) { Icon(Icons.Rounded.Edit, contentDescription = "Новый диалог") }
    }

    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        if (rail) {
            NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                header = { composeButton() }) {
                Spacer(Modifier.height(24.dp))
                tabs.forEach { (key, title, icon) ->
                    NavigationRailItem(selectedTab == key, { switchTopLevel(key) },
                        icon = { Icon(icon, if (hideLabels) title else null) },
                        label = if (hideLabels) null else {{ Text(title, maxLines = 1) }})
                }
            }
        }
        Scaffold(
            modifier = Modifier.weight(1f),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState, Modifier.imePadding()) },
            floatingActionButton = {
                AnimatedVisibility(
                    visible = !rail && LocalDensity.current.fontScale <= 1.35f && activeKey is ChatsKey && chats.isNotEmpty(),
                    enter = if (reduced) fadeIn(effects) else scaleIn(motion.defaultSpatialSpec()) + fadeIn(effects),
                    exit = if (reduced) fadeOut(effects) else scaleOut(motion.fastSpatialSpec()) + fadeOut(exitEffects),
                ) { composeButton() }
            },
            bottomBar = {
                AnimatedVisibility(
                    visible = !rail && showDock,
                    enter = fadeIn(exitEffects),
                    exit = fadeOut(exitEffects),
                ) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        tabs.forEach { (key, title, icon) ->
                            NavigationBarItem(selectedTab == key, { switchTopLevel(key) },
                                icon = { Icon(icon, if (hideLabels) title else null) },
                                label = if (hideLabels) null else {{ Text(title, maxLines = 1) }})
                        }
                    }
                }
            },
        ) { padding ->
            // The chat and appearance screens own their bottom insets throughout the transition.
            val content = if (showDock) Modifier.padding(padding).consumeWindowInsets(padding) else Modifier
            Box(Modifier.fillMaxSize().then(content)) {
                NavDisplay(
                    backStack = backStack,
                    transitionSpec = { if (selectedChatId != null || activeKey is AppearanceKey) forward else tabChange },
                    popTransitionSpec = { backward },
                    predictivePopTransitionSpec = { backward },
                    onBack = {
                        if (backStack.size > 1) {
                            backStack.removeLastOrNull()
                        }
                    },
                    sceneStrategies = listOf(listDetailStrategy),
                    entryProvider = entryProvider {
                        entry<ChatsKey>(
                            metadata = ListDetailSceneStrategy.listPane(
                                detailPlaceholder = { DetailPlaceholder() },
                            ),
                        ) {
                            val drafts by viewModel.drafts.collectAsStateWithLifecycle()
                            ChatListScreen(
                                owner = currentUserId,
                                drafts = drafts,
                                onBulk = viewModel::bulk,
                                onToggleMute = viewModel::toggleMute,
                                chats = chats,
                                connectionState = connectionState,
                                selectedFilter = selectedFilter,
                                selectedChatId = if (split) selectedChatId else null,
                                isRefreshing = isRefreshing,
                                error = error,
                                onSelectFilter = viewModel::selectFilter,
                                onChatClick = { openChat(it) },
                                onTogglePin = viewModel::togglePin,
                                onToggleArchive = viewModel::toggleArchive,
                                onRefresh = viewModel::refreshChats,
                                onNewChatClick = ::pick,
                                onSearch = ::search,
                            )
                        }

                        entry<ChatDetailKey>(
                            metadata = ListDetailSceneStrategy.detailPane(),
                        ) { key ->
                            val chat by remember(key.chatId, viewModel) { viewModel.observeChat(key.chatId) }.collectAsStateWithLifecycle(initialValue = null)
                            val messages by remember(key.chatId, viewModel) { viewModel.observeMessages(key.chatId) }.collectAsStateWithLifecycle(initialValue = emptyList())
                            val typingUsers = typingByChat[key.chatId].orEmpty()
                            val drafts by viewModel.drafts.collectAsStateWithLifecycle()
                            val isTyping = typingUsers.any { it != currentUserId }

                            val pending by viewModel.pending.collectAsStateWithLifecycle()
                            val history by viewModel.history.collectAsStateWithLifecycle()
                            LaunchedEffect(key.chatId, connectionState == ru.nios.mess.core.network.WsConnectionState.Connected) {
                                viewModel.openChat(key.chatId)
                            }

                            if (currentUserId != null) ChatDetailScreen(
                                initialDraft = drafts[key.chatId],
                                onDraft = { viewModel.saveDraft(key.chatId, it) },
                                loadEarlier = { viewModel.loadEarlier(key.chatId, it) },
                                transfer = viewModel.keyTransfer,
                                onImported = { viewModel.refreshChats(); viewModel.openChat(key.chatId) },
                                chat = chat,
                                openPerson = { person = it },
                                loadStickers = viewModel::loadStickers,
                                onSticker = { reply, sticker -> viewModel.sendSticker(key.chatId, reply, sticker) },
                                chats = chats,
                                onEdit = viewModel::edit,
                                onForward = viewModel::forward,
                                messages = messages,
                                ownUserId = currentUserId,
                                isTyping = isTyping,
                                securityInfo = chatSecurity,
                                showBackButton = !split && backStack.size > 1,
                                parseReactions = viewModel::parseReactions,
                                onBack = {
                                    if (backStack.size > 1 && backStack.lastOrNull() == key) backStack.removeLastOrNull()
                                },
                                onUpload = { reply, bytes, name, mime, kind, caption, progress ->
                                    viewModel.upload(key.chatId, reply, bytes, name, mime, kind, caption, progress)
                                },
                                onDownload = viewModel::download,
                                onSendMessage = { text, replyId, queued -> viewModel.sendMessage(key.chatId, text, replyId, queued) },
                                pending = pending.filter { it.chatId == key.chatId },
                                onRetry = viewModel::retry,
                                onDiscard = viewModel::discard,
                                history = history,
                                retryHistory = { viewModel.openChat(key.chatId) },
                                onRead = { if (activeKey == key) viewModel.read(key.chatId) },
                                targetId = key.messageId,
                                findMessage = { viewModel.findMessage(key.chatId, it) },
                                missingMessage = { scope.launch { snackbarHostState.showSnackbar("Сообщение недоступно") } },
                                onNotifyTyping = { viewModel.notifyTyping(key.chatId) },
                                onDeleteMessage = { viewModel.deleteMessage(key.chatId, it) },
                                onReact = { id, emoji -> viewModel.react(key.chatId, id, emoji) },
                                palette = appearance.activePalette(),
                                onOpenSecurityInfo = { viewModel.loadChatSecurity(key.chatId) },
                            )
                        }

                        entry<SearchKey> {
                            val failed by viewModel.searchFailed.collectAsStateWithLifecycle()
                            SearchScreen(searchQuery, searchResults, chats, isSearching, failed,
                                viewModel::onSearchQueryChange,
                                onUserClick = { person = it },
                                onOpen = ::openChat,
                                onSaved = ::saved,
                            )
                        }
                        entry<ProfileKey> {
                            LaunchedEffect(connectionState) { viewModel.loadProfile() }
                            val failed by viewModel.profileFailed.collectAsStateWithLifecycle()
                            ProfileScreen(me, appearance.activePalette(), failed,
                                viewModel::loadProfile, viewModel::editProfile, ::saved,
                                onRename = viewModel::renameUser, onPhoto = viewModel::uploadAvatar)
                        }
                        entry<SettingsKey> {
                            LaunchedEffect(connectionState) { viewModel.loadSettings() }
                            val failed by viewModel.sessionsFailed.collectAsStateWithLifecycle()
                            SettingsScreen(sessions, deviceFingerprint, failed, appearance.activePalette(),
                                viewModel::loadSettings, { backStack.add(AppearanceKey) },
                                viewModel::kickSession, { viewModel.logout(onLoggedOut) },
                                keyTransfer = {
                                    currentUserId?.let { account ->
                                        ru.nios.mess.ui.lock.LockSettings(account)
                                        ru.nios.mess.ui.profile.NotificationCard(viewModel.push, account)
                                        ru.nios.mess.ui.support.HelpCard()
                                    }
                                    ru.nios.mess.ui.keys.TransferCard(viewModel.keyTransfer) {
                                        viewModel.loadSettings()
                                        viewModel.refreshChats()
                                    }
                                    currentUserId?.let { account ->
                                        ru.nios.mess.ui.keys.DraftTransferCard(account, chats, viewModel)
                                    }
                                })
                        }
                        entry<AppearanceKey> {
                            AppearanceScreen(appearance, onSetPalette, onSetThemeMode, onSetAmoledBlack, onMeshMotion) {
                                backStack.removeLastOrNull()
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DetailPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(MaterialShapes.Puffy.toShape())
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                NiosLogoMark(
                    modifier = Modifier.size(80.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "Выберите чат, чтобы начать общение",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
