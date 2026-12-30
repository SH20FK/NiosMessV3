@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.nios.mess.core.designsystem.GroupedSettingsCard

internal fun Context.copyLabel(label: String, text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show()
}

@Composable
internal fun ProfileLayout(
    title: String,
    leading: @Composable ColumnScope.() -> Unit,
    trailing: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.surface).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 740.dp && LocalDensity.current.fontScale < 1.6f
        val gutter = if (split) 24.dp else 16.dp
        Column(Modifier.widthIn(max = if (split) 1080.dp else 640.dp).fillMaxWidth()
            .verticalScroll(scroll).padding(gutter),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, Modifier.padding(start = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineLargeEmphasized)
            if (split) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp), content = leading)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp), content = trailing)
                }
            } else {
                leading()
                trailing()
            }
        }
    }
}

@Composable
internal fun ProfileRow(
    index: Int,
    count: Int,
    icon: ImageVector,
    title: String,
    summary: String? = null,
    action: ImageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    GroupedSettingsCard(index, count, color = colors.surfaceContainerLow, onClick = onClick) {
        Icon(icon, null, tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = type.titleMedium)
            if (!summary.isNullOrBlank()) Text(summary, style = type.bodyMedium, color = colors.onSurfaceVariant)
        }
        Icon(action, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun ProfileModal(
    title: String,
    close: () -> Unit,
    canDismiss: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val dismissible by rememberUpdatedState(canDismiss)
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || dismissible },
    )
    ModalBottomSheet(onDismissRequest = { if (dismissible) close() }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmallEmphasized)
                IconButton(enabled = canDismiss, onClick = {
                    scope.launch {
                        sheet.hide()
                        if (!sheet.isVisible && dismissible) close()
                    }
                }) { Icon(Icons.Rounded.Close, "Закрыть") }
            }
            content()
        }
    }
}
