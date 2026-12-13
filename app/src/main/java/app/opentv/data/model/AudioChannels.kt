/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.model

import kotlinx.serialization.Serializable

/**
 * An audio-only stream the viewer brings themselves — a radio station, a commentary feed, a
 * language track served as its own stream — played on top of the picture in the player.
 *
 * Deliberately not a [Channel]: a channel is catalogue data owned by a provider and stored in
 * Room, whereas these are a short hand-written list kept in the preferences, nothing to do with
 * a provider's catalogue and never offered in the guide.
 */
@Serializable
data class AudioChannel(
    val name: String,
    val url: String,
    /** `tvg-logo` from an imported playlist, when it carries one. Shown on the settings list. */
    val logoUrl: String? = null,
    /** `group-title` from an imported playlist. Only used as a hint under the name. */
    val group: String? = null,
)

/**
 * Reads an M3U/M3U8 playlist into [AudioChannel]s.
 *
 * Plenty of radio lists are a bare list of URLs with no `#EXTINF` at all, and plenty of mixed
 * playlists carry both radio and television entries, so this parser is forgiving on purpose: an
 * entry without a title is named after its host, and a line that is not a playable URL is skipped
 * rather than aborting the whole import.
 */
object AudioPlaylist {

    private val attribute = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

    /** Addresses worth asking the player to open. Anything else in a playlist is not audio. */
    private fun playable(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("rtsp://") || lower.startsWith("rtmp://") ||
            lower.startsWith("udp://") || lower.startsWith("rtp://") ||
            lower.startsWith("icy://")
    }

    /** The name a playlist entry without a title falls back to: the host it comes from. */
    private fun fallbackName(url: String): String =
        runCatching { java.net.URI(url).host ?: url }.getOrDefault(url).removePrefix("www.")

    fun parse(text: String): List<AudioChannel> {
        val out = LinkedHashMap<String, AudioChannel>()
        var pendingTitle: String? = null
        var pendingLogo: String? = null
        var pendingGroup: String? = null

        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = attribute.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    pendingLogo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                    pendingGroup = attrs["group-title"]?.takeIf { it.isNotBlank() }
                    // Everything after the first comma outside the attributes is the display name.
                    val title = line.substringAfter(',', "").trim()
                    pendingTitle = (title.takeIf { it.isNotBlank() }
                        ?: attrs["tvg-name"]?.takeIf { it.isNotBlank() })
                }
                line.startsWith("#") -> Unit
                playable(line) -> {
                    val channel = AudioChannel(
                        name = pendingTitle ?: fallbackName(line),
                        url = line,
                        logoUrl = pendingLogo,
                        group = pendingGroup,
                    )
                    // First wins: a playlist that lists the same URL twice should not double it.
                    out.putIfAbsent(channel.url, channel)
                    pendingTitle = null
                    pendingLogo = null
                    pendingGroup = null
                }
                else -> {
                    pendingTitle = null
                    pendingLogo = null
                    pendingGroup = null
                }
            }
        }
        return out.values.toList()
    }

    /** Whether [url] points at a playlist rather than at a single stream. */
    fun looksLikePlaylist(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?')
        return path.endsWith(".m3u", ignoreCase = true) || path.endsWith(".m3u8", ignoreCase = true)
    }
}
