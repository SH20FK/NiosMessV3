@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.profile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.*
import ru.nios.mess.core.network.WsUserSummaryDto
import ru.nios.mess.ui.auth.VerificationQr

private enum class ProfilePanel { Edit, Rename, Qr, Photo }

@Composable
fun ProfileScreen(
    me: WsUserSummaryDto?,
    palette: Palette,
    failed: Boolean,
    onRetry: () -> Unit,
    onEdit: (String, String, (Boolean) -> Unit) -> Unit,
    onSaved: () -> Unit,
    onRename: ((String, (String?) -> Unit) -> Unit)? = null,
    onPhoto: ((ByteArray, (Boolean) -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    if (me == null) {
        Column(Modifier.fillMaxSize().background(colors.surface).systemBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (failed) {
                Icon(Icons.Rounded.CloudOff, null, Modifier.size(48.dp), colors.onSurfaceVariant)
                Text("Не удалось загрузить профиль", Modifier.padding(vertical = 12.dp), style = type.titleMedium)
                FilledTonalButton(onRetry) { Text("Повторить") }
            } else if (rememberReducedMotion()) Text("Загружаем профиль…") else LoadingIndicator()
        }
        return
    }

    var panel by rememberSaveable(me.id) { mutableStateOf<ProfilePanel?>(null) }
    val close = { panel = null }
    val name = me.displayName.ifBlank { me.username }
    val link = remember(me.username) {
        me.username.takeIf { it.isNotBlank() }?.let { "https://ni-os.ru/u/" + Uri.encode(it) }
    }
    fun share() {
        if (link == null) return
        val send = Intent(Intent.ACTION_SEND).apply {
            this.type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "$name в NiosMess\n$link")
        }
        try {
            context.startActivity(Intent.createChooser(send, "Поделиться профилем"))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Нет приложений для отправки ссылки", Toast.LENGTH_SHORT).show()
        }
    }

    ProfileLayout("Профиль", leading = {
        if (failed) ProfileRow(0, 1, Icons.Rounded.CloudOff, "Не удалось обновить профиль",
            "Повторить", Icons.Rounded.Refresh, onRetry)
        Surface(shape = MaterialTheme.shapes.extraLargeIncreased, color = colors.surfaceContainerLow) {
            Column {
                Box {
                    NiosMesh(palette, Modifier.fillMaxWidth().height(132.dp))
                    NiosLogoMark(Modifier.align(Alignment.TopEnd).padding(20.dp).size(40.dp),
                        Color.White.copy(alpha = .8f))
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 72.dp),
                        verticalAlignment = Alignment.Bottom) {
                        val photoAction = if (onPhoto == null) Modifier else Modifier.clip(MaterialTheme.shapes.large)
                            .clickable(role = Role.Button) { panel = ProfilePanel.Photo }
                            .semantics { contentDescription = "Изменить фото профиля" }
                        Box(Modifier.background(colors.surfaceContainerLow, CircleShape)
                            .padding(4.dp).then(photoAction).statePulse(me.avatarUrl)) {
                            ShapeMorphAvatar(name, me.avatarUrl, NiosEntityKind.DIRECT, size = 124.dp)
                            if (onPhoto != null) Icon(Icons.Rounded.PhotoCamera, null,
                                Modifier.align(Alignment.BottomEnd)
                                    .background(colors.surfaceContainerLow, CircleShape).padding(4.dp)
                                    .background(colors.primary, CircleShape).padding(10.dp).size(20.dp),
                                tint = colors.onPrimary)
                        }
                        Spacer(Modifier.weight(1f))
                        if (link != null) {
                            FilledTonalIconButton({ panel = ProfilePanel.Qr }, Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.QrCode2, "Мой QR-код")
                            }
                            Spacer(Modifier.width(8.dp))
                            FilledTonalIconButton(::share, Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.Share, "Поделиться профилем")
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(name, style = type.headlineMediumEmphasized)
                    if (link != null) {
                        val handle = "@${me.username}"
                        Row(Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                            .clickable(onClickLabel = "Скопировать имя пользователя", role = Role.Button) {
                                context.copyLabel("Имя пользователя", handle)
                            }, verticalAlignment = Alignment.CenterVertically) {
                            Text(handle, Modifier.weight(1f, fill = false), color = colors.primary, style = type.titleMedium)
                            Icon(Icons.Rounded.ContentCopy, null, Modifier.padding(start = 8.dp).size(16.dp), colors.primary)
                        }
                    }
                    if (me.bio.isNotBlank()) {
                        var expanded by rememberSaveable(me.id, me.bio) { mutableStateOf(false) }
                        var overflows by remember(me.bio) { mutableStateOf(false) }
                        val size = if (rememberReducedMotion()) Modifier
                            else Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
                        SelectionContainer {
                            Text(me.bio, size, style = type.bodyLarge, color = colors.onSurfaceVariant,
                                maxLines = if (expanded) Int.MAX_VALUE else 4,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow })
                        }
                        if (expanded || overflows) TextButton({ expanded = !expanded }) {
                            Text(if (expanded) "Свернуть" else "Читать полностью")
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Button({ panel = ProfilePanel.Edit }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.Edit, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Изменить профиль", textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }, trailing = {
        NiosSectionContainer("Мои данные") {
            val count = if (onRename != null) 2 else 1
            if (onRename != null) ProfileRow(0, count, Icons.Rounded.AlternateEmail, "Имя пользователя",
                link?.removePrefix("https://") ?: "Добавить", Icons.Rounded.Edit) { panel = ProfilePanel.Rename }
            ProfileRow(count - 1, count, Icons.Rounded.Tag, "ID в NiosMess", me.id.toString(),
                Icons.Rounded.ContentCopy) { context.copyLabel("ID в NiosMess", me.id.toString()) }
        }
        GroupedSettingsCard(0, 1, color = colors.secondaryContainer, onClick = onSaved) {
            ShapeMorphAvatar("Избранное", null, NiosEntityKind.SAVED, size = 44.dp)
            Column(Modifier.weight(1f)) {
                Text("Избранное", style = type.titleMedium, color = colors.onSecondaryContainer)
                Text("Сообщения для себя", style = type.bodyMedium, color = colors.onSecondaryContainer)
            }
        }
    })

    when (panel) {
        ProfilePanel.Edit -> EditProfile(me, onEdit, close)
        ProfilePanel.Rename -> if (onRename != null) RenameProfile(me.username, onRename, close)
        ProfilePanel.Photo -> if (onPhoto != null) ProfilePhoto(me, onPhoto, close)
        ProfilePanel.Qr -> if (link != null) ProfileModal("Мой QR-код", close) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, style = type.titleLargeEmphasized, textAlign = TextAlign.Center)
                Box(Modifier.size(220.dp).clip(MaterialTheme.shapes.large), contentAlignment = Alignment.Center) {
                    VerificationQr(link, "QR-код профиля @${me.username}")
                }
                TextButton({ context.copyLabel("Ссылка на профиль", link) }) {
                    Text(link.removePrefix("https://"))
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.padding(start = 8.dp).size(18.dp))
                }
                ExpressivePrimaryButton("Поделиться ссылкой", ::share)
            }
        }
        null -> Unit
    }
}

@Composable
private fun EditProfile(me: WsUserSummaryDto, save: (String, String, (Boolean) -> Unit) -> Unit, close: () -> Unit) {
    var name by rememberSaveable(me.id) { mutableStateOf(me.displayName) }
    var bio by rememberSaveable(me.id) { mutableStateOf(me.bio) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val haptic = rememberNiosHaptics()
    ProfileModal("Изменить профиль", close, canDismiss = !saving) {
        OutlinedTextField(name, { if (it.length <= 128) name = it }, Modifier.fillMaxWidth(), enabled = !saving,
            label = { Text("Имя") }, singleLine = true, shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
        OutlinedTextField(bio, { if (it.length <= 2000) bio = it }, Modifier.fillMaxWidth(), enabled = !saving,
            label = { Text("О себе") }, minLines = 3, maxLines = 6, shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            supportingText = { Text("${bio.length} / 2000") })
        if (failed) Text("Не удалось сохранить. Попробуйте ещё раз.", color = MaterialTheme.colorScheme.error)
        val changed = name.trim() != me.displayName || bio.trim() != me.bio
        ExpressivePrimaryButton(text = if (saving) "Сохраняем…" else "Сохранить",
            enabled = name.isNotBlank() && changed && !saving, onClick = {
                saving = true
                save(name.trim(), bio.trim()) {
                    saving = false
                    failed = !it
                    haptic(if (it) NiosHaptic.Confirm else NiosHaptic.Reject)
                    if (it) close()
                }
            })
    }
}

private val HandlePattern = Regex("[a-z0-9][a-z0-9_.]{1,30}[a-z0-9]")

@Composable
private fun RenameProfile(current: String, save: (String, (String?) -> Unit) -> Unit, close: () -> Unit) {
    var name by rememberSaveable(current) { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val valid = HandlePattern.matches(name)
    val haptic = rememberNiosHaptics()
    ProfileModal("Имя пользователя", close, canDismiss = !saving) {
        OutlinedTextField(name, {
            name = it.trim().removePrefix("@").lowercase()
            error = null
        }, Modifier.fillMaxWidth(), enabled = !saving, prefix = { Text("@") },
            label = { Text("Имя пользователя") }, singleLine = true, shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
            isError = error != null || (!valid && name != current),
            supportingText = { Text(error ?: "От 3 до 32 символов. Латиница и цифры, внутри можно ставить точки и подчёркивания.") })
        if (valid) Text("Ссылка на профиль\nni-os.ru/u/$name", style = MaterialTheme.typography.bodyMedium)
        ExpressivePrimaryButton(if (saving) "Сохраняем…" else "Сохранить", enabled = valid && name != current && !saving,
            onClick = {
                saving = true
                save(name) {
                    saving = false
                    error = it
                    haptic(if (it == null) NiosHaptic.Confirm else NiosHaptic.Reject)
                    if (it == null) close()
                }
            })
    }
}
