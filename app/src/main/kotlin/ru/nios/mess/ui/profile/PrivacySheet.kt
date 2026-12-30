package ru.nios.mess.ui.profile

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.nios.mess.core.designsystem.NiosSectionContainer
import ru.nios.mess.core.designsystem.rememberReducedMotion
import ru.nios.mess.core.network.PrivacyRuleDto
import ru.nios.mess.core.network.PrivacySettingsDto
import ru.nios.mess.core.network.WsConnectionState

private val Policies = linkedMapOf("everyone" to "Все", "contacts" to "Мои контакты", "nobody" to "Никто")
private val ProfileRules = linkedMapOf(
    "profile_photos" to ("Фото профиля" to Icons.Rounded.Person),
    "bio" to ("О себе" to Icons.Rounded.Info),
    "last_seen" to ("Время посещения" to Icons.Rounded.Schedule),
    "phone" to ("Номер телефона" to Icons.Rounded.Phone),
    "birthday" to ("День рождения" to Icons.Rounded.Cake),
    "gifts" to ("Подарки" to Icons.Rounded.CardGiftcard),
    "saved_music" to ("Сохранённая музыка" to Icons.Rounded.MusicNote),
    "forwards" to ("Ссылка на меня при пересылке" to Icons.Rounded.Link),
)
private val ChatRules = linkedMapOf(
    "messages" to ("Личные сообщения" to Icons.Rounded.ChatBubble),
    "calls" to ("Звонки" to Icons.Rounded.Call),
    "voice_messages" to ("Голосовые сообщения" to Icons.Rounded.Mic),
    "invites" to ("Приглашения в группы" to Icons.Rounded.GroupAdd),
)

@Composable
internal fun PrivacySheet(close: () -> Unit) {
    val vm: PrivacyViewModel = hiltViewModel(LocalActivity.current as ComponentActivity)
    val owner = rememberSaveable { mutableStateOf<Long?>(vm.owner) }.value
    val connection by vm.connection.collectAsStateWithLifecycle()
    if (owner == null || owner <= 0L || owner != vm.owner || connection is WsConnectionState.AuthRequired) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<PrivacySettingsDto?>(null) }
    var original by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by rememberSaveable { mutableLongStateOf(0L) }
    var showBlocked by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun reload(clearError: Boolean = true) {
        busy = true
        snapshot = null
        if (clearError) error = null
        scope.launch {
            vm.load(owner).onSuccess { snapshot = it }.onFailure {
                error = listOfNotNull(error, "Не удалось загрузить правила приватности.").joinToString(" ")
            }
            busy = false
        }
    }
    LaunchedEffect(vm) { reload() }

    ProfileModal("Приватность", close, canDismiss = !busy || original == null) {
        ProfileRow(0, 1, Icons.Rounded.Block, "Заблокированные", "Посмотреть список или добавить человека") {
            showBlocked = true
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (busy) {
            if (rememberReducedMotion()) Text("Загружаем…") else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        val rules = snapshot?.rules.orEmpty()
        if (!busy && rules.none { (it.key in ProfileRules || it.key in ChatRules) && it.policy in Policies }) {
            if (error == null) Text("Нет доступных правил.")
            FilledTonalButton({ reload() }) { Text("Повторить") }
        }
        for ((group, labels) in listOf("Кто видит данные профиля" to ProfileRules, "Кто может со мной связаться" to ChatRules)) {
            val available = labels.keys.mapNotNull { name -> rules.firstOrNull { it.key == name && it.policy in Policies } }
            if (available.isEmpty()) continue
            NiosSectionContainer(group) {
                available.forEachIndexed { index, rule ->
                    val (name, icon) = labels.getValue(rule.key)
                    val exceptions = rule.alwaysAllow.size + rule.neverAllow.size
                    ProfileRow(index, available.size, icon, name,
                        Policies.getValue(rule.policy) + if (exceptions == 0) "" else " · Исключений $exceptions") {
                        if (!busy) {
                            revision = snapshot?.revision ?: 0L
                            original = Json.encodeToString(rule)
                            error = null
                        }
                    }
                }
            }
        }
    }
    if (showBlocked) {
        PrivacyPeopleDialog(vm, owner, PrivacyList.Blocked, close = { showBlocked = false })
    }
    original?.let { encoded ->
        val rule = remember(encoded) { Json.decodeFromString<PrivacyRuleDto>(encoded) }
        var draft by rememberSaveable(encoded) { mutableStateOf(encoded) }
        val edited = remember(draft) { Json.decodeFromString<PrivacyRuleDto>(draft) }
        var list by rememberSaveable { mutableStateOf<PrivacyList?>(null) }
        val valid = edited.validExceptions(owner)
        val dismiss = { original = null }
        AlertDialog(onDismissRequest = { if (!busy) dismiss() },
            title = { Text((ProfileRules[rule.key] ?: ChatRules.getValue(rule.key)).first) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Column(Modifier.selectableGroup()) {
                        Policies.forEach { (key, label) ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .selectable(edited.policy == key, enabled = !busy, role = Role.RadioButton) {
                                    draft = Json.encodeToString(edited.copy(policy = key))
                                },
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(edited.policy == key, null, enabled = !busy)
                                Text(label)
                            }
                        }
                    }
                    NiosSectionContainer("Исключения") {
                        ProfileRow(0, 2, Icons.Rounded.PersonAdd, PrivacyList.Always.title,
                            "Выбрано · ${edited.alwaysAllow.size}") { if (!busy) list = PrivacyList.Always }
                        ProfileRow(1, 2, Icons.Rounded.PersonRemove, PrivacyList.Never.title,
                            "Выбрано · ${edited.neverAllow.size}") { if (!busy) list = PrivacyList.Never }
                    }
                    if (!valid) Text("Проверьте исключения. В каждом списке может быть до 500 человек. Удалите свой аккаунт и повторы.",
                        color = MaterialTheme.colorScheme.error)
                    if (busy) Text("Проверяем правила…")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Отмена") } },
            confirmButton = {
                TextButton(enabled = !busy && valid && edited != rule, onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val failure = vm.save(owner, rule, revision, edited).exceptionOrNull()
                        if (failure != null && failure.message?.contains("RevisionConflict", ignoreCase = true) != true) {
                            error = "Не удалось подтвердить сохранение. Проверьте подключение и повторите."
                            busy = false
                            return@launch
                        }
                        if (failure != null) error = "Правила изменились на другом устройстве. Проверьте их ещё раз."
                        dismiss()
                        reload(clearError = false)
                    }
                }) { Text("Сохранить") }
            })
        list?.let { mode ->
            PrivacyPeopleDialog(vm, owner, mode, close = { list = null }, rule = edited,
                update = { draft = Json.encodeToString(it) })
        }
    }
}
