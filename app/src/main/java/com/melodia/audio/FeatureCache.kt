/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia.audio

import android.content.Context
import com.melodia.dsp.TrackFeatures
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Feature cache on the device: analysing a whole library takes a while, so results are kept
 * between launches. Nothing here is uploaded anywhere.
 */
object FeatureCache {
    private fun file(ctx: Context) = File(ctx.filesDir, "features.json")

    fun load(ctx: Context): MutableMap<String, TrackFeatures> {
        val map = HashMap<String, TrackFeatures>()
        val f = file(ctx)
        if (!f.exists()) return map
        runCatching {
            val root = JSONObject(f.readText())
            for (key in root.keys()) {
                val o = root.getJSONObject(key)
                map[key] = TrackFeatures(
                    key, o.getString("title"),
                    arr(o.getJSONArray("mfccMean")), arr(o.getJSONArray("mfccStd")), arr(o.getJSONArray("mfccDelta")),
                    arr(o.getJSONArray("chroma")), emptyArray(), emptyArray(),
                    o.getDouble("centroid"), o.getDouble("rolloff"), o.getDouble("flatness"), arr(o.getJSONArray("contrast")),
                    o.getDouble("zcr"), o.getDouble("rmsMean"), o.getDouble("rmsStd"), o.getDouble("dynRange"),
                    o.getDouble("bpm"), o.getDouble("regularity"), o.getInt("keyPc"), o.getBoolean("isMajor"),
                    o.getDouble("arousal"), o.getDouble("valence"), o.getBoolean("unanalyzable")
                )
            }
        }
        return map
    }

    fun save(ctx: Context, map: Map<String, TrackFeatures>) {
        val root = JSONObject()
        for ((k, t) in map) {
            root.put(k, JSONObject().apply {
                put("title", t.title)
                put("mfccMean", json(t.mfccMean)); put("mfccStd", json(t.mfccStd)); put("mfccDelta", json(t.mfccDelta))
                put("chroma", json(t.chroma)); put("contrast", json(t.contrast))
                put("centroid", t.centroid); put("rolloff", t.rolloff); put("flatness", t.flatness)
                put("zcr", t.zcr); put("rmsMean", t.rmsMean); put("rmsStd", t.rmsStd); put("dynRange", t.dynRange)
                put("bpm", t.bpm); put("regularity", t.beatRegularity); put("keyPc", t.keyPc); put("isMajor", t.isMajor)
                put("arousal", t.arousal); put("valence", t.valence); put("unanalyzable", t.unanalyzable)
            })
        }
        runCatching { file(ctx).writeText(root.toString()) }
    }

    private fun json(a: DoubleArray) = JSONArray().also { j -> a.forEach { j.put(it) } }
    private fun arr(a: JSONArray) = DoubleArray(a.length()) { a.getDouble(it) }
}
