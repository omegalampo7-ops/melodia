/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.melodia.dsp.Audio
import com.melodia.dsp.TARGET_SR
import com.melodia.dsp.resample
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes any audio the device can play (mp3, m4a, ogg, wav, flac...) to mono PCM at 22.05 kHz.
 * Everything happens on the device; the bytes never leave it.
 */
object Decoder {

    fun decode(ctx: Context, uri: Uri, maxSeconds: Int = 180): Audio {
        val ex = MediaExtractor()
        try {
            ctx.contentResolver.openFileDescriptor(uri, "r").use { pfd ->
                requireNotNull(pfd) { "cannot open" }
                ex.setDataSource(pfd.fileDescriptor)
            }
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { trackIndex = i; format = f; break }
            }
            require(trackIndex >= 0 && format != null) { "no audio track" }
            ex.selectTrack(trackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val srcSr = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val srcCh = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val maxFrames = maxSeconds.toLong() * srcSr * srcCh
            val out = ArrayList<Short>((maxFrames / 4).toInt().coerceAtLeast(1024))
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var frames = 0L
            while (!sawOutputEos && frames < maxFrames) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    if (info.size > 0) {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        val shorts = ShortArray(info.size / 2)
                        buf.asShortBuffer().get(shorts)
                        for (s in shorts) { out.add(s); frames++ }
                        if (frames >= maxFrames) { codec.releaseOutputBuffer(outIdx, false); break }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEos = true
                }
            }
            codec.stop(); codec.release()

            // downmix to mono
            val n = out.size / srcCh
            val mono = DoubleArray(n)
            for (i in 0 until n) {
                var acc = 0.0
                for (c in 0 until srcCh) acc += out[i * srcCh + c] / 32768.0
                mono[i] = acc / srcCh
            }
            return Audio(TARGET_SR, resample(mono, srcSr, TARGET_SR))
        } finally {
            ex.release()
        }
    }
}
