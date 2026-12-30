package ru.nios.mess.ui.folders

import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsConnectionState
import javax.inject.Inject

@HiltViewModel
internal class FolderViewModel @Inject constructor(
    private val ws: NiosWsClient,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val connection = ws.connectionState
    private val cache by lazy { context.getSharedPreferences("chat_folders_v1", Context.MODE_PRIVATE) }
    private var owner by mutableLongStateOf(0L)
    private var operation: Job? = null
    private var initialized = false
    var folders by mutableStateOf(emptyList<ChatFolder>())
        private set
    var selected by mutableStateOf<String?>(null)
        private set
    var draft by mutableStateOf<ChatFolder?>(null)
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun active(account: Long) = account > 0 && owner == account && ws.accountId == account

    fun bind(account: Long) {
        if (owner != account || !active(account)) {
            operation?.cancel()
            folders = emptyList()
            selected = null
            draft = null
            error = null
            busy = false
            initialized = false
            owner = account
        }
        if (active(account)) refresh()
    }

    fun select(id: String?) {
        if (!active(owner)) return
        selected = id?.takeIf { key -> folders.any { it.id == key } }
        cache.edit().putString("selected_$owner", selected).apply()
    }

    fun create() {
        if (!busy && active(owner) && folders.size < 30) {
            error = null
            draft = ChatFolder(position = ((folders.lastOrNull()?.position ?: -1) + 1).coerceIn(0, 1000))
        }
    }

    fun dismiss() {
        if (!busy) {
            draft = null
            error = null
        }
    }

    fun refresh() = execute("list_chat_folders", JsonObject(emptyMap()))
    fun save(folder: ChatFolder) {
        if (folder == draft && folder.valid) execute("save_chat_folder", folder.payload())
    }
    fun remove(folder: ChatFolder) {
        if (folder == draft && folders.any { it.id == folder.id && it.version == folder.version }) {
            execute("delete_chat_folder", buildJsonObject { put("id", folder.id) })
        }
    }

    private suspend fun call(account: Long, action: String, payload: JsonObject): JsonObject {
        check(active(account) && connection.value == WsConnectionState.Connected)
        val response = ws.request(action, payload).getOrThrow().jsonObject
        currentCoroutineContext().ensureActive()
        check(active(account))
        response["error"]?.jsonPrimitive?.contentOrNull?.let { throw IllegalStateException(it) }
        return response
    }

    private fun applyResponse(response: JsonObject) {
        folders = parseFolders(response)
        if (selected != null && folders.none { it.id == selected }) select(null)
        cache.edit().putString("folders_$owner", buildJsonObject {
            put("folders", response.getValue("folders"))
        }.toString()).apply()
    }

    private fun execute(action: String, payload: JsonObject) {
        val account = owner
        if (busy || !active(account)) return
        busy = true
        error = null
        operation = viewModelScope.launch {
            try {
                if (!initialized) {
                    val (list, id) = withContext(Dispatchers.IO) {
                        val list = runCatching {
                            val raw = cache.getString("folders_$account", null) ?: return@runCatching emptyList()
                            parseFolders(Json.parseToJsonElement(raw).jsonObject)
                        }.getOrDefault(emptyList())
                        list to cache.getString("selected_$account", null)
                    }
                    if (!active(account)) return@launch
                    folders = list
                    selected = id?.takeIf { key -> list.any { it.id == key } }
                    initialized = true
                }
                if (connection.value != WsConnectionState.Connected) return@launch
                val response = call(account, action, payload)
                applyResponse(if ("folders" in response) response else call(account, "list_chat_folders", JsonObject(emptyMap())))
                if (action != "list_chat_folders") {
                    if (action == "save_chat_folder") select(draft?.id)
                    draft = null
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (!active(account)) return@launch
                val conflict = listOf("version", "conflict", "409", "изменен", "изменён").any {
                    e.message.orEmpty().contains(it, ignoreCase = true)
                }
                if (conflict) {
                    runCatching { applyResponse(call(account, "list_chat_folders", JsonObject(emptyMap()))) }
                    currentCoroutineContext().ensureActive()
                }
                error = when {
                    conflict -> "Папка изменилась на другом устройстве. Закройте редактор и откройте папку заново."
                    action == "list_chat_folders" -> "Не удалось обновить папки."
                    else -> "Не удалось изменить папку. Проверьте соединение и повторите попытку."
                }
            } finally {
                if (isActive && owner == account) busy = false
            }
        }
    }
}
