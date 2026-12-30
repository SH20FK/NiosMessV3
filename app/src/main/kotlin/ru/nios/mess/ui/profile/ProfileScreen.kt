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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.*
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.text.selection.SelectionContainer
import ru.nios.mess.core.network.WsUserSummaryDto

@Composable
fun ProfileScreen(
    me: WsUserSummaryDto?,
    palette: Palette,
    failed: Boolean,
    onRetry: () -> Unit,
    onEdit: (String, String, (Boolean) -> Unit) -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    var editing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(colors.surface).systemBarsPadding()
        .wrapContentWidth().widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Профиль", Modifier.align(Alignment.Start).padding(start = 4.dp, bottom = 18.dp),
            style = type.headlineLargeEmphasized)
        if (me == null) {
            if (failed) {
                Text("Не удалось загрузить профиль")
                TextButton(onRetry) { Text("Повторить") }
            } else LoadingIndicator()
            return@Column
        }
        val name = me.displayName.ifBlank { me.username }
        val handle = "@${me.username}"
        Box(contentAlignment = Alignment.BottomCenter) {
            Tide(palette, Modifier.fillMaxWidth().padding(bottom = 54.dp)
                .height(158.dp).clip(RoundedCornerShape(34.dp)))
            ShapeMorphAvatar(name, me.avatarUrl, NiosEntityKind.DIRECT,
                Modifier.background(colors.surface, CircleShape).padding(5.dp), size = 112.dp)
        }
        Spacer(Modifier.height(10.dp))
        Text(name, style = type.headlineMediumEmphasized, textAlign = TextAlign.Center)
        if (me.username.isNotBlank()) {
            TextButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Nios ID", handle))
                if (android.os.Build.VERSION.SDK_INT < 33)
                    Toast.makeText(context, "Скопировано", Toast.LENGTH_SHORT).show()
            }) {
                Text(handle, style = type.titleMedium)
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
            }
        }
        if (me.bio.isNotBlank()) SelectionContainer {
            Text(me.bio, Modifier.padding(12.dp, 4.dp), textAlign = TextAlign.Center,
                style = type.bodyLarge, color = colors.onSurfaceVariant)
        }
        Row(Modifier.padding(vertical = 22.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ editing = true }, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Edit, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Изменить профиль")
            }
            if (me.username.isNotBlank()) FilledTonalIconButton({
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    this.type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "$name · $handle в NiosMess")
                }, "Поделиться профилем"))
            }, Modifier.size(52.dp)) { Icon(Icons.Rounded.Share, "Поделиться профилем") }
        }
        GroupedSettingsCard(0, 1, onClick = onSaved) {
            ShapeMorphAvatar("Избранное", null, NiosEntityKind.SAVED, size = 44.dp)
            Column(Modifier.weight(1f)) {
                Text("Избранное", style = type.titleMedium)
                Text("Сообщения для себя", style = type.bodyMedium, color = colors.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight, null)
        }
        if (editing) EditProfile(me, onEdit) { editing = false }
    }
}

@Composable
private fun EditProfile(me: WsUserSummaryDto, save: (String, String, (Boolean) -> Unit) -> Unit, close: () -> Unit) {
    var name by rememberSaveable(me.id) { mutableStateOf(me.displayName) }
    var bio by rememberSaveable(me.id) { mutableStateOf(me.bio) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = { if (!saving) close() }) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Изменить профиль", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(name, { name = it.take(128) }, Modifier.fillMaxWidth(), enabled = !saving,
                label = { Text("Имя") }, singleLine = true, shape = MaterialTheme.shapes.large)
            OutlinedTextField(bio, { bio = it.take(2000) }, Modifier.fillMaxWidth(), enabled = !saving,
                label = { Text("О себе") }, minLines = 3, maxLines = 6, shape = MaterialTheme.shapes.large,
                supportingText = { Text("${bio.length} / 2000") })
            if (failed) Text("Не удалось сохранить. Попробуйте ещё раз.", color = MaterialTheme.colorScheme.error)
            ExpressivePrimaryButton(text = if (saving) "Сохраняем…" else "Сохранить",
                enabled = name.isNotBlank() && !saving, onClick = {
                    saving = true
                    save(name.trim(), bio.trim()) {
                        saving = false
                        failed = !it
                        if (it) close()
                    }
                })
        }
    }
}
