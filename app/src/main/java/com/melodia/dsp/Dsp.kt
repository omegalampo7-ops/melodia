/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia.dsp

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Mono PCM in -1..1 at [sr] Hz. Everything below works on plain arrays so it is unit-testable on the JVM. */
class Audio(val sr: Int, val mono: DoubleArray)

const val NFFT = 2048
const val HOP = 512
const val NMEL = 128
const val NMFCC = 20
const val TARGET_SR = 22050

class TrackFeatures(
    val id: String,
    val title: String,
    val mfccMean: DoubleArray,
    val mfccStd: DoubleArray,
    val mfccDelta: DoubleArray,
    val chroma: DoubleArray,
    val mfccTraj: Array<DoubleArray>,
    val chromaTraj: Array<DoubleArray>,
    val centroid: Double,
    val rolloff: Double,
    val flatness: Double,
    val contrast: DoubleArray,
    val zcr: Double,
    val rmsMean: Double,
    val rmsStd: Double,
    val dynRange: Double,
    val bpm: Double,
    val beatRegularity: Double,
    val keyPc: Int,
    val isMajor: Boolean,
    val arousal: Double,
    val valence: Double,
    val unanalyzable: Boolean
)

private class Fft(val n: Int) {
    private val cosT = DoubleArray(n / 2) { cos(-2 * Math.PI * it / n) }
    private val sinT = DoubleArray(n / 2) { sin(-2 * Math.PI * it / n) }
    fun transform(re: DoubleArray, im: DoubleArray) {
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                while (k < half) {
                    val c = cosT[k * step]
                    val s = sinT[k * step]
                    val jr = i + k + half
                    val tr = re[jr] * c - im[jr] * s
                    val ti = re[jr] * s + im[jr] * c
                    re[jr] = re[i + k] - tr
                    im[jr] = im[i + k] - ti
                    re[i + k] += tr
                    im[i + k] += ti
                    k++
                }
                i += len
            }
            len = len shl 1
        }
    }
}

private fun hz2mel(f: Double) = 2595.0 * log10(1.0 + f / 700.0)
private fun mel2hz(m: Double) = 700.0 * (10.0.pow(m / 2595.0) - 1.0)

private fun melFilterbank(sr: Int, nfft: Int, nmel: Int): Array<DoubleArray> {
    val nb = nfft / 2 + 1
    val mmin = hz2mel(20.0)
    val mmax = hz2mel(min(8000.0, sr / 2.0))
    val pts = DoubleArray(nmel + 2) { mel2hz(mmin + (mmax - mmin) * it / (nmel + 1)) }
    val bins = DoubleArray(nmel + 2) { floor((nfft + 1) * pts[it] / sr).toInt().toDouble().coerceIn(0.0, (nb - 1).toDouble()) }
    return Array(nmel) { m ->
        val fb = DoubleArray(nb)
        val l = bins[m].toInt(); val c = bins[m + 1].toInt(); val r = bins[m + 2].toInt()
        for (k in l..c) if (c > l) fb[k] = (k - l).toDouble() / (c - l)
        for (k in c..r) if (r > c) fb[k] = (r - k).toDouble() / (r - c)
        fb
    }
}

private fun dct2(x: DoubleArray, nOut: Int): DoubleArray {
    val n = x.size
    return DoubleArray(nOut) { k ->
        var s = 0.0
        for (i in 0 until n) s += x[i] * cos(Math.PI * k * (i + 0.5) / n)
        s * (if (k == 0) sqrt(1.0 / n) else sqrt(2.0 / n))
    }
}

private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

private fun pearson(a: DoubleArray, b: DoubleArray): Double {
    val n = a.size
    val ma = a.average(); val mb = b.average()
    var num = 0.0; var da = 0.0; var db = 0.0
    for (i in 0 until n) { val x = a[i] - ma; val y = b[i] - mb; num += x * y; da += x * x; db += y * y }
    return if (da <= 1e-12 || db <= 1e-12) 0.0 else num / sqrt(da * db)
}

fun camelot(pc: Int, major: Boolean): Int = if (major) (pc + 7) % 12 + 1 else (pc + 4) % 12 + 1

/** Linear resampler, enough for feature extraction (we only care about spectral shape below 8 kHz). */
fun resample(x: DoubleArray, from: Int, to: Int): DoubleArray {
    if (from == to) return x
    val n = (x.size.toDouble() * to / from).roundToInt()
    val out = DoubleArray(n)
    for (i in 0 until n) {
        val pos = i.toDouble() * from / to
        val i0 = pos.toInt().coerceIn(0, x.size - 1)
        val i1 = (i0 + 1).coerceAtMost(x.size - 1)
        val f = pos - i0
        out[i] = x[i0] * (1 - f) + x[i1] * f
    }
    return out
}

object Analyzer {

    /**
     * @param maxSeconds how much of the middle of the track to analyse. A short window (45 s) is
     * enough to fingerprint a library track; the query track gets the full window.
     */
    fun analyze(input: Audio, id: String, title: String, maxSeconds: Double = 180.0): TrackFeatures {
        val sr = input.sr
        val x = input.mono
        val skip = (2.0 * sr).toInt()
        var from = skip
        var to = x.size - skip
        if (to - from < sr) { from = 0; to = x.size }
        if (to - from < NFFT * 4) {
            return empty(id, title)
        }
        val maxLen = (maxSeconds * sr).toInt()
        if (to - from > maxLen) { val mid = (from + to) / 2; from = mid - maxLen / 2; to = mid + maxLen / 2 }
        val seg = x.copyOfRange(from, to)

        var rmsAll = 0.0
        for (v in seg) rmsAll += v * v
        rmsAll = sqrt(rmsAll / max(1, seg.size))
        if (rmsAll < 1e-4) return empty(id, title)

        val fft = Fft(NFFT)
        val fb = melFilterbank(sr, NFFT, NMEL)
        val win = DoubleArray(NFFT) { 0.5 - 0.5 * cos(2 * Math.PI * it / (NFFT - 1)) }
        val nFrames = (seg.size - NFFT) / HOP + 1
        val nyqBins = NFFT / 2 + 1

        val melFrames = ArrayList<DoubleArray>(nFrames)
        val chromaFrames = ArrayList<DoubleArray>(nFrames)
        var centroidSum = 0.0; var rollSum = 0.0; var flatSum = 0.0; var zcrSum = 0.0
        val contrastAcc = DoubleArray(6)
        val rmsList = DoubleArray(nFrames)
        val edges = intArrayOf(0, (200.0 * NFFT / sr).toInt(), (400.0 * NFFT / sr).toInt(), (800.0 * NFFT / sr).toInt(),
            (1600.0 * NFFT / sr).toInt(), (3200.0 * NFFT / sr).toInt(), nyqBins)

        for (fi in 0 until nFrames) {
            val off = fi * HOP
            val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
            for (i in 0 until NFFT) re[i] = seg[off + i] * win[i]
            fft.transform(re, im)
            val mag = DoubleArray(nyqBins) { sqrt(re[it] * re[it] + im[it] * im[it]) }
            val power = DoubleArray(nyqBins) { mag[it] * mag[it] }

            val mel = DoubleArray(NMEL)
            for (m in 0 until NMEL) {
                var s = 0.0
                val row = fb[m]
                for (k in 0 until nyqBins) s += row[k] * power[k]
                mel[m] = ln(1.0 + 10000.0 * s)
            }
            melFrames.add(mel)

            val ch = DoubleArray(12)
            for (k in 1 until nyqBins) {
                val freq = k.toDouble() * sr / NFFT
                if (freq < 55.0 || freq > 5000.0) continue
                val pcD = 12.0 * ln(freq / 440.0) / ln(2.0) + 69.0
                val pc = ((pcD.roundToInt() % 12) + 12) % 12
                ch[pc] += mag[k]
            }
            val chSum = ch.sum()
            if (chSum > 1e-12) for (i in 0 until 12) ch[i] /= chSum
            chromaFrames.add(ch)

            var num = 0.0; var den = 0.0
            for (k in 0 until nyqBins) { num += k * mag[k]; den += mag[k] }
            centroidSum += if (den > 1e-12) num / den * sr / NFFT else 0.0
            var acc = 0.0; var roll = 0.0
            for (k in 0 until nyqBins) { acc += mag[k]; if (acc >= 0.85 * den && roll == 0.0) roll = k.toDouble() * sr / NFFT }
            rollSum += roll
            var geo = 0.0; var arith = 0.0
            for (k in 1 until nyqBins) { val m = mag[k] + 1e-10; geo += ln(m); arith += m }
            flatSum += exp(geo / (nyqBins - 1)) / (arith / (nyqBins - 1))

            var zc = 0
            for (i in 1 until NFFT) if ((seg[off + i - 1] < 0) != (seg[off + i] < 0)) zc++
            zcrSum += zc.toDouble() / NFFT

            var s2 = 0.0
            for (i in 0 until NFFT) s2 += seg[off + i] * seg[off + i]
            rmsList[fi] = sqrt(s2 / NFFT)

            for (band in 0 until 6) {
                val lo = edges[band].coerceIn(1, nyqBins - 2)
                val hi = edges[band + 1].coerceIn(lo + 1, nyqBins - 1)
                val vals = DoubleArray(hi - lo + 1) { mag[lo + it] + 1e-10 }.sortedArray()
                val q = max(1, vals.size / 5)
                val peak = vals.takeLast(q).average()
                val valley = vals.take(q).average()
                contrastAcc[band] += ln(peak / valley)
            }
        }

        val mfccFrames = Array(nFrames) { dct2(melFrames[it], NMFCC) }
        val mfccMean = DoubleArray(NMFCC)
        val mfccStd = DoubleArray(NMFCC)
        for (k in 0 until NMFCC) {
            var m = 0.0
            for (f in 0 until nFrames) m += mfccFrames[f][k]
            m /= nFrames
            mfccMean[k] = m
            var v = 0.0
            for (f in 0 until nFrames) { val d = mfccFrames[f][k] - m; v += d * d }
            mfccStd[k] = sqrt(v / nFrames)
        }
        val mfccDelta = DoubleArray(NMFCC)
        if (nFrames > 2) for (k in 0 until NMFCC) {
            var s = 0.0
            for (f in 1 until nFrames) s += mfccFrames[f][k] - mfccFrames[f - 1][k]
            mfccDelta[k] = s / (nFrames - 1)
        }

        val chromaMean = DoubleArray(12)
        for (cf in chromaFrames) for (i in 0 until 12) chromaMean[i] += cf[i]
        for (i in 0 until 12) chromaMean[i] /= nFrames

        val onset = DoubleArray(nFrames)
        for (fi in 1 until nFrames) {
            var s = 0.0
            val a = melFrames[fi]
            val b = melFrames[fi - 1]
            for (m in 0 until NMEL) { val d = a[m] - b[m]; if (d > 0) s += d }
            onset[fi] = s / NMEL
        }
        val om = onset.average()
        for (i in onset.indices) onset[i] -= om
        val frameRate = sr.toDouble() / HOP
        val minLag = max(2, (60.0 * frameRate / 220.0).roundToInt())
        val maxLag = min(nFrames - 2, (60.0 * frameRate / 40.0).roundToInt())
        fun acf(l: Int): Double {
            var s = 0.0
            val n = nFrames - l
            if (n <= 0) return 0.0
            for (i in 0 until n) s += onset[i] * onset[i + l]
            return s / n
        }
        var bestLag = -1
        var bestScore = -1e18
        var acfSum = 0.0
        var acfCnt = 0
        for (lag in minLag..maxLag) {
            val s = acf(lag)
            acfSum += s
            acfCnt++
            val bpmCandidate = 60.0 * frameRate / lag
            val prior = exp(-0.5 * (ln(bpmCandidate / 120.0) / 0.9).pow(2))
            val sc = s * prior
            if (sc > bestScore) { bestScore = sc; bestLag = lag }
        }
        var bestLagF = bestLag.toDouble()
        if (bestLag > minLag && bestLag < maxLag) {
            val a = acf(bestLag - 1); val b = acf(bestLag); val c = acf(bestLag + 1)
            val den = a - 2 * b + c
            if (abs(den) > 1e-12) {
                val delta = 0.5 * (a - c) / den
                if (abs(delta) < 1.0) bestLagF = bestLag + delta
            }
        }
        val bpm = if (bestLag > 0) 60.0 * frameRate / bestLagF else 0.0
        val regularity = if (acfCnt > 0 && acfSum / acfCnt > 1e-12) bestScore / (acfSum / acfCnt) else 0.0

        var bestCorr = -2.0
        var keyPc = 0
        var isMajor = true
        for (pc in 0 until 12) {
            val rotMaj = DoubleArray(12) { MAJOR[((it - pc) % 12 + 12) % 12] }
            val rotMin = DoubleArray(12) { MINOR[((it - pc) % 12 + 12) % 12] }
            val cm = pearson(chromaMean, rotMaj)
            if (cm > bestCorr) { bestCorr = cm; keyPc = pc; isMajor = true }
            val cn = pearson(chromaMean, rotMin)
            if (cn > bestCorr) { bestCorr = cn; keyPc = pc; isMajor = false }
        }

        val rmsMean = rmsList.average()
        val rmsStd = sqrt(rmsList.map { (it - rmsMean).pow(2) }.average())
        val dbSorted = rmsList.map { 20 * log10(it + 1e-9) }.sorted()
        val p95 = dbSorted[(0.95 * (dbSorted.size - 1)).toInt()]
        val p5 = dbSorted[(0.05 * (dbSorted.size - 1)).toInt()]
        var onsetDensity = 0.0
        for (fi in 1 until nFrames) if (onset[fi] > 0.02) onsetDensity++
        onsetDensity /= nFrames
        val cen = centroidSum / nFrames
        val arousal = 0.45 * (bpm / 200.0).coerceIn(0.0, 1.0) + 0.25 * (rmsMean * 6).coerceIn(0.0, 1.0) +
            0.20 * (cen / 4000.0).coerceIn(0.0, 1.0) + 0.10 * onsetDensity.coerceIn(0.0, 1.0)
        val valence = 0.5 * (if (isMajor) 1.0 else 0.0) + 0.25 * (1.0 - (cen / 5000.0).coerceIn(0.0, 1.0)) +
            0.25 * (bpm / 160.0).coerceIn(0.0, 1.0)

        val step = max(1, (frameRate / 2.0).roundToInt())
        val mfccTraj = ArrayList<DoubleArray>()
        val chromaTraj = ArrayList<DoubleArray>()
        var i = 0
        while (i < nFrames) { mfccTraj.add(mfccFrames[i]); chromaTraj.add(chromaFrames[i]); i += step }

        return TrackFeatures(id, title, mfccMean, mfccStd, mfccDelta, chromaMean, mfccTraj.toTypedArray(), chromaTraj.toTypedArray(),
            cen, rollSum / nFrames, flatSum / nFrames, contrastAcc.map { it / nFrames }.toDoubleArray(), zcrSum / nFrames,
            rmsMean, rmsStd, p95 - p5, bpm, regularity, keyPc, isMajor, arousal, valence, false)
    }

    private fun empty(id: String, title: String) = TrackFeatures(id, title, DoubleArray(NMFCC), DoubleArray(NMFCC), DoubleArray(NMFCC),
        DoubleArray(12), emptyArray(), emptyArray(), 0.0, 0.0, 0.0, DoubleArray(6), 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0, true, 0.0, 0.0, true)
}

fun featureVec(t: TrackFeatures): DoubleArray =
    t.mfccMean + t.mfccStd + t.chroma + doubleArrayOf(t.centroid, t.rolloff, t.flatness, t.zcr, t.rmsMean, t.rmsStd) + t.contrast

class Norm(val mu: DoubleArray, val sd: DoubleArray) {
    // A dimension that never varies in this library keeps its raw deviation (sd treated as 1), so a
    // one-track library or a uniform feature does not collapse every similarity to zero.
    fun z(v: DoubleArray) = DoubleArray(v.size) { if (sd[it] > 1e-9) (v[it] - mu[it]) / sd[it] else (v[it] - mu[it]) }
    companion object {
        fun of(tracks: List<TrackFeatures>): Norm {
            if (tracks.isEmpty()) return Norm(DoubleArray(0), DoubleArray(0))
            val vs = tracks.map { featureVec(it) }
            val n = vs[0].size
            val mu = DoubleArray(n) { k -> vs.map { it[k] }.average() }
            val sd = DoubleArray(n) { k -> sqrt(vs.map { (it[k] - mu[k]).pow(2) }.average()) }
            return Norm(mu, sd)
        }
    }
}

fun cosine(a: DoubleArray, b: DoubleArray): Double {
    var d = 0.0; var na = 0.0; var nb = 0.0
    for (i in a.indices) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
    // Two silent frames carry the same (empty) content, so they are identical, not unrelated.
    if (na <= 1e-12 && nb <= 1e-12) return 1.0
    return if (na <= 1e-12 || nb <= 1e-12) 0.0 else d / sqrt(na * nb)
}

fun dtw(a: Array<DoubleArray>, b: Array<DoubleArray>, bandPct: Double = 0.1): Double {
    val n = a.size; val m = b.size
    if (n == 0 || m == 0) return 1.0
    val band = max(1, (bandPct * max(n, m)).toInt())
    val inf = 1e18
    val d = Array(n + 1) { DoubleArray(m + 1) { inf } }
    d[0][0] = 0.0
    for (i in 1..n) {
        val lo = max(1, i - band)
        val hi = min(m, i + band)
        for (j in lo..hi) {
            val cost = 1.0 - cosine(a[i - 1], b[j - 1])
            d[i][j] = cost + minOf(d[i - 1][j], d[i][j - 1], d[i - 1][j - 1])
        }
    }
    val path = d[n][m]
    return if (path >= inf / 2) 1.0 else path / max(n, m)
}

fun octaveDistance(a: Double, b: Double): Double {
    if (a <= 0 || b <= 0) return 1.0
    val r = ln(a / b) / ln(2.0)
    return min(abs(r), min(abs(r - 1), abs(r + 1)))
}

enum class MatchMode { VIBE, TEMPO, KEY }

class Match(val track: TrackFeatures, val score: Double, val why: List<String>)

object Matcher {
    private val groups = mapOf<String, IntRange>(
        "timbre" to (0 until NMFCC * 2),
        "harmony" to (NMFCC * 2 until NMFCC * 2 + 12),
        "energy" to (NMFCC * 2 + 12 until NMFCC * 2 + 18),
        "texture" to (NMFCC * 2 + 18 until NMFCC * 2 + 24)
    )

    private fun weights(mode: MatchMode) = when (mode) {
        MatchMode.VIBE -> mapOf("timbre" to 0.30, "harmony" to 0.20, "tempo" to 0.20, "energy" to 0.20, "texture" to 0.10)
        MatchMode.TEMPO -> mapOf("timbre" to 0.10, "harmony" to 0.05, "tempo" to 0.70, "energy" to 0.10, "texture" to 0.05)
        MatchMode.KEY -> mapOf("timbre" to 0.10, "harmony" to 0.65, "tempo" to 0.10, "energy" to 0.10, "texture" to 0.05)
    }

    fun similarity(q: TrackFeatures, c: TrackFeatures, norm: Norm, mode: MatchMode = MatchMode.VIBE): Pair<Double, List<String>> {
        val zq = norm.z(featureVec(q))
        val zc = norm.z(featureVec(c))
        val parts = LinkedHashMap<String, Double>()
        for ((name, r) in groups) {
            val idx = r.toList()
            val a = DoubleArray(idx.size) { zq[idx[it]] }
            val b = DoubleArray(idx.size) { zc[idx[it]] }
            parts[name] = cosine(a, b)
        }
        parts["tempo"] = exp(-octaveDistance(q.bpm, c.bpm) / 0.08)
        var total = 0.0
        for ((k, w) in weights(mode)) total += w * (parts[k] ?: 0.0)
        val dtwd = 1.0 - min(1.0, dtw(q.mfccTraj, c.mfccTraj))
        val score = 0.7 * total + 0.3 * dtwd
        val why = parts.entries.sortedByDescending { it.value }.take(3).map { it.key }
        return score to why
    }

    fun rank(q: TrackFeatures, lib: List<TrackFeatures>, norm: Norm, mode: MatchMode, tempoTolerance: Double): List<Match> =
        lib.filter { it.id != q.id && !it.unanalyzable }
            .map { c ->
                val (s, why) = similarity(q, c, norm, mode)
                val tempoOk = if (tempoTolerance >= 1.0) true else octaveDistance(q.bpm, c.bpm) <= tempoTolerance
                Match(c, if (tempoOk) s else s * 0.5, why)
            }
            .sortedByDescending { it.score }
}

object WavCodec {
    /** Minimal PCM-16 WAV reader, used by the unit tests and by the "open file" path for uncompressed wav. */
    fun read(bytes: ByteArray): Audio {
        var p = 12
        var sr = TARGET_SR
        var ch = 1
        var bits = 16
        var dataOff = -1
        var dataLen = 0
        while (p + 8 <= bytes.size) {
            val id = String(bytes, p, 4, Charsets.US_ASCII)
            val sz = (bytes[p + 4].toInt() and 255) or ((bytes[p + 5].toInt() and 255) shl 8) or
                ((bytes[p + 6].toInt() and 255) shl 16) or ((bytes[p + 7].toInt() and 255) shl 24)
            if (id == "fmt ") {
                ch = (bytes[p + 10].toInt() and 255) or ((bytes[p + 11].toInt() and 255) shl 8)
                sr = (bytes[p + 12].toInt() and 255) or ((bytes[p + 13].toInt() and 255) shl 8) or
                    ((bytes[p + 14].toInt() and 255) shl 16) or ((bytes[p + 15].toInt() and 255) shl 24)
                bits = (bytes[p + 22].toInt() and 255) or ((bytes[p + 23].toInt() and 255) shl 8)
            } else if (id == "data") {
                dataOff = p + 8
                dataLen = min(sz, bytes.size - dataOff)
                break
            }
            p += 8 + sz + (sz and 1)
        }
        require(dataOff > 0 && bits == 16) { "unsupported wav" }
        val frames = dataLen / (2 * ch)
        val out = DoubleArray(frames)
        var o = dataOff
        for (i in 0 until frames) {
            var acc = 0.0
            for (c in 0 until ch) {
                val lo = bytes[o].toInt() and 255
                val hi = bytes[o + 1].toInt()
                acc += ((hi shl 8) or lo).toShort() / 32768.0
                o += 2
            }
            out[i] = acc / ch
        }
        return Audio(sr, out)
    }
}
