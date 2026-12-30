package ru.nios.mess.core.crypto

/**
 * Merge before the vault's compare-and-set write. Repeating registration or restoring the
 * same backup must not erase the local archive or silently reassign an existing epoch.
 */
internal fun StoredSession.withIdentity(next: StoredIdentityKeys): StoredSession {
    val owner = requireNotNull(userId)
    require(owner > 0)
    // Only a previously stored legacy identity can be confirmed without an explicit owner.
    require(next.ownerId == owner || next.ownerId == null && next.epoch == identity?.epoch)
    require(next.edSeedB64.isNotEmpty() && next.backupKeyB64.isNotEmpty())
    require(identity?.ownerId == null || identity.ownerId == owner)
    val history = linkedMapOf<String, StoredIdentityKeys>()

    fun retain(keys: StoredIdentityKeys) {
        val known = if (keys.epoch == next.epoch) next else history[keys.epoch]
        if (known != null) {
            require(known.dhPublicB64 == keys.dhPublicB64 && known.edPublicB64 == keys.edPublicB64)
            return
        }
        // A retired key can open its own recipient box and verify its own messages.
        // It must never be used to send, sign in, approve a pairing or export a backup.
        history[keys.epoch] = StoredIdentityKeys(
            epoch = keys.epoch,
            dhPrivateB64 = keys.dhPrivateB64,
            dhPublicB64 = keys.dhPublicB64,
            edSeedB64 = "",
            edPublicB64 = keys.edPublicB64,
            backupKeyB64 = "",
            backupB64 = "",
            registerSignatureB64 = "",
            ownerId = owner,
        )
    }

    identity?.let { current ->
        // A missing register response does not prove that the key was never published.
        retain(current)
        current.previous.forEach(::retain)
    }
    next.previous.forEach(::retain)
    // First registration checks that the exact newly generated instance was installed.
    val previous = history.values.toList()
    val updated = if (next.ownerId == owner && next.previous == previous) next
    else next.copy(ownerId = owner, previous = previous)
    return copy(identity = updated)
}
