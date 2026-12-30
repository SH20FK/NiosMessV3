package ru.nios.mess.core.network

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WsDeliveryTest {
    @Test
    fun timeoutRejectsLateReplyAndLeavesCallerAbleToRetry() = runTest {
        val replies = WsReplies()
        val first = replies.request("first", "history", 500) { true }
        assertEquals("history", (first.exceptionOrNull() as WsActionException).action)
        val second = replies.request("second", "history", 500) {
            assertFalse(replies.complete("first", Result.success(JsonPrimitive("late"))))
            replies.complete("second", Result.success(JsonPrimitive("fresh")))
        }
        assertEquals(JsonPrimitive("fresh"), second.getOrThrow())
    }

    @Test
    fun callerTimeoutPropagatesAndUnregistersRequest() = runTest {
        val replies = WsReplies()
        val result = withTimeoutOrNull(100) {
            replies.request("cancel", "send_message", 15_000) { true }
        }
        assertNull(result)
        assertFalse(replies.complete("cancel", Result.success(JsonPrimitive(true))))
    }

    @Test
    fun disconnectCompletesAllWaitersAndDropsDuplicates() = runTest {
        val replies = WsReplies()
        val jobs = listOf("a", "b").map { id ->
            async(start = CoroutineStart.UNDISPATCHED) { replies.request(id, "history", 15_000) { true } }
        }
        val error = WsActionException("connection", "Соединение потеряно")
        replies.failAll(error)
        jobs.forEach { assertEquals(error, it.await().exceptionOrNull()) }
        assertFalse(replies.complete("a", Result.success(JsonPrimitive(true))))
    }

    @Test
    fun queuedEventsAreCheckedWhenConsumedAfterReconnectOrOwnerChange() = runTest {
        var source = WsEventSource(1, 21)
        val queue = WsEventQueue { source }
        for (next in listOf(WsEventSource(2, 21), WsEventSource(2, 32))) {
            val delivery = async(start = CoroutineStart.UNDISPATCHED) { queue.events.first() }
            assertTrue(queue.offer(source, WsPushEvent.MessageDeleted(12, 4)))
            source = next
            val fresh = WsPushEvent.MessageDeleted(12, 5)
            assertTrue(queue.offer(source, fresh))
            assertEquals(fresh, delivery.await())
        }
    }

    @Test
    fun anonymousSocketOnlyDeliversRegionNotice() = runTest {
        val source = WsEventSource(8, null)
        val queue = WsEventQueue { source }
        val delivery = async(start = CoroutineStart.UNDISPATCHED) { queue.events.first() }
        assertTrue(queue.offer(source, WsPushEvent.ChatStateChanged))
        val region = WsPushEvent.RegionUnavailable("https://ni-os.ru/id/appeal")
        assertTrue(queue.offer(source, region))
        assertEquals(region, delivery.await())
    }
}
