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
    val source: String = ""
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
                    previewUrl = o.optString("preview").ifBlank { null },
                    link = o.optString("link").ifBlank { null },
                    source = "deezer"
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

    fun enrich(song: SongRef): SongRef {
        if (song.title.isBlank()) return song
        val found = runCatching {
            parseDeezerSearch(httpGet("https://api.deezer.com/search?q=artist:${enc(song.artist)} track:${enc(song.title)}&limit=1"))
        }.getOrDefault(emptyList())
        return found.firstOrNull() ?: song
    }
}
