package com.cadence.music.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * Permission-free PCM FFT visualizer sink attached to ExoPlayer's AudioSink via TeeAudioProcessor.
 *
 * Accumulates mono PCM into a sliding 1024-sample Hann-windowed FFT (~21ms window, ~16ms hops)
 * for smooth spectral stability without jitter, timestamps each frame to its expected audible
 * wall-clock time via live AudioSink latency, and interpolates between buffered frames at 60fps.
 */
@OptIn(UnstableApi::class)
class CadenceAudioVisualizerSink : TeeAudioProcessor.AudioBufferSink {
    private val fftSize = 1024
    val bandCount = 32
    private val halfBands = bandCount / 2

    private data class TimedFrame(
        val targetWallMs: Long,
        val bands: FloatArray,
        val beat: Float,
    )

    private val lock = Any()
    private val queue = ArrayDeque<TimedFrame>(256)
    private var lastMatchedFrame: TimedFrame? = null

    private val displayBands = FloatArray(bandCount) { 0.04f }
    private val bandActivity = FloatArray(bandCount) { 0.35f }
    private var displayBeat = 0f
    private var beatBaseline = 0.15f

    @Volatile
    private var estimatedLatencyMs = 220L
    @Volatile
    private var hasValidLatency = false

    private var sampleRateHz = 48000
    private var channelCount = 2
    private var encoding = C.ENCODING_PCM_16BIT

    // Sliding mono PCM ring buffer so small or irregular AudioSink buffers never drop or jitter
    private val pcmRing = FloatArray(fftSize)
    private var pcmRingPos = 0
    private var pcmSamplesFilled = 0
    private var samplesSinceLastHop = 0

    private val hann = FloatArray(fftSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))).toFloat()
    }
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.sampleRateHz = sampleRateHz.coerceAtLeast(8000)
        this.channelCount = channelCount.coerceAtLeast(1)
        this.encoding = encoding
        pcmRing.fill(0f)
        pcmRingPos = 0
        pcmSamplesFilled = 0
        samplesSinceLastHop = 0
    }

    /**
     * Called on ExoPlayer's playback thread right before [handleBuffer] to measure the live
     * AudioTrack + HAL + Bluetooth output latency in milliseconds.
     */
    fun updateLatencyEstimate(presentationTimeUs: Long, heardPositionUs: Long) {
        if (heardPositionUs == AudioSink.CURRENT_POSITION_NOT_SET || heardPositionUs < 0L) return
        if (presentationTimeUs <= heardPositionUs) return
        val diffMs = (presentationTimeUs - heardPositionUs) / 1000L
        if (diffMs in 10L..2500L) {
            estimatedLatencyMs = if (hasValidLatency) {
                (estimatedLatencyMs * 0.90 + diffMs * 0.10).toLong()
            } else {
                hasValidLatency = true
                diffMs
            }
        }
    }

    fun clearBuffer() {
        synchronized(lock) {
            queue.clear()
            lastMatchedFrame = null
        }
        pcmRing.fill(0f)
        pcmRingPos = 0
        pcmSamplesFilled = 0
        samplesSinceLastHop = 0
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (encoding != C.ENCODING_PCM_16BIT) return

        val dup = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        val totalShorts = dup.remaining() / 2
        val frames = totalShorts / channelCount
        if (frames <= 0) return

        val nowElapsed = SystemClock.elapsedRealtime()
        val latencyMs = estimatedLatencyMs
        val hopFrames = (sampleRateHz / 60).coerceAtLeast(256) // ~16.7ms smooth 60fps hops

        for (f in 0 until frames) {
            var sum = 0f
            for (ch in 0 until channelCount) {
                sum += dup.short.toFloat() / 32768f
            }
            pcmRing[pcmRingPos] = sum / channelCount
            pcmRingPos = (pcmRingPos + 1) % fftSize
            if (pcmSamplesFilled < fftSize) pcmSamplesFilled++
            samplesSinceLastHop++

            if (pcmSamplesFilled >= fftSize && samplesSinceLastHop >= hopFrames) {
                samplesSinceLastHop = 0
                val sliceOffsetMs = (f * 1000L) / sampleRateHz
                val targetWallMs = nowElapsed + latencyMs + sliceOffsetMs
                computeAndEnqueueFft(targetWallMs)
            }
        }
    }

    private fun computeAndEnqueueFft(targetWallMs: Long) {
        for (i in 0 until fftSize) {
            val idx = (pcmRingPos + i) % fftSize
            re[i] = pcmRing[idx] * hann[i]
            im[i] = 0f
        }

        fftInPlace(re, im)

        val halfBins = fftSize / 2
        val fMin = 48.0
        val fMax = (sampleRateHz / 2.0).coerceAtMost(12000.0)
        val rawBands = FloatArray(bandCount)
        var bassSum = 0f

        for (i in 0 until halfBands) {
            val f0 = fMin * (fMax / fMin).pow(i.toDouble() / halfBands)
            val f1 = fMin * (fMax / fMin).pow((i + 1).toDouble() / halfBands)
            val k0 = (f0 * fftSize / sampleRateHz).toInt().coerceIn(1, halfBins - 1)
            val k1 = (f1 * fftSize / sampleRateHz).toInt().coerceIn(k0, halfBins - 1)

            var peakMag = 0f
            for (k in k0..k1) {
                val mag = hypot(re[k], im[k]) / (fftSize / 2f)
                if (mag > peakMag) peakMag = mag
            }

            // True dBFS mapping: -56 dB -> 0.04, -8 dB -> 1.0
            val db = (20.0 * log10(peakMag.toDouble().coerceAtLeast(1e-5))).toFloat()
            val normI = i.toFloat() / (halfBands - 1).coerceAtLeast(1)
            val tiltedDb = db + normI * 9f
            val normalized = ((tiltedDb + 56f) / 48f).coerceIn(0.04f, 1f)
            val punchy = normalized.toDouble().pow(1.30).toFloat().coerceIn(0.04f, 1f)

            if (i < 4) bassSum += punchy

            val leftIdx = halfBands - 1 - i
            val rightIdx = halfBands + i
            rawBands[leftIdx] = punchy
            rawBands[rightIdx] = punchy
        }

        val beat = (bassSum / 4f).coerceIn(0f, 1f)
        synchronized(lock) {
            if (queue.size >= 256) queue.removeFirst()
            queue.addLast(TimedFrame(targetWallMs, rawBands, beat))
        }
    }

    /**
     * Samples the smoothed spectrum aligned to [nowElapsedMs] (from [SystemClock.elapsedRealtime]),
     * interpolating between buffered frames to eliminate frame-boundary jitter, and returning
     * `(bands, beatPulse)` where `beatPulse` emphasizes beat drops above the rolling baseline.
     */
    fun sampleAt(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Pair<FloatArray, Float> {
        var prevFrame: TimedFrame?
        var nextFrame: TimedFrame?
        synchronized(lock) {
            while (queue.isNotEmpty() && queue.first().targetWallMs <= nowElapsedMs) {
                lastMatchedFrame = queue.removeFirst()
            }
            prevFrame = lastMatchedFrame
            nextFrame = queue.firstOrNull()
        }

        val prev = prevFrame
        val next = nextFrame

        if (prev != null) {
            val interpT = if (next != null && next.targetWallMs > prev.targetWallMs && nowElapsedMs < next.targetWallMs) {
                ((nowElapsedMs - prev.targetWallMs).toFloat() / (next.targetWallMs - prev.targetWallMs).toFloat())
                    .coerceIn(0f, 1f)
            } else {
                0f
            }

            for (i in 0 until bandCount) {
                val target = if (next != null && interpT > 0f) {
                    prev.bands[i] * (1f - interpT) + next.bands[i] * interpT
                } else {
                    prev.bands[i]
                }
                val cur = displayBands[i]

                // Adaptive decay: frequently-active bands drop faster; rarely-used bands linger slower
                val isHit = target > cur + 0.025f || target > 0.36f
                bandActivity[i] = if (isHit) {
                    (bandActivity[i] * 0.95f + 0.05f).coerceIn(0f, 1f)
                } else {
                    (bandActivity[i] * 0.994f).coerceIn(0f, 1f)
                }

                displayBands[i] = if (target > cur) {
                    // Smooth, non-jittery attack
                    cur * 0.50f + target * 0.50f
                } else {
                    val decayKeep = 0.93f - bandActivity[i] * 0.25f // 0.93 (rare) -> 0.68 (frequent)
                    cur * decayKeep + target * (1f - decayKeep)
                }
            }

            val rawBeat = if (next != null && interpT > 0f) {
                prev.beat * (1f - interpT) + next.beat * interpT
            } else {
                prev.beat
            }
            beatBaseline = beatBaseline * 0.97f + rawBeat * 0.03f
            val dropBoost = ((rawBeat - beatBaseline) * 0.85f).coerceAtLeast(0f)
            val targetBeat = (rawBeat * 0.55f + dropBoost).coerceIn(0f, 1f)
            displayBeat = if (targetBeat > displayBeat) {
                displayBeat * 0.65f + targetBeat * 0.35f
            } else {
                displayBeat * 0.90f + targetBeat * 0.10f
            }
        } else {
            for (i in 0 until bandCount) {
                bandActivity[i] = (bandActivity[i] * 0.995f).coerceIn(0f, 1f)
                val idleKeep = 0.95f - bandActivity[i] * 0.12f
                displayBands[i] = (displayBands[i] * idleKeep).coerceAtLeast(0.04f)
            }
            displayBeat *= 0.88f
        }
        return displayBands.copyOf() to displayBeat
    }

    fun reset() {
        synchronized(lock) {
            queue.clear()
            lastMatchedFrame = null
        }
        displayBands.fill(0.04f)
        bandActivity.fill(0.35f)
        displayBeat = 0f
        beatBaseline = 0.15f
        hasValidLatency = false
    }

    private fun fftInPlace(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = real[i + k]
                    val uIm = imag[i + k]
                    val vRe = real[i + k + half] * wRe - imag[i + k + half] * wIm
                    val vIm = real[i + k + half] * wIm + imag[i + k + half] * wRe
                    real[i + k] = uRe + vRe
                    imag[i + k] = uIm + vIm
                    real[i + k + half] = uRe - vRe
                    imag[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
