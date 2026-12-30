package ru.nios.mess.update

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nios.mess.BuildConfig
import java.io.File
import java.io.IOException

internal data class UpdateState(
    val release: Update? = null,
    val checking: Boolean = false,
    val progress: Int? = null,
    val ready: Boolean = false,
    val dialog: Boolean = false,
    val note: String? = null,
) {
    val busy get() = checking || progress != null
}

private class DifferentSigner : Exception()

internal class UpdateViewModel(private val app: Application) : AndroidViewModel(app) {
    private val github = GitHubReleases()
    private val prefs = app.getSharedPreferences("updates", 0)
    private val directory get() = File(app.cacheDir, "updates")
    private val apk get() = File(directory, "NiosMess.apk")
    private val ui = MutableStateFlow(UpdateState())
    val state = ui.asStateFlow()

    fun check(manual: Boolean = false) {
        if (ui.value.busy) return
        if (manual && ui.value.release != null) {
            ui.update { it.copy(dialog = true) }
            return
        }
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("checked", 0) in 0 until 6 * 3600_000L &&
            prefs.getInt("available", 0) <= BuildConfig.VERSION_CODE) return
        if (!manual && ui.value.release != null) return
        ui.value = UpdateState(checking = true)
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { github.latest(BuildConfig.VERSION_CODE) }
                prefs.edit().putLong("checked", now).putInt("available", release?.code ?: 0).apply()
                if (release == null) {
                    withContext(Dispatchers.IO) { apk.delete() }
                    ui.value = UpdateState(note = "Новых версий нет")
                    return@launch
                }
                val ready = withContext(Dispatchers.IO) {
                    apk.exists() && runCatching { verify(apk, release) }.isSuccess
                }
                val show = manual || prefs.getInt("later", 0) != release.code
                ui.value = UpdateState(release, ready = ready, dialog = show)
                val unmetered = !app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
                if (show && !manual && !ready && !BuildConfig.DEBUG && unmetered) download()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ui.value = UpdateState(note = "Не удалось проверить. Повторить")
            }
        }
    }

    fun dismiss() {
        ui.value.release?.let { prefs.edit().putInt("later", it.code).apply() }
        ui.update { it.copy(dialog = false) }
    }

    fun download() {
        val release = ui.value.release ?: return
        if (ui.value.busy) return
        ui.update { it.copy(progress = 0, note = null, ready = false) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(directory.isDirectory || directory.mkdirs())
                    val partial = File(directory, "download.apk")
                    try {
                        github.download(release, partial) { percent -> ui.update { it.copy(progress = percent) } }
                        verify(partial, release)
                        require(partial.renameTo(apk))
                    } finally {
                        partial.delete()
                    }
                }
                ui.update { it.copy(progress = null, ready = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val note = when (e) {
                    is DifferentSigner -> "Подпись этой установки отличается от релизной. Обновить поверх неё нельзя."
                    is IOException -> "Загрузка прервалась. Проверьте сеть и свободное место."
                    else -> "Не удалось проверить APK. Установка заблокирована."
                }
                ui.update { it.copy(progress = null, note = note) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun verify(file: File, release: Update) {
        if (file == apk) file.inputStream().use { copyVerified(release.apk, it, null) {} }
        val pm = app.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = pm.getPackageInfo(app.packageName, flags)
        val candidate = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags))
        require(candidate.packageName == installed.packageName)
        require(candidate.longVersionCode == release.code.toLong() && candidate.longVersionCode > installed.longVersionCode)
        fun signers(info: PackageInfo) = requireNotNull(info.signingInfo).apkContentsSigners.toSet()
        val trusted = signers(installed)
        if (trusted.isEmpty() || signers(candidate) != trusted) throw DifferentSigner()
    }

    @Suppress("DEPRECATION")
    fun install(launch: (Intent) -> Unit) {
        val release = ui.value.release ?: return
        if (ui.value.busy || !ui.value.ready) return
        val pm = app.packageManager
        viewModelScope.launch {
            try {
                if (!pm.canRequestPackageInstalls()) {
                    ui.update { it.copy(note = "Разрешите установку из NiosMess, затем нажмите «Установить» ещё раз.") }
                    launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
                    return@launch
                }
                withContext(Dispatchers.IO) { verify(apk, release) }
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", apk)
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val installer = pm.queryIntentActivities(intent,
                    PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
                    .firstOrNull { it.activityInfo.exported }?.activityInfo
                checkNotNull(installer)
                intent.setClassName(installer.packageName, installer.name)
                launch(intent)
                ui.update { it.copy(note = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ui.update { it.copy(ready = false, note = "Не удалось запустить установку. Скачайте обновление заново.") }
            }
        }
    }
}
