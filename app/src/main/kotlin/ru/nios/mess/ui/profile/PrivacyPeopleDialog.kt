package ru.nios.mess.ui.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.nios.mess.core.designsystem.GroupedSettingsCard
import ru.nios.mess.core.designsystem.NiosEntityKind
import ru.nios.mess.core.designsystem.ShapeMorphAvatar
import ru.nios.mess.core.designsystem.rememberReducedMotion
import ru.nios.mess.core.network.PrivacyRuleDto

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PrivacyPeopleDialog(
    vm: PrivacyViewModel,
    owner: Long,
    mode: PrivacyList,
    close: () -> Unit,
    rule: PrivacyRuleDto? = null,
    update: (PrivacyRuleDto) -> Unit = {},
) {
    val blocking = mode == PrivacyList.Blocked
    val scope = rememberCoroutineScope()
    val cache = remember { mutableStateMapOf<Long, PrivacyPerson>() }
    var blocked by remember { mutableStateOf<List<PrivacyPerson>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<PrivacyPerson?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim().removePrefix("@").trim()
    val searching = query.isNotBlank()
    var hits by remember(term, attempt) { mutableStateOf<List<PrivacyPerson>?>(null) }
    var searchFailed by remember(term, attempt) { mutableStateOf(false) }
    val ids = when (mode) {
        PrivacyList.Always -> requireNotNull(rule).alwaysAllow
        PrivacyList.Never -> requireNotNull(rule).neverAllow
        PrivacyList.Blocked -> blocked.orEmpty().map { it.id }
    }
    val opposite = if (mode == PrivacyList.Always) PrivacyList.Never else PrivacyList.Always
    val otherIds = if (mode == PrivacyList.Always) rule?.neverAllow.orEmpty() else rule?.alwaysAllow.orEmpty()
    val full = !blocking && ids.size >= ExceptionLimit

    LaunchedEffect(attempt) {
        if (blocking) {
            loadFailed = false
            vm.blocked(owner).onSuccess { blocked = it }.onFailure { loadFailed = true }
        }
    }
    LaunchedEffect(term, attempt) {
        if (term.length < 2) return@LaunchedEffect
        delay(300)
        vm.search(owner, term).onSuccess { results ->
            hits = results.filter { !blocking || it.canBlock(owner) }
        }.onFailure { searchFailed = true }
    }
    val people = when {
        searching -> hits.orEmpty().filterNot { it.id in ids }
        blocking -> blocked.orEmpty()
        else -> ids.distinct().map { cache[it] ?: PrivacyPerson(it) }
    }
    val failed = loadFailed || (searching && searchFailed)
    val status = when {
        loadFailed -> "Не удалось загрузить список. Проверьте подключение."
        blocking && blocked == null -> "Загружаем список…"
        searching && term.length < 2 -> "Введите хотя бы два символа."
        searching && searchFailed -> "Поиск недоступен. Проверьте подключение."
        searching && hits == null -> "Ищем…"
        searching && people.isEmpty() -> "Нет новых совпадений."
        people.isEmpty() && blocking -> "Вы никого не заблокировали."
        people.isEmpty() -> "Исключений пока нет. Найдите человека по имени или @нику."
        else -> null
    }

    Dialog(onDismissRequest = { if (!busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        val colors = MaterialTheme.colorScheme
        val reduced = rememberReducedMotion()
        val placement = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntOffset>()
        val scroll = rememberLazyListState()
        val showAvatar = LocalDensity.current.fontScale < 1.6f
        Surface(Modifier.imePadding().padding(12.dp).widthIn(max = 600.dp).fillMaxWidth().fillMaxHeight(.92f),
            shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainer) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(mode.title, Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLargeEmphasized)
                    IconButton(onClick = close, enabled = !busy) { Icon(Icons.Rounded.Close, "Закрыть список") }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll,
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    item("search") {
                        TextField(value = query, onValueChange = {
                            query = it.take(128)
                            message = null
                        }, singleLine = true, enabled = !busy && (!blocking || blocked != null),
                            label = { Text("Имя или @ник") },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            leadingIcon = { Icon(Icons.Rounded.Search, null) },
                            trailingIcon = {
                                if (query.isNotEmpty()) IconButton(onClick = { query = "" }, enabled = !busy) {
                                    Icon(Icons.Rounded.Close, "Очистить поиск")
                                }
                            }, shape = MaterialTheme.shapes.extraLarge,
                            colors = TextFieldDefaults.colors(
                                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            ))
                    }
                    item("info") {
                        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
                            if (!blocking) Text(
                                if (full) "В списке уже 500 человек. Удалите кого-нибудь, чтобы добавить другого."
                                else "Выбрано · ${ids.size} из 500. Сохраните изменения в правиле.",
                                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            if (busy) Text("Обновляем список…")
                            message?.let { Text(it, color = colors.error) }
                            status?.let { Text(it, color = if (failed) colors.error else colors.onSurfaceVariant) }
                            if (failed) TextButton(onClick = { attempt++ }) { Text("Повторить") }
                        }
                    }
                    if (status == null) itemsIndexed(people, key = { _, person -> person.id }) { index, person ->
                        if (!blocking && !searching && person.id > 0 && person.id != owner && person.id !in cache) {
                            LaunchedEffect(person.id) {
                                cache[person.id] = vm.lookup(owner, person.id).getOrDefault(person)
                            }
                        }
                        val action = when {
                            blocking && searching -> "Заблокировать"
                            blocking -> "Разблокировать"
                            searching && person.id in otherIds -> "Перенести из «${opposite.title}»"
                            searching -> "Добавить"
                            else -> "Перенести или удалить"
                        }
                        GroupedSettingsCard(index, people.size,
                            modifier = if (reduced) Modifier else Modifier.animateItem(placementSpec = placement),
                            color = colors.surfaceContainerLow,
                            onClick = if (busy || (searching && full)) null else ({
                                focus.clearFocus()
                                message = null
                                if (blocking || !searching) selected = person
                                else {
                                    cache[person.id] = person
                                    update(requireNotNull(rule).withException(person.id, mode))
                                    query = ""
                                }
                            })) {
                            if (showAvatar) ShapeMorphAvatar(person.label, person.avatar, NiosEntityKind.DIRECT, size = 40.dp)
                            Column(Modifier.weight(1f)) {
                                Text(person.label, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                if (person.username.isNotBlank() && person.name.isNotBlank()) {
                                    Text("@${person.username}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                }
                                Text(action, color = colors.primary, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
    }

    selected?.let { person ->
        val remove = person.id in ids
        val verb = if (remove) "Разблокировать" else "Заблокировать"
        AlertDialog(onDismissRequest = { selected = null },
            title = { Text(if (blocking) "$verb пользователя?" else person.label) },
            text = {
                if (blocking) {
                    val identity = person.username.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "ID ${person.id}"
                    Text(if (remove) "Вы снимете свою блокировку с $identity. Встречная блокировка сохранится."
                    else "Вы и $identity больше не сможете обмениваться сообщениями.")
                } else Column {
                    Text("Сейчас в списке «${mode.title}».")
                    TextButton(enabled = otherIds.size < ExceptionLimit && person.id > 0 && person.id != owner, onClick = {
                        update(requireNotNull(rule).withException(person.id, opposite))
                        selected = null
                    }) { Text("Перенести в «${opposite.title}»") }
                }
            },
            dismissButton = { TextButton({ selected = null }) { Text("Отмена") } },
            confirmButton = {
                TextButton(onClick = {
                    selected = null
                    if (!blocking) {
                        update(requireNotNull(rule).withException(person.id, null))
                    } else {
                        busy = true
                        scope.launch {
                            vm.changeBlock(owner, person, !remove).onSuccess {
                                blocked = if (remove) blocked.orEmpty().filterNot { it.id == person.id }
                                    else listOf(person) + blocked.orEmpty()
                                query = ""
                            }.onFailure {
                                message = "Не удалось подтвердить изменение. Обновите список."
                                attempt++
                            }
                            busy = false
                        }
                    }
                }) { Text(if (blocking) verb else "Удалить из списка") }
            })
    }
}
