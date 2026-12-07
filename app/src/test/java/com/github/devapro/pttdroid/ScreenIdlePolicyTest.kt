package com.github.devapro.pttdroid

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenIdlePolicyTest {
    @Test fun childDimsAtOneMinuteAndReleasesAtFive() {
        val p = ScreenIdlePolicy(5, true, 15)
        assertEquals(ScreenIdleDecision(true, false, 60000L), p.decision(0, false))
        assertEquals(ScreenIdleDecision(true, true, 240000L), p.decision(60000, false))
        assertEquals(ScreenIdleDecision(false, true, null), p.decision(300000, false))
    }
    @Test fun allFiniteTimeoutsReleaseAtDeadline() {
        for (minutes in listOf(1, 3, 5, 10)) {
            val p = ScreenIdlePolicy(minutes)
            val deadline = minutes * 60000L
            assertEquals(true, p.decision(deadline - 1, false).keepAwake)
            assertEquals(false, p.decision(deadline, false).keepAwake)
        }
    }
    @Test fun systemDefaultDoesNotOverrideKeepAwakeWhileIdle() {
        assertEquals(ScreenIdleDecision(false, false, 60000L), ScreenIdlePolicy().decision(0, false))
        assertEquals(ScreenIdleDecision(false, true, null), ScreenIdlePolicy().decision(60000, false))
    }
    @Test fun neverStillDimsAndAudioRestores() {
        val p = ScreenIdlePolicy(-1)
        assertEquals(ScreenIdleDecision(true, true, null), p.decision(900000, false))
        assertEquals(ScreenIdleDecision(true, false, null), p.decision(900000, true))
    }
    @Test fun dimCanBeDisabled() {
        assertEquals(ScreenIdleDecision(true, false, null), ScreenIdlePolicy(-1, false).decision(900000, false))
    }
}
