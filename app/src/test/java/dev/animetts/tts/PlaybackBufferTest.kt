package dev.animetts.tts

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException

class PlaybackBufferTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 0L
    private var stop = false
    private val played = ByteArrayOutputStream()

    // At 8 kHz each 3200-byte block represents 200 ms of mono PCM16.
    private fun block(index: Int) = ByteArray(3200) { (it + index).toByte() }
    private fun buffer(policy: PlaybackPolicy, write: (ByteArray) -> Unit = { played.write(it) }) =
        PlaybackBuffer(policy, 8000, { stop }, { now }, folder.root, write)

    @Test fun cachedSpeechAlwaysBypassesDelay() {
        for (policy in PlaybackPolicy.entries) {
            played.reset()
            val playback = buffer(policy)
            playback.offer(block(0), immediate = true)
            assertArrayEquals(block(0), played.toByteArray())
            playback.offer(block(1), immediate = true)
            playback.finish()
            assertEquals(0L, playback.bufferedMs)
            assertEquals(0L, playback.deficitMs)
            assertNull(playback.estimatedRtf)
        }
    }

    @Test fun progressivePreservesCallbacksAndMeasuresCumulativeShortfall() {
        val playback = buffer(PlaybackPolicy.PROGRESSIVE)
        now = 2000
        playback.offer(block(0))
        assertArrayEquals(block(0), played.toByteArray())
        now += 700
        playback.offer(block(1))
        assertEquals(500L, playback.deficitMs)
        now += 600
        playback.offer(block(2))
        playback.offer(block(3))
        playback.finish()
        assertEquals(900L, playback.deficitMs)
        assertEquals(0L, playback.bufferedMs)
        assertArrayEquals(block(0) + block(1) + block(2) + block(3), played.toByteArray())
    }

    @Test fun fullAndAdaptiveWaitForSlowInferenceAndPreserveAudio() {
        for (policy in listOf(PlaybackPolicy.FULL, PlaybackPolicy.ADAPTIVE)) {
            played.reset()
            val playback = buffer(policy)
            val reusable = block(0)
            playback.offer(reusable)
            now += 600
            block(1).copyInto(reusable)
            playback.offer(reusable)
            now += 600
            playback.offer(block(2))
            assertEquals(0, played.size())
            assertEquals(3.0, checkNotNull(playback.estimatedRtf), 0.00001)
            now += 5
            playback.finish()
            assertArrayEquals(block(0) + block(1) + block(2), played.toByteArray())
            assertEquals(1205L, playback.bufferedMs)
            assertEquals(0L, playback.deficitMs)
        }
    }

    @Test fun adaptiveUsesPostStartupThroughputAndReleasesFasterStreamWithReserve() {
        val playback = buffer(PlaybackPolicy.ADAPTIVE)
        now = 9000
        playback.offer(block(0))
        now += 100
        playback.offer(block(1))
        assertEquals(0, played.size())
        now += 100
        playback.offer(block(2))
        assertArrayEquals(block(0) + block(1) + block(2), played.toByteArray())
        assertEquals(0.5, checkNotNull(playback.estimatedRtf), 0.00001)
        now += 400
        playback.offer(block(3))
        assertEquals(12800, played.size())
        playback.finish()
        assertEquals(200L, playback.bufferedMs)
        assertEquals(0L, playback.deficitMs)
    }

    @Test fun adaptiveRejectsMisleadingBurstAndLargeRecentGap() {
        val playback = buffer(PlaybackPolicy.ADAPTIVE)
        repeat(3) { playback.offer(block(it)) }
        assertEquals(0, played.size())
        now += 450
        playback.offer(block(3))
        assertEquals(0, played.size())
        playback.finish()
        assertEquals(12800, played.size())
    }

    @Test fun stopBeforeCompletionDiscardsQueuedSpeechAndNextRequestIsIsolated() {
        val playback = buffer(PlaybackPolicy.FULL)
        playback.offer(block(1))
        stop = true
        assertThrows(CancellationException::class.java) { playback.finish() }
        assertEquals(0, played.size())
        stop = false
        assertThrows(IllegalStateException::class.java) { playback.finish() }
        val next = buffer(PlaybackPolicy.FULL)
        next.offer(block(2))
        next.finish()
        assertArrayEquals(block(2), played.toByteArray())
    }

    @Test fun cancellationDuringDrainAndCallbackFailureAreTerminal() {
        val playback = buffer(PlaybackPolicy.FULL) { played.write(it); stop = true }
        playback.offer(block(1))
        playback.offer(block(2))
        assertThrows(CancellationException::class.java) { playback.finish() }
        assertArrayEquals(block(1), played.toByteArray())
        stop = false
        val failed = buffer(PlaybackPolicy.FULL) { played.write(it); error("Rejected") }
        failed.offer(block(3))
        failed.offer(block(4))
        assertThrows(IllegalStateException::class.java) { failed.finish() }
        assertThrows(IllegalStateException::class.java) { failed.finish() }
        assertArrayEquals(block(1) + block(3), played.toByteArray())
    }

    @Test fun timeoutDiscardsStagedPcmAndFallbackWindowClosesOnFirstDeliveryOnly() {
        val window = FirstAudioWindow(0, 500)
        buffer(PlaybackPolicy.FULL) { window.accept(now); played.write(it) }.use {
            now = 100
            it.offer(block(1))
            now = 500
            assertTrue(window.canFallback)
            assertEquals(0L, window.remaining(now))
        }
        assertEquals(0, played.size())
        now = 200
        val completed = buffer(PlaybackPolicy.FULL) { window.accept(now); played.write(it) }
        completed.offer(block(2))
        completed.finish()
        assertFalse(window.canFallback)
        assertArrayEquals(block(2), played.toByteArray())
    }

    @Test fun rejectMalformedEmptyOrMixedSourceWithoutDraining() {
        assertThrows(IllegalStateException::class.java) { buffer(PlaybackPolicy.FULL).finish() }
        val odd = buffer(PlaybackPolicy.FULL)
        odd.offer(block(1))
        assertThrows(IllegalArgumentException::class.java) { odd.offer(ByteArray(1)) }
        val mixed = buffer(PlaybackPolicy.FULL)
        mixed.offer(block(2))
        assertThrows(IllegalStateException::class.java) { mixed.offer(block(3), immediate = true) }
        assertEquals(0, played.size())
    }

    @Test fun longSpeechSpillsToPrivateStorageAndLeavesNoFileAfterSuccessOrStop() {
        val speech = ByteArray(2 * 1024 * 1024 + 9000) { (it % 239).toByte() }
        val playback = buffer(PlaybackPolicy.FULL)
        playback.offer(block(0))
        playback.offer(speech)
        playback.offer(block(1))
        assertEquals(0, played.size())
        playback.finish()
        assertArrayEquals(block(0) + speech + block(1), played.toByteArray())
        assertTrue(folder.root.listFiles()!!.isEmpty())
        val interrupted = buffer(PlaybackPolicy.FULL)
        interrupted.offer(speech)
        stop = true
        assertThrows(CancellationException::class.java) { interrupted.finish() }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }
}
