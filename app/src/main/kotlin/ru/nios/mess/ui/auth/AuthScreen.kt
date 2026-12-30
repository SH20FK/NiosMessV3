@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.auth

import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.*
import ru.nios.mess.core.designsystem.enterScreen
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import ru.nios.mess.MainActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import ru.nios.mess.R
import ru.nios.mess.core.designsystem.ExpressivePrimaryButton
import ru.nios.mess.core.designsystem.NiosLogoMark
import ru.nios.mess.core.designsystem.rememberReducedMotion

@Composable
fun AuthScreen(viewModel: AuthViewModel, sessionError: String?) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val activity = LocalActivity.current as? MainActivity
    var legal by rememberSaveable { mutableStateOf(false) }
    if (legal) {
        val uri = androidx.compose.ui.platform.LocalUriHandler.current
        var failed by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { legal = false },
            title = { Text("Документы NiosMess") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for ((slug, label) in listOf(
                        "privacy" to "Политика конфиденциальности",
                        "terms" to "Условия использования",
                        "consent" to "Согласие на обработку данных",
                    )) {
                        TextButton(onClick = {
                            failed = runCatching { uri.openUri("https://ni-os.ru/legal/$slug") }.isFailure
                        }) { Text(label) }
                    }
                    if (failed) Text("Не удалось открыть браузер", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { TextButton({ legal = false }) { Text("Закрыть") } })
    }
    val confirmation = state as? AuthState.Confirm
    var remote by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf(false) }
    var browserFailed by remember { mutableStateOf(false) }
    fun openBrowser() {
        val url = confirmation?.url ?: return
        browserFailed = runCatching {
            checkNotNull(activity).showNiosId(url)
        }.isFailure
        opened = true
    }
    LaunchedEffect(confirmation) {
        if (confirmation == null) {
            opened = false
            browserFailed = false
        } else if (!opened && !remote) openBrowser()
    }
    val motion = MaterialTheme.motionScheme
    val reduced = rememberReducedMotion()
    val cancellable = confirmation != null || state == AuthState.Requesting
    BackHandler(enabled = cancellable, onBack = { remote = false; viewModel.cancel() })
    Surface(color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            val wide = maxWidth >= 720.dp && maxHeight >= 360.dp
            val artHeight = (maxHeight * if (wide) 0.7f else 0.36f).coerceIn(120.dp, 360.dp)
            Row(Modifier.widthIn(max = 1040.dp).fillMaxWidth().padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                if (wide) {
                    WelcomeArt(Modifier.weight(1f).height(artHeight))
                    Spacer(Modifier.width(32.dp))
                }
                Column(
                    Modifier.widthIn(max = 420.dp).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (!wide && !remote) WelcomeArt(Modifier.fillMaxWidth().height(artHeight))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NiosLogoMark(Modifier.size(56.dp), MaterialTheme.colorScheme.primary)
                        Text("NiosMess", style = MaterialTheme.typography.displaySmallEmphasized)
                    }
                    Column(
                        Modifier.fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        AnimatedContent(
                            targetState = state,
                            contentAlignment = Alignment.Center,
                            transitionSpec = {
                                val fade = motion.defaultEffectsSpec<Float>()
                                if (reduced) fadeIn(fade) togetherWith fadeOut(fade)
                                else (slideInVertically(motion.defaultSpatialSpec()) { it / 6 } + fadeIn(fade)) togetherWith
                                    fadeOut(motion.fastEffectsSpec())
                            },
                            label = "signInStep",
                        ) { current ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                when (current) {
                                    AuthState.Requesting, AuthState.Connecting -> {
                                        if (!rememberReducedMotion()) LoadingIndicator()
                                        Text(if (current == AuthState.Requesting) "Получаем код…" else "Открываем чаты…")
                                    }
                                    is AuthState.Confirm -> {
                                        if (remote) {
                                            VerificationQr(current.url)
                                            Text("Сканируйте QR-код на другом устройстве или введите код на ni-os.ru/id/device. Подтвердите вход только для своего устройства.", textAlign = TextAlign.Center)
                                        } else Text("Подтвердите вход в Nios ID и вернитесь сюда.",
                                            textAlign = TextAlign.Center)
                                        Surface(shape = MaterialTheme.shapes.extraLarge,
                                            color = MaterialTheme.colorScheme.primaryContainer) {
                                            SelectionContainer {
                                                Text(current.code, Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                                                    style = MaterialTheme.typography.headlineMediumEmphasized)
                                            }
                                        }
                                        Expiry(current.deadline)
                                        if (browserFailed) Text("Не удалось открыть браузер. Проверьте браузер по умолчанию.",
                                            color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                                        if (remote) TextButton(onClick = ::openBrowser) { Text("Открыть на этом устройстве") }
                                        else {
                                            ExpressivePrimaryButton("Открыть Nios ID", ::openBrowser)
                                            TextButton(onClick = { remote = true }) { Text("Показать QR-код") }
                                        }
                                    }
                                    else -> {
                                        val error = (current as? AuthState.Failure)?.message ?: sessionError
                                        Text(error ?: "Используйте свой Nios ID или создайте аккаунт при входе.",
                                            color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                                        Spacer(Modifier.height(8.dp))
                                        ExpressivePrimaryButton(if (error == null) "Войти через Nios ID" else "Повторить вход",
                                            { remote = false; viewModel.start() })
                                        TextButton(onClick = { remote = true; viewModel.start() }) { Text("Войти по QR-коду") }
                                    }
                                }
                            }
                        }
                        if (!cancellable) TextButton({ legal = true }) { Text("Условия и конфиденциальность") }
                        if (cancellable) TextButton(onClick = { remote = false; viewModel.cancel() }) { Text("Отмена") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WelcomeArt(modifier: Modifier) {
    AsyncImage(model = R.drawable.welcome_bubbles, contentDescription = null, modifier = modifier.enterScreen())
}

@Composable
private fun Expiry(deadline: Long) {
    val seconds by produceState(0L, deadline) {
        do {
            value = ((deadline - android.os.SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0)
            kotlinx.coroutines.delay(1000)
        } while (value > 0)
    }
    Text("Код действует ещё %d:%02d".format(seconds / 60, seconds % 60),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun VerificationQr(url: String, description: String = "QR-код для подтверждения входа") {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, url) {
        value = withContext(Dispatchers.Default) {
            val size = 640
            val bits = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size) { i ->
                if (bits[i % size, i / size]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
            android.graphics.Bitmap.createBitmap(pixels, size, size, android.graphics.Bitmap.Config.ARGB_8888)
                .asImageBitmap()
        }
    }
    bitmap?.let { Image(it, description, Modifier.size(220.dp)) }
}
