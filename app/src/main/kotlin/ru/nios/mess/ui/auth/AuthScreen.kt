@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.auth

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.LocalUriHandler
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
    val uriHandler = LocalUriHandler.current
    val confirmation = state as? AuthState.Confirm
    var opened by rememberSaveable { mutableStateOf(false) }
    var browserFailed by remember { mutableStateOf(false) }
    fun openBrowser() {
        val url = confirmation?.url ?: return
        browserFailed = runCatching { uriHandler.openUri(url) }.isFailure
        opened = true
    }
    LaunchedEffect(confirmation) {
        if (confirmation == null) {
            opened = false
            browserFailed = false
        } else if (!opened) openBrowser()
    }
    val motion = MaterialTheme.motionScheme
    val reduced = rememberReducedMotion()
    val cancellable = confirmation != null || state == AuthState.Requesting
    BackHandler(enabled = cancellable, onBack = viewModel::cancel)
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
                    if (!wide) WelcomeArt(Modifier.fillMaxWidth().height(artHeight))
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
                                        Text("Подтвердите вход в браузере и вернитесь сюда.",
                                            textAlign = TextAlign.Center)
                                        Surface(shape = MaterialTheme.shapes.extraLarge,
                                            color = MaterialTheme.colorScheme.primaryContainer) {
                                            SelectionContainer {
                                                Text(current.code, Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                                                    style = MaterialTheme.typography.headlineMediumEmphasized)
                                            }
                                        }
                                        if (browserFailed) Text("Не удалось открыть браузер. Проверьте браузер по умолчанию.",
                                            color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                                        ExpressivePrimaryButton("Открыть Nios ID", ::openBrowser)
                                    }
                                    else -> {
                                        val error = (current as? AuthState.Failure)?.message ?: sessionError
                                        Text(error ?: "Войдите или создайте аккаунт в Nios ID. Подтверждение откроется в браузере.",
                                            color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                                        Spacer(Modifier.height(8.dp))
                                        ExpressivePrimaryButton(if (error == null) "Войти через Nios ID" else "Повторить вход",
                                            viewModel::start)
                                    }
                                }
                            }
                        }
                        if (cancellable) TextButton(onClick = viewModel::cancel) { Text("Отмена") }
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
