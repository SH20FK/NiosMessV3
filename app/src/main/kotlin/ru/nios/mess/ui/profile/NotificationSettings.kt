@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.profile

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nios.mess.core.designsystem.GroupedSettingsCard
import ru.nios.mess.core.designsystem.NiosSectionContainer
import ru.nios.mess.core.designsystem.rememberReducedMotion
import ru.nios.mess.notifications.PushController
import ru.nios.mess.notifications.PushSettings
import ru.nios.mess.notifications.PushState
import ru.nios.mess.notifications.PushStatus

// Use the latest preferences for each edit, including callbacks from Android after a possible logout.
private fun PushController.edit(owner: Long, change: PushSettings.() -> PushSettings) {
    val current = state.value
    if (current.owner == owner) update(owner, current.settings.change())
}

@Composable
internal fun NotificationPrompt(controller: PushController, owner: Long) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (state.owner != owner) return
    key(owner) {
        // Keep the result launcher registered after dismissing the offer.
        val enable = notificationEnableAction(controller, owner)
        if (!state.settings.prompted && !state.settings.enabled) {
            fun dismiss() = controller.edit(owner) { copy(prompted = true) }
            AlertDialog(
                onDismissRequest = ::dismiss,
                icon = { Icon(Icons.Rounded.Notifications, null) },
                title = { Text("Включить уведомления?") },
                text = {
                    Text(if (state.settings.preview) "NiosMess покажет новые сообщения вместе с текстом. Скрыть текст можно в настройках уведомлений."
                        else "NiosMess будет уведомлять о новых сообщениях. Текст скрыт. Включить предпросмотр можно в настройках.",
                        Modifier.verticalScroll(rememberScrollState()))
                },
                confirmButton = {
                    Button(onClick = {
                        dismiss()
                        enable()
                    }, shapes = ButtonDefaults.shapes()) { Text("Включить") }
                },
                dismissButton = { TextButton(::dismiss) { Text("Не сейчас") } },
            )
        }
    }
}

@Composable
internal fun NotificationCard(controller: PushController, owner: Long) {
    val state by controller.state.collectAsStateWithLifecycle()
    key(owner) {
        var open by rememberSaveable { mutableStateOf(false) }
        val current = state.takeIf { it.owner == owner }
        ProfileRow(0, 1, when {
            current == null -> Icons.Rounded.Notifications
            current.settings.enabled && current.permitted -> Icons.Rounded.NotificationsActive
            else -> Icons.Rounded.NotificationsOff
        }, "Уведомления", current?.summary() ?: "Загружаем настройки…") { open = true }
        if (open) {
            ProfileModal("Уведомления", { open = false }) {
                if (current == null) Text("Загружаем настройки…")
                else NotificationOptions(controller, owner, current)
            }
        }
    }
}

private fun PushState.summary() = when {
    !settings.enabled -> "Выключены"
    !permitted -> "Нужно разрешение Android"
    else -> when (status) {
        PushStatus.Disabled -> "Доставка отключена"
        PushStatus.LocalOnly -> "Только при подключении к серверу"
        PushStatus.Waiting -> "Ожидаем подключения"
        PushStatus.Registering -> "Подключаем фоновую доставку…"
        PushStatus.Registered -> "Фоновая доставка подключена"
        PushStatus.Failed -> "Не удалось подключить фоновую доставку"
    }
}

@Composable
private fun NotificationOptions(controller: PushController, owner: Long, state: PushState) {
    val context = LocalContext.current
    val enable = notificationEnableAction(controller, owner)
    val prefs = state.settings
    val colors = MaterialTheme.colorScheme
    val delivery = prefs.enabled && state.permitted
    val failed = delivery && state.status == PushStatus.Failed
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        NotificationSwitch(0, 2, "Получать уведомления", prefs.enabled, state.summary(), highlight = true) {
            if (it) enable() else controller.edit(owner) { copy(enabled = false, prompted = true) }
        }
        ProfileRow(1, 2, Icons.Rounded.Settings, "Настройки Android",
            if (state.permitted) "Уведомления разрешены" else "Нет разрешения на показ",
            action = Icons.AutoMirrored.Rounded.OpenInNew) {
            openNotificationSettings(context) { context.startActivity(it) }
        }
    }
    if (failed) {
        FilledTonalButton(onClick = {
            if (controller.state.value.owner == owner) controller.retry()
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Rounded.Refresh, null)
            Text("Повторить подключение", Modifier.padding(start = 8.dp))
        }
    } else if (delivery && state.status == PushStatus.LocalOnly) {
        Text("Firebase недоступен. Уведомления о сообщениях приходят, пока NiosMess подключён к серверу. После закрытия приложения они могут не прийти.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    } else if (delivery && state.status == PushStatus.Registering && !rememberReducedMotion()) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    NiosSectionContainer("О чём сообщать") {
        NotificationSwitch(0, 4, "Личные сообщения", prefs.direct) {
            controller.edit(owner) { copy(direct = it) }
        }
        NotificationSwitch(1, 4, "Группы", prefs.groups) {
            controller.edit(owner) { copy(groups = it) }
        }
        NotificationSwitch(2, 4, "Каналы", prefs.channels) {
            controller.edit(owner) { copy(channels = it) }
        }
        NotificationSwitch(3, 4, "Активность", prefs.activity, "Лайки и комментарии к публикациям") {
            controller.edit(owner) { copy(activity = it) }
        }
    }
    if (prefs.enabled && !prefs.direct && !prefs.groups && !prefs.channels && !prefs.activity) {
        Text("Чтобы получать уведомления, выберите хотя бы одну категорию.",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    NiosSectionContainer("Текст и звук") {
        NotificationSwitch(0, 2, "Показывать текст", prefs.preview,
            "Только для обычных чатов, если сообщение удалось расшифровать на устройстве") {
            controller.edit(owner) { copy(preview = it) }
        }
        NotificationSwitch(1, 2, "Звук", prefs.sound, "Мелодию можно изменить в настройках Android") {
            controller.edit(owner) { copy(sound = it) }
        }
    }
}

@Composable
private fun NotificationSwitch(
    index: Int,
    count: Int,
    label: String,
    checked: Boolean,
    detail: String? = null,
    highlight: Boolean = false,
    onChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    GroupedSettingsCard(index, count,
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
        color = if (highlight) colors.primaryContainer else colors.surfaceContainerLowest) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = if (highlight) type.titleMediumEmphasized else type.titleMedium)
            if (detail != null) Text(detail, style = type.bodyMedium,
                color = if (highlight) colors.onPrimaryContainer else colors.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null, thumbContent = if (checked) {
            { Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize)) }
        } else null)
    }
}

private enum class PermissionDialog { Rationale, Settings }

@Composable
private fun notificationEnableAction(controller: PushController, owner: Long): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var dialog by rememberSaveable { mutableStateOf<PermissionDialog?>(null) }

    fun enableIfAllowed(): Boolean {
        controller.refreshPermission()
        if (!controller.state.value.permitted) return false
        controller.edit(owner) { copy(enabled = true, prompted = true) }
        return true
    }
    fun explain() = Build.VERSION.SDK_INT >= 33 &&
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true

    // Only the explicit enable flow can opt in on return. Visiting sound settings must not opt in.
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        enableIfAllowed()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (controller.state.value.owner != owner) return@rememberLauncherForActivityResult
        if (granted) enableIfAllowed() else {
            controller.refreshPermission()
            if (!explain()) dialog = PermissionDialog.Settings
            else Toast.makeText(context, "Уведомления остались выключены", Toast.LENGTH_SHORT).show()
        }
    }
    fun request() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: SecurityException) {
                dialog = PermissionDialog.Settings
            }
        }
    }
    dialog?.let { step ->
        val rationale = step == PermissionDialog.Rationale
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(if (rationale) "Разрешить уведомления?" else "Уведомления выключены") },
            text = {
                Text(if (rationale) "С разрешением Android NiosMess сможет показывать уведомления о новых сообщениях. Переписка доступна и без него."
                    else "Чтобы включить уведомления, разрешите их для NiosMess в настройках Android.",
                    Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    if (rationale) request() else openNotificationSettings(context) { settings.launch(it) }
                }) { Text(if (rationale) "Продолжить" else "Открыть настройки") }
            },
            dismissButton = { TextButton({ dialog = null }) { Text("Отмена") } },
        )
    }
    return {
        if (controller.state.value.owner == owner && !enableIfAllowed()) {
            when {
                Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ->
                    dialog = PermissionDialog.Settings
                explain() -> dialog = PermissionDialog.Rationale
                else -> request()
            }
        }
    }
}

private fun openNotificationSettings(context: Context, launch: (Intent) -> Unit) {
    val notifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    for (intent in listOf(notifications, details)) {
        try {
            launch(intent)
            return
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            continue
        }
    }
    Toast.makeText(context, "Не удалось открыть настройки Android", Toast.LENGTH_SHORT).show()
}
