@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.profile

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.AlertDialog
import coil3.compose.AsyncImage
import ru.nios.mess.R
import ru.nios.mess.BuildConfig
import ru.nios.mess.core.designsystem.NiosLogoMark
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.data.AppearanceSettings
import ru.nios.mess.core.designsystem.ConnectedFilterGroup
import ru.nios.mess.core.designsystem.GroupedSettingsCard
import ru.nios.mess.core.designsystem.NiosEntityKind
import ru.nios.mess.core.designsystem.NiosSectionContainer
import ru.nios.mess.core.designsystem.ShapeMorphAvatar
import ru.nios.mess.core.designsystem.ThemeMode
import ru.nios.mess.core.network.WsSessionItemDto
import ru.nios.mess.core.network.WsUserSummaryDto

@Composable
fun ProfileSettingsScreen(
    me: WsUserSummaryDto?,
    sessions: List<WsSessionItemDto>,
    deviceFingerprint: String?,
    appearance: AppearanceSettings,
    onSetDynamicColor: (Boolean) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAmoledBlack: (Boolean) -> Unit,
    onKickSession: (Long) -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentMode = runCatching { ThemeMode.valueOf(appearance.themeMode) }
        .getOrDefault(ThemeMode.SYSTEM)

    var confirmLogout by rememberSaveable { mutableStateOf(false) }
    if (confirmLogout) AlertDialog(
        onDismissRequest = { confirmLogout = false },
        title = { Text("Выйти из NiosMess?") },
        text = { Text("На этом устройстве будут удалены сохранённые чаты и локальные ключи.") },
        confirmButton = {
            TextButton(onClick = { confirmLogout = false; onLogout() }) {
                Text("Выйти", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Отмена") } },
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding().navigationBarsPadding().wrapContentWidth().widthIn(max = 680.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Text(
                text = "Профиль",
                style = MaterialTheme.typography.headlineLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        // Hero profile card
        item {
            Surface(color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ShapeMorphAvatar(
                        displayName = me?.displayName?.ifBlank { me.username } ?: "Nios",
                        avatarUrl = me?.avatarUrl, entityKind = NiosEntityKind.DIRECT, size = 96.dp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(me?.displayName?.ifBlank { me.username } ?: "Профиль Nios ID",
                        style = MaterialTheme.typography.headlineSmallEmphasized)
                    me?.username?.takeIf { it.isNotBlank() }?.let {
                        Text("@$it", style = MaterialTheme.typography.titleMedium)
                    }
                    me?.email?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    me?.bio?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                }
            }
        }

        // Appearance grouped settings
        item {
            NiosSectionContainer(title = "Внешний вид") {
                GroupedSettingsCard(index = 0, count = 3) {
                    Icon(
                        imageVector = Icons.Rounded.Palette,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Цвета обоев",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "На Android 12+ подстраивается под тему системы",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = appearance.dynamicColor,
                        onCheckedChange = onSetDynamicColor,
                    )
                }

                GroupedSettingsCard(index = 1, count = 3) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Тема оформления",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        ConnectedFilterGroup(
                            items = ThemeMode.entries,
                            selectedItem = currentMode,
                            labelProvider = {
                                when (it) {
                                    ThemeMode.SYSTEM -> "Система"
                                    ThemeMode.LIGHT -> "Светлая"
                                    ThemeMode.DARK -> "Тёмная"
                                }
                            },
                            onSelect = onSetThemeMode,
                        )
                    }
                }

                GroupedSettingsCard(index = 2, count = 3) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Чёрный фон",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Только для тёмной темы",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = appearance.amoledBlack,
                        onCheckedChange = onSetAmoledBlack,
                    )
                }
            }
        }

        // Security / Rust crypto key card
        item {
            NiosSectionContainer(title = "Безопасность и ключи") {
                GroupedSettingsCard(index = 0, count = 1) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Отпечаток ключа устройства",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = deviceFingerprint ?: "Формируется после подключения",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Active sessions
        if (sessions.isNotEmpty()) {
            item {
                NiosSectionContainer(title = "Активные сессии") {
                    sessions.take(6).forEachIndexed { index, session ->
                        GroupedSettingsCard(index = index, count = sessions.take(6).size) {
                            Icon(
                                imageVector = Icons.Rounded.Devices,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session.deviceInfo?.ifBlank { "Устройство" } ?: "Устройство",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                )
                                Text(
                                    text = session.ipAddress.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onKickSession(session.id) }) {
                                Text("Завершить")
                            }
                        }
                    }
                }
            }
        }

        item {
            NiosSectionContainer(title = "О приложении") {
                GroupedSettingsCard(0, 3) {
                    NiosLogoMark(Modifier.size(48.dp), MaterialTheme.colorScheme.primary)
                    Column {
                        Text("NiosMess", style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                listOf("SH20FK" to R.drawable.developer_sh20fk, "Sanlsan" to R.drawable.developer_sanlsan)
                    .forEachIndexed { index, (name, image) ->
                        GroupedSettingsCard(index + 1, 3) {
                            AsyncImage(image, null, Modifier.size(48.dp).clip(CircleShape))
                            Column {
                                Text(name, style = MaterialTheme.typography.titleMedium)
                                Text("Разработчик", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
            }
        }

        // Sign out
        item {
            Spacer(Modifier.height(4.dp))
            GroupedSettingsCard(
                index = 0,
                count = 1,
                color = MaterialTheme.colorScheme.errorContainer,
                onClick = { confirmLogout = true },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Logout,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Выйти из аккаунта",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}
