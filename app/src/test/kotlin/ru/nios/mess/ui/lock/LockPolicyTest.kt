package ru.nios.mess.ui.lock

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LockPolicyTest {
    @get:Rule val folder = TemporaryFolder()
    private val protected = LockSession(42, LockTimeout.Seconds30)
    private val verified = protected.confirmed(42, true)

    @Test fun startupDoesNotRestoreConfirmation() {
        assertFalse(LockSession(42).confirmed(42, true).open)
        assertFalse(protected.open)
        assertFalse(protected.confirmed(42, false).open)
        assertFalse(protected.confirmed(13, true).open)
        assertTrue(verified.open)
        assertFalse(LockSession(42, verified.timeout).open)
        assertTrue(LockSession(42, LockTimeout.Off).open)
    }

    @Test fun repeatedStopDoesNotExtendGracePeriod() {
        val stopped = verified.stopped(500).stopped(5_000)
        assertFalse(stopped.open)
        assertTrue(stopped.started(30_499).open)
        assertFalse(stopped.started(30_500).open)
        assertFalse(stopped.started(30_500).started(30_501).open)
        assertFalse(stopped.started(499).open)
        assertFalse(protected.stopped(500).started(501).open)
    }

    @Test fun immediateLockRequiresAnotherSuccessfulCheck() {
        val stopped = LockSession(42, LockTimeout.Immediately).confirmed(42, true).stopped(10)
        val resumed = stopped.started(10)
        assertFalse(resumed.confirmed(42, false).open)
        assertTrue(resumed.confirmed(42, true).open)
    }

    @Test fun onlyMissingRecordIsOffAndWritesAreAccountScoped() {
        val dir = folder.newFolder()
        val policy = LockPolicy(dir, 42)
        assertEquals(LockTimeout.Off, policy.read())
        for (delay in LockTimeout.entries) {
            policy.write(delay)
            assertEquals(delay, LockPolicy(dir, 42).read())
            assertEquals(LockTimeout.Off, LockPolicy(dir, 13).read())
        }
        val file = dir.listFiles()!!.single()
        for (damaged in listOf("", "garbage", "29999", "-1\n")) {
            file.writeText(damaged)
            assertThrows(NoSuchElementException::class.java) { policy.read() }
        }
        assertThrows(Exception::class.java) { LockPolicy(folder.newFile(), 42).read() }
    }
}
