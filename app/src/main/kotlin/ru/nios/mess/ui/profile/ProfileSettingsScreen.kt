@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.profile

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

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Text(
                text = "Профиль",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        // Hero profile card
        item {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    ShapeMorphAvatar(
                        displayName = me?.displayName?.ifBlank { me.username } ?: "Nios",
                        avatarUrl = me?.avatarUrl,
                        entityKind = NiosEntityKind.DIRECT,
                        size = 64.dp,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = me?.displayName?.ifBlank { me.username } ?: "Загрузка…",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        if (!me?.username.isNullOrBlank()) {
                            Text(
                                text = "@${me?.username}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            )
                        }
                        if (!me?.email.isNullOrBlank()) {
                            Text(
                                text = me?.email.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                            )
                        }
                    }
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
                            text = "Цвета обоев (Material You)",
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
                            text = "Чистый чёрный (AMOLED)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Абсолютно чёрный фон в тёмной теме",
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
                            text = "Ключ устройства (Rust E2EE)",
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

        // Sign out
        item {
            Spacer(Modifier.height(4.dp))
            GroupedSettingsCard(
                index = 0,
                count = 1,
                color = MaterialTheme.colorScheme.errorContainer,
                onClick = onLogout,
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
