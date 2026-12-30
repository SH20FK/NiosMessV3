package ru.nios.mess.ui.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LockControls(
    val owner: Long,
    val timeout: LockTimeout,
    val busy: Boolean,
    val error: String?,
    val change: (LockTimeout) -> Unit,
    val securitySettings: (() -> Unit)?,
)

internal val LocalLockControls = staticCompositionLocalOf<LockControls?> { null }

// Another activity for the same account can be launched by a link while this one is stopped.
private val revisions = mutableStateMapOf<Long, Long>()
private val policyMutex = Mutex()
private data class Request(val owner: Long, val revision: Long, val change: LockTimeout?)

@Composable
fun SessionGate(owner: Long, content: @Composable () -> Unit) {
    key(owner) { OwnerGate(owner, content) }
}

@Composable
@Suppress("DEPRECATION") // Keyguard works on API 28+ without requiring biometric permission.
private fun OwnerGate(owner: Long, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val window = LocalActivity.current?.window
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val saved = rememberSaveableStateHolder()
    var session by remember { mutableStateOf(LockSession(owner)) }
    val revision = revisions[owner] ?: 0L
    var loaded by remember { mutableLongStateOf(-1L) }
    var retry by remember { mutableIntStateOf(0) }
    var readFailed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Request?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var needPin by remember { mutableStateOf(false) }

    LaunchedEffect(retry, revision) {
        if (loaded == revision) return@LaunchedEffect
        readFailed = false
        session = LockSession(owner)
        try {
            val timeout = policyMutex.withLock {
                withContext(Dispatchers.IO) { LockPolicy(context.noBackupFilesDir, owner).read() }
            }
            session = LockSession(owner, timeout)
            loaded = revision
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            readFailed = true
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> session = session.stopped(SystemClock.elapsedRealtime())
                Lifecycle.Event.ON_START -> session = session.started(SystemClock.elapsedRealtime())
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val timeout = session.timeout.takeIf { loaded == revision }
    if (window != null && timeout != LockTimeout.Off) {
        DisposableEffect(window) {
            val flag = WindowManager.LayoutParams.FLAG_SECURE
            val alreadySecure = window.attributes.flags and flag != 0
            if (!alreadySecure) window.addFlags(flag)
            onDispose { if (!alreadySecure) window.clearFlags(flag) }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (request.owner != owner || request.revision != (revisions[owner] ?: 0L)) {
            return@rememberLauncherForActivityResult
        }
        val success = result.resultCode == Activity.RESULT_OK
        session = session.confirmed(request.owner, success)
        if (!success) {
            error = "Личность не подтверждена. Попробуйте ещё раз."
            return@rememberLauncherForActivityResult
        }
        val next = request.change ?: return@rememberLauncherForActivityResult
        saving = true
        scope.launch {
            try {
                policyMutex.withLock {
                    if (request.revision != (revisions[owner] ?: 0L)) return@withLock
                    withContext(Dispatchers.IO) { LockPolicy(context.noBackupFilesDir, owner).write(next) }
                    // A second background transition during the disk write invalidates the grant.
                    session = LockSession(owner, next).confirmed(owner,
                        session.open && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                    loaded = request.revision + 1
                    revisions[owner] = loaded
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Не удалось сохранить настройки блокировки. Попробуйте ещё раз."
            } finally {
                saving = false
            }
        }
    }

    fun verify(change: LockTimeout?) {
        if (pending != null || saving || timeout == null || loaded != (revisions[owner] ?: 0L)) return
        error = null
        needPin = false
        try {
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            if (!keyguard.isDeviceSecure) {
                needPin = true
                error = "Настройте PIN-код, графический ключ или пароль экрана в Android. Затем повторите проверку."
                return
            }
            val reason = when (change) {
                null -> "Подтвердите личность, чтобы открыть чаты"
                LockTimeout.Off -> "Отключить блокировку приложения"
                else -> "Блокировать после сворачивания: ${change.label.lowercase()}"
            }
            val intent = checkNotNull(keyguard.createConfirmDeviceCredentialIntent("NiosMess", reason))
            pending = Request(owner, loaded, change)
            launcher.launch(intent)
        } catch (_: Exception) {
            pending = null
            error = "Не удалось открыть проверку Android. Повторите попытку."
        }
    }
    val securitySettings: (() -> Unit)? = if (needPin) ({
        try {
            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        } catch (_: Exception) {
            error = "Откройте настройки безопасности Android и установите блокировку экрана."
        }
    }) else null

    val busy = pending != null || saving
    // No outgoing animation or overlay. Locked content must leave the focus and semantics trees.
    if (timeout != null && session.open) {
        val controls = LockControls(owner, timeout, busy, error, ::verify, securitySettings)
        CompositionLocalProvider(LocalLockControls provides controls) {
            saved.SaveableStateProvider(owner) { content() }
        }
    } else {
        LockedScreen(timeout == null, readFailed, busy, error, securitySettings) {
            if (readFailed) retry++ else verify(null)
        }
    }
}
