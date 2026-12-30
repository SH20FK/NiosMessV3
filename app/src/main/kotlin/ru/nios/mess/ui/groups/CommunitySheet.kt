@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.groups

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.designsystem.*
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.ui.profile.copyLabel

@Composable
fun CommunitySheet(chat: ChatEntity, close: () -> Unit, onLeft: () -> Unit) {
    val activity = LocalActivity.current as ComponentActivity
    val vm: CommunityViewModel = hiltViewModel(activity)
    val connection by vm.connection.collectAsStateWithLifecycle()
    val owner = rememberSaveable(chat.id) { vm.account ?: -1L }
    val session = remember(vm, chat.id, owner) { vm.open(chat.id, owner) }
    DisposableEffect(session, activity) {
        onDispose { if (!activity.isChangingConfigurations) vm.release(session) }
    }
    if (!session.active || chat.isSaved || chat.chatType !in listOf("group", "channel")) {
        LaunchedEffect(session) { close() }
        return
    }
    if (session.left) {
        LaunchedEffect(session) { onLeft() }
        return
    }
    val connected = connection == WsConnectionState.Connected
    LaunchedEffect(session, connected) { if (connected) session.refresh() }
    LaunchedEffect(session) { session.observe() }
    val canClose by rememberUpdatedState(!session.saving)
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || canClose },
    )
    ModalBottomSheet(onDismissRequest = { if (canClose) close() }, sheetState = sheet) {
        key(session) { CommunityContent(chat, session, connected, close) }
    }
}

private enum class CommunityDialog { Leave, Edit, Invite }

@Composable
private fun CommunityContent(chat: ChatEntity, session: CommunitySession, connected: Boolean, close: () -> Unit) {
    val info = session.profile
    val channel = chat.chatType == "channel"
    val enabled = connected && !session.busy
    val context = LocalContext.current
    val reduced = rememberReducedMotion()
    val sizeMotion = if (reduced) Modifier else Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
    val leave = if (channel) "Отписаться от канала" else "Покинуть группу"
    var dialog by remember(session.revision) { mutableStateOf<CommunityDialog?>(null) }
    var selected by remember(session.revision) { mutableStateOf<CommunityMember?>(null) }
    val haptic = rememberNiosHaptics()
    LaunchedEffect(session.revision) { if (session.revision > 0) haptic(NiosHaptic.Confirm) }

    LazyColumn(
        Modifier.fillMaxWidth().imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).then(sizeMotion),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (channel) "Канал" else "Группа", Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmallEmphasized)
                    IconButton(session::refresh, enabled = enabled) { Icon(Icons.Rounded.Refresh, "Обновить") }
                    IconButton(close, enabled = !session.saving) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                GroupedSettingsCard(0, 1, color = MaterialTheme.colorScheme.secondaryContainer) {
                    val title = info?.settings?.name ?: chat.name
                    ShapeMorphAvatar(title, if (info == null) chat.avatarUrl else info.avatar,
                        if (channel) NiosEntityKind.CHANNEL else NiosEntityKind.GROUP, size = 64.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLargeEmphasized)
                        info?.privateChat?.let {
                            Text(if (it) "Только по приглашению" else "Открытый доступ", style = MaterialTheme.typography.labelLarge)
                        }
                        info?.settings?.description?.takeIf { it.isNotBlank() }?.let { Text(it) }
                        if (info == null) Text("Участники · ${chat.membersCount}")
                    }
                }
                if (!connected) Text("Нет соединения. Сведения обновятся после подключения.")
                if (session.busy) {
                    if (reduced) Text("Подождите…") else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                session.error?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                    TextButton(session::refresh, enabled = enabled) { Text("Обновить сведения") }
                }
                if (info != null) {
                    Text(info.rights(), style = MaterialTheme.typography.bodyMedium)
                    if (info.settings.autoDelete != 0) Text("Автоудаление · ${lifetime(info.settings.autoDelete)}")
                    info.settings.comments?.let { Text(if (it) "Комментарии включены" else "Комментарии отключены") }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (info.manager) {
                            FilledTonalButton({ dialog = CommunityDialog.Edit }, enabled = enabled) { Text("Изменить") }
                            OutlinedButton({ dialog = CommunityDialog.Invite }, enabled = enabled) { Text("Пригласить") }
                        }
                        info.link?.takeIf { info.manager || info.privateChat == false }?.let { url ->
                            OutlinedButton({ context.copyLabel("Приглашение", url) }, enabled = enabled) {
                                Text("Скопировать ссылку")
                            }
                        }
                        if (!info.topic) {
                            TextButton({ dialog = CommunityDialog.Leave }, enabled = enabled,
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                                Text(leave)
                            }
                        }
                    }
                    if (info.members.isNotEmpty() || session.error == null) {
                        Text("Участники · ${info.members.size}", Modifier.semantics { heading() },
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                        if (info.members.isEmpty()) Text("Список участников пуст.")
                    }
                }
            }
        }
        if (info != null) {
            itemsIndexed(info.members, key = { _, member -> member.id }) { index, member ->
                val manage = enabled && info.actions(member).isNotEmpty()
                GroupedSettingsCard(index, info.members.size, onClick = if (manage) {{ selected = member }} else null) {
                    ShapeMorphAvatar(member.name, member.avatar, NiosEntityKind.DIRECT, size = 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text(member.name + if (member.id == session.account) " (вы)" else "",
                            style = MaterialTheme.typography.titleMedium)
                        val detail = listOfNotNull(member.username?.let { "@$it" }, member.label, when {
                            member.banned -> "Заблокирован"
                            member.muted -> "Запрещено писать"
                            else -> null
                        })
                        Text(detail.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (manage) Icon(Icons.Rounded.MoreVert, "Управление участником")
                }
            }
        }
    }
    if (info == null) return
    val cancel: () -> Unit = {
        if (!session.saving) {
            dialog = null
            selected = null
        }
    }
    if (dialog == CommunityDialog.Leave && !info.topic) {
        AlertDialog(onDismissRequest = cancel,
            title = { Text("$leave?") },
            text = { Text("Вы перестанете получать сообщения из «${info.settings.name}». Для возвращения может потребоваться приглашение.") },
            confirmButton = {
                TextButton({ dialog = null; session.leave() }, enabled = enabled) {
                    Text(if (channel) "Отписаться" else "Выйти", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(cancel) { Text("Отмена") } },
        )
    }
    if (!info.manager) return
    when (dialog) {
        CommunityDialog.Edit -> CommunityEditor(session, info.settings, enabled, cancel)
        CommunityDialog.Invite -> {
            var input by remember { mutableStateOf("") }
            val username = input.trim().removePrefix("@")
            val exists = info.members.any { it.username.equals(username, true) }
            AlertDialog(onDismissRequest = cancel, title = { Text("Пригласить в чат") },
                text = {
                    Column {
                        TextField(input, { input = it.take(128) }, singleLine = true, enabled = !session.saving,
                            label = { Text("Адрес пользователя") }, placeholder = { Text("@username") })
                        if (exists) Text("Этот человек уже в списке участников.")
                        session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = {
                    TextButton({ session.invite(input) }, enabled = enabled && username.isNotBlank() && !exists) { Text("Пригласить") }
                }, dismissButton = { TextButton(cancel, enabled = !session.saving) { Text("Отмена") } })
        }
        else -> Unit
    }
    selected?.takeIf { it in info.members && info.actions(it).isNotEmpty() }?.let { member ->
        var choice by remember(member) { mutableStateOf<MemberAction?>(null) }
        var reason by remember(member) { mutableStateOf("") }
        AlertDialog(onDismissRequest = cancel, title = { Text(member.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    info.actions(member).forEach { action ->
                        FilterChip(choice == action, { choice = action }, enabled = !session.saving,
                            label = { Text(action.title) })
                    }
                    if (choice == MemberAction.Ban || choice == MemberAction.Mute) {
                        TextField(reason, { reason = it.take(512) }, enabled = !session.saving, maxLines = 4,
                            label = { Text("Причина (необязательно)") })
                    }
                    session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton({ choice?.let { session.moderate(member, it, reason) } }, enabled = enabled && choice != null) {
                    Text("Подтвердить")
                }
            }, dismissButton = { TextButton(cancel, enabled = !session.saving) { Text("Отмена") } })
    }
}

private fun CommunityProfile.rights(): String = when {
    topic -> "Настройки и участники доступны в основной группе."
    me == null -> "Ваша роль неизвестна."
    me.banned -> "Доступ заблокирован."
    me.muted -> "${me.label} · Вам запрещено писать."
    manager -> "${me.label} · Вы можете менять настройки и управлять участниками."
    channel -> "${me.label} · Публиковать записи могут администраторы и владелец."
    else -> me.label
}

private fun lifetime(seconds: Int) = when (seconds) {
    0 -> "Выключено"
    86400 -> "Сутки"
    604800 -> "Неделя"
    2592000 -> "30 дней"
    else -> "$seconds с"
}

@Composable
private fun CommunityEditor(session: CommunitySession, initial: CommunitySettings, enabled: Boolean, cancel: () -> Unit) {
    var form by remember(initial) { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = cancel, title = { Text("Настройки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextField(form.name, { form = form.copy(name = it.take(64)) }, singleLine = true,
                    enabled = !session.saving, label = { Text("Название") }, supportingText = { Text("От 2 до 64 символов") })
                TextField(form.description, { form = form.copy(description = it.take(255)) },
                    enabled = !session.saving, maxLines = 4, label = { Text("Описание") })
                form.comments?.let { value ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value, enabled = !session.saving, role = Role.Switch) { form = form.copy(comments = it) },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Комментарии", Modifier.weight(1f))
                        Switch(value, onCheckedChange = null, enabled = !session.saving)
                    }
                }
                Text("Автоудаление сообщений для всех", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 86400, 604800, 2592000, initial.autoDelete).distinct().forEach { seconds ->
                        FilterChip(form.autoDelete == seconds, { form = form.copy(autoDelete = seconds) },
                            enabled = !session.saving, label = { Text(lifetime(seconds)) })
                    }
                }
                session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton({ session.update(form) }, enabled = enabled && form.valid && form != initial) { Text("Сохранить") } },
        dismissButton = { TextButton(cancel, enabled = !session.saving) { Text("Отмена") } },
    )
}
