/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.player.AudioRingBuffer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AudioRingBufferTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `the buffer never grows past its window`() {
        val ring = AudioRingBuffer(capacityMillis = 10_000)

        // One chunk a second, for thirty seconds.
        for (second in 0 until 30) {
            ring.append(bytes(second), atMillis = second * 1_000L)
        }

        assertThat(ring.bufferedMillis()).isAtMost(10_000L)
        // The oldest ten seconds are what is left: seconds 19..29 (29 - 19 = the window).
        assertThat(ring.oldestMillis()).isEqualTo(19_000L)
        assertThat(ring.newestMillis()).isEqualTo(29_000L)
    }

    @Test
    fun `a cursor starts at the first chunk at or after the requested moment`() {
        val ring = AudioRingBuffer(capacityMillis = 60_000)
        ring.append(bytes(1), atMillis = 1_000)
        ring.append(bytes(2), atMillis = 2_000)
        ring.append(bytes(3), atMillis = 3_000)

        assertThat(ring.cursorFor(0)).isEqualTo(1L)
        assertThat(ring.cursorFor(2_500)).isEqualTo(3L)
        // Newer than anything held: the reader waits for what comes next.
        assertThat(ring.cursorFor(9_000)).isEqualTo(4L)
    }

    @Test
    fun `reads walk across chunk boundaries`() {
        val ring = AudioRingBuffer()
        ring.append(bytes(1, 2, 3), atMillis = 1_000)
        ring.append(bytes(4, 5, 6), atMillis = 2_000)

        val target = ByteArray(4)
        var seq = ring.cursorFor(0)
        var offset = 0
        var read = ring.read(seq, offset, target, 0, 4)
        seq = read.nextSeq
        offset = read.nextOffset

        assertThat(read.bytes).isEqualTo(3)
        assertThat(target.map { it.toInt() }).containsExactly(1, 2, 3, 0).inOrder()

        read = ring.read(seq, offset, target, 0, 4)
        assertThat(read.bytes).isEqualTo(3)
        assertThat(target.take(3).map { it.toInt() }).containsExactly(4, 5, 6).inOrder()
    }

    @Test
    fun `a reader at the live head gets nothing rather than the end of the stream`() {
        val ring = AudioRingBuffer()
        ring.startRecording()
        ring.append(bytes(1), atMillis = 1_000)

        // Read the whole chunk, which lands the cursor past the head.
        val target = ByteArray(8)
        val first = ring.read(1L, 0, target, 0, 8)
        assertThat(first.bytes).isEqualTo(1)
        assertThat(first.nextSeq).isEqualTo(2L)

        val second = ring.read(first.nextSeq, first.nextOffset, target, 0, 8)
        assertThat(second.bytes).isEqualTo(0)
        assertThat(ring.recording).isTrue()
    }

    @Test
    fun `a reader left behind by the trim rejoins at the oldest audio held`() {
        val ring = AudioRingBuffer(capacityMillis = 5_000)
        for (second in 0 until 20) {
            ring.append(bytes(second), atMillis = second * 1_000L)
        }

        // Cursor 1 was trimmed away a long time ago.
        val target = ByteArray(4)
        val result = ring.read(1L, 0, target, 0, 1)

        assertThat(result.bytes).isEqualTo(1)
        assertThat(target[0]).isEqualTo(14.toByte())
    }
}
