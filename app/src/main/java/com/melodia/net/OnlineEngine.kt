/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia.net

import android.content.Context
import android.util.Log
import android.net.Uri
import com.melodia.audio.Decoder
import com.melodia.dsp.Analyzer
import com.melodia.dsp.MatchMode
import com.melodia.dsp.Matcher
import com.melodia.dsp.Norm
import com.melodia.dsp.TrackFeatures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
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
        return try {
            if (!f.exists() || f.length() < 1024) f.writeBytes(Catalog.httpGetBytes(url, 8000))
            val audio = Decoder.decode(ctx, Uri.fromFile(f), maxSeconds = maxSeconds)
            Analyzer.analyze(audio, song.title + "|" + song.artist, song.title, maxSeconds = maxSeconds.toDouble())
        } catch (e: Throwable) {
            Log.e("Melodia", "analyse failed id=" + song.id + " '" + song.title + "' by " + song.artist + ": " + e, e)
            null
        }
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

    /**
     * The candidate pool, built from several free Deezer sources so it is a few hundred tracks
     * rather than a dozen: the seed artist's top tracks, the top tracks of its related artists,
     * the artist radio playlist, and the chart of the seed's genre.
     */
    /**
     * The candidate pool: the seed artist's radio playlist plus the top tracks of its related
     * artists. Nothing else - a genre chart drags in whatever is charting, which is how a
     * Christmas record ended up next to a film score.
     */
    fun candidatePool(song: SongRef, perRelated: Int = 6): List<SongRef> {
        val seed = Catalog.enrich(song)
        // seed.id is a TRACK id. Asking /artist/{trackId}/radio returns no data, which silently
        // emptied the whole pool in 0.7 and 0.8. Resolve the real artist id from the track.
        val artistId = (if (seed.id > 0) Catalog.deezerArtistIdForTrack(seed.id) else 0)
            .takeIf { it > 0 } ?: Catalog.deezerArtistId(seed.artist)
        if (artistId <= 0) return emptyList()
        val out = ArrayList<SongRef>()
        out.addAll(Catalog.deezerArtistRadio(artistId, 40))
        val related = runCatching {
            Catalog.parseDeezerRelatedArtists(Catalog.httpGet("https://api.deezer.com/artist/$artistId/related?limit=10"))
        }.getOrDefault(emptyList())
        for (name in related) {
            val rid = Catalog.deezerArtistId(name)
            if (rid > 0) out.addAll(Catalog.deezerArtistTop(rid, perRelated))
        }
        val seedKey = normTitle(seed.title)
        return out
            .filter { it.previewUrl != null && it.title.isNotBlank() }
            .filter { !sameSong(it.title, seedKey) }
            .distinctBy { (it.title + "|" + it.artist).lowercase() }
            .sortedByDescending { it.rank }
    }

    /** Song-level match: a cover or a "From ..." version of the seed is the seed, not a neighbour. */
    private fun sameSong(candidateTitle: String, seedKey: String): Boolean {
        val k = normTitle(candidateTitle)
        if (k.isEmpty() || seedKey.isEmpty()) return false
        return k == seedKey || k.contains(seedKey) || seedKey.contains(k)
    }

    /** "Light of the Seven (From ...) [Remastered]" and "Light of the Seven - Live" are one song. */
    private fun normTitle(t: String): String =
        Catalog.cleanQuery(t).lowercase()
            .replace(Regex("\\b(feat|ft|featuring|remaster|remastered|version|live|edit|mix|acoustic|instrumental|cover)\\b"), " ")
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** One row per song, not one per recording: keeps the most popular representative of each title. */
    private fun dedupeBySong(list: List<SongRef>): List<SongRef> =
        list.groupBy { normTitle(it.title) }.values.mapNotNull { g -> g.maxByOrNull { it.rank } }

    /** Tempo distance that treats a double or half tempo as the same groove. */
    private fun tempoDistance(seedBpm: Double, candBpm: Double): Double =
        listOf(0.5, 1.0, 2.0).minOf { r -> Math.abs(candBpm * r - seedBpm) }

    private fun rank(q: TrackFeatures, analysed: List<Candidate>, mode: MatchMode, show: Int): List<Pair<SongRef, Double>> {
        if (analysed.isEmpty()) return emptyList()
        val norm = Norm.of(analysed.map { it.features } + q)
        return analysed.map { cand ->
            val (score, _) = Matcher.similarity(q, cand.features, norm, mode)
            cand.song to score
        }.sortedByDescending { it.second }.take(show)
    }

    /**
     * Analyse the query and a slice of candidates, four previews at a time, and hand back ranked
     * results as soon as five are ready. Progress is reported per item so the UI can show numbers.
     */
    companion object {
        private val poolCache = HashMap<String, List<SongRef>>()
    }

    /** Why the last search ended where it did, for the error line on screen. */
    @Volatile
    var lastDiag: String = ""

    suspend fun findSimilar(
        song: SongRef,
        queryText: String? = null,
        mode: MatchMode = MatchMode.VIBE,
        maxAnalyse: Int = 16,
        show: Int = 25,
        onProgress: ((Int, Int) -> Unit)? = null,
        onPartial: ((List<Pair<SongRef, Double>>, Boolean) -> Unit)? = null
    ): Pair<TrackFeatures?, List<Pair<SongRef, Double>>> {
        val seed = Catalog.enrich(song)
        val q = withContext(Dispatchers.IO) { analysePreview(seed, "q_" + seed.artist + seed.title) }
            ?.let { withTempo(it, seed) } ?: return null to emptyList()

        // Same seed, same pool, same list. Deezer's radio playlist shifts between calls, which made
        // a repeated search move under the user's finger. Pinned per seed for the session.
        val poolKey = (seed.artist + "|" + seed.title).lowercase()
        val full = poolCache[poolKey] ?: withContext(Dispatchers.IO) {
            val seedTitle = normTitle(seed.title)
            dedupeBySong(candidatePool(seed))
                .filter { !sameSong(it.title, seedTitle) }
        }.also { poolCache[poolKey] = it }
        if (full.isEmpty()) lastDiag = "pool empty"
        val seedBpm = seed.bpm
        val pool = withContext(Dispatchers.IO) {
            if (seedBpm != null && seedBpm > 0) {
                val probed = full.take(30).map { c ->
                    val b = if (c.id > 0) Catalog.deezerTrackBpm(c.id) else 0.0
                    if (b > 0) c.copy(bpm = b) else c
                }
                probed.sortedBy { c -> c.bpm?.let { tempoDistance(seedBpm, it) } ?: Double.MAX_VALUE }.take(maxAnalyse)
            } else full.take(maxAnalyse)
        }

        // first pass: rank on what the catalogue already knows, so a real list appears in seconds
        val seedTempo = seedBpm ?: q.bpm
        if (onPartial != null) {
            val provisional = pool.map { c ->
                val dist = if (seedTempo > 0) c.bpm?.let { tempoDistance(seedTempo, it) } else null
                val score = if (dist != null) (1.0 - (dist / 60.0).coerceIn(0.0, 1.0)) else 0.0
                c to score
            }.sortedByDescending { it.second }.take(show)
            val pBest = provisional.firstOrNull()?.second ?: 0.0
            val pRel = if (pBest > 0) provisional.map { (s2, sc) -> s2 to sc / pBest } else provisional
            if (pRel.isNotEmpty()) onPartial.invoke(pRel, true)
        }

        val analysed = ArrayList<Candidate>()
        var done = 0
        onProgress?.invoke(0, pool.size)
        coroutineScope {
        for (chunk in pool.chunked(4)) {
            val pairs = chunk.map { c ->
                async(Dispatchers.IO) {
                    c to try {
                        analysePreview(c, "c_" + c.artist + c.title, maxSeconds = 20)?.let { withTempo(it, c) }
                    } catch (e: Throwable) {
                        Log.e("Melodia", "candidate failed id=" + c.id + " '" + c.title + "': " + e, e)
                        null
                    }
                }
            }.awaitAll()
            for ((songRef, feats) in pairs) {
                done++
                onProgress?.invoke(done, pool.size)
                if (feats != null) analysed.add(Candidate(songRef, feats))
            }
        }
        }
        val seedTitleFinal = normTitle(seed.title)
        val rankedAll = rank(q, analysed, mode, show * 4)
        val seen = HashSet<String>()
        val unique = rankedAll.filter { (song, _) ->
            !sameSong(song.title, seedTitleFinal) && seen.add(normTitle(song.title))
        }
        val top = unique.firstOrNull()?.second ?: 0.0
        val final = if (top <= 0) emptyList() else unique
            .filter { it.second >= top * 0.45 }
            .map { (song, score) -> song to (score / top) }
            .take(show)
        lastDiag = "pool ${full.size}, analysed ${analysed.size}, kept ${final.size}"
        onPartial?.invoke(final, false)
        return q to final
    }
}
