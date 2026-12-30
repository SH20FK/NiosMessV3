@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.groups

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nios.mess.core.designsystem.*
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.ui.profile.ProfileRow
import java.util.UUID

@Composable
fun NewConversationSheet(
    onDirect: () -> Unit,
    onCreated: (Long) -> Unit,
    close: () -> Unit,
    invite: String? = null,
) {
    val activity = LocalActivity.current as ComponentActivity
    val vm: NewConversationViewModel = hiltViewModel(activity)
    val connection by vm.connection.collectAsStateWithLifecycle()
    val owner = rememberSaveable { vm.account ?: -1L }
    val ticket = rememberSaveable { UUID.randomUUID().toString() }
    val draft = remember(vm, ticket, invite) { vm.open(ticket, owner, invite) }
    DisposableEffect(draft, activity) {
        onDispose { if (!activity.isChangingConfigurations) vm.release(draft) }
    }
    if (!draft.active || owner <= 0) {
        LaunchedEffect(draft) { close() }
        return
    }
    val connected = connection == WsConnectionState.Connected
    LaunchedEffect(draft, connected) { if (connected) draft.checkInitial() }
    val haptic = rememberNiosHaptics()
    LaunchedEffect(draft, draft.openId) {
        draft.openId?.let { if (draft.active) {
            haptic(NiosHaptic.Confirm)
            onCreated(it)
        } }
    }
    val dismissible by rememberUpdatedState(!draft.busy)
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || dismissible },
    )
    ModalBottomSheet(onDismissRequest = { if (!draft.busy) close() }, sheetState = sheet) {
        val reduced = rememberReducedMotion()
        val animate = if (reduced) Modifier else Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
        key(draft.step) {
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp).then(animate),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (draft.step != Step.Menu && draft.step != Step.Result) {
                        IconButton({ draft.go(if (draft.step == Step.Group) Step.Members else Step.Menu) },
                            enabled = !draft.busy) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") }
                    }
                    Text(draft.step.title, Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmallEmphasized)
                    IconButton(close, enabled = !draft.busy) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                if (!connected && draft.step != Step.Menu) {
                    Text("Нет соединения. Дождитесь подключения к серверу.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (draft.step) {
                    Step.Menu -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        ProfileRow(0, 4, Icons.Rounded.Person, "Личный чат", "Найти собеседника", onClick = onDirect)
                        ProfileRow(1, 4, Icons.Rounded.GroupAdd, "Новая группа", "Выбрать участников") { draft.go(Step.Members) }
                        ProfileRow(2, 4, Icons.Rounded.Campaign, "Новый канал", "Публиковать новости") { draft.go(Step.Channel) }
                        ProfileRow(3, 4, Icons.Rounded.Link, "Вступить по ссылке", "Проверить приглашение") { draft.go(Step.Invite) }
                    }
                    Step.Members -> Members(draft, connected)
                    Step.Group, Step.Channel -> Details(draft, connected)
                    Step.Invite -> Invitation(draft, connected)
                    Step.Result -> ResultActions(draft, connected)
                }
                if (draft.busy) {
                    if (reduced) Text("Подождите…") else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                draft.error?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun Members(draft: ConversationDraft, connected: Boolean) {
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(draft, draft.query, retry, connected) { if (connected) draft.search() }
    TextField(
        draft.query, { draft.query = it.take(128) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Имя или @адрес") },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = if (draft.query.isNotEmpty()) {{
            IconButton({ draft.query = "" }) { Icon(Icons.Rounded.Close, "Очистить поиск") }
        }} else null,
    )
    val selected = draft.selected
    if (selected.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(selected.values.toList(), key = { it.id }) { person ->
                InputChip(true, { selected.remove(person.id) },
                    label = { Text(person.name, Modifier.widthIn(max = 168.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = { Icon(Icons.Rounded.Close, "Исключить из списка", Modifier.size(18.dp)) })
            }
        }
        ExpressivePrimaryButton("Далее · ${selected.size}", { draft.go(Step.Group) })
    }
    when {
        !connected -> return
        draft.query.trim().removePrefix("@").length < 2 -> Text("Введите не менее двух символов для поиска.")
        draft.error != null -> TextButton({ retry++ }) { Text("Повторить поиск") }
        draft.searching -> if (rememberReducedMotion()) Text("Ищем…") else LinearProgressIndicator(Modifier.fillMaxWidth())
        draft.people.isEmpty() -> Text("Никого не нашли. Попробуйте другое имя.")
        else -> draft.people.forEach { person ->
            val picked = person.id in selected
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                    .toggleable(picked, role = Role.Checkbox) {
                        if (it) selected[person.id] = person else selected.remove(person.id)
                    }.padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                ShapeMorphAvatar(person.name, person.avatarUrl, NiosEntityKind.DIRECT, size = 48.dp, isSelected = picked)
                Column(Modifier.weight(1f)) {
                    Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    person.username?.let { Text("@$it", style = MaterialTheme.typography.bodyMedium) }
                }
                Checkbox(picked, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun Details(draft: ConversationDraft, connected: Boolean) {
    val channel = draft.step == Step.Channel
    val form = if (channel) draft.channel else draft.group
    fun update(next: ConversationDetails) {
        if (channel) draft.channel = next else draft.group = next
        draft.error = null
    }
    val enabled = !draft.busy
    if (!channel) {
        TextButton({ draft.go(Step.Members) }, enabled = enabled) {
            Text("Изменить состав · ${draft.selected.size}")
        }
    }
    TextField(form.name, { update(form.copy(name = it.take(64))) }, Modifier.fillMaxWidth(),
        enabled = enabled, singleLine = true, label = { Text("Название") },
        supportingText = { Text("От 2 до 64 символов") })
    TextField(form.description, { update(form.copy(description = it.take(255))) }, Modifier.fillMaxWidth(),
        enabled = enabled, maxLines = 4, label = { Text("Описание (необязательно)") })
    Setting("Только по приглашению", if (form.privateChat) "Вход по закрытой ссылке" else "Чат виден в поиске",
        form.privateChat, enabled) { update(form.copy(privateChat = it)) }
    if (channel) {
        if (!form.privateChat) {
            TextField(form.username, { update(form.copy(username = it)) }, Modifier.fillMaxWidth(),
                enabled = enabled, singleLine = true, label = { Text("Публичный адрес") },
                placeholder = { Text("@channel") }, isError = form.username.isNotEmpty() && !form.validSlug,
                supportingText = { Text("От 3 до 32 символов. Латинские буквы, цифры, дефис и подчёркивание.") })
        }
        Setting("Комментарии", "При включении сервер создаст группу для обсуждений.", form.comments, enabled) {
            update(form.copy(comments = it))
        }
    }
    ExpressivePrimaryButton(if (channel) "Создать канал" else "Создать группу", draft::create,
        enabled = enabled && connected && form.valid(channel))
}

@Composable
private fun Setting(label: String, hint: String, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
        .toggleable(value = value, enabled = enabled, role = Role.Switch, onValueChange = change).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun Invitation(draft: ConversationDraft, connected: Boolean) {
    TextField(draft.link, draft::updateLink, Modifier.fillMaxWidth(), enabled = !draft.busy, singleLine = true,
        label = { Text("Ссылка или код") }, placeholder = { Text("https://ni-os.ru/u/+…") })
    val preview = draft.preview
    if (preview == null) {
        ExpressivePrimaryButton("Проверить приглашение", draft::inspect,
            enabled = connected && !draft.busy && draft.link.isNotBlank())
    } else {
        GroupedSettingsCard(0, 1, color = MaterialTheme.colorScheme.secondaryContainer) {
            ShapeMorphAvatar(preview.name, preview.avatar,
                if (preview.channel) NiosEntityKind.CHANNEL else NiosEntityKind.GROUP)
            Column(Modifier.weight(1f)) {
                Text(if (preview.channel) "Канал" else "Группа", style = MaterialTheme.typography.labelLarge)
                Text(preview.name, style = MaterialTheme.typography.titleLargeEmphasized)
                preview.members?.let { Text("Участников — $it") }
                preview.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
        ExpressivePrimaryButton(if (preview.channel) "Подписаться на канал" else "Вступить в группу", draft::join,
            enabled = connected && !draft.busy)
    }
}

@Composable
private fun ResultActions(draft: ConversationDraft, connected: Boolean) {
    if (draft.failed.isNotEmpty()) {
        Text("Группа создана. Не удалось добавить следующих участников.")
        Text(draft.failed.joinToString("\n") { id ->
            val person = draft.selected[id]
            "${person?.name.orEmpty()} · ${person?.username?.let { "@$it" } ?: id}"
        })
        FilledTonalButton(draft::retryFailed, enabled = connected && !draft.busy) { Text("Повторить приглашения") }
    }
    ExpressivePrimaryButton("Открыть чат", draft::openChat, enabled = connected && !draft.busy)
}
