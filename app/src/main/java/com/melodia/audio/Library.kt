/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia.audio

import android.content.Context
import android.net.Uri
import android.provider.MediaStore

data class TrackRef(val uri: Uri, val title: String, val artist: String, val durationMs: Long)

object Library {
    /** The device's own music library. This is the whole catalogue: nothing is downloaded. */
    fun scan(ctx: Context): List<TrackRef> {
        val out = ArrayList<TrackRef>()
        val cols = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION)
        ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} ASC")?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val tCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val aCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val dCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val uri = android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                out.add(TrackRef(uri, c.getString(tCol) ?: "Track", c.getString(aCol) ?: "", c.getLong(dCol)))
            }
        }
        return out
    }
}
