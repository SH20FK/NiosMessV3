@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.profile

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nios.mess.core.designsystem.*
import ru.nios.mess.core.network.WsUserSummaryDto
import java.io.ByteArrayOutputStream

private class AvatarPreview(val bitmap: Bitmap, val jpeg: ByteArray)

private fun avatarPreview(resolver: ContentResolver, uri: Uri): AvatarPreview {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val source = ImageDecoder.createSource(resolver, uri)
    val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width
        val h = info.size.height
        val scale = minOf(1f, 768f / minOf(w, h), 2048f / maxOf(w, h))
        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
    }
    val side = minOf(image.width, image.height)
    val crop = Bitmap.createBitmap(image, (image.width - side) / 2, (image.height - side) / 2, side, side)
    if (image !== crop) image.recycle()
    // Re-encode the visible square only. Original metadata and location stay on the phone.
    val data = ByteArrayOutputStream()
    check(crop.compress(Bitmap.CompressFormat.JPEG, 88, data))
    if (data.size() > 524_288) {
        data.reset()
        check(crop.compress(Bitmap.CompressFormat.JPEG, 70, data))
    }
    return AvatarPreview(crop, data.toByteArray())
}

@Composable
internal fun ProfilePhoto(
    me: WsUserSummaryDto,
    upload: (ByteArray, (Boolean) -> Unit) -> Unit,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = rememberNiosHaptics()
    var preview by remember { mutableStateOf<AvatarPreview?>(null) }
    var reading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            error = null
            reading = true
            try {
                preview = withContext(Dispatchers.IO) { avatarPreview(context.contentResolver, uri) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Не удалось открыть фото. Попробуйте выбрать другое."
            } finally {
                reading = false
            }
        }
    }
    ProfileModal("Фото профиля", close, canDismiss = !saving) {
        val photo = preview
        Box(Modifier.align(Alignment.CenterHorizontally).size(208.dp), contentAlignment = Alignment.Center) {
            when {
                reading -> if (rememberReducedMotion()) Text("Загружаем…") else LoadingIndicator()
                photo != null -> Image(photo.bitmap.asImageBitmap(), "Новое фото профиля",
                    Modifier.fillMaxSize().clip(CircleShape))
                else -> ShapeMorphAvatar(me.displayName.ifBlank { me.username }, me.avatarUrl,
                    NiosEntityKind.DIRECT, size = 208.dp)
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (photo != null) ExpressivePrimaryButton(if (saving) "Сохраняем…" else "Сохранить фото", enabled = !reading && !saving,
            onClick = {
                saving = true
                error = null
                upload(photo.jpeg) { success ->
                    saving = false
                    haptic(if (success) NiosHaptic.Confirm else NiosHaptic.Reject)
                    if (success) close() else error = "Не удалось загрузить фото. Попробуйте ещё раз."
                }
            })
        FilledTonalButton({
            try {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            } catch (_: android.content.ActivityNotFoundException) {
                error = "На устройстве нет приложения для выбора фото."
            }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !reading && !saving,
            shapes = ButtonDefaults.shapes()) {
            Text(if (photo == null) "Выбрать фото" else "Выбрать другое фото")
        }
    }
}
