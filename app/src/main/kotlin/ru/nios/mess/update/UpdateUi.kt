package ru.nios.mess.update

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import ru.nios.mess.BuildConfig
import ru.nios.mess.core.designsystem.GroupedSettingsCard

@Composable
private fun updates(): UpdateViewModel =
    viewModel(viewModelStoreOwner = LocalActivity.current as ComponentActivity)

@Composable
internal fun UpdateHost() {
    val updater = updates()
    val state = updater.state.collectAsStateWithLifecycle().value
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(updater, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (!BuildConfig.DEBUG) updater.check()
                delay(CHECK_INTERVAL)
            }
        }
    }
    val release = state.release ?: return
    if (!state.dialog) return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = updater::dismiss,
        icon = { Icon(Icons.Rounded.SystemUpdate, null) },
        title = { Text("NiosMess " + release.tag) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Сейчас установлена версия ${BuildConfig.VERSION_NAME}.")
                when {
                    state.checking -> Text("Проверяем GitHub…")
                    state.installing -> Text("Готовим установку…")
                    state.cancelling -> Text("Отменяем загрузку…")
                    BuildConfig.DEBUG -> Text("Это отладочная сборка. Обновления доступны в релизной версии.")
                    state.progress != null -> {
                        LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                        Text(if (state.progress == 100) "Проверяем APK…" else "Загрузка · ${state.progress}%")
                        Text("Если выбрать «Позже», загрузка продолжится.", style = MaterialTheme.typography.bodySmall)
                    }
                    state.ready -> Text("Подпись проверена. Подтвердите обновление в Android.")
                    else -> Text("Обновление с GitHub · ${(release.apk.size + 1048575) / 1048576} МБ")
                }
                state.note?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = {
            if (state.progress != null && !state.cancelling) {
                FilledTonalButton(onClick = updater::cancelDownload) { Text("Отменить") }
            } else if (!BuildConfig.DEBUG && !state.busy) {
                Button(onClick = {
                    if (state.ready) updater.install { context.startActivity(it) } else updater.download()
                }) {
                    Text(when {
                        state.ready -> "Установить"
                        state.retry -> "Повторить"
                        else -> "Скачать"
                    })
                }
            }
        },
        dismissButton = { TextButton(updater::dismiss) { Text(if (BuildConfig.DEBUG) "Закрыть" else "Позже") } },
    )
}

@Composable
internal fun UpdateCard() {
    val updater = updates()
    val state = updater.state.collectAsStateWithLifecycle().value
    GroupedSettingsCard(0, 1, onClick = { updater.check(manual = true) }) {
        Icon(Icons.Rounded.SystemUpdate, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text("Обновления", style = MaterialTheme.typography.titleMedium)
            Text(when {
                state.checking -> "Проверяем GitHub…"
                state.cancelling -> "Отменяем загрузку…"
                state.installing -> "Готовим установку…"
                state.ready -> "Готово к установке"
                state.progress == 100 -> "Проверяем APK…"
                state.progress != null -> "Загружено ${state.progress}%"
                state.release != null -> "Доступна версия ${state.release.tag}"
                else -> state.note ?: "Проверить на GitHub"
            }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
