/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/**
 * The last [capacityMillis] of an audio stream, held in memory.
 *
 * The point of keeping it in RAM rather than on disk: a radio stream is a couple of minutes of
 * low-bitrate audio (a few megabytes), a flash chip is the wrong place to write and re-write that
 * continuously, and timeshift has to be instant — rewinding to "two minutes ago" should not wait
 * for a file to be re-read.
 *
 * The buffer is filled by one reader (the recorder thread) and emptied by one reader (the player's
 * data source), so everything is guarded by a single lock; the chunks themselves are immutable once
 * written, which keeps the lock held for a memcpy rather than a decode.
 *
 * Chunks carry the wall-clock time they arrived, and the capacity is enforced on that timeline —
 * so a stream that stalls for thirty seconds does not "keep" thirty extra seconds of audio, and one
 * that bursts does not throw away audio it has only just received. Nothing here assumes a bitrate,
 * a container or a codec: it is a byte queue with timestamps.
 */
class AudioRingBuffer(
    val capacityMillis: Long = CAPACITY_MILLIS,
    private val maxBytes: Long = MAX_BYTES,
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    class Chunk(val seq: Long, val startMillis: Long, val data: ByteArray)

    private val lock = Any()
    private val chunks = ArrayList<Chunk>()
    private var nextSeq = 1L
    private var storedBytes = 0L

    /**
     * Whether the recorder is still feeding this buffer. A player that has caught up with the head
     * waits for more while this is true, and treats the end of the buffer as end-of-stream when it
     * is false. Volatile because the recorder and the player's reader live on different threads.
     */
    @Volatile
    var recording: Boolean = false
        private set

    fun startRecording() {
        recording = true
    }

    fun stopRecording() {
        recording = false
    }

    fun append(data: ByteArray, atMillis: Long = now()) {
        if (data.isEmpty()) return
        synchronized(lock) {
            chunks.add(Chunk(nextSeq++, atMillis, data))
            storedBytes += data.size
            trimLocked()
        }
    }

    /** Drop from the front until the buffer is inside both the time and the byte budget. */
    private fun trimLocked() {
        val head = chunks.lastOrNull() ?: return
        while (chunks.size > 1) {
            val oldest = chunks[0]
            val tooOld = head.startMillis - oldest.startMillis > capacityMillis
            val tooBig = storedBytes > maxBytes
            if (!tooOld && !tooBig) break
            chunks.removeAt(0)
            storedBytes -= oldest.data.size
        }
    }

    fun clear() {
        synchronized(lock) {
            chunks.clear()
            storedBytes = 0
            nextSeq = 1L
        }
    }

    fun isEmpty(): Boolean = synchronized(lock) { chunks.isEmpty() }

    /** How much audio is in the buffer right now, in milliseconds. */
    fun bufferedMillis(): Long = synchronized(lock) {
        val oldest = chunks.firstOrNull() ?: return 0
        val head = chunks.last()
        val span = head.startMillis - oldest.startMillis
        // The head chunk's own duration is unknown; the span between timestamps is the honest
        // answer, and the buffer is trimmed on that same measure so it never exceeds capacity.
        span.coerceIn(0, capacityMillis)
    }

    /** Wall-clock time of the oldest audio still held. */
    fun oldestMillis(): Long = synchronized(lock) { chunks.firstOrNull()?.startMillis } ?: now()

    /** Wall-clock time of the newest audio held. */
    fun newestMillis(): Long = synchronized(lock) { chunks.lastOrNull()?.startMillis } ?: now()

    /** The sequence number a reader should start at to hear what arrived at or after [millis]. */
    fun cursorFor(millis: Long): Long = synchronized(lock) {
        val first = chunks.firstOrNull() ?: return nextSeq
        if (millis <= first.startMillis) return first.seq
        // The first chunk that *started* after the requested moment; if the request is newer than
        // everything held, the head — the reader then waits for the next chunk to arrive.
        chunks.firstOrNull { it.startMillis >= millis }?.seq ?: nextSeq
    }

    data class ReadResult(val bytes: Int, val nextSeq: Long, val nextOffset: Int)

    /**
     * Copy up to [length] bytes from the chunk [seq] onwards into [dst].
     *
     * Returns `bytes == 0` when the reader is at the live head and nothing new has arrived yet —
     * the caller decides whether to wait. A cursor whose chunk has already been trimmed away jumps
     * to the oldest audio still held, which is the only honest thing to do when a listener has been
     * paused beyond the two-minute window.
     */
    fun read(seq: Long, chunkOffset: Int, dst: ByteArray, dstOff: Int, length: Int): ReadResult {
        synchronized(lock) {
            if (chunks.isEmpty()) return ReadResult(0, seq, chunkOffset)
            val headSeq = chunks.last().seq
            if (seq > headSeq) return ReadResult(0, seq, chunkOffset)

            var index = -1
            for (i in 0 until chunks.size) {
                if (chunks[i].seq == seq) { index = i; break }
            }
            val chunk: Chunk
            val offset: Int
            if (index < 0) {
                // Trimmed away while the listener was behind: rejoin at the oldest audio held,
                // from its first byte.
                chunk = chunks[0]
                offset = 0
            } else {
                chunk = chunks[index]
                offset = chunkOffset.coerceIn(0, chunk.data.size)
            }
            val available = chunk.data.size - offset
            if (available > 0) {
                val copy = minOf(available, length)
                System.arraycopy(chunk.data, offset, dst, dstOff, copy)
                val nextOffset = offset + copy
                return if (nextOffset >= chunk.data.size) {
                    ReadResult(copy, chunk.seq + 1, 0)
                } else {
                    ReadResult(copy, chunk.seq, nextOffset)
                }
            }
            // The chunk is fully read; step to the next one if it exists, else wait at the head.
            return if (chunk.seq < headSeq) ReadResult(0, chunk.seq + 1, 0) else ReadResult(0, seq, chunkOffset)
        }
    }

    companion object {
        /** Two minutes, the window the player offers timeshift over. */
        const val CAPACITY_MILLIS: Long = 120_000L

        /**
         * A hard ceiling on what two minutes is allowed to cost. A 320 kbit/s stream is 4.8 MB for
         * two minutes, so this only bites on something pathological — an uncompressed stream, or a
         * provider that ignores the request and sends a video track along with the audio. Better to
         * shorten the window than to be killed by the system on a cheap box.
         */
        const val MAX_BYTES: Long = 24L * 1024 * 1024
    }
}
