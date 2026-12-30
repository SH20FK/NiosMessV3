@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.lock

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.ExpressivePrimaryButton
import ru.nios.mess.core.designsystem.GroupedSettingsCard
import ru.nios.mess.core.designsystem.NiosSectionContainer

@Composable
fun LockSettings(owner: Long) {
    val controls = LocalLockControls.current?.takeIf { it.owner == owner } ?: return
    val enabled = controls.timeout != LockTimeout.Off
    var choosing by rememberSaveable(owner) { mutableStateOf(false) }
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    NiosSectionContainer("Блокировка приложения") {
        GroupedSettingsCard(0, if (enabled) 2 else 1,
            Modifier.toggleable(enabled, enabled = !controls.busy, role = Role.Switch) {
                controls.change(if (it) LockTimeout.Immediately else LockTimeout.Off)
            }) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Проверять при входе", style = type.titleMedium)
                Text("Для этого аккаунта на устройстве. Android запросит разблокировку экрана. Снимки экрана будут запрещены.",
                    style = type.bodyMedium, color = colors.onSurfaceVariant)
            }
            Switch(enabled, onCheckedChange = null, enabled = !controls.busy)
        }
        if (enabled) {
            GroupedSettingsCard(1, 2, onClick = if (controls.busy) null else ({ choosing = true })) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("После сворачивания", style = type.titleMedium)
                    Text(controls.timeout.label, style = type.bodyMedium, color = colors.primary)
                }
            }
        }
        LockError(controls.error, controls.securitySettings)
    }
    if (choosing && enabled) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Когда блокировать?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    for (option in LockTimeout.entries) {
                        if (option == LockTimeout.Off) continue
                        val selected = option == controls.timeout
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(selected, role = Role.RadioButton) {
                                choosing = false
                                if (!selected) controls.change(option)
                            },
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, onClick = null)
                            Text(option.label, style = type.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ choosing = false }) { Text("Отмена") } },
        )
    }
}

@Composable
internal fun LockedScreen(
    loading: Boolean,
    readFailed: Boolean,
    busy: Boolean,
    error: String?,
    securitySettings: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Box(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.primaryContainer) {
                    Icon(Icons.Rounded.Lock, null, Modifier.padding(20.dp).size(40.dp))
                }
                Text(if (loading && !readFailed) "Проверяем настройки…" else "NiosMess заблокирован",
                    style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                if (readFailed) {
                    LockError("Не удалось прочитать настройки блокировки. Доступ к чатам закрыт.", null)
                    ExpressivePrimaryButton("Повторить", onClick)
                } else if (!loading) {
                    Text("Подтвердите личность на этом устройстве, чтобы открыть чаты.",
                        color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                    LockError(error, securitySettings)
                    ExpressivePrimaryButton("Разблокировать", onClick, enabled = !busy)
                }
            }
        }
    }
}

@Composable
private fun LockError(error: String?, securitySettings: (() -> Unit)?) {
    if (error == null) return
    Text(error, Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    if (securitySettings != null) {
        FilledTonalButton(securitySettings, modifier = Modifier.heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
            Text("Безопасность Android")
        }
    }
}
