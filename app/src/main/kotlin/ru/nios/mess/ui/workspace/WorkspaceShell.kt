@file:OptIn(
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalMaterial3AdaptiveApi::class,
    ExperimentalMaterial3Api::class,
)

package ru.nios.mess.ui.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFloatingActionButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import ru.nios.mess.core.designsystem.ExpressivePrimaryButton
import ru.nios.mess.core.designsystem.NiosHaptic
import ru.nios.mess.core.designsystem.NiosLogoMark
import ru.nios.mess.core.designsystem.ThemeMode
import ru.nios.mess.core.designsystem.rememberNiosHaptics
import ru.nios.mess.ui.chats.ChatDetailScreen
import ru.nios.mess.ui.chats.ChatListScreen
import ru.nios.mess.ui.chats.WorkspaceViewModel
import ru.nios.mess.ui.profile.ProfileSettingsScreen
import ru.nios.mess.ui.search.SearchScreen

@Serializable
data object ChatsKey : NavKey

@Serializable
data class ChatDetailKey(val chatId: Long) : NavKey

@Serializable
data object SearchKey : NavKey

@Serializable
data object ProfileKey : NavKey

@Composable
fun WorkspaceShell(
    viewModel: WorkspaceViewModel,
    appearance: AppearanceSettings,
    onSetDynamicColor: (Boolean) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAmoledBlack: (Boolean) -> Unit,
    onLoggedOut: () -> Unit,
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

    var showNewChatSheet by remember { mutableStateOf(false) }
    var newChatUsername by remember { mutableStateOf("") }

    val activeKey = backStack.lastOrNull()
    val selectedChatId = (activeKey as? ChatDetailKey)?.chatId
    val showDock = activeKey is ChatsKey || activeKey is SearchKey || activeKey is ProfileKey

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

    fun openChat(chatId: Long) {
        viewModel.openChat(chatId)
        val existingIndex = backStack.indexOfLast { it is ChatDetailKey }
        if (existingIndex >= 0) {
            backStack[existingIndex] = ChatDetailKey(chatId)
        } else {
            backStack.add(ChatDetailKey(chatId))
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavDisplay(
            backStack = backStack,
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
                    ChatListScreen(
                        chats = chats,
                        connectionState = connectionState,
                        selectedFilter = selectedFilter,
                        selectedChatId = selectedChatId,
                        isRefreshing = isRefreshing,
                        error = error,
                        onSelectFilter = viewModel::selectFilter,
                        onChatClick = { openChat(it) },
                        onTogglePin = viewModel::togglePin,
                        onToggleArchive = viewModel::toggleArchive,
                        onRefresh = viewModel::refreshChats,
                        onNewChatClick = { showNewChatSheet = true },
                    )
                }

                entry<ChatDetailKey>(
                    metadata = ListDetailSceneStrategy.detailPane(),
                ) { key ->
                    val chat by viewModel.observeChat(key.chatId).collectAsStateWithLifecycle(initialValue = null)
                    val messages by viewModel.observeMessages(key.chatId).collectAsStateWithLifecycle(initialValue = emptyList())
                    val typingUsers = typingByChat[key.chatId].orEmpty()
                    val isTyping = typingUsers.any { it != currentUserId }

                    LaunchedEffect(key.chatId) {
                        viewModel.openChat(key.chatId)
                    }

                    ChatDetailScreen(
                        chat = chat,
                        messages = messages,
                        ownUserId = currentUserId,
                        isTyping = isTyping,
                        securityInfo = chatSecurity,
                        showBackButton = backStack.size > 1,
                        parseReactions = viewModel::parseReactions,
                        onBack = { backStack.removeLastOrNull() },
                        onSendMessage = { text, replyId -> viewModel.sendMessage(key.chatId, text, replyId) },
                        onNotifyTyping = { viewModel.notifyTyping(key.chatId) },
                        onDeleteMessage = viewModel::deleteMessage,
                        onReact = viewModel::react,
                        onOpenSecurityInfo = { viewModel.loadChatSecurity(key.chatId) },
                    )
                }

                entry<SearchKey> {
                    SearchScreen(
                        query = searchQuery,
                        results = searchResults,
                        isSearching = isSearching,
                        onQueryChange = viewModel::onSearchQueryChange,
                        onUserClick = { user ->
                            val uname = user.username ?: return@SearchScreen
                            viewModel.openDirect(
                                username = uname,
                                onOpened = { chatId -> openChat(chatId) },
                                onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                            )
                        },
                    )
                }

                entry<ProfileKey> {
                    LaunchedEffect(Unit) {
                        viewModel.loadProfile()
                    }
                    ProfileSettingsScreen(
                        me = me,
                        sessions = sessions,
                        deviceFingerprint = deviceFingerprint,
                        appearance = appearance,
                        onSetDynamicColor = onSetDynamicColor,
                        onSetThemeMode = onSetThemeMode,
                        onSetAmoledBlack = onSetAmoledBlack,
                        onKickSession = viewModel::kickSession,
                        onLogout = { viewModel.logout(onLoggedOut) },
                    )
                }
            },
        )

        // Floating M3 Expressive toolbar + morphing FAB
        if (showDock) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HorizontalFloatingToolbar(
                    expanded = true,
                    colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(
                        toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        toolbarContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    DockTabButton(
                        selected = activeKey is ChatsKey,
                        icon = Icons.Rounded.ChatBubble,
                        contentDescription = "Чаты",
                        onClick = { switchTopLevel(ChatsKey) },
                    )
                    DockTabButton(
                        selected = activeKey is SearchKey,
                        icon = Icons.Rounded.Search,
                        contentDescription = "Поиск",
                        onClick = { switchTopLevel(SearchKey) },
                    )
                    DockTabButton(
                        selected = activeKey is ProfileKey,
                        icon = Icons.Rounded.Person,
                        contentDescription = "Профиль",
                        onClick = { switchTopLevel(ProfileKey) },
                    )
                }

                MediumFloatingActionButton(
                    onClick = {
                        haptics(NiosHaptic.Tap)
                        showNewChatSheet = true
                    },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Новый диалог",
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (showDock) 92.dp else 16.dp),
        )
    }

    if (showNewChatSheet) {
        ModalBottomSheet(
            onDismissRequest = { showNewChatSheet = false },
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Новый диалог",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                OutlinedTextField(
                    value = newChatUsername,
                    onValueChange = { newChatUsername = it },
                    label = { Text("@username собеседника") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                ExpressivePrimaryButton(
                    text = "Открыть диалог",
                    enabled = newChatUsername.trim().isNotEmpty(),
                    onClick = {
                        val uname = newChatUsername.trim()
                        showNewChatSheet = false
                        newChatUsername = ""
                        viewModel.openDirect(
                            username = uname,
                            onOpened = { chatId -> openChat(chatId) },
                            onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                        )
                    },
                )

                TextButton(
                    onClick = {
                        showNewChatSheet = false
                        viewModel.openSavedMessages(
                            onOpened = { chatId -> openChat(chatId) },
                            onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                        )
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bookmark,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text("Открыть Избранное")
                }
            }
        }
    }
}

@Composable
private fun DockTabButton(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val bg by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            androidx.compose.ui.graphics.Color.Transparent
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "dockTabBg",
    )
    val corner by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (selected) 20.dp else 12.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "dockTabCorner",
    )
    Surface(
        color = bg,
        shape = RoundedCornerShape(corner),
        modifier = Modifier.size(48.dp),
    ) {
        IconButton(onClick = onClick) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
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
                    .size(72.dp)
                    .clip(MaterialShapes.Puffy.toShape())
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                NiosLogoMark(
                    modifier = Modifier.size(38.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "Выберите чат из списка",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
