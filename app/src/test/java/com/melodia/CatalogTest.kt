/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia

import com.melodia.net.Catalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsers are tested on real payloads captured from the live APIs. */
class CatalogTest {

    private val youTube = """
    {"title":"Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams, Nile Rodgers","author_name":"DaftPunkVEVO","type":"video"}
    """.trimIndent()

    private val spotify = """
    {"html":"<iframe style=\"border-radius: 12px\" title=\"Spotify Embed: Get Lucky (feat. Pharrell Williams and Nile Rodgers)\" src=\"https://open.spotify.com/embed/track/69kOkLUCkxIZYexIgSG8rq\"></iframe>"}
    """.trimIndent()

    private val deezerTrack = """
    {"id":66609426,"title":"Get Lucky (Radio Edit - feat. Pharrell Williams and Nile Rodgers)","bpm":116.13,"gain":-10.9,
     "release_date":"2013-04-19","artist":{"id":27,"name":"Daft Punk"},"link":"https://www.deezer.com/track/66609426",
     "preview":"https://cdnt-preview.dzcdn.net/api/1/1/1/b/f/0/x.mp3"}
    """.trimIndent()

    private val deezerSearch = """
    {"data":[{"id":1,"title":"Tamally Maak","artist":{"name":"Amr Diab"},"preview":"https://p/1.mp3","link":"https://www.deezer.com/track/1"},
             {"id":2,"title":"Tamly Maak","artist":{"name":"Isaac Roman"},"preview":"https://p/2.mp3","link":"https://www.deezer.com/track/2"}]}
    """.trimIndent()

    private val itunes = """
    {"resultCount":2,"results":[{"trackName":"Tamly Maak","artistName":"Amr Diab","previewUrl":"https://a/1.m4a","trackViewUrl":"https://music.apple.com/x"},
                                {"wrapperType":"artist"}]}
    """.trimIndent()

    @Test
    fun youtubeLinkResolvesToArtistAndTitle() {
        val s = Catalog.parseYouTubeOEmbed(youTube)
        assertEquals("Daft Punk", s.artist)
        assertTrue(s.title.startsWith("Get Lucky"))
    }

    @Test
    fun spotifyLinkResolvesTitle() {
        val s = Catalog.parseSpotifyOEmbed(spotify)
        assertTrue(s.title.startsWith("Get Lucky"))
    }

    @Test
    fun linkKindsAreRecognised() {
        assertEquals("youtube", Catalog.linkKind("https://www.youtube.com/watch?v=5NV6Rdv1a3I"))
        assertEquals("youtube", Catalog.linkKind("https://youtu.be/5NV6Rdv1a3I"))
        assertEquals("spotify", Catalog.linkKind("https://open.spotify.com/track/69kOkLUCkxIZYexIgSG8rq"))
        assertEquals("deezer", Catalog.linkKind("https://www.deezer.com/track/66609426"))
        assertEquals("apple", Catalog.linkKind("https://music.apple.com/us/album/x/1?i=2"))
        assertNull(Catalog.linkKind("https://example.com/song"))
    }

    @Test
    fun deezerTrackCarriesRealBpmAndPreview() {
        val s = Catalog.parseDeezerTrack(deezerTrack)
        assertEquals("Daft Punk", s.artist)
        assertEquals(116.13, s.bpm!!, 0.001)
        assertTrue(s.previewUrl!!.startsWith("https://"))
    }

    @Test
    fun deezerSearchKeepsArtistNames() {
        val list = Catalog.parseDeezerSearch(deezerSearch)
        assertEquals(2, list.size)
        assertEquals("Amr Diab", list[0].artist)
        assertEquals("Tamally Maak", list[0].title)
    }

    @Test
    fun itunesSkipsRowsWithoutATrackName() {
        val list = Catalog.parseITunes(itunes)
        assertEquals(1, list.size)
        assertEquals("Amr Diab", list[0].artist)
    }
}
