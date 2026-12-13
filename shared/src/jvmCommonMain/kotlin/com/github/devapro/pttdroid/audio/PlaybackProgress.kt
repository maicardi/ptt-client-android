package com.github.devapro.pttdroid.audio

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A generation-scoped, ordered native-write checkpoint. A discard, device failure or flush
 * invalidates the entire outstanding generation, so a dropped frame cannot produce a receipt.
 * Waiting on a message's last frame does not wait for later messages or the radio idle timer.
 */
class PlaybackProgress {
    private var epoch=0L
    private var submitted=0L
    private var written=0L

    @Synchronized fun checkpoint()=PlaybackCheckpoint(epoch,submitted)
    @Synchronized fun submit()=PlaybackCheckpoint(epoch,++submitted)
    @Synchronized fun invalidate(){epoch++;submitted=0;written=0}
    @Synchronized fun complete(ticket:PlaybackCheckpoint) {
        if(ticket.epoch!=epoch)return
        if(ticket.sequence==written+1)written++ else invalidate()
    }
    @Synchronized fun valid(ticket:PlaybackCheckpoint)=ticket.epoch==epoch && ticket.sequence in 0..submitted
    @Synchronized fun writtenThrough(ticket:PlaybackCheckpoint)=valid(ticket)&&written>=ticket.sequence

    /**
     * Native write completion plus the player's conservative hardware-buffer tail, not
     * evidence that a human actually heard the speaker. Failure falls back to durable replay.
     */
    suspend fun await(ticket:PlaybackCheckpoint,tailMs:Long,timeoutMs:Long=6000):Boolean =
        withTimeoutOrNull(timeoutMs) {
            while(valid(ticket)&&!writtenThrough(ticket))delay(20)
            if(!writtenThrough(ticket))return@withTimeoutOrNull false
            delay(tailMs)
            writtenThrough(ticket)
        }?:false
}
