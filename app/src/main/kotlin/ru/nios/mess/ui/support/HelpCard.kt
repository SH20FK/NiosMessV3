@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.support

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ru.nios.mess.core.designsystem.NiosSectionContainer
import ru.nios.mess.core.designsystem.rememberReducedMotion
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.ui.profile.ProfileRow

@Composable
fun HelpCard() {
    var open by rememberSaveable { mutableStateOf(false) }
    ProfileRow(0, 1, Icons.Rounded.SupportAgent, "Поддержка", "Мои заявки и документы") { open = true }
    if (open) HelpSheet { open = false }
}

@Composable
private fun HelpSheet(close: () -> Unit) {
    val vm: SupportViewModel = hiltViewModel(LocalActivity.current as ComponentActivity)
    val owner = rememberSaveable { mutableStateOf(vm.owner) }.value
    val connection by vm.connection.collectAsStateWithLifecycle()
    if (owner == null || owner <= 0 || vm.owner != owner || connection is WsConnectionState.AuthRequired) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val online = connection == WsConnectionState.Connected
    val scope = rememberCoroutineScope()
    var tickets by remember { mutableStateOf<List<SupportTicket>?>(null) }
    var selected by remember { mutableStateOf<SupportTicket?>(null) }
    var creating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var subject by remember { mutableStateOf("") }
    var copyright by remember { mutableStateOf(false) }
    val drafts = remember { mutableStateMapOf<Long, String>() }
    val current = selected
    val composing = creating || current != null
    val draftKey = current?.id ?: 0L
    val body = drafts[draftKey].orEmpty()
    val listState = rememberLazyListState()
    val threadState = rememberLazyListState()
    val scroll = if (composing) threadState else listState
    val reduced = rememberReducedMotion()

    fun replace(ticket: SupportTicket) {
        selected = ticket
        tickets = (tickets.orEmpty().filterNot { it.id == ticket.id } + ticket)
            .sortedByDescending { it.id }.take(50)
    }

    fun refresh(ticket: SupportTicket?) {
        if (sending || loading || !online) return
        error = null
        loading = true
        scope.launch {
            if (ticket == null) {
                vm.list(owner).onSuccess { tickets = it }.onFailure {
                    error = "Не удалось обновить список заявок."
                }
            } else {
                vm.details(owner, ticket).onSuccess { replace(it) }.onFailure {
                    error = "Переписка недоступна. Показываем данные из списка заявок."
                }
            }
            loading = false
        }
    }

    fun send() {
        if (sending || loading || !online || selected != current || (!creating && current == null)) return
        val title = subject
        val claim = copyright
        sending = true
        confirmation = null
        error = null
        scope.launch {
            val result = if (current == null) vm.create(owner, title, body, claim)
                else vm.reply(owner, current, body)
            result.onSuccess {
                drafts.remove(draftKey)
                if (current == null) {
                    subject = ""
                    copyright = false
                    creating = false
                }
                replace(it)
                confirmation = if (current == null) "Заявка №${it.id} создана" else "Ответ отправлен"
            }.onFailure {
                error = "Сервер не подтвердил отправку. Обновите заявку или список перед повторной отправкой."
            }
            sending = false
        }
    }

    LaunchedEffect(online) { if (online && !composing && tickets == null) refresh(null) }
    LaunchedEffect(composing, current?.id) { if (composing) threadState.scrollToItem(0) }
    val canClose by rememberUpdatedState(!sending)
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || canClose })
    ModalBottomSheet(onDismissRequest = { if (!sending) close() }, sheetState = sheet) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (composing) IconButton(enabled = !sending && !loading, onClick = {
                selected = null
                creating = false
                confirmation = null
                error = null
            }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "К списку заявок") }
            Text(when {
                creating -> "Новая заявка"
                current != null -> "Заявка №${current.id}"
                else -> "Поддержка"
            }, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)
            if (!creating) IconButton(enabled = online && !sending && !loading,
                onClick = { refresh(current) }) { Icon(Icons.Rounded.Refresh, "Обновить") }
            IconButton(enabled = !sending, onClick = close) { Icon(Icons.Rounded.Close, "Закрыть") }
        }
        if (!online) Text("Нет соединения с сервером", Modifier.padding(horizontal = 20.dp))
        if (loading || sending) {
            if (reduced) Text(if (sending) "Отправляем…" else "Загружаем…", Modifier.padding(horizontal = 20.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        error?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
        confirmation?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.primary) }
        LazyColumn(Modifier.fillMaxWidth().imePadding(), state = scroll,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!composing) {
                item {
                    Button(onClick = { creating = true; error = null }, enabled = !loading,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shapes = ButtonDefaults.shapes()) {
                        Text(if (subject.isBlank() && body.isBlank()) "Создать заявку" else "Продолжить заявку")
                    }
                }
                item { Documents() }
                item { Text("Последние заявки", style = MaterialTheme.typography.titleMediumEmphasized) }
                val rows = tickets.orEmpty()
                if (tickets != null && rows.isEmpty()) item { Text("У вас пока нет заявок.") }
                itemsIndexed(rows, key = { _, ticket -> ticket.id }) { index, ticket ->
                    ProfileRow(index, rows.size, Icons.Rounded.Forum, ticket.subject,
                        "№${ticket.id} · ${ticket.label}") {
                        if (!loading) {
                            selected = ticket
                            error = null
                            refresh(ticket)
                        }
                    }
                }
            } else {
                if (creating) item {
                    Column {
                        FilterChip(selected = copyright, enabled = !sending, onClick = { copyright = !copyright },
                            label = { Text("Нарушение авторских прав") },
                            leadingIcon = if (copyright) ({ Icon(Icons.Rounded.Check, null) }) else null)
                        TextField(subject, { if (it.length <= SubjectLimit) subject = it },
                            Modifier.fillMaxWidth(), enabled = !sending, singleLine = true,
                            label = { Text("Тема") }, supportingText = { Text("${subject.length} / $SubjectLimit") })
                    }
                }
                if (current != null) {
                    item {
                        Text(current.subject, style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(current.label, color = MaterialTheme.colorScheme.primary)
                    }
                    if (current.body.isNotBlank() && current.messages.firstOrNull() != TicketMessage(false, current.body)) {
                        item { Message(TicketMessage(false, current.body)) }
                    }
                    itemsIndexed(current.messages) { _, message -> Message(message) }
                    if (current.resolution.isNotBlank() && current.messages.none { it.fromSupport && it.body == current.resolution }) {
                        item { Message(TicketMessage(true, current.resolution)) }
                    }
                }
                if (current?.closed != true || body.isNotBlank()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextField(body, { if (it.length <= MessageLimit) drafts[draftKey] = it },
                            Modifier.fillMaxWidth(), enabled = !sending, minLines = 3, maxLines = 8,
                            label = { Text(if (creating) "Опишите проблему" else "Ваш ответ") },
                            supportingText = { Text("${body.length} / $MessageLimit") })
                        Text("Не указывайте пароли и коды входа. Приложение не прикрепляет логи или переписку.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { send() }, enabled = online && !sending && !loading && body.isNotBlank() &&
                            current?.closed != true && (!creating || subject.isNotBlank()),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shapes = ButtonDefaults.shapes()) {
                            Text(if (creating) "Отправить заявку" else "Отправить ответ")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(message: TicketMessage) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large,
        color = if (message.fromSupport) colors.secondaryContainer else colors.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (message.fromSupport) "Поддержка" else "Вы", style = MaterialTheme.typography.labelLarge)
            SelectionContainer { Text(message.body) }
        }
    }
}

private val documents = listOf(
    "Политика конфиденциальности" to "https://ni-os.ru/legal/privacy",
    "Условия использования" to "https://ni-os.ru/legal/terms",
    "Согласие на обработку данных" to "https://ni-os.ru/legal/consent",
)

@Composable
private fun Documents() {
    val handler = LocalUriHandler.current
    val context = LocalContext.current
    NiosSectionContainer("Документы NiosMess") {
        documents.forEachIndexed { index, (title, url) ->
            ProfileRow(index, documents.size, Icons.Rounded.Description, title,
                action = Icons.AutoMirrored.Rounded.OpenInNew) {
                runCatching { handler.openUri(url) }.onFailure {
                    Toast.makeText(context, "Не удалось открыть документ", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
