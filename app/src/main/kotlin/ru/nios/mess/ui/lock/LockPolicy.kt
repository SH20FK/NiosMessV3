package ru.nios.mess.ui.lock

import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

internal enum class LockTimeout(val millis: Long, val label: String) {
    Off(-1, "Выключено"),
    Immediately(0, "Сразу"),
    Seconds30(30_000, "Через 30 секунд"),
    Minute(60_000, "Через 1 минуту"),
    Minutes5(300_000, "Через 5 минут"),
    Minutes30(1_800_000, "Через 30 минут"),
}

// Only the delay is persistent. A restored activity must never restore a successful check.
internal data class LockSession(
    val owner: Long,
    val timeout: LockTimeout? = null,
    private val verified: Boolean = false,
    private val stoppedAt: Long? = null,
) {
    val open: Boolean get() = timeout == LockTimeout.Off ||
        (timeout != null && verified && stoppedAt == null)

    fun confirmed(requestOwner: Long, success: Boolean): LockSession =
        if (owner == requestOwner && timeout != null && success) copy(verified = true, stoppedAt = null)
        else this

    fun stopped(now: Long): LockSession =
        if (open && timeout != LockTimeout.Off) copy(stoppedAt = now) else this

    fun started(now: Long): LockSession {
        val since = stoppedAt ?: return this
        val inTime = now >= since && now - since < (timeout?.millis ?: 0)
        return copy(verified = verified && inTime, stoppedAt = null)
    }
}

// SharedPreferences can silently replace unreadable XML with empty defaults. Only an absent
// policy file is a first run. A malformed record or any other IO failure must reach the gate.
internal class LockPolicy(directory: File, owner: Long) {
    private val file = File(directory, "session-lock-$owner")

    fun read(): LockTimeout {
        val bytes = try {
            Files.readAllBytes(file.toPath())
        } catch (_: NoSuchFileException) {
            check(file.parentFile?.isDirectory == true)
            return LockTimeout.Off
        }
        return LockTimeout.entries.single { bytes.contentEquals(it.millis.toString().toByteArray()) }
    }

    fun write(timeout: LockTimeout) {
        val pending = File.createTempFile("session-lock-", ".tmp", file.parentFile)
        try {
            pending.outputStream().use {
                it.write(timeout.millis.toString().toByteArray())
                it.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }
}
