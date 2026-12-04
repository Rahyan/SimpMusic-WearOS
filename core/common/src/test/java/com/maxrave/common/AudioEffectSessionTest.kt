package com.maxrave.common

import org.junit.Assert.*
import org.junit.Test

class AudioEffectSessionTest {
    @Test fun waitsForAssignedSession() {
        val state = AudioEffectSession()
        assertTrue(state.update(0, true).isEmpty())
        assertTrue(state.update(-1, true).isEmpty())
        assertEquals(listOf(AudioEffectSession.Command(true, 17)), state.update(17, true))
    }

    @Test fun replacementClosesTheOldIdBeforeOpeningTheNewId() {
        val state = AudioEffectSession()
        state.update(17, true)
        assertEquals(listOf(AudioEffectSession.Command(false, 17), AudioEffectSession.Command(true, 23)), state.update(23, true))
        assertTrue(state.update(23, true).isEmpty())
    }

    @Test fun pauseOrReleaseClosesThePreviouslyAnnouncedSessionEvenIfCurrentIdChanged() {
        val state = AudioEffectSession()
        state.update(17, true)
        assertEquals(listOf(AudioEffectSession.Command(false, 17)), state.update(23, false))
        assertTrue(state.update(0, false).isEmpty())
    }

    @Test fun pausedSessionChangesStayClosedUntilResume() {
        val state = AudioEffectSession()
        assertTrue(state.update(17, false).isEmpty())
        assertTrue(state.update(23, false).isEmpty())
        assertEquals(listOf(AudioEffectSession.Command(true, 23)), state.update(23, true))
    }

    @Test fun lossOfSessionClosesEffectsAndLaterSessionCanReopen() {
        val state = AudioEffectSession()
        state.update(17, true)
        assertEquals(listOf(AudioEffectSession.Command(false, 17)), state.update(0, true))
        assertEquals(listOf(AudioEffectSession.Command(true, 29)), state.update(29, true))
    }
}
