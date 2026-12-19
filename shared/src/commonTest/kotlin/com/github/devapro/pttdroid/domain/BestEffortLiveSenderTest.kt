package com.github.devapro.pttdroid.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class BestEffortLiveSenderTest {
    @Test fun stalledSocketDoesNotBlockCanonicalRecording()=runTest {
        val gate=CompletableDeferred<Boolean>()
        val recorded=mutableListOf<Int>()
        var lost=0
        val sender=BestEffortLiveSender(backgroundScope,{true},{gate.await()},{lost++},capacity=2)
        repeat(20) { index -> recorded.add(index);sender.offer(byteArrayOf(index.toByte())) }
        assertEquals((0 until 20).toList(),recorded)
        assertEquals(1,lost)
        gate.complete(false)
        runCurrent()
        sender.finish()
        assertEquals(1,lost)
    }
}
