@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.people

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ru.nios.mess.core.designsystem.*
import ru.nios.mess.core.network.WsConnectionState

@Composable
fun PersonSheet(username: String, close: () -> Unit, message: (String) -> Unit) {
    val vm: PersonViewModel = hiltViewModel()
    val account = rememberSaveable { vm.owner ?: -1L }
    val connection by vm.connection.collectAsStateWithLifecycle()
    if (account <= 0 || vm.owner != account) {
        LaunchedEffect(Unit) { close() }
        return
    }
    key(username, account) {
        PersonContent(vm, account, username, connection == WsConnectionState.Connected, close, message)
    }
}

@Composable
private fun PersonContent(
    vm: PersonViewModel, account: Long, username: String, connected: Boolean,
    close: () -> Unit, message: (String) -> Unit,
) {
    var profile by remember { mutableStateOf<Person?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reported by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptic = rememberNiosHaptics()
    val reduced = rememberReducedMotion()
    LaunchedEffect(connected, reload) {
        loading = connected
        if (!connected) return@LaunchedEffect
        error = null
        val result = vm.load(account, username, profile?.identity?.id)
        if (vm.owner != account) return@LaunchedEffect close()
        result.onSuccess { profile = it }.onFailure {
            if (it.message == "User not found") {
                profile = null
                error = "Профиль недоступен."
            } else error = "Не удалось обновить профиль."
        }
        loading = false
    }
    fun submit(action: suspend () -> Result<*>) {
        if (submitting || loading || !connected || vm.owner != account) return
        submitting = true
        error = null
        scope.launch {
            val result = action()
            if (vm.owner != account) return@launch close()
            submitting = false
            haptic(if (result.isSuccess) NiosHaptic.Confirm else NiosHaptic.Reject)
        }
    }
    val canDismiss by rememberUpdatedState(!submitting)
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || canDismiss },
    )
    ModalBottomSheet(onDismissRequest = { if (!submitting) close() }, sheetState = sheet) {
        val motion = if (reduced) Modifier else Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).then(motion)
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Профиль", Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
                IconButton(close, enabled = !submitting) { Icon(Icons.Rounded.Close, "Закрыть") }
            }
            if (!connected) Text("Нет соединения. Профиль обновится после подключения.")
            if (loading || submitting) {
                if (reduced) Text("Подождите…") else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            error?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                if (connected && !loading) TextButton({ reload++ }) { Text("Обновить профиль") }
            }
            profile?.let { person ->
                val user = person.identity
                val enabled = connected && !loading && !submitting
                PersonHeader(person, account)
                if (user.id != account && !person.blocked) {
                    ExpressivePrimaryButton("Написать", {
                        if (vm.owner == account) message(user.username)
                    }, enabled = enabled)
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    person.fields.forEachIndexed { index, (label, value) ->
                        GroupedSettingsCard(index, person.fields.size) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                SelectionContainer { Text(value) }
                            }
                        }
                    }
                }
                if (user.canBlock(account)) {
                    BlockAction(person, enabled) {
                        submit {
                            vm.changeBlock(account, person).onSuccess {
                                profile = it
                                reload++
                            }.onFailure { error = "Не удалось изменить блокировку. Обновите профиль и попробуйте ещё раз." }
                        }
                    }
                }
                if (reported) {
                    Text("Жалоба отправлена", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                } else if (person.canReport(account)) {
                    val flow = remember(user.id) { vm.reportChat(account, user.id) }
                    val chatId by flow.collectAsStateWithLifecycle(initialValue = null)
                    chatId?.let { id ->
                        ReportAction(user.username, enabled) { reason ->
                            submit {
                                vm.report(account, person, id, reason)
                                    .onSuccess { reported = true }
                                    .onFailure { error = "Сервер не подтвердил отправку жалобы." }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonHeader(person: Person, account: Long) {
    val user = person.identity
    ShapeMorphAvatar(user.label, user.avatar, NiosEntityKind.DIRECT, size = 112.dp, isOnline = person.online)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (user.name.isNotBlank()) {
            Text(user.name, Modifier.semantics { heading() }, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineMediumEmphasized)
        }
        SelectionContainer { Text("@${user.username}", color = MaterialTheme.colorScheme.primary) }
        val status = when {
            account == user.id -> "Это вы"
            person.blockedByMe && person.blockedByUser -> "Вы заблокировали друг друга"
            person.blockedByMe -> "Вы заблокировали этого пользователя"
            person.blockedByUser -> "Пользователь ограничил общение"
            person.bot -> "Бот"
            person.online -> "В сети"
            else -> null
        }
        if (status != null) Text(status, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BlockAction(person: Person, enabled: Boolean, confirm: () -> Unit) {
    val block = !person.blockedByMe
    val action = if (block) "Заблокировать" else "Разблокировать"
    var open by remember(person.identity.id, block, enabled) { mutableStateOf(false) }
    FilledTonalButton({ open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled,
        shapes = ButtonDefaults.shapes()) {
        Icon(if (block) Icons.Rounded.Block else Icons.Rounded.LockOpen, null)
        Spacer(Modifier.width(8.dp))
        Text(action)
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("$action @${person.identity.username}?") },
        text = { Text(when {
            block -> "Пользователь больше не сможет писать вам. Переписка сохранится."
            person.blockedByUser -> "Пользователь останется недоступен, пока сам не снимет ограничение."
            else -> "Пользователь снова сможет писать вам, если это разрешено настройками приватности."
        }) },
        confirmButton = { TextButton({ open = false; confirm() }) { Text(action) } },
        dismissButton = { TextButton({ open = false }) { Text("Отмена") } },
    )
}

@Composable
private fun ReportAction(username: String, enabled: Boolean, confirm: (ReportReason) -> Unit) {
    var open by remember(username, enabled) { mutableStateOf(false) }
    TextButton({ open = true }, enabled = enabled) { Text("Пожаловаться") }
    if (!open) return
    var selected by remember { mutableStateOf<ReportReason?>(null) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Жалоба на @$username") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text("На сервер уйдут причина жалобы, ID пользователя и чата. Текст сообщений не прикладывается.")
                ReportReason.entries.forEach { reason ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected == reason, role = Role.RadioButton) { selected = reason },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RadioButton(selected == reason, onClick = null)
                        Text(reason.label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ selected?.let { open = false; confirm(it) } }, enabled = selected != null) { Text("Отправить") }
        },
        dismissButton = { TextButton({ open = false }) { Text("Отмена") } },
    )
}
