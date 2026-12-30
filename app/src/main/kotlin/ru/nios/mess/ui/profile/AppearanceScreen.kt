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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.*
import android.os.Build
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import ru.nios.mess.core.data.AppearanceSettings

@Composable
internal fun AppearanceSettings.activePalette() =
    if (dynamicColor && Build.VERSION.SDK_INT >= 31) Palette.WALLPAPER
    else Palette.from(palette).takeUnless { it == Palette.WALLPAPER } ?: Palette.NIOS

@Composable
fun AppearanceScreen(
    appearance: AppearanceSettings,
    onPalette: (Palette) -> Unit,
    onMode: (ThemeMode) -> Unit,
    onBlack: (Boolean) -> Unit,
    onMeshMotion: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val selected = appearance.activePalette()
    val mode = ThemeMode.entries.find { it.name == appearance.themeMode } ?: ThemeMode.SYSTEM
    val dark = mode == ThemeMode.DARK || (mode == ThemeMode.SYSTEM && isSystemInDarkTheme())
    val choices = Palette.entries.filter { it != Palette.WALLPAPER || Build.VERSION.SDK_INT >= 31 }
    val clock = meshClock()
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    Column(Modifier.fillMaxSize().background(colors.surface).systemBarsPadding()
        .wrapContentWidth().widthIn(max = 780.dp).fillMaxWidth()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") }
            Text("Оформление", style = MaterialTheme.typography.headlineSmallEmphasized)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 164.dp).clip(MaterialTheme.shapes.extraLarge)) {
                Crossfade(selected, modifier = Modifier.matchParentSize(), animationSpec = motion.defaultEffectsSpec(), label = "wall") {
                    NiosMesh(it, Modifier.fillMaxSize(), colors, clock)
                }
                Column(Modifier.fillMaxWidth().align(Alignment.Center).padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(shape = RoundedCornerShape(20.dp,20.dp,20.dp,5.dp), color = colors.surfaceContainerLowest) {
                        Text("Как тебе цвет?", Modifier.padding(14.dp, 9.dp))
                    }
                    Surface(Modifier.align(Alignment.End), shape = RoundedCornerShape(20.dp,20.dp,5.dp,20.dp),
                        color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                        Text("Оставляем!", Modifier.padding(14.dp, 9.dp))
                    }
                }
            }
            ConnectedFilterGroup(ThemeMode.entries, mode, {
                when (it) {
                    ThemeMode.SYSTEM -> "Система"
                    ThemeMode.LIGHT -> "Светлая"
                    ThemeMode.DARK -> "Тёмная"
                }
            }, onMode)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val count = if (maxWidth < 310.dp || LocalDensity.current.fontScale > 1.4f) 2
                    else if (maxWidth >= 710.dp) 6 else 3
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    choices.chunked(count).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { palette ->
                                val active = palette == selected
                                val corner by animateDpAsState(if (active) 28.dp else 16.dp,
                                    motion.fastSpatialSpec(), label = "paletteShape")
                                val shape = RoundedCornerShape(corner)
                                val preview = paletteColors(palette, dark, appearance.amoledBlack)
                                Column(Modifier.weight(1f).clip(shape).background(preview.surfaceContainerLow)
                                    .then(if (active) Modifier.border(2.dp, colors.primary, shape) else Modifier)
                                    .selectable(active, role = Role.RadioButton) { onPalette(palette) }
                                    .padding(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(contentAlignment = Alignment.Center) {
                                        NiosMesh(palette, Modifier.fillMaxWidth().height(72.dp)
                                            .clip(RoundedCornerShape(corner - 5.dp)), preview, clock)
                                        androidx.compose.animation.AnimatedVisibility(active, enter = fadeIn(motion.fastEffectsSpec()) +
                                            scaleIn(motion.fastSpatialSpec()), exit = fadeOut(motion.fastEffectsSpec())) {
                                            Icon(Icons.Rounded.Check, null, Modifier.background(preview.surface, CircleShape)
                                                .padding(5.dp), tint = preview.primary)
                                        }
                                    }
                                    Text(palette.title, Modifier.padding(vertical = 7.dp), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            repeat(count - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                GroupedSettingsCard(0, 2) {
                    Column(Modifier.weight(1f)) {
                        Text("Живой фон", style = MaterialTheme.typography.titleMedium)
                        Text(if (rememberReducedMotion()) "Анимации отключены в системе"
                            else "В чате, профиле и оформлении", style = MaterialTheme.typography.bodyMedium)
                    }
                    Switch(appearance.animateMesh, onMeshMotion, enabled = !rememberReducedMotion())
                }
                GroupedSettingsCard(1, 2) {
                Column(Modifier.weight(1f)) {
                    Text("Чёрный фон", style = MaterialTheme.typography.titleMedium)
                    Text("В тёмном режиме", style = MaterialTheme.typography.bodyMedium)
                }
                Switch(appearance.amoledBlack, onBlack)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
