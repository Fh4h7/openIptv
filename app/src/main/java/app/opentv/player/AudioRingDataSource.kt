/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * Serves an audio stream out of [AudioRingBuffer] — the player reads the copy that is already in
 * memory instead of opening the stream a second time.
 *
 * That is the whole reason timeshift can be instant and free here: the recorder is pulling the
 * stream anyway (it has to, to keep the two minutes), so rewinding is a cursor move inside RAM.
 * A second HTTP connection would double the load on the provider — on a single-connection IPTV
 * account it would get the audio cut off.
 *
 * Addressed by `optvaudio://ring?from=<wall clock millis>`: [from] is the moment to start
 * listening at, which is what makes "thirty seconds ago" a different media item rather than a
 * seek. At the live head the source waits for the recorder instead of reporting end-of-stream, so
 * playback never stops on its own while the station is still sending.
 */
@OptIn(UnstableApi::class)
class AudioRingDataSource(private val ring: AudioRingBuffer) : BaseDataSource(/* isNetwork = */ true) {

    private var uri: Uri = Uri.EMPTY
    private var seq: Long = 0
    private var chunkOffset: Int = 0
    private var opened = false

    @Volatile
    private var closed = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        closed = false
        val from = dataSpec.uri.getQueryParameter(URI_FROM)?.toLongOrNull() ?: ring.oldestMillis()
        seq = ring.cursorFor(from)
        chunkOffset = 0
        opened = true
        transferStarted(dataSpec)
        // Live: the end is not knowable up front.
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened) return C.RESULT_END_OF_INPUT
        var waited = 0L
        while (true) {
            if (closed) throw IOException("Audio buffer closed while reading")
            val result = ring.read(seq, chunkOffset, buffer, offset, length)
            if (result.bytes > 0) {
                seq = result.nextSeq
                chunkOffset = result.nextOffset
                bytesTransferred(result.bytes)
                return result.bytes
            }
            if (result.nextSeq != seq || result.nextOffset != chunkOffset) {
                // A step between chunks rather than a wait: loop straight round.
                seq = result.nextSeq
                chunkOffset = result.nextOffset
                continue
            }
            if (!ring.recording) {
                // The station stopped and nothing more is coming: a real end of stream.
                return C.RESULT_END_OF_INPUT
            }
            if (waited >= HEAD_WAIT_MILLIS) {
                // Long silence from a live station: let the player retry from the head rather than
                // sit on a spinner for ever.
                throw IOException("No audio arrived for ${HEAD_WAIT_MILLIS / 1000}s")
            }
            Thread.sleep(POLL_MILLIS)
            waited += POLL_MILLIS
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closed = true
        if (opened) transferEnded()
        opened = false
    }

    companion object {
        /** The query parameter carrying "start listening at this wall-clock moment". */
        const val URI_FROM = "from"

        /** Scheme the player routes to this source. */
        const val SCHEME = "optvaudio"

        private const val POLL_MILLIS = 40L
        private const val HEAD_WAIT_MILLIS = 20_000L
    }
}
