package com.melodia.net

import android.content.Context
import android.net.Uri
import com.melodia.audio.Decoder
import com.melodia.dsp.Analyzer
import com.melodia.dsp.MatchMode
import com.melodia.dsp.Matcher
import com.melodia.dsp.Norm
import com.melodia.dsp.TrackFeatures
import org.json.JSONObject
import java.io.File

/**
 * Online mode: finds real, playable songs near the one you gave it, using only free key-less APIs.
 *
 * The query song and its candidates are 30-second previews that are downloaded, analysed on the
 * device with the same engine as the offline mode, and ranked by audio similarity. Deezer's own
 * tempo is used when it exists, because our estimate is weaker on real music (measured: exact on
 * 3 of 5 tracks with a published BPM, with metrical errors on the other two).
 */
class OnlineEngine(private val ctx: Context) {

    data class Candidate(val song: SongRef, val features: TrackFeatures)

    private fun previewFile(key: String) = File(ctx.cacheDir, "prev_" + key.replace(Regex("[^A-Za-z0-9]"), "_") + ".m4a")

    fun analysePreview(song: SongRef, key: String, maxSeconds: Int = 30): TrackFeatures? {
        val url = song.previewUrl ?: return null
        val f = previewFile(key)
        return runCatching {
            if (!f.exists() || f.length() < 1024) f.writeBytes(Catalog.httpGetBytes(url))
            val audio = Decoder.decode(ctx, Uri.fromFile(f), maxSeconds = maxSeconds)
            Analyzer.analyze(audio, song.title + "|" + song.artist, song.title, maxSeconds = maxSeconds.toDouble())
        }.getOrNull()
    }

    private fun withTempo(f: TrackFeatures, song: SongRef): TrackFeatures {
        val bpm = song.bpm ?: return f
        if (bpm <= 0) return f
        return TrackFeatures(f.id, f.title, f.mfccMean, f.mfccStd, f.mfccDelta, f.chroma, f.mfccTraj, f.chromaTraj,
            f.centroid, f.rolloff, f.flatness, f.contrast, f.zcr, f.rmsMean, f.rmsStd, f.dynRange,
            bpm, f.beatRegularity, f.keyPc, f.isMajor, f.arousal, f.valence, f.unanalyzable)
    }

    private fun artistId(song: SongRef): Int = runCatching {
        val json = Catalog.httpGet("https://api.deezer.com/search?q=artist:${Catalog.enc(song.artist)}&limit=1")
        JSONObject(json).optJSONArray("data")?.optJSONObject(0)?.optJSONObject("artist")?.optInt("id", 0) ?: 0
    }.getOrDefault(0)

    /** Related artists -> their popular tracks. This is the pool of "similar songs". */
    fun candidatesFor(song: SongRef, perArtist: Int = 3): List<SongRef> {
        val seed = Catalog.enrich(song)
        val id = artistId(seed)
        if (id == 0) return emptyList()
        val related = runCatching {
            Catalog.parseDeezerRelatedArtists(Catalog.httpGet("https://api.deezer.com/artist/$id/related?limit=6"))
        }.getOrDefault(emptyList())
        val out = ArrayList<SongRef>()
        for (name in related) {
            runCatching {
                val json = Catalog.httpGet("https://api.deezer.com/search?q=artist:${Catalog.enc(name)}&limit=$perArtist")
                out.addAll(Catalog.parseDeezerSearch(json).filter { it.previewUrl != null })
            }
        }
        return out.distinctBy { it.title.lowercase() + "|" + it.artist.lowercase() }
    }

    /** Analyse the query and its candidates, then rank. Returns query features and ranked songs. */
    fun findSimilar(song: SongRef, mode: MatchMode = MatchMode.VIBE, maxCandidates: Int = 10):
        Pair<TrackFeatures?, List<Pair<SongRef, Double>>> {
        val seed = Catalog.enrich(song)
        val q = analysePreview(seed, "q_" + seed.artist + seed.title)?.let { withTempo(it, seed) }
            ?: return null to emptyList()
        val pool = ArrayList<Candidate>()
        for (c in candidatesFor(seed).take(maxCandidates)) {
            val f = analysePreview(c, "c_" + c.artist + c.title)?.let { withTempo(it, c) } ?: continue
            pool.add(Candidate(c, f))
        }
        if (pool.isEmpty()) return q to emptyList()
        val norm = Norm.of(pool.map { it.features } + q)
        val ranked = pool.map { cand ->
            val (score, _) = Matcher.similarity(q, cand.features, norm, mode)
            cand.song to score
        }.sortedByDescending { it.second }
        return q to ranked
    }
}
