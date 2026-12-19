package com.github.devapro.pttdroid.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Only the optional live preview may be discarded; its input is already appended locally. */
internal class BestEffortLiveSender(
    scope:CoroutineScope,
    private val canSend:()->Boolean,
    private val send:suspend (ByteArray)->Boolean,
    private val onLost:()->Unit,
    capacity:Int=64,
) {
    private val queue=Channel<ByteArray>(capacity)
    private val failed=MutableStateFlow(false)
    private fun fail() {
        if(failed.compareAndSet(false,true)) {
            queue.cancel()
            onLost()
        }
    }
    private val worker=scope.launch(start=CoroutineStart.UNDISPATCHED) {
        try {
            for(packet in queue) {
                if(!canSend() || failed.value) break
                if(withTimeoutOrNull(250){send(packet)}!=true){fail();break}
            }
        } catch(e:CancellationException){throw e}
        catch(_:Exception){fail()}
        finally {queue.cancel()}
    }
    fun offer(packet:ByteArray) {
        if(canSend()&&!failed.value&&!queue.trySend(packet).isSuccess)fail()
    }
    suspend fun finish() {
        queue.close()
        if(withTimeoutOrNull(1000){worker.join();true}!=true){fail();worker.cancel()}
    }
}
