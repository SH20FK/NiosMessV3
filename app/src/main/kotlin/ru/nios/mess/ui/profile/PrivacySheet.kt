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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.designsystem.NiosSectionContainer
import ru.nios.mess.core.designsystem.rememberReducedMotion
import ru.nios.mess.core.network.PrivacyRuleDto
import ru.nios.mess.core.network.PrivacySettingsDto
import javax.inject.Inject

@HiltViewModel
internal class PrivacyViewModel @Inject constructor(
    private val repository: MessengerRepository,
) : ViewModel() {
    suspend fun load() = repository.getPrivacy()
    suspend fun save(rule: PrivacyRuleDto, revision: Long) = repository.changePrivacy(rule, revision)
}

private val Policies = linkedMapOf("everyone" to "Все", "contacts" to "Мои контакты", "nobody" to "Никто")
private val ProfileRules = linkedMapOf(
    "profile_photos" to ("Фото профиля" to Icons.Rounded.Person),
    "bio" to ("О себе" to Icons.Rounded.Info),
    "last_seen" to ("Время посещения" to Icons.Rounded.Schedule),
    "phone" to ("Номер телефона" to Icons.Rounded.Phone),
    "birthday" to ("День рождения" to Icons.Rounded.Cake),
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
    // The dialog owns the snapshot. Never retain another account's exceptions across logout.
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<PrivacySettingsDto?>(null) }
    var selected by remember { mutableStateOf<PrivacyRuleDto?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun reload(clearError: Boolean = true) {
        busy = true
        snapshot = null
        if (clearError) error = null
        scope.launch {
            vm.load().onSuccess { snapshot = it }.onFailure { error = "Не удалось загрузить правила приватности." }
            busy = false
        }
    }
    LaunchedEffect(vm) { reload() }

    ProfileModal("Приватность", close) {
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
                        if (!busy) selected = rule
                    }
                }
            }
        }
    }
    selected?.let { rule ->
        var policy by remember(rule) { mutableStateOf(rule.policy) }
        AlertDialog(onDismissRequest = { selected = null },
            title = { Text((ProfileRules[rule.key] ?: ChatRules.getValue(rule.key)).first) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    Policies.forEach { (key, label) ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(policy == key, role = Role.RadioButton) { policy = key },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(policy == key, null)
                            Text(label)
                        }
                    }
                    if (rule.alwaysAllow.isNotEmpty() || rule.neverAllow.isNotEmpty())
                        Text("Сохранятся ваши исключения. Всегда разрешено — ${rule.alwaysAllow.size}, запрещено — ${rule.neverAllow.size}.")
                }
            },
            dismissButton = { TextButton({ selected = null }) { Text("Отмена") } },
            confirmButton = {
                TextButton(enabled = policy != rule.policy, onClick = {
                    val revision = snapshot?.revision ?: return@TextButton
                    selected = null
                    busy = true
                    error = null
                    scope.launch {
                        vm.save(rule.copy(policy = policy), revision).onFailure {
                            error = if (it.message?.contains("RevisionConflict", ignoreCase = true) == true)
                                "Правила изменились на другом устройстве. Проверьте их ещё раз."
                            else "Не удалось сохранить правило. Проверьте подключение."
                        }
                        reload(clearError = false)
                    }
                }) { Text("Сохранить") }
            })
    }
}
