package ru.nios.mess.core.network

import kotlinx.serialization.json.Json
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrdinaryStatusTest {
    @Test
    fun explicitNullIdentitySupportsIntegerAndBooleanFlags() {
        for (flag in listOf("1", "true")) {
            val result = Json.parseToJsonElement("""{"enabled":$flag,"identity":null,"backup":null}""")
                .ordinaryStatus(71)
            assertTrue(result.enabled)
            assertNull(result.identity)
        }
    }

    @Test
    fun doesNotMistakeFailureOrOtherAccountForFirstLogin() {
        val key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val foreign = """{"user_id":42,"epoch":"f6746f73-2f61-4877-b74b-74689b7b4b17","dh":"$key","ed":"$key"}"""
        for (json in listOf(
            """{}""",
            """{"enabled":true}""",
            """{"enabled":true,"error":"failed","identity":null}""",
            """{"enabled":true,"identity":null,"backup":"still here"}""",
            """{"enabled":true,"identity":$foreign}""",
        )) {
            assertTrue(runCatching { Json.parseToJsonElement(json).ordinaryStatus(71) }.isFailure)
        }
    }
}
