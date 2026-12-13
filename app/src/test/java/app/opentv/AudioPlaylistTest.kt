/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.AudioPlaylist
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AudioPlaylistTest {

    @Test
    fun `extended entries keep their title, logo and group`() {
        val channels = AudioPlaylist.parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-logo="http://img/r1.png" group-title="Radio",Radio One
            http://host/radio1.mp3
            #EXTINF:-1 group-title="Quran",Quran Radio
            http://host/quran.aac
            """.trimIndent(),
        )

        assertThat(channels).hasSize(2)
        assertThat(channels[0].name).isEqualTo("Radio One")
        assertThat(channels[0].logoUrl).isEqualTo("http://img/r1.png")
        assertThat(channels[0].group).isEqualTo("Radio")
        assertThat(channels[1].name).isEqualTo("Quran Radio")
        assertThat(channels[1].group).isEqualTo("Quran")
    }

    @Test
    fun `a bare list of URLs is still a playlist`() {
        val channels = AudioPlaylist.parse(
            """
            http://a.example/one.mp3
            https://b.example/two
            """.trimIndent(),
        )

        assertThat(channels).hasSize(2)
        assertThat(channels[0].name).isEqualTo("a.example")
        assertThat(channels[1].name).isEqualTo("b.example")
    }

    @Test
    fun `television entries without a stream are ignored rather than breaking the import`() {
        val channels = AudioPlaylist.parse(
            """
            #EXTM3U
            #EXTINF:-1,Channel with no address
            #EXTINF:-1,Good one
            http://host/good.mp3
            not a url at all
            """.trimIndent(),
        )

        assertThat(channels.map { it.name }).containsExactly("Good one")
    }

    @Test
    fun `the same stream twice is kept once`() {
        val channels = AudioPlaylist.parse(
            """
            #EXTINF:-1,First name
            http://host/same.mp3
            #EXTINF:-1,Second name
            http://host/same.mp3
            """.trimIndent(),
        )

        assertThat(channels).hasSize(1)
        assertThat(channels[0].name).isEqualTo("First name")
    }

    @Test
    fun `a playlist address is recognised with a query string`() {
        assertThat(AudioPlaylist.looksLikePlaylist("http://host/list.m3u?token=1")).isTrue()
        assertThat(AudioPlaylist.looksLikePlaylist("http://host/list.M3U8")).isTrue()
        assertThat(AudioPlaylist.looksLikePlaylist("http://host/stream.mp3")).isFalse()
    }
}
