@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
package ru.nios.mess.ui.chats

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.hilt.navigation.compose.hiltViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import ru.nios.mess.core.crypto.ChatDraft
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.data.ScheduleAttempt
import ru.nios.mess.core.data.ScheduledItem
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
internal class ScheduleViewModel @Inject constructor(val repository: MessengerRepository) : ViewModel()

@Composable
internal fun ScheduleSheet(chat: Long, owner: Long, draft: ChatDraft, close: () -> Unit, sent: () -> Unit) {
    val repo = hiltViewModel<ScheduleViewModel>().repository
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val format = remember(zone) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone) }
    var jobs by remember { mutableStateOf<List<ScheduledItem>?>(null) }
    var attempt by remember { mutableStateOf<ScheduleAttempt?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<ScheduledItem?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val text = withExcerpt(draft.text.trim(), draft.excerpt)
    LaunchedEffect(chat, revision) {
        repo.scheduled(chat).onSuccess { jobs = it }.onFailure { error = "Не удалось обновить список" }
    }
    fun change(item: ScheduledItem, date: Instant?) {
        if (busy) return
        busy = true
        scope.launch {
            error = null
            try {
                repo.changeSchedule(item, date).onSuccess { revision++ }
                    .onFailure { error = "Не удалось изменить задание" }
            } finally { busy = false }
        }
    }
    fun choose(item: ScheduledItem?) {
        val initial = (item?.due ?: Instant.now().plusSeconds(3600)).atZone(zone)
        DatePickerDialog(context, { _, y, m, d ->
            TimePickerDialog(context, { _, h, minute ->
                val date = LocalDateTime.of(y, m + 1, d, h, minute).atZone(zone).toInstant()
                if (date.isBefore(Instant.now().plusSeconds(6)) || date.isAfter(Instant.now().plusSeconds(366L * 86400))) {
                    error = "Выберите будущее время в пределах года"
                } else {
                    error = null
                    if (item != null) change(item, date)
                    else attempt = ScheduleAttempt(owner, chat, date)
                }
            }, initial.hour, initial.minute, true).show()
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    ModalBottomSheet(onDismissRequest = { if (!busy) close() }) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text("Отложенные сообщения", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(zone.id, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (draft.text.isNotBlank()) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    val selected = attempt
                    FilledTonalButton({ choose(null) }, enabled = !busy) {
                        Text(selected?.let { format.format(it.due) } ?: "Выбрать дату и время")
                    }
                    if (selected != null) Button({
                        busy = true
                        scope.launch {
                            try {
                                repo.schedule(chat, text, draft.replyId, selected).onSuccess { sent() }.onFailure {
                                    error = "Нет подтверждения. Сверьте список перед изменением даты."
                                    revision++
                                }
                            } finally { busy = false }
                        }
                    }, enabled = !busy) { Text("Запланировать") }
                }
            } else item {
                Text("Для новой отправки сначала введите текст в чате.")
            }
            error?.let { reason -> item {
                Text(reason, color = MaterialTheme.colorScheme.error)
                TextButton({ error = null; revision++ }, enabled = !busy) { Text("Обновить список") }
            } }
            if (busy || (jobs == null && error == null)) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (jobs?.isEmpty() == true) item { Text("Нет запланированных сообщений") }
            items(jobs.orEmpty(), key = { it.id }) { job ->
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(format.format(job.due), style = MaterialTheme.typography.titleMedium)
                        if (job.failed) Text("Не отправлено", color = MaterialTheme.colorScheme.error)
                        Text(job.label, maxLines = 3)
                        FlowRow {
                            TextButton({ choose(job) }, enabled = !busy) { Text("Перенести") }
                            TextButton({ remove = job }, enabled = !busy) { Text("Отменить отправку") }
                        }
                    }
                }
            }
        }
    }
    remove?.let { item ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Отменить отправку?") },
            text = { Text(format.format(item.due)) },
            confirmButton = { TextButton({ remove = null; change(item, null) }) { Text("Отменить отправку") } },
            dismissButton = { TextButton({ remove = null }) { Text("Оставить") } })
    }
}
