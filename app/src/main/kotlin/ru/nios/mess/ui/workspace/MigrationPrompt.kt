package ru.nios.mess.ui.workspace

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import ru.nios.mess.core.network.WsUserSummaryDto
import ru.nios.mess.ui.chats.WorkspaceViewModel
import ru.nios.mess.ui.keys.KeyTransferDialog
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun MigrationPrompt(
    viewModel: WorkspaceViewModel,
    me: WsUserSummaryDto?,
    owner: Long,
    connected: Boolean,
    inSettings: Boolean,
) {
    var checking by rememberSaveable(owner) { mutableStateOf(true) }
    var transfer by remember(owner) { mutableStateOf(false) }
    var dismissed by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var busy by remember(owner) { mutableStateOf(false) }
    var failed by remember(owner) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val deletion = me?.takeIf { it.id == owner && it.pendingDeletion }
    val stamp = deletion?.deletionAt.orEmpty()
    var settingsDismissed by remember(owner, inSettings, stamp) { mutableStateOf(false) }
    val warning = deletion != null && (dismissed != stamp || (inSettings && !settingsDismissed))
    LaunchedEffect(connected, checking, me?.id, warning) {
        if (connected && checking && me?.id == owner && !warning) {
            transfer = runCatching { viewModel.keyTransfer.needsTransfer() }.getOrNull() ?: return@LaunchedEffect
            checking = false
        }
    }
    if (warning) {
        val date = remember(stamp) {
            runCatching { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withZone(ZoneId.systemDefault()).format(java.time.Instant.parse(stamp)) }.getOrNull()
        }
        fun later() {
            if (busy) return
            dismissed = stamp
            settingsDismissed = true
        }
        AlertDialog(onDismissRequest = ::later,
            title = { Text("Запланировано удаление аккаунта") },
            text = {
                Text(when {
                    failed -> "Не удалось подтвердить отмену. Проверьте подключение и повторите."
                    date != null -> "Аккаунт будет удалён $date. Вход в приложение не отменяет удаление."
                    else -> "Для сохранения аккаунта и переписки отмените удаление."
                })
            },
            confirmButton = {
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try { failed = !viewModel.cancelDeletion() } finally { busy = false }
                    }
                }) { Text(if (busy) "Проверяем…" else "Отменить удаление") }
            },
            dismissButton = { TextButton(::later, enabled = !busy) { Text("Позже") } })
    } else if (!checking && !transfer && !inSettings) {
        ru.nios.mess.ui.profile.NotificationPrompt(viewModel.push, owner)
    } else if (transfer) {
        KeyTransferDialog(viewModel.keyTransfer, { transfer = false }) {
            viewModel.refreshChats()
            viewModel.loadSettings()
        }
    }
}
