package com.cadence.music.ui.components

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthesizes and plays a ~2.1s stereo harmonic soundscape synchronized to [CadenceIntroOverlay]:
 * - 0.00-0.45s: Deep resonant first-note pluck + crystalline ripple ping
 * - 0.42-1.15s: Rising 5-voice harmonic swell + soft airy convergence whoosh
 * - 1.08-2.10s: Warm Dmaj9 "Cadence" lock-in chord with sub-thump & shimmering decay tail
 */
internal class CadenceIntroAudioPlayer {
    private var audioTrack: AudioTrack? = null

    suspend fun start() {
        val pcm = withContext(Dispatchers.Default) { synthesizeIntroPcm() }
        withContext(Dispatchers.Main) {
            runCatching {
                val sampleRate = 48000
                val bufferBytes = pcm.size * 2
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(pcm, 0, pcm.size)
                track.play()
                audioTrack = track
            }
        }
    }

    fun stopAndRelease() {
        runCatching {
            audioTrack?.let { track ->
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.stop()
                track.release()
            }
        }
        audioTrack = null
    }

    private fun synthesizeIntroPcm(): ShortArray {
        val sampleRate = 48000
        val durationSec = 2.15f
        val totalFrames = (sampleRate * durationSec).toInt()
        val out = ShortArray(totalFrames * 2)

        // Dmaj9 harmonic frequencies (D2, D3, A3, E4, F#4, A4, D5, E5, A5)
        val rng = Random(77)
        var noiseLp = 0f
        var noiseLp2 = 0f

        for (i in 0 until totalFrames) {
            val t = i.toFloat() / sampleRate.toFloat()
            val twoPiT = (2.0 * PI * t).toDouble()

            var left = 0.0
            var right = 0.0

            // 1. Act 1 (0.01s): First-note warm sub pluck + ripple chime
            if (t >= 0.01f) {
                val dt = (t - 0.01f).toDouble()
                val pluckEnv = exp(-dt * 5.2) * (1.0 - exp(-dt * 120.0))
                val sub = sin(twoPiT * 73.42) * 0.55 + sin(twoPiT * 146.83) * 0.35
                left += sub * pluckEnv * 0.42
                right += sub * pluckEnv * 0.42

                // Glassy ripple ping
                val pingEnv = exp(-dt * 4.5) * (1.0 - exp(-dt * 200.0))
                val pingL = sin(twoPiT * 880.0) * 0.6 + sin(twoPiT * 1318.51) * 0.25
                val pingR = sin(twoPiT * 882.2) * 0.6 + sin(twoPiT * 1320.0) * 0.25
                left += pingL * pingEnv * 0.14
                right += pingR * pingEnv * 0.14
            }

            // 2. Act 2 (0.28s -> 1.18s): Rising harmonic swell + airy convergence whoosh
            if (t in 0.24f..1.35f) {
                val u = ((t - 0.24f) / 0.90f).coerceIn(0f, 1f)
                val swellEnv = if (t < 1.12f) {
                    (u * u).toDouble()
                } else {
                    exp(-(t - 1.12f) * 9.0)
                }

                // Gentle rising fifths/ninths
                val padL = sin(twoPiT * 146.83) * 0.30 +
                    sin(twoPiT * 220.00) * 0.28 +
                    sin(twoPiT * 329.63) * 0.22 +
                    sin(twoPiT * 369.99) * 0.16
                val padR = sin(twoPiT * 147.20) * 0.30 +
                    sin(twoPiT * 219.40) * 0.28 +
                    sin(twoPiT * 330.40) * 0.22 +
                    sin(twoPiT * 370.80) * 0.16
                left += padL * swellEnv * 0.26
                right += padR * swellEnv * 0.26

                // Soft filtered air whoosh peaking at convergence (~1.06s)
                val white = rng.nextFloat() * 2f - 1f
                noiseLp = noiseLp * 0.92f + white * 0.08f
                noiseLp2 = noiseLp2 * 0.85f + noiseLp * 0.15f
                val whooshEnv = exp(-((t - 1.02f) * 4.5f).let { it * it }.toDouble())
                left += noiseLp2 * whooshEnv * 0.22
                right += (noiseLp2 * 0.85f + noiseLp * 0.15f) * whooshEnv * 0.22
            }

            // 3. Act 3 (1.06s -> 2.15s): Warm "Cadence" lock-in chord (Dmaj9) + sub thump + shimmer
            if (t >= 1.06f) {
                val dt = (t - 1.06f).toDouble()
                val attack = 1.0 - exp(-dt * 48.0)
                val bodyEnv = exp(-dt * 2.15) * attack
                val subEnv = exp(-dt * 4.2) * (1.0 - exp(-dt * 110.0))

                // Deep warm sub anchor (D2)
                val sub = sin(twoPiT * 73.42) * 0.72 + sin(twoPiT * 146.83) * 0.28
                left += sub * subEnv * 0.44
                right += sub * subEnv * 0.44

                // Wide stereo Dmaj9 harmonic chord
                val chordL = sin(twoPiT * 146.83) * 0.26 +
                    sin(twoPiT * 220.00) * 0.22 +
                    sin(twoPiT * 329.63) * 0.20 +
                    sin(twoPiT * 369.99) * 0.18 +
                    sin(twoPiT * 440.00) * 0.14 +
                    sin(twoPiT * 587.33) * 0.10
                val chordR = sin(twoPiT * 147.25) * 0.26 +
                    sin(twoPiT * 219.50) * 0.22 +
                    sin(twoPiT * 330.35) * 0.20 +
                    sin(twoPiT * 370.75) * 0.18 +
                    sin(twoPiT * 439.20) * 0.14 +
                    sin(twoPiT * 588.40) * 0.10
                left += chordL * bodyEnv * 0.42
                right += chordR * bodyEnv * 0.42

                // Crystalline rim-sheen overtone sparkle
                val shimmerEnv = exp(-dt * 3.2) * (1.0 - exp(-dt * 28.0))
                val shimmerL = sin(twoPiT * 880.0) * 0.55 + sin(twoPiT * 1174.66) * 0.35
                val shimmerR = sin(twoPiT * 882.4) * 0.55 + sin(twoPiT * 1177.20) * 0.35
                left += shimmerL * shimmerEnv * 0.11
                right += shimmerR * shimmerEnv * 0.11
            }

            // Master fade-in (15ms) and fade-out (160ms) to guarantee zero clicks
            val fadeIn = (t / 0.015f).coerceIn(0f, 1f).toDouble()
            val fadeOut = ((durationSec - t) / 0.16f).coerceIn(0f, 1f).toDouble()
            val master = 0.72 * fadeIn * fadeOut

            // Soft tanh-like saturation ceiling
            val sL = (left * master).coerceIn(-0.98, 0.98)
            val sR = (right * master).coerceIn(-0.98, 0.98)

            out[i * 2] = (sL * 32767.0).toInt().toShort()
            out[i * 2 + 1] = (sR * 32767.0).toInt().toShort()
        }
        return out
    }
}
