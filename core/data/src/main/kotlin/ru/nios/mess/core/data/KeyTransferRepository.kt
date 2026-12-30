package ru.nios.mess.core.data

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import ru.nios.mess.core.crypto.OrdinaryBackup
import ru.nios.mess.core.crypto.OrdinaryPairing
import ru.nios.mess.core.crypto.StoredIdentityKeys
import ru.nios.mess.core.crypto.StoredSession
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.OrdinaryE2eeStatusDto
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.ordinaryStatus
import ru.nios.mess.core.network.publicIdentity

/** In-memory only. Do not retain codes in saved instance state or notifications. */
class KeyPairing internal constructor(
    private val session: StoredSession,
    internal val pairing: OrdinaryPairing,
) : AutoCloseable {
    private val expires = SystemClock.elapsedRealtime() + 600_000L
    @Volatile private var closed = false

    val code: String get() {
        check(!closed && SystemClock.elapsedRealtime() < expires)
        return pairing.code()
    }

    internal fun checkActive(current: StoredSession) {
        check(!closed && SystemClock.elapsedRealtime() < expires && session === current)
    }

    override fun close() {
        closed = true
        pairing.close()
    }
}

/** Manual device linking from the legacy Flutter client and recovery via its offline code. */
class KeyTransferRepository(private val wsClient: NiosWsClient) {

    suspend fun needsTransfer(): Boolean = withContext(Dispatchers.IO) {
        val session = session()
        val remote = status(session)
        val current = session.identity
        remote.identity != null && !remote.backup.isNullOrBlank() &&
            (current?.registeredOnServer != true ||
                remote.identity?.publicIdentity()?.matches(current) != true || current.backupB64 != remote.backup)
    }

    suspend fun isReady(): Boolean = withContext(Dispatchers.IO) {
        val session = session()
        val remote = status(session)
        remote.identity?.publicIdentity()?.matches(session.identity) == true &&
            session.identity?.registeredOnServer == true && session.identity?.backupB64 == remote.backup
    }

    suspend fun beginPairing(): KeyPairing = withContext(Dispatchers.IO) {
        val session = session()
        val remote = status(session)
        require(!remote.backup.isNullOrBlank() && remote.identity != null)
        val pairing = OrdinaryPairing(requireNotNull(session.userId))
        val handle = KeyPairing(session, pairing)
        try {
            val reply = call(session, "pair_start") {
                put("request_id", pairing.requestId)
                put("target_key", pairing.targetKey)
            }
            require(reply["request_id"]?.jsonPrimitive?.contentOrNull == pairing.requestId)
            handle
        } catch (failure: Exception) {
            handle.close()
            throw failure
        }
    }

    suspend fun completePairing(pairing: KeyPairing): Boolean = withContext(Dispatchers.IO) {
        val session = session()
        pairing.checkActive(session)
        val target = pairing.pairing
        val response = call(session, "pair_get") { put("request_id", target.requestId) }
        val packet = response["packet"]?.jsonPrimitive?.contentOrNull ?: return@withContext false
        require(response["target_key"]?.jsonPrimitive?.contentOrNull == target.targetKey)
        val remote = status(session)
        val keys = target.receive(
            packet, requireNotNull(remote.identity).publicIdentity(), requireNotNull(remote.backup),
        )
        ensureActive()
        pairing.checkActive(session)
        wsClient.installIdentity(session, keys)
        pairing.close()
        true
    }

    suspend fun restore(code: String): Unit = withContext(Dispatchers.IO) {
        val session = session()
        val remote = status(session)
        val keys = OrdinaryBackup.restore(
            requireNotNull(remote.identity).publicIdentity(), requireNotNull(remote.backup), code,
        )
        ensureActive()
        wsClient.installIdentity(session, keys)
    }

    suspend fun recoveryCode(): String = withContext(Dispatchers.IO) {
        val session = session()
        val keys = verifiedLocalKeys(session)
        check(session === session())
        OrdinaryBackup.code(keys)
    }

    suspend fun approvePairing(code: String): Unit = withContext(Dispatchers.IO) {
        val session = session()
        val approved = OrdinaryPairing.approve(requireNotNull(session.userId), verifiedLocalKeys(session), code)
        ensureActive()
        val result = call(session, "pair_approve") {
            put("request_id", approved.requestId)
            put("target_key", approved.targetKey)
            put("packet", approved.packet)
            put("signature", approved.signature)
        }
        check(result["target_key"]?.jsonPrimitive?.contentOrNull == approved.targetKey)
    }

    private suspend fun verifiedLocalKeys(session: StoredSession): StoredIdentityKeys {
        val keys = requireNotNull(session.identity)
        val remote = status(session)
        val identity = requireNotNull(remote.identity).publicIdentity()
        check(keys.registeredOnServer && identity.matches(keys) && remote.backup == keys.backupB64)
        // Do not export a code the receiving phone cannot use to restore the current account.
        return OrdinaryBackup.restore(identity, keys.backupB64, OrdinaryBackup.code(keys))
    }

    private suspend fun session(): StoredSession {
        check(wsClient.connectionState.value == WsConnectionState.Connected)
        val session = checkNotNull(wsClient.getCurrentSession())
        check(session.userId != null && !session.messengerToken.isNullOrBlank())
        return session
    }

    private suspend fun status(session: StoredSession): OrdinaryE2eeStatusDto =
        call(session, "status").ordinaryStatus(requireNotNull(session.userId))

    private suspend fun call(
        session: StoredSession,
        op: String,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject {
        check(session === session())
        val response = wsClient.request("ordinary_e2ee", buildJsonObject {
            put("op", op)
            fields()
        }).getOrThrow().jsonObject
        check(session === session())
        return response
    }
}
