@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.keys

import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import kotlinx.coroutines.*
import ru.nios.mess.core.data.KeyTransferRepository
import ru.nios.mess.ui.auth.VerificationQr

@Composable
internal fun TransferCard(repository: KeyTransferRepository, onImported: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface({ open = true }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = colors.secondaryContainer) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Rounded.PhonelinkLock, null)
            Column(Modifier.weight(1f)) {
                Text("Ключи переписки", style = MaterialTheme.typography.titleMediumEmphasized)
                Text("Перенос между устройствами и восстановление", style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
        }
    }
    if (open) KeyTransferDialog(repository, { open = false }, onImported)
}

private enum class Step { CHECK, RECEIVE, WAIT, RESTORE, SEND, ENTER, CONFIRM, REVEAL, IMPORTED, SENT }

// Only the dialog composition holds codes. Never put them into saved state or navigation arguments.
@Composable
@Suppress("DEPRECATION")
internal fun KeyTransferDialog(repository: KeyTransferRepository, close: () -> Unit, onImported: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(Step.CHECK) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var authorize by remember { mutableStateOf<Step?>(null) }
    val imported by rememberUpdatedState(onImported)
    fun move(next: Step) {
        if (next != Step.CONFIRM) input = ""
        secret = ""
        error = null
        step = next
    }
    fun perform(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = failure
            } finally { busy = false }
        }
    }
    fun approved(target: Step) {
        if (target == Step.REVEAL) {
            perform("Код недоступен. Проверьте подключение и повторите.") {
                val recovery = repository.recoveryCode()
                withContext(Dispatchers.Main) {
                    if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        move(Step.REVEAL)
                        secret = recovery
                    }
                }
            }
        } else if (target == Step.SENT) {
            val value = input
            perform("Проверьте код устройства и срок действия запроса.") {
                repository.approvePairing(value)
                withContext(Dispatchers.Main) { move(Step.SENT) }
            }
        }
    }
    val unlock = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = authorize
        authorize = null
        if (result.resultCode == Activity.RESULT_OK && target != null) approved(target)
    }
    fun verify(target: Step) {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (!keyguard.isDeviceSecure) {
            error = "Сначала настройте блокировку экрана в Android для защиты ключей."
            return
        }
        val intent = keyguard.createConfirmDeviceCredentialIntent("Ключи NiosMess", "Подтвердите доступ к переписке")
        if (intent != null) {
            authorize = target
            try { unlock.launch(intent) } catch (_: android.content.ActivityNotFoundException) {
                authorize = null
                error = "Не удалось запустить проверку Android."
            }
        } else error = "Android не смог подтвердить владельца."
    }
    fun checkStatus() {
        perform("Не удалось проверить ключи. Проверьте подключение.") {
            val ready = repository.isReady()
            withContext(Dispatchers.Main) { move(if (ready) Step.SEND else Step.RECEIVE) }
        }
    }
    LaunchedEffect(Unit) { checkStatus() }
    LaunchedEffect(step) {
        if (step == Step.REVEAL) {
            delay(60_000L)
            move(Step.SEND)
        }
        if (step != Step.WAIT) return@LaunchedEffect
        val deadline = SystemClock.elapsedRealtime() + 600_000L
        try {
            val request = withContext(Dispatchers.IO) { repository.beginPairing() }
            try {
                secret = request.code
                var failures = 0
                owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (isActive && step == Step.WAIT) {
                        if (SystemClock.elapsedRealtime() >= deadline) {
                            move(Step.RECEIVE)
                            error = "Код истёк. Создайте новый запрос."
                            break
                        }
                        delay(3500L)
                        try {
                            if (withContext(Dispatchers.IO) { repository.completePairing(request) }) {
                                move(Step.IMPORTED)
                                imported()
                                break
                            }
                            error = null
                            failures = 0
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            if (++failures >= 3) throw IllegalStateException()
                            error = "Проверяем подключение…"
                        }
                    }
                }
            } finally { request.close() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            move(Step.RECEIVE)
            error = "Запрос недоступен. Проверьте подключение или создайте новый код позже."
        }
    }
    if (step == Step.REVEAL) {
        androidx.lifecycle.compose.LifecycleEventEffect(Lifecycle.Event.ON_STOP) { move(Step.SEND) }
    }
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    Dialog(onDismissRequest = { if (!busy) close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 440.dp).fillMaxWidth().imePadding(),
            color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ключи переписки", Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
                    IconButton(onClick = close, enabled = !busy) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                AnimatedContent(step, transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())).using(null)
                }, label = "keyTransfer") { page ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (page) {
                            Step.CHECK -> {
                                Text("Проверяем ключи этого устройства…")
                                if (!busy && error != null) Button({ checkStatus() }) { Text("Повторить") }
                            }
                            Step.RECEIVE -> {
                                Text("Откройте переписку на этом устройстве. Понадобится старый телефон с доступом к сообщениям или сохранённый код.")
                                Button({ move(Step.WAIT) }) { Text("Подключить через старый телефон") }
                                OutlinedButton({ move(Step.RESTORE) }) { Text("У меня есть код восстановления") }
                            }
                            Step.WAIT -> {
                                Text("В старой версии откройте «Секретные чаты» и вставьте код устройства. В новой выберите «Подключить телефон» и отсканируйте QR.")
                                if (page == step && secret.isNotBlank()) {
                                    Box(Modifier.align(Alignment.CenterHorizontally)) {
                                        VerificationQr(secret, "Код подключения устройства")
                                    }
                                    FilledTonalButton({ copyRequest(context, secret) }) { Text("Скопировать код устройства") }
                                    Text("Ждём подтверждения. Код действует 10 минут.", style = MaterialTheme.typography.bodyMedium)
                                } else LoadingIndicator()
                                TextButton({ move(Step.RECEIVE) }) { Text("Отменить запрос") }
                            }
                            Step.RESTORE -> {
                                Text("Введите личный код восстановления со старого устройства. Никому его не сообщайте.")
                                OutlinedTextField(input, { if (it.length <= 256) input = it.trim() },
                                    label = { Text("Код восстановления") }, singleLine = true,
                                    enabled = !busy, visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                                Button({
                                    val code = input
                                    perform("Не удалось восстановить ключи. Проверьте код и подключение.") {
                                        repository.restore(code)
                                        withContext(Dispatchers.Main) { move(Step.IMPORTED); imported() }
                                    }
                                }, enabled = !busy && input.isNotBlank()) { Text("Восстановить") }
                                TextButton({ move(Step.RECEIVE) }, enabled = !busy) { Text("Другой способ") }
                            }
                            Step.SEND -> {
                                Text("У этого телефона есть доступ к переписке. С него можно подтвердить другое устройство того же аккаунта.")
                                Button({ move(Step.ENTER) }, enabled = !busy) { Text("Подключить телефон") }
                                OutlinedButton({ verify(Step.REVEAL) }, enabled = !busy) { Text("Показать код восстановления") }
                            }
                            Step.ENTER -> {
                                Text("На новом телефоне запросите перенос ключей. Используйте код с его экрана.")
                                FilledTonalButton({
                                    val options = GmsBarcodeScannerOptions.Builder()
                                        .setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
                                    GmsBarcodeScanning.getClient(context, options).startScan()
                                        .addOnSuccessListener { result ->
                                            val raw = result.rawValue
                                            if (scope.isActive && step == Step.ENTER && !raw.isNullOrBlank() && raw.length <= 1024) {
                                                input = raw.trim()
                                                move(Step.CONFIRM)
                                            }
                                        }.addOnFailureListener {
                                            if (scope.isActive && step == Step.ENTER) error = "Сканер недоступен. Вставьте код вручную."
                                        }
                                }) { Icon(Icons.Rounded.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("Сканировать QR") }
                                OutlinedTextField(input, { if (it.length <= 1024) input = it.trim() },
                                    label = { Text("Код устройства") }, singleLine = true,
                                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                                Button({ move(Step.CONFIRM) }, enabled = input.isNotBlank()) { Text("Продолжить") }
                            }
                            Step.CONFIRM -> {
                                Text("Открыть доступ к сообщениям?", style = MaterialTheme.typography.titleMediumEmphasized)
                                Text("Подтверждайте только код со своего нового телефона. Если вам прислали код в сообщении, отмените перенос.")
                                Button({ verify(Step.SENT) }, enabled = !busy) { Text("Подтвердить перенос") }
                                TextButton({ move(Step.ENTER) }, enabled = !busy) { Text("Отменить") }
                            }
                            Step.REVEAL -> {
                                Text("Запишите личный код в надёжном месте. Он откроет доступ к переписке. Через минуту код скроется.")
                                if (page == step) Text(secret, fontFamily = FontFamily.Monospace, color = colors.primary,
                                    style = MaterialTheme.typography.titleMedium)
                                Button({ move(Step.SEND) }) { Text("Скрыть код") }
                            }
                            Step.IMPORTED, Step.SENT -> {
                                Text(if (page == Step.IMPORTED) "Ключи восстановлены. Откройте чат, чтобы загрузить переписку."
                                    else "Перенос подтверждён. Дождитесь завершения на новом устройстве.")
                                Button(close) { Text("Готово") }
                            }
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium) }
                if (step == Step.RECEIVE || step == Step.SEND) Text(
                    "Отдельные секретные чаты остаются на исходном устройстве.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun copyRequest(context: Context, value: String) {
    val clip = ClipData.newPlainText("NiosMess", value)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Код скопирован", Toast.LENGTH_SHORT).show()
}
