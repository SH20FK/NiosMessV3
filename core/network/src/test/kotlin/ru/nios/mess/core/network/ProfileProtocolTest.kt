package ru.nios.mess.core.network

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ProfileProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun listAndEnvelopeBothPreserveCurrentSession() {
        fun parse(raw: String) = WsSessionItemDto.parseList(json, json.parseToJsonElement(raw))
        val sessions = parse("""[{"id":1,"is_current":true},{"id":2}]""")
        assertTrue(sessions.first().isCurrent)
        assertFalse(sessions.last().isCurrent)
        assertEquals(sessions, parse("""{"current_session_id":1,"sessions":[{"id":1},{"id":2}]}"""))
        assertFalse(parse("""[{"id":1}]""").single().isCurrent)
    }

    @Test fun privacyChangeKeepsExceptionsAndRevision() {
        val original = json.decodeFromString<PrivacySettingsDto>("""
            {"revision":17,"rules":[{"key":"bio","default_policy":"contacts",
                "always_allow":[31,32],"never_allow":[52],"updated_at":"2026-01-01"}]}
        """)
        val rule = original.rules.single().copy(policy = "nobody")
        assertEquals(json.parseToJsonElement("""
            {"key":"bio","default_policy":"nobody","always_allow":[31,32],
                "never_allow":[52],"expected_revision":17}
        """), rule.changeRequest(original.revision))
        assertFalse(rule.changeRequest(0).containsKey("expected_revision"))
    }
}
