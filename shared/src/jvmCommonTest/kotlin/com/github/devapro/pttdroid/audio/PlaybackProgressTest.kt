package com.github.devapro.pttdroid.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressTest {
    @Test fun earlierBurstCompletesWithoutWaitingForSubsequentFrames()=runTest {
        val p=PlaybackProgress()
        val a=p.submit()
        val b=p.submit()
        p.complete(a)
        val receipt=async { p.await(b,1500) }
        runCurrent()
        assertFalse(receipt.isCompleted)
        p.complete(b)
        p.submit() // another burst is already queued
        advanceTimeBy(1521)
        assertTrue(receipt.await())
    }

    @Test fun droppedOrFlushedFramesCannotConfirm()=runTest {
        val p=PlaybackProgress()
        val first=p.submit()
        val second=p.submit()
        p.complete(second) // missing first native write
        assertFalse(p.await(first,10))
        assertFalse(p.await(second,10))
        val next=p.submit()
        p.complete(next)
        val receipt=async { p.await(next,1500) }
        runCurrent()
        advanceTimeBy(500)
        p.invalidate()
        assertFalse(receipt.await())
    }

    @Test fun stalledDeviceTimesOut()=runTest {
        val p=PlaybackProgress()
        val end=p.submit()
        assertFalse(p.await(end,1500,100))
    }
}
