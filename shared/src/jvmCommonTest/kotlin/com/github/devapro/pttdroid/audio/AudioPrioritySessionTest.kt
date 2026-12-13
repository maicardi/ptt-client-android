package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.data.settings.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AudioPrioritySessionTest {
    private class Backend:AudioPriorityBackend {
        var level:Float?=.3f
        var begins=0
        var ends=0
        var supported=true
        override fun readVolume()=level
        override fun supportsAutomaticVolume()=supported
        override fun acquire(settings:AppSettings,target:Float):AudioPriorityLease {
            begins++
            val old=level
            if(settings.autoDeviceVolume)level=target
            return AudioPriorityLease {ends++;if(level==target)level=old}
        }
    }

    @Test fun fortyMessagesShareOneLeaseUntilTailAndSafetyDelay()=runTest {
        val backend=Backend()
        var now=0L
        var pending=true
        val session=AudioPrioritySession(backgroundScope,backend,{pending},{now})
        session.configure(AppSettings(autoDeviceVolume=true,pauseOtherMedia=true,playbackVolume=.8f,audioReleaseSeconds=5))
        session.refreshVolume()
        repeat(40){repeat(10){assertTrue(session.beforeWrite());now+=40};now+=300;assertTrue(session.checkIdle())}
        assertEquals(1,backend.begins)
        assertEquals(.8f,backend.level)
        pending=false
        assertTrue(session.checkIdle())
        now+=4999
        assertTrue(session.checkIdle())
        assertEquals(0,backend.ends)
        now++
        assertFalse(session.checkIdle())
        assertEquals(1,backend.ends)
        assertEquals(.3f,backend.level)
        session.interrupt()
        assertEquals(1,backend.ends)
    }

    @Test fun callImmediatelyReleasesLeaseAndPreventsReacquisition()=runTest {
        val backend=Backend()
        val session=AudioPrioritySession(backgroundScope,backend,{true})
        session.configure(AppSettings(autoDeviceVolume=true,pauseOtherMedia=true,playbackVolume=.7f))
        assertTrue(session.beforeWrite())
        session.setBlocked(true)
        assertEquals(1,backend.ends)
        assertFalse(session.beforeWrite())
        session.setBlocked(false)
        assertTrue(session.beforeWrite())
        assertEquals(2,backend.begins)
        session.interrupt()
    }

    @Test fun focusLossDoesNotRequestFocusAgainOnNextFrame()=runTest {
        val backend=Backend()
        val session=AudioPrioritySession(backgroundScope,backend,{true})
        session.configure(AppSettings(autoDeviceVolume=true,pauseOtherMedia=true))
        assertTrue(session.beforeWrite())
        session.yieldFocus()
        repeat(100){assertTrue(session.beforeWrite())}
        assertEquals(1,backend.begins)
        assertEquals(1,backend.ends)
        session.interrupt()
    }

    @Test fun disabledAutomationStoresTargetWithoutChangingSystemVolumeEvenOnCommit()=runTest {
        val backend=Backend()
        val session=AudioPrioritySession(backgroundScope,backend,{false})
        session.configure(AppSettings(autoDeviceVolume=false,pauseOtherMedia=false,playbackVolume=.8f))
        session.refreshVolume()
        assertEquals(1f,session.gain())
        repeat(100){assertTrue(session.beforeWrite())}
        assertEquals(0,backend.begins)
        assertEquals(.3f,backend.level)
        session.setTarget(.5f)
        session.commitTarget(.7f)
        assertEquals(.3f,backend.level)
        assertEquals(.3f,session.deviceVolume.value)
        assertTrue(session.beforeWrite())
        assertEquals(.3f,backend.level)
        assertEquals(0,backend.begins)
    }

    @Test fun enabledAutomationAppliesCommittedTargetOnlyWhenPlaybackStartsAndRestores()=runTest {
        val backend=Backend()
        val session=AudioPrioritySession(backgroundScope,backend,{false})
        session.configure(AppSettings(autoDeviceVolume=true,pauseOtherMedia=false,playbackVolume=.8f))
        session.refreshVolume()
        session.setTarget(.5f)
        session.commitTarget(.7f)
        assertEquals(.3f,backend.level)
        assertEquals(.3f,session.deviceVolume.value)
        assertEquals(0,backend.begins)
        assertTrue(session.beforeWrite())
        assertEquals(.7f,backend.level)
        assertEquals(1,backend.begins)
        session.interrupt()
        assertEquals(.3f,backend.level)
        assertEquals(1,backend.ends)
    }

    @Test fun unavailableAutomaticControlDoesNotTurnSliderIntoSystemVolumeControl()=runTest {
        val backend=Backend().apply{supported=false}
        val session=AudioPrioritySession(backgroundScope,backend,{false})
        session.configure(AppSettings(autoDeviceVolume=true,pauseOtherMedia=false))
        session.refreshVolume()
        assertFalse(session.automaticVolumeAvailable.value)
        session.commitTarget(.9f)
        assertEquals(.3f,backend.level)
        assertEquals(.3f,session.deviceVolume.value)
        assertEquals(0,backend.begins)
    }
}
