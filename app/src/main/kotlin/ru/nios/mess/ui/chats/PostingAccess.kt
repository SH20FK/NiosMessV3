package ru.nios.mess.ui.chats

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.serialization.json.*
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.WsPushEvent
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject

internal enum class PostingStatus(val explanation: String) {
    Allowed(""),
    Checking("Проверяем права на отправку…"),
    Offline("Чтобы проверить права на отправку, подключитесь к сети."),
    Failed("Не удалось проверить права на отправку."),
    Subscriber("Публиковать в канале могут владелец и администраторы."),
    Muted("Администратор ограничил отправку сообщений."),
    NoAccess("У вас нет права писать в этот чат."),
    Closed("Тема закрыта. Сообщения можно читать."),
}

private fun ChatEntity.localPostingStatus(owner: Long): PostingStatus? = when {
    isSecret || owner <= 0 || id <= 0 -> PostingStatus.NoAccess
    isSaved || chatType == "direct" -> PostingStatus.Allowed
    chatType == "group" || chatType == "channel" -> null
    else -> PostingStatus.Failed
}

private fun parseMuteEnd(value: String): Instant? =
    runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) }.getOrNull()

internal fun postingRole(
    members: JsonArray, account: Long, channel: Boolean, now: Instant = Instant.now(),
): PostingStatus {
    val mine = members.asSequence().filterIsInstance<JsonObject>()
        .filter { (it["user_id"] as? JsonPrimitive)?.longOrNull == account }.take(2).toList()
    if (mine.isEmpty()) return PostingStatus.NoAccess
    val row = mine.singleOrNull() ?: return PostingStatus.Failed
    val banned = (row["is_banned"] as? JsonPrimitive)?.booleanOrNull ?: return PostingStatus.Failed
    if (banned) return PostingStatus.NoAccess
    // notifications_muted controls notifications only. The moderation flag is is_muted.
    val muted = (row["is_muted"] as? JsonPrimitive)?.booleanOrNull ?: return PostingStatus.Failed
    if (muted) {
        val end = (row["muted_until"] as? JsonPrimitive)?.contentOrNull?.let(::parseMuteEnd)
        if (end == null || end.isAfter(now)) return PostingStatus.Muted
    }
    return when ((row["role"] as? JsonPrimitive)?.contentOrNull?.lowercase()) {
        "owner", "admin" -> PostingStatus.Allowed
        "member" -> if (channel) PostingStatus.Subscriber else PostingStatus.Allowed
        else -> PostingStatus.Failed
    }
}

internal suspend fun resolvePostingAccess(
    chat: ChatEntity, owner: Long, request: suspend (String, JsonObject) -> JsonElement,
): PostingStatus {
    chat.localPostingStatus(owner)?.let { return it }
    val payload = buildJsonObject { put("chat_id", chat.id) }
    if (chat.chatType == "group") {
        val info = request("get_chat", payload) as? JsonObject ?: return PostingStatus.Failed
        if ((info["id"] as? JsonPrimitive)?.longOrNull != chat.id ||
            (info["chat_type"] as? JsonPrimitive)?.contentOrNull != "group") return PostingStatus.Failed
        if ((info["is_banned"] as? JsonPrimitive)?.booleanOrNull == true) return PostingStatus.NoAccess
        val closed = (info["topic_closed"] as? JsonPrimitive)?.booleanOrNull
        if (closed == true) return PostingStatus.Closed
        if (closed == null && info["topic_parent_id"]?.let { it !is JsonNull } == true) return PostingStatus.Failed
    }
    val rows = request("get_members", payload) as? JsonArray ?: return PostingStatus.Failed
    return postingRole(rows, owner, chat.chatType == "channel")
}

internal suspend fun NiosWsClient.checkPostingAccess(chat: ChatEntity, owner: Long): PostingStatus {
    if (accountId != owner) return PostingStatus.NoAccess
    chat.localPostingStatus(owner)?.let { return it }
    if (connectionState.value != WsConnectionState.Connected) return PostingStatus.Offline
    val session = getCurrentSession() ?: return PostingStatus.NoAccess
    return try {
        val result = withContext(Dispatchers.Default) {
            resolvePostingAccess(chat, owner) { action, data ->
                ensureActive()
                check(accountId == owner && session === getCurrentSession())
                request(action, data).getOrThrow()
            }
        }
        if (accountId == owner && session === getCurrentSession() &&
            connectionState.value == WsConnectionState.Connected) result else PostingStatus.Failed
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        when {
            connectionState.value != WsConnectionState.Connected -> PostingStatus.Offline
            e.message?.contains("not a member", ignoreCase = true) == true -> PostingStatus.NoAccess
            else -> PostingStatus.Failed
        }
    }
}

internal class PostingAccess(
    initial: PostingStatus,
    private val load: (suspend () -> PostingStatus)? = null,
) {
    var status by mutableStateOf(initial)
        private set
    val allowed get() = status == PostingStatus.Allowed
    private var revision = 0L

    fun offline() {
        revision++
        status = PostingStatus.Offline
    }

    // A refresh can race a retry or a newer moderation event. Only the latest
    // answer may open the composer or allow a message to enter the outbox.
    suspend fun verify(): Boolean {
        val fetch = load ?: return allowed
        val version = ++revision
        if (!allowed) status = PostingStatus.Checking
        val result = fetch()
        if (version != revision) return false
        status = result
        return allowed
    }
}

@HiltViewModel
internal class PostingAccessViewModel @Inject constructor(private val ws: NiosWsClient) : ViewModel() {
    fun open(chat: ChatEntity, owner: Long) =
        PostingAccess(PostingStatus.Checking) { ws.checkPostingAccess(chat, owner) }

    suspend fun canForward(chat: ChatEntity, owner: Long) =
        ws.checkPostingAccess(chat, owner) == PostingStatus.Allowed

    suspend fun observe(chatId: Long, access: PostingAccess) = coroutineScope {
        launch {
            ws.connectionState.collectLatest {
                if (it == WsConnectionState.Connected) access.verify() else access.offline()
            }
        }
        ws.events.filter { it is WsPushEvent.ChatUpdated && (it.chatId == null || it.chatId == chatId) }
            .collectLatest { access.verify() }
    }
}

@Composable
internal fun postingViewModel(): PostingAccessViewModel = hiltViewModel(LocalActivity.current as ComponentActivity)

@Composable
internal fun rememberPostingAccess(chat: ChatEntity?, owner: Long?): PostingAccess {
    if (chat == null || owner == null) return remember { PostingAccess(PostingStatus.Checking) }
    val local = chat.localPostingStatus(owner)
    if (local != null) return remember(local) { PostingAccess(local) }
    val vm = postingViewModel()
    val access = remember(vm, chat.id, chat.chatType, owner) { vm.open(chat, owner) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, access) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.observe(chat.id, access) }
    }
    return access
}

@Composable
internal fun PostingNotice(access: PostingAccess) {
    val scope = rememberCoroutineScope()
    val status = access.status
    Surface(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp, 8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(status.explanation, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status == PostingStatus.Checking) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else if (status != PostingStatus.Offline) {
                TextButton({ scope.launch { access.verify() } }) { Text("Проверить") }
            }
        }
    }
}
