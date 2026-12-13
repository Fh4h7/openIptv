/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.opentv.data.model.AudioChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Plays an audio-only stream alongside the picture, with a two-minute timeshift over the copy it
 * keeps in RAM.
 *
 * Two players exist in the app: the live one, which owns the video and its sound, and this one,
 * which owns only the audio channel. They are kept apart on purpose — the video player is
 * mid-programme, holding a decoder and a surface, and tearing it down to hear a radio feed would
 * lose the picture and, worse, the same source connection.
 *
 * The sound of the live channel is not stopped by this class: the caller mutes the video player's
 * volume while [state] names a channel and restores it afterwards, which is what keeps the picture
 * playing (a paused player would stall the stream and drift away from live).
 *
 * Deliberately single-connection. The recorder is the only thing that opens the station's URL, and
 * playback reads [AudioRingBuffer] instead of opening it again — that is what makes rewinding
 * instant, and what keeps the load on the provider at one connection.
 */
@OptIn(UnstableApi::class)
class AudioChannelEngine(
    private val context: Context,
    httpClient: OkHttpClient,
) {

    /**
     * What the player bar should show. [bufferedSeconds] is the length of the copy held in RAM,
     * capped at [AudioRingBuffer.CAPACITY_MILLIS]; [behindSeconds] is how far the sound is behind
     * the live station right now.
     */
    data class State(
        val channel: AudioChannel? = null,
        val bufferedSeconds: Int = 0,
        val behindSeconds: Int = 0,
        val behindMillis: Long = 0,
        val timeshiftAvailable: Boolean = true,
        val loading: Boolean = false,
        val error: String? = null,
    ) {
        val active: Boolean get() = channel != null
    }

    /** The window timeshift covers, exposed so the bar and the buttons agree on the number. */
    val timeshiftSeconds: Int = (AudioRingBuffer.CAPACITY_MILLIS / 1000L).toInt()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ring = AudioRingBuffer()

    /**
     * A client of its own: the app's shared client gives up on a call after five minutes, which is
     * right for a catalogue download and fatal for a radio station somebody leaves on all evening.
     */
    private val streamClient: OkHttpClient = httpClient.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var player: ExoPlayer? = null
    private var recorderJob: Job? = null
    private var tickerJob: Job? = null

    @Volatile
    private var activeCall: Call? = null

    /** How far behind live the listener asked to be, in milliseconds. 0 = live. */
    private var behindMillis: Long = 0L

    /** True while the station is fetched as an endless byte stream rather than a playlist. */
    private var ringActive: Boolean = false

    private var current: AudioChannel? = null

    private lateinit var progressiveFactory: ProgressiveMediaSource.Factory
    private lateinit var hlsFactory: HlsMediaSource.Factory

    // ---- Public surface -------------------------------------------------------------------

    fun play(channel: AudioChannel) {
        if (current?.url == channel.url && player?.playerError == null) {
            // Same station again: treat it as "back to live" rather than a restart.
            goLive()
            return
        }
        stop()
        current = channel
        behindMillis = 0
        ringActive = !StreamFormat.isHls(channel.url)
        _state.value = State(channel = channel, loading = true, timeshiftAvailable = true)
        if (ringActive) {
            ring.clear()
            ring.startRecording()
            startRecorder(channel)
        }
        startPlayback(channel)
        startTicker()
    }

    /** Turn the audio channel off; the caller restores the live channel's sound. */
    fun stop() {
        recorderJob?.cancel()
        recorderJob = null
        tickerJob?.cancel()
        tickerJob = null
        runCatching { activeCall?.cancel() }
        activeCall = null
        ring.stopRecording()
        ring.clear()
        runCatching { player?.stop() }
        runCatching { player?.clearMediaItems() }
        current = null
        behindMillis = 0
        _state.value = State()
    }

    /**
     * Step back [seconds] into the last two minutes. Beyond what has actually arrived the request is
     * clamped, so holding the button parks the listener at the start of the buffer instead of
     * jumping into audio that was never recorded.
     */
    fun timeshiftBack(seconds: Int) {
        val channel = current ?: return
        if (!ringActive) {
            // A playlist stream: the player's own live window is the only history there is, and it
            // clamps a seek beyond its start by itself.
            val p = player ?: return
            val target = (p.currentPosition - seconds * 1000L).coerceAtLeast(0L)
            runCatching { p.seekTo(target) }
            return
        }
        val buffered = ring.bufferedMillis()
        if (buffered <= 0) return
        behindMillis = (behindMillis + seconds * 1000L).coerceAtMost(buffered)
        startPlayback(channel)
    }

    /**
     * Move the listening point by [deltaMillis] relative to where it is now: positive means more
     * delay (further behind live), negative means less. Clamped between live and what is buffered.
     */
    fun shiftBy(deltaMillis: Long) {
        val channel = current ?: return
        if (!ringActive) {
            val p = player ?: return
            val target = (p.currentPosition - deltaMillis).coerceAtLeast(0L)
            runCatching { p.seekTo(target) }
            return
        }
        val buffered = ring.bufferedMillis()
        if (buffered <= 0) return
        val next = (behindMillis + deltaMillis).coerceIn(0L, buffered)
        if (next == behindMillis) return
        behindMillis = next
        startPlayback(channel)
    }

    /** Back to the live station, keeping the buffer. */
    fun goLive() {
        val channel = current ?: return
        if (!ringActive) {
            val p = player ?: return
            runCatching { p.seekToDefaultPosition() }
            return
        }
        if (behindMillis == 0L && player?.playbackState != Player.STATE_IDLE) return
        behindMillis = 0
        startPlayback(channel)
    }

    fun release() {
        stop()
        runCatching { player?.release() }
        player = null
        scope.cancel()
    }

    // ---- Playback -------------------------------------------------------------------------

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val httpFactory = OkHttpDataSource.Factory(streamClient).apply {
            setDefaultRequestProperties(mapOf("User-Agent" to DEFAULT_USER_AGENT))
        }
        val ringSource = androidx.media3.datasource.DataSource.Factory { AudioRingDataSource(ring) }
        val routing = RoutingDataSourceFactory(
            DefaultDataSource.Factory(context, httpFactory),
            mapOf(AudioRingDataSource.SCHEME to ringSource),
        )
        progressiveFactory = ProgressiveMediaSource.Factory(routing)
        hlsFactory = HlsMediaSource.Factory(routing)
        val created = ExoPlayer.Builder(context).build().apply {
            // Focus stays with the live player, which keeps playing (silently). Asking for focus
            // here would make the two of them pause each other in turn.
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ false,
            )
            setHandleAudioBecomingNoisy(false)
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_READY -> _state.update { it.copy(loading = false) }
                        Player.STATE_ENDED -> _state.update { it.copy(loading = false) }
                        else -> Unit
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    _state.update {
                        it.copy(loading = false, error = error.errorCodeName)
                    }
                }
            })
        }
        player = created
        return created
    }

    private fun startPlayback(channel: AudioChannel) {
        val p = ensurePlayer()
        val source: MediaSource = if (ringActive) {
            val from = (System.currentTimeMillis() - behindMillis)
            val uri = Uri.parse("${AudioRingDataSource.SCHEME}://ring/audio")
                .buildUpon()
                .appendQueryParameter(AudioRingDataSource.URI_FROM, from.toString())
                .build()
            progressiveFactory.createMediaSource(MediaItem.fromUri(uri))
        } else {
            hlsFactory.createMediaSource(MediaItem.fromUri(channel.url))
        }
        runCatching {
            p.stop()
            p.setMediaSource(source)
            p.playWhenReady = true
            p.prepare()
        }.onFailure { t ->
            _state.update { it.copy(loading = false, error = t.message) }
        }
        _state.update { it.copy(loading = true, error = null) }
    }

    // ---- Recording the stream into RAM -----------------------------------------------------

    private fun startRecorder(channel: AudioChannel) {
        recorderJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val call = streamClient.newCall(
                    Request.Builder()
                        .url(channel.url)
                        .header("User-Agent", DEFAULT_USER_AGENT)
                        .header("Icy-MetaData", "0")
                        .build(),
                )
                activeCall = call
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val body = response.body ?: throw IOException("empty response")
                        val input = body.byteStream()
                        val buffer = ByteArray(READ_CHUNK_BYTES)
                        while (isActive) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read > 0) ring.append(buffer.copyOf(read))
                        }
                    }
                } catch (_: IOException) {
                    // Dropped or offline: reconnect on the next pass.
                } catch (_: IllegalStateException) {
                    // Cancelled while reading.
                } finally {
                    activeCall = null
                    runCatching { call.cancel() }
                }
                if (!isActive) break
                // A station that simply ends, or a provider that drops the connection: reconnect
                // quietly. The listener keeps hearing whatever is still in the buffer meanwhile.
                delay(RECONNECT_MILLIS)
            }
            ring.stopRecording()
        }
    }

    // ---- Progress -------------------------------------------------------------------------

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                val buffered = if (ringActive) {
                    (ring.bufferedMillis() / 1000L).toInt()
                } else {
                    val offset = player?.currentLiveOffset ?: C.TIME_UNSET
                    if (offset == C.TIME_UNSET) 0 else (offset / 1000L).toInt().coerceIn(0, timeshiftSeconds)
                }
                val behind = if (ringActive) {
                    (behindMillis / 1000L).toInt().coerceIn(0, timeshiftSeconds)
                } else {
                    buffered
                }
                _state.update {
                    it.copy(
                        bufferedSeconds = buffered.coerceIn(0, timeshiftSeconds),
                        behindSeconds = behind,
                        behindMillis = if (ringActive) this@AudioChannelEngine.behindMillis else buffered * 1000L,
                    )
                }
                delay(TICK_MILLIS)
            }
        }
    }

    companion object {
        /** Browsers get 403'd far less often with something that names a player. */
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

        private const val READ_CHUNK_BYTES = 32 * 1024
        private const val RECONNECT_MILLIS = 1_500L
        private const val TICK_MILLIS = 500L
    }
}
