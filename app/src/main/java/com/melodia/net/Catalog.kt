/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia.net

import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Online catalogue built only from free, key-less public APIs:
 *  - Deezer: search, real BPM, 30 s preview, related artists
 *  - iTunes Search: search + previews (strong Arabic coverage)
 *  - YouTube / Spotify oEmbed: resolve a pasted link to a title and artist
 * Nothing here uploads audio. Only the text of a search or the link itself leaves the device.
 */
data class SongRef(
    val title: String,
    val artist: String,
    val bpm: Double? = null,
    val previewUrl: String? = null,
    val link: String? = null,
    val source: String = "",
    val id: Int = 0,
    val albumId: Int = 0,
    val rank: Int = 0
)

object Catalog {

    private const val UA = "Melodia/0.1 (Android; omegalampo7@gmail.com)"

    fun httpGet(url: String, timeoutMs: Int = 8000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.setRequestProperty("User-Agent", UA)
        try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            require(code in 200..299) { "http $code" }
            return body
        } finally {
            c.disconnect()
        }
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Binary GET, for preview audio. */
    fun httpGetBytes(url: String, timeoutMs: Int = 15000): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.setRequestProperty("User-Agent", UA)
        try {
            require(c.responseCode in 200..299) { "http ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    // ---------- link resolution ----------

    fun linkKind(link: String): String? = when {
        link.contains("youtube.com/") || link.contains("youtu.be/") -> "youtube"
        link.contains("open.spotify.com/") -> "spotify"
        link.contains("deezer.com/") -> "deezer"
        link.contains("music.apple.com/") || link.contains("itunes.apple.com/") -> "apple"
        else -> null
    }

    fun parseYouTubeOEmbed(json: String): SongRef {
        val o = JSONObject(json)
        val raw = o.optString("title")
        val author = o.optString("author_name")
        return splitTitleArtist(raw, author)
    }

    fun parseSpotifyOEmbed(json: String): SongRef {
        val html = JSONObject(json).optString("html")
        val m = Regex("title=\"Spotify Embed: ([^\"]+)\"").find(html)
        val t = m?.groupValues?.get(1) ?: ""
        return splitTitleArtist(t, "")
    }

    /**
     * Video titles are messy: "Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams".
     * Strip the usual noise and split on the first dash.
     */
    fun splitTitleArtist(title: String, channel: String): SongRef {
        var t = title
        listOf("(Official Video)", "[Official Video]", "(Official Audio)", "[Official Audio]", "(Lyrics)", "[Lyrics]",
            "(Official Music Video)", "(Audio)", "(HD)", "(HQ)", "| Official Video", "- Official Video")
            .forEach { t = t.replace(it, "", ignoreCase = true) }
        t = t.replace(Regex("\\s{2,}"), " ").trim()
        val parts = t.split(" - ", " – ", " — ").map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.size >= 2) {
            SongRef(title = parts[1], artist = parts[0], source = "link")
        } else {
            val a = channel.replace(Regex("VEVO$", RegexOption.IGNORE_CASE), "").replace(" - Topic", "").trim()
            SongRef(title = t, artist = a, source = "link")
        }
    }

    // ---------- Deezer ----------

    fun parseDeezerSearch(json: String): List<SongRef> {
        val arr = JSONObject(json).optJSONArray("data") ?: return emptyList()
        val out = ArrayList<SongRef>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                SongRef(
                    title = o.optString("title"),
                    artist = o.optJSONObject("artist")?.optString("name") ?: "",
                    bpm = o.optDouble("bpm", 0.0).takeIf { it > 0 },
                    previewUrl = o.optString("preview").ifBlank { null },
                    link = o.optString("link").ifBlank { null },
                    source = "deezer",
                    id = o.optInt("id", 0),
                    albumId = o.optJSONObject("album")?.optInt("id", 0) ?: 0,
                    rank = o.optInt("rank", 0)
                )
            )
        }
        return out
    }

    fun parseDeezerTrack(json: String): SongRef {
        val o = JSONObject(json)
        val bpm = o.optDouble("bpm", 0.0)
        return SongRef(
            title = o.optString("title"),
            artist = o.optJSONObject("artist")?.optString("name") ?: "",
            bpm = if (bpm > 0) bpm else null,
            previewUrl = o.optString("preview").ifBlank { null },
            link = o.optString("link").ifBlank { null },
            source = "deezer"
        )
    }

    fun parseDeezerRelatedArtists(json: String): List<String> {
        val arr = JSONObject(json).optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it).optString("name") }
    }

    // ---------- iTunes ----------

    fun parseITunes(json: String): List<SongRef> {
        val arr = JSONObject(json).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SongRef>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.optString("trackName")
            if (name.isBlank()) continue
            out.add(
                SongRef(
                    title = name,
                    artist = o.optString("artistName"),
                    previewUrl = o.optString("previewUrl").ifBlank { null },
                    link = o.optString("trackViewUrl").ifBlank { null },
                    source = "itunes"
                )
            )
        }
        return out
    }

    // ---------- calls ----------

    /** Same as searchOnline but lets a network failure through, so the UI can tell it from "no results". */
    fun searchOnlineStrict(query: String, limit: Int = 10): List<SongRef> {
        val deezer = parseDeezerSearch(httpGet("https://api.deezer.com/search?q=${enc(query)}&limit=$limit"))
        if (deezer.isNotEmpty()) return deezer
        return parseITunes(httpGet("https://itunes.apple.com/search?term=${enc(query)}&entity=song&limit=$limit"))
    }

    fun searchOnline(query: String, limit: Int = 10): List<SongRef> {
        val deezer = runCatching { parseDeezerSearch(httpGet("https://api.deezer.com/search?q=${enc(query)}&limit=$limit")) }
            .getOrDefault(emptyList())
        if (deezer.isNotEmpty()) return deezer
        return runCatching { parseITunes(httpGet("https://itunes.apple.com/search?term=${enc(query)}&entity=song&limit=$limit")) }
            .getOrDefault(emptyList())
    }

    fun resolveLink(link: String): SongRef? = when (linkKind(link)) {
        "youtube" -> runCatching { parseYouTubeOEmbed(httpGet("https://www.youtube.com/oembed?format=json&url=${enc(link)}")) }.getOrNull()
        "spotify" -> runCatching { parseSpotifyOEmbed(httpGet("https://open.spotify.com/oembed?url=${enc(link)}")) }.getOrNull()
        else -> null
    }

    /** Titles from links carry noise: "(Official Audio)", "OST", "Season 6", "ft. ...", brackets. */
    fun cleanQuery(raw: String): String {
        var t = raw
        listOf("official video", "official audio", "official music video", "lyrics", "lyric video",
            "audio", "hd", "hq", "remastered", "ost", "soundtrack", "full song", "video clip")
            .forEach { t = t.replace(it, " ", ignoreCase = true) }
        t = t.replace(Regex("\\[.*?\\]"), " ").replace(Regex("\\(.*?\\)"), " ")
        t = t.replace(Regex("(?i)\\bft\\..*$"), " ")
        t = t.replace(Regex("\\s{2,}"), " ").trim().trim('-', ':', '|', '.', ',')
        return t
    }

    /**
     * Turns a resolved link (or a loose name) into a catalogue track that actually has a preview.
     * Tries, in order: the cleaned artist+title, the cleaned title alone, the last dash segment,
     * then iTunes. Returns null only when the catalogue genuinely has no playable match.
     */
    fun bestMatchFor(song: SongRef): SongRef? {
        val cleaned = cleanQuery(song.artist + " " + song.title)
        val titleOnly = cleanQuery(song.title)
        val lastSegment = song.title.split(" - ").map { it.trim() }.lastOrNull()?.let { cleanQuery(it) } ?: titleOnly
        val queries = listOf(cleaned, titleOnly, lastSegment).filter { it.isNotBlank() }.distinct()
        for (q in queries) {
            val hits = runCatching { parseDeezerSearch(httpGet("https://api.deezer.com/search?q=${enc(q)}&limit=8")) }
                .getOrDefault(emptyList()).filter { it.previewUrl != null }
            val hit = hits.maxByOrNull { it.rank }
            if (hit != null) return hit
        }
        for (q in queries) {
            val hit = runCatching { parseITunes(httpGet("https://itunes.apple.com/search?term=${enc(q)}&entity=song&limit=5")) }
                .getOrDefault(emptyList()).firstOrNull { it.previewUrl != null }
            if (hit != null) return hit
        }
        return null
    }

    fun enrich(song: SongRef): SongRef {
        if (song.title.isBlank()) return song
        val found = runCatching {
            parseDeezerSearch(httpGet("https://api.deezer.com/search?q=${enc((song.artist + " " + song.title).trim())}&limit=1"))
        }.getOrDefault(emptyList())
        val hit = found.firstOrNull() ?: return song
        return hit.copy(bpm = hit.bpm ?: song.bpm, link = hit.link ?: song.link)
    }

    // ---------- Deezer candidate sources (all free and key-less) ----------

    fun deezerArtistId(artist: String): Int = runCatching {
        val o = JSONObject(httpGet("https://api.deezer.com/search?q=${enc(artist)}&limit=1"))
        o.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("artist")?.optInt("id", 0) ?: 0
    }.getOrDefault(0)

    /** The artist behind a track id. /track/{id} is the only place that answers this exactly. */
    fun deezerArtistIdForTrack(trackId: Int): Int = runCatching {
        val o = JSONObject(httpGet("https://api.deezer.com/track/$trackId"))
        o.optJSONObject("artist")?.optInt("id", 0) ?: 0
    }.getOrDefault(0)

    fun deezerArtistTop(artistId: Int, limit: Int = 25): List<SongRef> =
        runCatching { parseDeezerSearch(httpGet("https://api.deezer.com/artist/$artistId/top?limit=$limit")) }
            .getOrDefault(emptyList())

    fun deezerArtistRadio(artistId: Int, limit: Int = 40): List<SongRef> =
        runCatching { parseDeezerSearch(httpGet("https://api.deezer.com/artist/$artistId/radio?limit=$limit")) }
            .getOrDefault(emptyList())

    fun deezerGenreOfAlbum(albumId: Int): Int = runCatching {
        val o = JSONObject(httpGet("https://api.deezer.com/album/$albumId"))
        o.optJSONObject("genres")?.optJSONArray("data")?.optJSONObject(0)?.optInt("id", 0) ?: 0
    }.getOrDefault(0)

    /** Deezer publishes a real BPM for most tracks; used to pre-pick candidates near the seed's tempo. */
    fun deezerTrackBpm(trackId: Int): Double = runCatching {
        val o = JSONObject(httpGet("https://api.deezer.com/track/$trackId", 6000))
        o.optDouble("bpm", 0.0)
    }.getOrDefault(0.0)

    fun deezerGenreChart(genreId: Int, limit: Int = 100): List<SongRef> =
        runCatching { parseDeezerSearch(httpGet("https://api.deezer.com/chart/$genreId/tracks?limit=$limit")) }
            .getOrDefault(emptyList())
}
