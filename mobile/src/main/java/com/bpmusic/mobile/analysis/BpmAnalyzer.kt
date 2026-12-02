package com.bpmusic.mobile.analysis

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.bpmusic.core.dsp.TempoEstimator
import java.nio.ByteOrder

data class BpmResult(
    val bpm: Double,
    /** Seconds into the file of the first detected beat. */
    val beatOffsetSec: Double,
    val confidence: Double,
)

/**
 * Offline tempo detection for a local file. Runs once at import time, never
 * during playback.
 *
 * This class only does the Android-specific part: decode an arbitrary audio file
 * down to mono float PCM. The actual tempo estimation lives in [TempoEstimator],
 * which is pure Kotlin and unit tested against synthetic click tracks.
 */
class BpmAnalyzer(private val context: Context) {

    fun analyze(uri: Uri): BpmResult? {
        val pcm = decodeMono(uri) ?: return null
        if (pcm.samples.size < pcm.sampleRate * 10) return null
        val estimate = TempoEstimator.estimate(pcm.samples, pcm.sampleRate) ?: return null
        return BpmResult(
            bpm = estimate.bpm,
            beatOffsetSec = SKIP_INTRO_SECONDS + estimate.beatOffsetSec,
            confidence = estimate.confidence,
        )
    }

    private data class Pcm(val samples: FloatArray, val sampleRate: Int)

    /**
     * Decodes at most [ANALYSIS_SECONDS] starting [SKIP_INTRO_SECONDS] in.
     * Skipping the intro matters: fade-ins, spoken intros and ambient openings
     * have no beat and drag the estimate around.
     */
    private fun decodeMono(uri: Uri): Pcm? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                extractor.setDataSource(pfd.fileDescriptor)
            } ?: return null

            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i)
                    .getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null

            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            extractor.seekTo(SKIP_INTRO_SECONDS * 1_000_000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            val maxSamples = sampleRate * ANALYSIS_SECONDS
            var out = FloatArray(maxSamples)
            var written = 0
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false

            while (!sawOutputEos && written < maxSamples) {
                if (!sawInputEos) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER, MediaCodec.INFO_OUTPUT_FORMAT_CHANGED,
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    else -> if (outIndex >= 0) {
                        val buffer = codec.getOutputBuffer(outIndex)!!
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                        val frames = shorts.remaining() / channels
                        for (f in 0 until frames) {
                            if (written >= maxSamples) break
                            var sum = 0f
                            for (c in 0 until channels) sum += shorts.get(f * channels + c) / 32768f
                            out[written++] = sum / channels
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            sawOutputEos = true
                        }
                    }
                }
            }

            if (written < out.size) out = out.copyOf(written)
            return Pcm(out, sampleRate)
        } catch (t: Throwable) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
        const val ANALYSIS_SECONDS = 90
        const val SKIP_INTRO_SECONDS = 20L
    }
}
