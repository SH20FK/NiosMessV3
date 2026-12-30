package ru.nios.mess.ui.profile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.network.PrivacyRuleDto
import ru.nios.mess.core.network.PrivacySettingsDto

class PrivacyPeopleTest {
    private val rule = PrivacyRuleDto("bio", "contacts", listOf(2L, 3L), listOf(4L))

    @Test fun moveAndRemoveAnUnavailableProfileById() {
        val moved = rule.withException(2L, PrivacyList.Never)
        assertEquals(listOf(3L), moved.alwaysAllow)
        assertEquals(listOf(4L, 2L), moved.neverAllow)
        assertEquals(moved, moved.withException(2L, PrivacyList.Never))
        assertEquals(rule.copy(alwaysAllow = listOf(3L)), moved.withException(2L, null))
        assertTrue(moved.withException(4L, PrivacyList.Always).validExceptions(1L))
    }

    @Test fun checkEachListAndDisallowOwnerInvalidIdsDuplicatesOrOverlap() {
        val full = rule.copy(alwaysAllow = (10L..509L).toList())
        assertTrue(full.validExceptions(1L))
        assertFalse(full.withException(510L, PrivacyList.Always).validExceptions(1L))
        assertFalse(rule.copy(neverAllow = (10L..510L).toList()).validExceptions(1L))
        assertFalse(rule.validExceptions(4L))
        assertFalse(rule.copy(alwaysAllow = listOf(0L)).validExceptions(1L))
        assertFalse(rule.copy(alwaysAllow = listOf(2L, 2L)).validExceptions(1L))
        assertFalse(rule.copy(neverAllow = listOf(2L)).validExceptions(1L))
    }

    @Test fun staleRulesConflictEvenWhenServerDoesNotReturnRevision() {
        val fresh = PrivacySettingsDto(listOf(rule))
        assertTrue(fresh.matchesOriginal(rule.copy(alwaysAllow = listOf(3L, 2L)), 0L))
        assertFalse(fresh.matchesOriginal(rule.copy(policy = "nobody"), 0L))
        assertFalse(fresh.matchesOriginal(rule.withException(3L, null), 0L))
        assertFalse(fresh.matchesOriginal(rule.withException(4L, null), 0L))
        assertFalse(fresh.matchesOriginal(rule, 1L))
        assertFalse(fresh.copy(revision = 8L).matchesOriginal(rule, 7L))
        assertTrue(fresh.copy(revision = 8L).matchesOriginal(rule, 8L))
    }

    @Test fun blockedIdsSurviveMissingProfilesAndAcknowledgementMustMatch() {
        val people = Json.parseToJsonElement("""
            {"user_ids":[1,2,2,3],"users":[{"id":2,"username":"ann"}]}
        """).jsonObject.blockedPeople(1L)
        assertEquals(listOf(PrivacyPerson(2L, "ann"), PrivacyPerson(3L)), people)
        val ack = Json.parseToJsonElement("""{"user_id":3,"blocked":false}""").jsonObject
        assertTrue(ack.confirmsBlock(3L, false))
        assertFalse(ack.confirmsBlock(2L, false))
        assertFalse(ack.confirmsBlock(3L, true))
        assertFalse(PrivacyPerson(1L, "me").canBlock(1L))
        assertFalse(PrivacyPerson(2L, "@SuPPort").canBlock(1L))
    }
}
