package dev.animetts.tts

import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.CancellationException

internal enum class PlaybackPolicy { PROGRESSIVE, FULL, ADAPTIVE }

/**
 * One consumer and one PCM16 mono utterance. Only finish() may release a complete
 * buffered request. Closing after a timeout, stop or worker failure drops it.
 * The caller commits the first-audio fallback window in deliver(), never in offer().
 */
internal class PlaybackBuffer(
    private val policy: PlaybackPolicy,
    sampleRate: Int,
    private val stopped: () -> Boolean,
    private val clock: () -> Long,
    private val scratchDir: File,
    private val deliver: (ByteArray) -> Unit
) : Closeable {
    private val bytesPerSecond = sampleRate.also { require(it > 0) } * 2L
    private val pending = ArrayDeque<ByteArray>()
    private var overflow: FileChannel? = null
    private var closed = false
    private var cached: Boolean? = null
    private var firstArrival = 0L
    private var lastArrival = 0L
    private var longestInterval = 0L
    private var intervals = 0
    private var firstSize = 0
    private var received = 0L
    private var firstDelivery = 0L
    private var sent = 0L

    /** Maximum cumulative PCM shortfall against immediate 1x playback, excluding startup. */
    var deficitMs = 0L
        private set
    var bufferedMs = 0L
        private set
    /** Chunk arrival time per second of audio before Android can exert backpressure. */
    var estimatedRtf: Double? = null
        private set

    fun offer(bytes: ByteArray, immediate: Boolean = false) = guarded {
        require(bytes.isNotEmpty() && bytes.size % 2 == 0)
        check(cached == null || cached == immediate) { "PCM source changed during playback" }
        cached = immediate
        val now = clock()
        if (received == 0L) {
            firstArrival = now
            firstSize = bytes.size
        }
        received += bytes.size
        if (sent > 0 || immediate || policy == PlaybackPolicy.PROGRESSIVE) {
            write(bytes)
        } else {
            if (received > firstSize) {
                intervals++
                longestInterval = maxOf(longestInterval, now - lastArrival)
                estimatedRtf = (now - firstArrival) * bytesPerSecond.toDouble() / (1000.0 * (received - firstSize))
            }
            lastArrival = now
            if (policy == PlaybackPolicy.ADAPTIVE && ready()) {
                drain()
                write(bytes)
            } else {
                stage(bytes)
            }
        }
    }

    // Unknown utterance length. Keep slow generation buffered through EOS rather
    // than guessing how much speech remains from the number of Japanese characters.
    private fun ready(): Boolean =
        intervals >= 2 && lastArrival - firstArrival >= 100 &&
            (estimatedRtf ?: Double.POSITIVE_INFINITY) <= 0.8 &&
            received * 1000 / bytesPerSecond >= maxOf(600L, 2 * longestInterval)

    private fun stage(bytes: ByteArray) {
        if (overflow == null && received <= 2L * 1024 * 1024 && pending.size < 512) {
            pending.addLast(bytes.copyOf())
            return
        }
        // Android unlinks DELETE_ON_CLOSE files on open. The descriptor stays
        // private until the request ends, including cancellation or process death.
        val file = overflow ?: run {
            val path = File(scratchDir, "utterance-${UUID.randomUUID()}.tmp").toPath()
            FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE).also { overflow = it }
        }
        val source = ByteBuffer.wrap(bytes)
        while (source.hasRemaining()) {
            checkActive()
            check(file.write(source) > 0) { "Could not stage PCM" }
        }
    }

    private fun write(bytes: ByteArray) {
        checkActive()
        val now = clock()
        if (sent == 0L) {
            firstDelivery = now
            bufferedMs = now - firstArrival
        }
        deliver(bytes)
        deficitMs = maxOf(deficitMs, now - firstDelivery - sent * 1000 / bytesPerSecond)
        sent += bytes.size
        checkActive()
    }

    private fun drain() {
        while (pending.isNotEmpty()) write(pending.removeFirst())
        val file = overflow ?: return
        file.position(0)
        var left = file.size()
        while (left > 0) {
            checkActive()
            val block = ByteArray(minOf(8192L, left).toInt())
            val target = ByteBuffer.wrap(block)
            while (target.hasRemaining()) check(file.read(target) > 0) { "Incomplete staged PCM" }
            write(block)
            left -= block.size
        }
        file.close()
        overflow = null
    }

    fun finish() = guarded {
        check(received > 0) { "The AI engine returned no PCM" }
        drain()
        check(sent == received)
        close()
    }

    private fun checkActive() {
        if (stopped()) throw CancellationException()
    }

    private inline fun guarded(action: () -> Unit) {
        check(!closed) { "Request already ended" }
        try {
            checkActive()
            action()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun close() {
        closed = true
        pending.clear()
        overflow?.close()
        overflow = null
    }
}
