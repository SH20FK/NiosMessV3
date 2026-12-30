@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.profile

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.*
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.foundation.text.selection.SelectionContainer
import coil3.compose.AsyncImage
import ru.nios.mess.BuildConfig
import ru.nios.mess.R
import ru.nios.mess.core.network.WsSessionItemDto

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
) {
    var sheet by rememberSaveable { mutableStateOf("") }
    var kick by rememberSaveable { mutableStateOf<Long?>(null) }
    var logout by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxSize().background(colors.surface).systemBarsPadding().wrapContentWidth()
        .widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text("Настройки", Modifier.padding(start = 4.dp), style = type.headlineLargeEmphasized)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            GroupedSettingsCard(0, 2, onClick = { sheet = "devices" }) {
                Icon(Icons.Rounded.Devices, null, tint = colors.primary)
                Column(Modifier.weight(1f)) {
                    Text("Устройства", style = type.titleMedium)
                    Text(when {
                        failed -> "Не удалось обновить"
                        sessions == null -> "Загружаем…"
                        else -> "Активных сессий · ${sessions.size}"
                    }, style = type.bodyMedium, color = colors.onSurfaceVariant)
                }
                Icon(Icons.Rounded.ChevronRight, null)
            }
            GroupedSettingsCard(1, 2, onClick = { sheet = "key" }) {
                Icon(Icons.Rounded.Lock, null, tint = colors.primary)
                Text("Ключ устройства", Modifier.weight(1f), style = type.titleMedium)
                Icon(Icons.Rounded.ChevronRight, null)
            }
        }
        GroupedSettingsCard(0, 1, onClick = onAppearance) {
            Tide(palette, Modifier.size(64.dp, 56.dp).clip(RoundedCornerShape(18.dp)))
            Column(Modifier.weight(1f)) {
                Text("Оформление", style = type.titleMedium)
                Text(palette.title, style = type.bodyMedium, color = colors.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight, null)
        }
        GroupedSettingsCard(0, 1, onClick = { sheet = "about" }) {
            NiosLogoMark(Modifier.size(36.dp), colors.primary)
            Column(Modifier.weight(1f)) {
                Text("О приложении", style = type.titleMedium)
                Text("NiosMess " + BuildConfig.VERSION_NAME, style = type.bodyMedium, color = colors.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight, null)
        }
        TextButton({ logout = true }, colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
            Icon(Icons.AutoMirrored.Rounded.Logout, null)
            Text("Выйти из аккаунта", Modifier.padding(start = 10.dp))
        }
    }
    if (sheet.isNotEmpty()) ModalBottomSheet(onDismissRequest = { sheet = "" }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (sheet) {
                "devices" -> {
                    Text("Устройства", style = type.headlineSmall)
                    if (failed) Text("Не удалось обновить список")
                    if (sessions == null && !failed) LoadingIndicator()
                    if (sessions?.isEmpty() == true) Text("Нет активных сессий")
                    sessions?.forEachIndexed { index, session ->
                        GroupedSettingsCard(index, sessions.size) {
                            Column(Modifier.weight(1f)) {
                                Text(session.deviceInfo?.takeIf { it.isNotBlank() } ?: "Устройство", style = type.titleMedium)
                                session.ipAddress?.let { Text(it, style = type.bodyMedium) }
                            }
                            IconButton({ kick = session.id }) {
                                Icon(Icons.AutoMirrored.Rounded.Logout, "Завершить сессию", tint = colors.error)
                            }
                        }
                    }
                    TextButton(onRetry) { Text(if (failed) "Повторить" else "Обновить") }
                }
                "key" -> {
                    Text("Отпечаток ключа", style = type.headlineSmall)
                    SelectionContainer { Text(deviceFingerprint ?: "Ключ появится после подключения") }
                }
                "about" -> {
                    Text("Команда NiosMess", style = type.headlineSmall)
                    listOf("SH20FK" to R.drawable.developer_sh20fk, "Sanlsan" to R.drawable.developer_sanlsan)
                        .forEachIndexed { index, (name, image) ->
                            GroupedSettingsCard(index, 2) {
                                AsyncImage(image, null, Modifier.size(48.dp).clip(CircleShape))
                                Column {
                                    Text(name, style = type.titleMedium)
                                    Text("Разработчик", style = type.bodySmall)
                                }
                            }
                        }
                }
            }
        }
    }
    if (logout || kick != null) {
        val cancel = { logout = false; kick = null }
        AlertDialog(onDismissRequest = cancel,
            title = { Text(if (logout) "Выйти из NiosMess?" else "Завершить сессию?") },
            text = { Text(if (logout) "На этом устройстве будут удалены сохранённые чаты и локальные ключи."
                else "На выбранном устройстве потребуется снова войти в аккаунт.") },
            confirmButton = {
                TextButton({
                    if (logout) onLogout() else kick?.let(onKick)
                    cancel()
                }) { Text(if (logout) "Выйти" else "Завершить", color = colors.error) }
            },
            dismissButton = { TextButton(cancel) { Text("Отмена") } },
        )
    }
}
