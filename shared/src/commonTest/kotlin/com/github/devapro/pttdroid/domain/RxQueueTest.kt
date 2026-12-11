package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.audio.AudioConfig
import kotlin.test.*

class RxQueueTest {
    private fun pcm(value: Int) = ByteArray(AudioConfig.FRAME_BYTES) { value.toByte() }
    private val a = RxSource(1, true)
    private val b = RxSource(2, false)
    private val sa = RxSpeaker(1, "Family", "A")
    private val sb = RxSpeaker(2, "Other", "B")

    @Test fun streams_first_and_queues_second_until_first_ends() {
        val records = mutableListOf<RxArchive>()
        val q = RxQueue({ 0L }, { records.add(it) })
        q.begin(a, "a", sa)
        q.audio(a, sa, pcm(1))
        q.begin(b, "b", sb)
        q.audio(b, sb, pcm(2))
        q.finish(b)
        assertEquals(1, q.waiting)
        assertEquals(sa, q.next()?.speaker)
        assertNull(q.next(), "do not interleave another channel while first holds floor")
        q.audio(a, sa, pcm(3))
        q.finish(a)
        assertEquals(3.toByte(), q.next()?.pcm?.first())
        assertEquals(sb, q.next()?.speaker)
        assertNull(q.next())
        assertFalse(q.busy)
        assertEquals(2, records.size)
    }

    @Test fun overflow_drops_oldest_unplayed_audio_but_archives_it() {
        val records = mutableListOf<RxArchive>()
        val q = RxQueue({ 0L }, { records.add(it) }, maxFrames = 2)
        q.begin(a, "a", sa)
        q.audio(a, sa, pcm(1)); q.audio(a, sa, pcm(2))
        q.begin(b, "b", sb)
        q.audio(b, sb, pcm(3))
        q.finish(a); q.finish(b)
        assertEquals(1, q.pendingFrames)
        assertEquals(sb, q.next()?.speaker)
        assertFalse(q.busy)
        assertEquals(2, records.first { it.speaker == sa }.frames.size)
    }

    @Test fun pause_leaves_remaining_frames_in_fifo() {
        val records = mutableListOf<RxArchive>()
        val q = RxQueue({ 0L }, { records.add(it) })
        q.begin(a, "a", sa)
        q.audio(a, sa, pcm(1)); q.audio(a, sa, pcm(2))
        assertEquals(1.toByte(), q.next()?.pcm?.first())
        // While playback is paused, only network input continues.
        q.begin(b, "b", sb); q.audio(b, sb, pcm(3)); q.finish(b)
        q.audio(a, sa, pcm(4)); q.finish(a)
        assertEquals(3, q.pendingFrames)
        assertEquals(2.toByte(), q.next()?.pcm?.first())
        assertEquals(4.toByte(), q.next()?.pcm?.first())
        assertEquals(3.toByte(), q.next()?.pcm?.first())
        assertFalse(q.busy)
    }

    @Test fun dnd_archives_without_playing_even_after_mode_changes() {
        val records = mutableListOf<RxArchive>()
        val q = RxQueue({ 0L }, { records.add(it) }, archiveFrames = 2)
        assertTrue(q.begin(a, "a", sa, deferred = true))
        assertFalse(q.begin(a, "a", sa, deferred = true))
        q.audio(a, sa, pcm(1), deferred = true)
        q.audio(a, sa, pcm(2), deferred = true)
        q.audio(a, sa, pcm(3), deferred = false)
        q.finish(a)
        assertNull(q.next())
        assertFalse(q.busy)
        assertEquals(3, records.sumOf { it.frames.size })
        assertTrue(records.all { it.unheard })
    }

    @Test fun reliableGroupKeepsOneIdAndArchivesAfterPlaybackDrains() {
        val records=mutableListOf<RxArchive>()
        val q=RxQueue({0L},{records.add(it)})
        val source=RxSource(2,false,"family")
        val id="123e4567-e89b-12d3-a456-426614174000"
        q.begin(source,"sender",sb,deliveryId=id,startedAt=1000)
        q.audio(source,sb,pcm(1));q.audio(source,sb,pcm(2))
        q.finish(source)
        assertTrue(records.isEmpty())
        assertNotNull(q.next());assertNotNull(q.next())
        assertFalse(q.busy)
        val r=records.single()
        assertEquals(id,r.deliveryId)
        assertEquals(1000L,r.startedAt)
        assertFalse(r.unheard)
        assertEquals(2,r.frames.size)
    }

    @Test fun reliablePartialOrMutedNeverClaimsCompleteLivePlayback() {
        val records=mutableListOf<RxArchive>()
        val q=RxQueue({0L},{records.add(it)},archiveFrames=2)
        val source=RxSource(2,false,"family")
        val id="123e4567-e89b-12d3-a456-426614174000"
        q.begin(source,"sender",sb,deferred=true,deliveryId=id)
        q.audio(source,sb,pcm(1),true);q.audio(source,sb,pcm(2),true);q.audio(source,sb,pcm(3),true)
        q.finish(source)
        assertEquals(1,records.size)
        assertTrue(records.single().unheard)
        assertEquals(2,records.single().frames.size)
        assertEquals(id,records.single().deliveryId)
        assertFalse(q.busy)
    }

    @Test fun disconnect_keeps_partial_history() {
        val records = mutableListOf<RxArchive>()
        val q = RxQueue({ 0L }, { records.add(it) })
        q.begin(a, "a", sa); q.audio(a, sa, pcm(1))
        q.clear()
        assertFalse(q.busy)
        assertEquals(1, records.single().frames.size)
    }
}
