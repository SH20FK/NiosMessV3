@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.profile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nios.mess.BuildConfig
import ru.nios.mess.R
import ru.nios.mess.core.designsystem.*
import ru.nios.mess.core.network.WsSessionItemDto
import ru.nios.mess.ui.chats.messageInstant
import ru.nios.mess.update.UpdateCard
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class Panel { Devices, Key, About, Storage, Privacy }

@Composable
fun SettingsScreen(
    sessions: List<WsSessionItemDto>?,
    deviceFingerprint: String?,
    failed: Boolean,
    palette: Palette,
    onRetry: () -> Unit,
    onAppearance: () -> Unit,
    onKick: (Long) -> Unit,
    onLogout: () -> Unit,
    keyTransfer: @Composable () -> Unit = {},
) {
    var sheet by rememberSaveable { mutableStateOf<Panel?>(null) }
    var kick by rememberSaveable { mutableStateOf<Long?>(null) }
    var logout by rememberSaveable { mutableStateOf(false) }
    val close = { sheet = null }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current

    ProfileLayout("Настройки", leading = {
        AppearanceBanner(palette, onAppearance)
        NiosSectionContainer("Безопасность") {
            ProfileRow(0, 3, Icons.Rounded.AdminPanelSettings, "Приватность",
                "Видимость профиля и общение") { sheet = Panel.Privacy }
            ProfileRow(1, 3, Icons.Rounded.Devices, "Устройства", when {
                failed -> "Не удалось обновить"
                sessions == null -> "Загружаем…"
                else -> "Активных сессий · ${sessions.size}"
            }) { sheet = Panel.Devices }
            ProfileRow(2, 3, Icons.Rounded.Fingerprint, "Ключ устройства",
                if (deviceFingerprint == null) "Ожидаем подключения" else "Посмотреть отпечаток") {
                sheet = Panel.Key
            }
        }
        keyTransfer()
    }, trailing = {
        NiosSectionContainer("Приложение") {
            ProfileRow(0, 2, Icons.Rounded.Storage, "Память", "Кеш изображений") { sheet = Panel.Storage }
            ProfileRow(1, 2, Icons.Rounded.Info, "О приложении", "NiosMess " + BuildConfig.VERSION_NAME) {
                sheet = Panel.About
            }
        }
        UpdateCard()
        TextButton({ logout = true }, modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
            Icon(Icons.AutoMirrored.Rounded.Logout, null)
            Text("Выйти из аккаунта", Modifier.padding(start = 12.dp))
        }
    })

    when (sheet) {
        Panel.Privacy -> PrivacySheet(close)
        Panel.Devices -> DeviceList(sessions, failed, onRetry, { kick = it }, close)
        Panel.Storage -> StorageSheet(close)
        Panel.About -> AboutSheet(close)
        Panel.Key -> ProfileModal("Отпечаток ключа", close) {
            if (deviceFingerprint.isNullOrBlank()) {
                Text("Ключ появится после подключения.")
                FilledTonalButton(onRetry) { Text("Обновить") }
            } else {
                Text("По отпечатку можно сверить ключи на двух устройствах.")
                Surface(color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.large) {
                    SelectionContainer {
                        Text(deviceFingerprint, Modifier.fillMaxWidth().padding(16.dp), fontFamily = FontFamily.Monospace)
                    }
                }
                FilledTonalButton({ context.copyLabel("Отпечаток ключа", deviceFingerprint) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(20.dp))
                    Text("Скопировать", Modifier.padding(start = 8.dp))
                }
            }
        }
        null -> Unit
    }

    val device = sessions?.find { it.id == kick && !it.isCurrent }
    if (logout || device != null) {
        fun cancel() {
            logout = false
            kick = null
        }
        AlertDialog(onDismissRequest = ::cancel,
            title = { Text(if (logout) "Выйти из NiosMess?" else "Завершить сессию?") },
            text = {
                if (logout) {
                    Text("На устройстве будут удалены сохранённые чаты и локальные ключи. Сначала перенесите ключи переписки, если хотите сохранить доступ к сообщениям.")
                } else if (device != null) {
                    val label = device.deviceInfo?.takeIf { it.isNotBlank() } ?: "Сессия №${device.id}"
                    val warning = if (sessions.orEmpty().none { it.isCurrent })
                        "\n\nЭто может быть текущая сессия. Сначала сохраните доступ к ключам переписки на другом устройстве."
                    else ""
                    Text("На устройстве «$label» потребуется снова войти в аккаунт.$warning")
                }
            },
            confirmButton = {
                TextButton({
                    if (logout) onLogout() else device?.let { onKick(it.id) }
                    cancel()
                    close()
                }) { Text(if (logout) "Выйти" else "Завершить", color = colors.error) }
            },
            dismissButton = { TextButton(::cancel) { Text("Отмена") } },
        )
    }
}

@Composable
private fun AppearanceBanner(palette: Palette, onAppearance: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val mode = if (colors.surface.luminance() < .4f) "Тёмная" else "Светлая"
    val large = LocalDensity.current.fontScale > 1.3f
    Surface(onAppearance, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!large) {
                Box(Modifier.size(88.dp, 80.dp).clip(MaterialTheme.shapes.large)) {
                    NiosMesh(palette, Modifier.matchParentSize())
                    Box(Modifier.align(Alignment.TopStart).padding(10.dp, 16.dp)
                        .size(44.dp, 20.dp).background(colors.surfaceContainerLowest, CircleShape))
                    Box(Modifier.align(Alignment.BottomEnd).padding(10.dp, 16.dp)
                        .size(32.dp, 20.dp).background(colors.primaryContainer, CircleShape))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Оформление", style = type.titleLargeEmphasized)
                Text("${palette.title} · $mode", style = type.bodyMedium)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
        }
    }
}

@Composable
private fun DeviceList(
    sessions: List<WsSessionItemDto>?,
    failed: Boolean,
    onRetry: () -> Unit,
    onKick: (Long) -> Unit,
    close: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val formatter = remember { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault()) }
    val devices = remember(sessions) {
        sessions.orEmpty().sortedWith(compareByDescending<WsSessionItemDto> { it.isCurrent }
            .thenByDescending { it.lastActive ?: it.createdAt })
    }
    ProfileModal("Устройства", close) {
        when {
            failed -> Text("Не удалось обновить список.", color = colors.error)
            sessions == null -> if (rememberReducedMotion()) Text("Загружаем…") else LoadingIndicator()
            sessions.isEmpty() -> Text("Нет активных сессий")
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            devices.forEachIndexed { index, session ->
                key(session.id) {
                    val device = session.deviceInfo?.takeIf { it.isNotBlank() } ?: "Сессия №${session.id}"
                    GroupedSettingsCard(index, devices.size) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (session.isCurrent) Text("Это устройство", color = colors.primary, style = type.labelLarge)
                            Text(device, style = type.titleMedium)
                            session.ipAddress?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = colors.onSurfaceVariant, style = type.bodyMedium)
                            }
                            val last = session.lastActive?.takeIf { it.isNotBlank() }
                            messageInstant(last ?: session.createdAt)?.let {
                                val label = if (last == null) "Вход" else "Активность"
                                Text("$label · ${formatter.format(it)}", color = colors.onSurfaceVariant, style = type.bodySmall)
                            }
                        }
                        if (!session.isCurrent) IconButton({ onKick(session.id) }) {
                            Icon(Icons.AutoMirrored.Rounded.Logout, "Завершить сессию на устройстве $device", tint = colors.error)
                        }
                    }
                }
            }
        }
        FilledTonalButton(onRetry, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (failed) "Повторить" else "Обновить список")
        }
    }
}

@Composable
private fun StorageSheet(close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bytes by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    fun refresh(clear: Boolean = false) {
        busy = true
        failed = false
        scope.launch {
            try {
                bytes = withContext(Dispatchers.IO) {
                    val disk = SingletonImageLoader.get(context).diskCache
                    if (clear) disk?.clear()
                    disk?.size ?: 0L
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    ProfileModal("Кеш изображений", close) {
        Text(bytes?.let { Formatter.formatFileSize(context, it) } ?: "…", style = MaterialTheme.typography.displaySmallEmphasized,
            color = MaterialTheme.colorScheme.primary)
        Text("Здесь хранятся временные копии картинок. После очистки они загрузятся заново. Чаты и ключи останутся на устройстве.")
        if (failed) Text("Не удалось открыть кеш.", color = MaterialTheme.colorScheme.error)
        FilledTonalButton({ if (failed) refresh() else confirm = true },
            enabled = !busy && (failed || (bytes ?: 0) > 0),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(when {
                failed -> "Повторить"
                busy -> "Подождите…"
                bytes == 0L -> "Кеш пуст"
                else -> "Очистить кеш"
            })
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Очистить кеш изображений?") },
        confirmButton = { TextButton({ confirm = false; refresh(clear = true) }) { Text("Очистить") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } })
}

@Composable
private fun AboutSheet(close: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    fun openSite(link: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
        }
    }
    ProfileModal("О приложении", close) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            NiosLogoMark(Modifier.size(72.dp), colors.primary)
            Text("NiosMess", style = MaterialTheme.typography.headlineMediumEmphasized)
            Text(BuildConfig.VERSION_NAME, color = colors.onSurfaceVariant)
        }
        NiosSectionContainer("Команда") {
            listOf("SH20FK" to R.drawable.developer_sh20fk, "Sanlsan" to R.drawable.developer_sanlsan)
                .forEachIndexed { index, (name, image) ->
                    GroupedSettingsCard(index, 2) {
                        AsyncImage(image, null, Modifier.size(48.dp).clip(CircleShape))
                        Column {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            Text("Разработчик", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                    }
                }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ProfileRow(0, 2, Icons.Rounded.Language, "Сайт NiosMess", action = Icons.AutoMirrored.Rounded.OpenInNew) {
                openSite("https://ni-os.ru")
            }
            ProfileRow(1, 2, Icons.Rounded.Code, "Код на GitHub", action = Icons.AutoMirrored.Rounded.OpenInNew) {
                openSite("https://github.com/SH20FK/NiosMessV3")
            }
        }
    }
}
