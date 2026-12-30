package com.lagradost.cloudstream3.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChallengeWaitTest {
    @Test
    fun aClearanceThatIsNotTheOneItStartedWithEndsTheWait() {
        val wait = ChallengeWait("old", startedAt = 0L, giveUpMs = 15_000L)

        assertEquals(
            ChallengeWait.State.WAITING,
            wait.check("cf_clearance=old; other=1", 1_000L)
        )
        assertEquals(
            ChallengeWait.State.SOLVED,
            wait.check("cf_clearance=new; other=1", 1_000L)
        )
    }

    @Test
    fun aStoreWithNoClearanceIsNotASolve() {
        val wait = ChallengeWait(null, startedAt = 0L)

        assertEquals(ChallengeWait.State.WAITING, wait.check(null, 1_000L))
        assertEquals(ChallengeWait.State.WAITING, wait.check("session=1", 1_000L))
    }

    @Test
    fun aFirstClearanceIsASolveWhenThereWasNoneBefore() {
        val wait = ChallengeWait(null, startedAt = 0L)

        assertEquals(
            ChallengeWait.State.SOLVED,
            wait.check("cf_clearance=fresh", 500L)
        )
    }

    @Test
    fun theSameClearanceIsNeverASolve() {
        val wait = ChallengeWait("same", startedAt = 0L)

        assertEquals(
            ChallengeWait.State.WAITING,
            wait.check("cf_clearance=same", 14_999L)
        )
    }

    @Test
    fun theWaitGivesUpAtItsOwnTime() {
        val wait = ChallengeWait("old", startedAt = 0L, giveUpMs = 15_000L)

        assertEquals(ChallengeWait.State.WAITING, wait.check("cf_clearance=old", 14_999L))
        assertEquals(ChallengeWait.State.GAVE_UP, wait.check("cf_clearance=old", 15_000L))
    }

    @Test
    fun aSolveAfterTheDeadlineStillCountsAsASolve() {
        // The cookie is checked first: a clearance that changed at the last moment is a pass.
        val wait = ChallengeWait("old", startedAt = 0L, giveUpMs = 15_000L)

        assertEquals(ChallengeWait.State.SOLVED, wait.check("cf_clearance=new", 15_100L))
    }

    @Test
    fun theClearanceIsReadOutOfAMessyHeader() {
        assertEquals("abc", clearanceValue("a=1; cf_clearance=abc; b=2"))
        assertEquals("abc", clearanceValue("cf_clearance=abc"))
        assertNull(clearanceValue("cf_clearance=; a=1"))
        assertNull(clearanceValue("garbage"))
        assertNull(clearanceValue(null))
    }
}
