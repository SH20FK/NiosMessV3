@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess

import android.os.Bundle
import androidx.compose.animation.Crossfade
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import ru.nios.mess.core.crypto.AndroidKeyStoreVault
import ru.nios.mess.core.data.AppearanceSettings
import ru.nios.mess.core.data.AppearanceStore
import ru.nios.mess.core.designsystem.NiosTheme
import ru.nios.mess.core.designsystem.ThemeMode
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.ui.auth.AuthScreen
import ru.nios.mess.ui.auth.AuthViewModel
import ru.nios.mess.ui.chats.WorkspaceViewModel
import ru.nios.mess.ui.workspace.WorkspaceShell
import javax.inject.Inject

private enum class AppRootState { LOADING, AUTH, WORKSPACE, REGION_BLOCKED }

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var appearanceStore: AppearanceStore
    @Inject lateinit var vault: AndroidKeyStoreVault
    @Inject lateinit var wsClient: NiosWsClient

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            val appearance by appearanceStore.settings.collectAsStateWithLifecycle(
                initialValue = AppearanceSettings(),
            )
            val themeMode = runCatching { ThemeMode.valueOf(appearance.themeMode) }
                .getOrDefault(ThemeMode.SYSTEM)
            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            val scope = rememberCoroutineScope()
            var rootState by remember { mutableStateOf(AppRootState.LOADING) }
            val connectionState by wsClient.connectionState.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                val existing = vault.loadSession()
                if (existing != null && !existing.messengerToken.isNullOrBlank()) {
                    wsClient.startSession(existing)
                    rootState = AppRootState.WORKSPACE
                } else {
                    rootState = AppRootState.AUTH
                }
            }

            LaunchedEffect(connectionState) {
                when (connectionState) {
                    WsConnectionState.Connected -> rootState = AppRootState.WORKSPACE
                    is WsConnectionState.AuthRequired -> rootState = AppRootState.AUTH
                    is WsConnectionState.RegionUnavailable -> rootState = AppRootState.REGION_BLOCKED
                    else -> Unit
                }
            }

            NiosTheme(
                darkTheme = darkTheme,
                dynamicColor = appearance.dynamicColor,
                amoledBlack = appearance.amoledBlack,
            ) {
                Crossfade(rootState, animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(), label = "session") { screen ->
                    when (screen) {
                        AppRootState.LOADING -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surface),
                                contentAlignment = Alignment.Center,
                            ) {
                                ru.nios.mess.core.designsystem.NiosLogoMark(Modifier.size(96.dp), MaterialTheme.colorScheme.primary)
                            }
                        }

                        AppRootState.AUTH -> {
                            val authVm: AuthViewModel = hiltViewModel()
                            AuthScreen(
                                viewModel = authVm,
                                sessionError = (connectionState as? WsConnectionState.AuthRequired)?.reason,
                            )
                        }

                        AppRootState.WORKSPACE -> {
                            val accountId = remember { wsClient.accountId }
                            val wsVm: WorkspaceViewModel = hiltViewModel(key = "workspace-$accountId")
                            WorkspaceShell(
                                viewModel = wsVm,
                                appearance = appearance,
                                onSetDynamicColor = { enabled ->
                                    scope.launch { appearanceStore.setDynamicColor(enabled) }
                                },
                                onSetThemeMode = { mode ->
                                    scope.launch { appearanceStore.setThemeMode(mode.name) }
                                },
                                onSetAmoledBlack = { enabled ->
                                    scope.launch { appearanceStore.setAmoledBlack(enabled) }
                                },
                                onLoggedOut = { rootState = AppRootState.AUTH },
                            )
                        }

                        AppRootState.REGION_BLOCKED -> {
                            RegionUnavailableScreen()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RegionUnavailableScreen() {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .safeDrawingPadding().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Сервис недоступен в вашем регионе",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Здесь можно узнать причину и подать апелляцию.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            androidx.compose.material3.FilledTonalButton(onClick = { uriHandler.openUri("https://ni-os.ru/id/appeal") }) {
                Text("Перейти в Nios ID")
            }
        }
    }
}
