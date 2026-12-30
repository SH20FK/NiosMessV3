package ru.nios.mess.ui.chats

import android.graphics.ImageDecoder
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nios.mess.core.data.ChatAttachment
import java.nio.ByteBuffer

@Composable
internal fun AttachmentPreview(
    file: ChatAttachment,
    kind: AttachmentKind,
    bytes: ByteArray,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val contract = remember(file) {
        val mime = file.mime ?: MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.name.substringAfterLast('.', "").lowercase())
        ActivityResultContracts.CreateDocument(mime ?: "application/octet-stream")
    }
    val save = rememberLauncherForActivityResult(contract) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { out ->
                        ensureActive()
                        out.write(bytes)
                    }
                }
                notice = "Файл сохранён"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "Не удалось сохранить файл"
            } finally {
                saving = false
            }
        }
    }
    val visual = kind == AttachmentKind.Image || kind == AttachmentKind.Video || kind == AttachmentKind.Circle
    Dialog(onDismissRequest = { if (!saving) close() }, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        Surface(modifier = Modifier.padding(12.dp).widthIn(max = if (visual) 960.dp else 460.dp)
            .fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                        Text("${kind.label} · ${attachmentSize(bytes.size.toLong())}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = close, enabled = !saving) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                val content = if (visual) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth()
                when (kind) {
                    AttachmentKind.Image -> PhotoPreview(bytes, file.name, content)
                    AttachmentKind.File -> Icon(Icons.Rounded.Description, null, Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    else -> AttachmentPlayer(bytes, kind, content)
                }
                notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                FilledTonalButton(onClick = {
                    notice = null
                    try {
                        save.launch(file.name)
                    } catch (_: Exception) {
                        notice = "Не удалось открыть выбор папки"
                    }
                }, modifier = Modifier.heightIn(min = 48.dp), enabled = !saving) {
                    Icon(Icons.Rounded.SaveAlt, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (saving) "Сохранение…" else "Сохранить копию")
                }
            }
        }
    }
}

@Composable
private fun PhotoPreview(bytes: ByteArray, name: String, modifier: Modifier) {
    var image by remember(bytes) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(bytes) { mutableStateOf(false) }
    LaunchedEffect(bytes) {
        try {
            image = withContext(Dispatchers.Default) {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                ImageDecoder.decodeBitmap(source) { decoder, header, _ ->
                    val w = header.size.width
                    val h = header.size.height
                    require(w in 1..65536 && h in 1..65536 && w.toLong() * h <= 128_000_000L)
                    decoder.setTargetSampleSize((maxOf(w, h) + 2047) / 2048)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap == null) {
            Text(if (failed) "Не удалось показать изображение" else "Открываем фото…")
            return@Box
        }
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        var size by remember { mutableStateOf(IntSize.Zero) }
        val gestures = rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 5f)
            val limitX = size.width * (scale - 1f) / 2f
            val limitY = size.height * (scale - 1f) / 2f
            offset = Offset((offset.x + pan.x).coerceIn(-limitX, limitX),
                (offset.y + pan.y).coerceIn(-limitY, limitY))
        }
        Image(bitmap, name, Modifier.fillMaxSize().onSizeChanged { size = it }
            .transformable(gestures).graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            })
        FilledTonalIconButton(onClick = {
            scale = if (scale > 1f) 1f else 2f
            offset = Offset.Zero
        }, modifier = Modifier.align(Alignment.BottomEnd)) {
            if (scale > 1f) Icon(Icons.Rounded.ZoomOut, "Сбросить масштаб")
            else Icon(Icons.Rounded.ZoomIn, "Увеличить")
        }
    }
}
