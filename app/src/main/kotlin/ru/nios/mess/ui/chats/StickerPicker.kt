@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import ru.nios.mess.core.data.ChatSticker
import ru.nios.mess.core.data.StickerPack

@Composable
internal fun StickerImage(item: ChatSticker, modifier: Modifier) {
    val context = LocalContext.current
    var failed by remember(item.url) { mutableStateOf(false) }
    val fallback = item.emoji.ifBlank { "Стикер" }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (failed || item.mime.startsWith("video/")) {
            Text(fallback, style = MaterialTheme.typography.titleLarge)
        } else {
            val request = remember(context, item.url) {
                ImageRequest.Builder(context).data(item.url)
                    .diskCachePolicy(CachePolicy.DISABLED).build()
            }
            AsyncImage(request, "Стикер $fallback", modifier = Modifier.fillMaxSize(), onError = { failed = true })
        }
    }
}

@Composable
internal fun StickerPicker(load: suspend () -> Result<List<StickerPack>>, send: suspend (ChatSticker) -> Boolean, done: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text("Стикеры") }
    if (!open) return
    val scope = rememberCoroutineScope()
    var packs by remember { mutableStateOf<List<StickerPack>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(revision) {
        error = null
        load().onSuccess { packs = it }.onFailure { error = "Не удалось получить наборы" }
    }
    ModalBottomSheet(onDismissRequest = { if (!sending) open = false }) {
        LazyVerticalGrid(GridCells.Adaptive(78.dp), modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text("Мои стикеры", style = MaterialTheme.typography.headlineSmallEmphasized)
                    if (sending || (packs == null && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (packs?.isEmpty() == true) Text("Сохранённых наборов пока нет")
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                        TextButton({ revision++ }) { Text("Обновить") }
                    }
                }
            }
            packs.orEmpty().forEach { pack ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(pack.title, modifier = Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                }
                items(pack.stickers) { sticker ->
                    Surface({
                        if (!sending) {
                            sending = true
                            error = null
                            scope.launch {
                                try {
                                    if (send(sticker)) { open = false; done() }
                                    else error = "Не удалось добавить стикер в очередь"
                                } finally { sending = false }
                            }
                        }
                    }, enabled = !sending, shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        StickerImage(sticker, Modifier.aspectRatio(1f).padding(6.dp))
                    }
                }
            }
        }
    }
}
