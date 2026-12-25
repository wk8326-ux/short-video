@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Lightweight real-time RMS loudness normalizer with asymmetric attack/release envelope
 * and soft limiter, inspired by broadcast AGC / dynaudnorm.
 *
 * Operates directly on PCM16 / PCM_FLOAT inside ExoPlayer's AudioSink so it stays immune
 * to OEM AudioEffect quirks and can be toggled cleanly per source (enabled for TVBox / short
 * feeds, bypassed for Emby / AList original audio tracks).
 */
internal class LoudnessNormalizerAudioProcessor(
    initialEnabled: Boolean = true,
) : BaseAudioProcessor() {

    @Volatile
    var enabled: Boolean = initialEnabled

    private var currentGain: Float = 1.0f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val encoding = inputAudioFormat.encoding
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
            return AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outputBuffer = replaceOutputBuffer(remaining)
        if (!enabled) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        val blockFrames = (sampleRate * BLOCK_DURATION_SEC).toInt().coerceAtLeast(64)

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, outputBuffer, channels, sampleRate, blockFrames)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, outputBuffer, channels, sampleRate, blockFrames)
            else -> outputBuffer.put(inputBuffer)
        }
        outputBuffer.flip()
    }

    override fun onFlush() {
        currentGain = 1.0f
    }

    override fun onReset() {
        currentGain = 1.0f
    }

    internal fun currentGainForTest(): Float = currentGain

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        sampleRate: Int,
        blockFrames: Int,
    ) {
        val bytesPerFrame = channels * 2
        val totalFrames = input.remaining() / bytesPerFrame
        val startPos = input.position()
        var frameOffset = 0

        while (frameOffset < totalFrames) {
            val count = minOf(blockFrames, totalFrames - frameOffset)
            val totalSamples = count * channels

            var sumSq = 0.0
            for (s in 0 until totalSamples) {
                val sample = input.getShort(startPos + (frameOffset * channels + s) * 2) / 32768.0
                sumSq += sample * sample
            }
            val rms = sqrt(sumSq / max(1, totalSamples))
            val startGain = currentGain
            val endGain = computeNextGain(startGain, rms, count.toDouble() / sampleRate)
            currentGain = endGain

            val denom = max(1, count - 1).toFloat()
            for (f in 0 until count) {
                val g = startGain + (endGain - startGain) * (f / denom)
                for (c in 0 until channels) {
                    val idx = startPos + ((frameOffset + f) * channels + c) * 2
                    val normalized = (input.getShort(idx) / 32768f) * g
                    val limited = softLimit(normalized)
                    val pcm = (limited * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    output.putShort(pcm.toShort())
                }
            }
            frameOffset += count
        }

        val consumedBytes = totalFrames * bytesPerFrame
        input.position(startPos + consumedBytes)
        if (input.hasRemaining()) {
            output.put(input)
        }
    }

    private fun processPcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        sampleRate: Int,
        blockFrames: Int,
    ) {
        val bytesPerFrame = channels * 4
        val totalFrames = input.remaining() / bytesPerFrame
        val startPos = input.position()
        var frameOffset = 0

        while (frameOffset < totalFrames) {
            val count = minOf(blockFrames, totalFrames - frameOffset)
            val totalSamples = count * channels

            var sumSq = 0.0
            for (s in 0 until totalSamples) {
                val sample = input.getFloat(startPos + (frameOffset * channels + s) * 4).toDouble()
                if (sample.isFinite()) sumSq += sample * sample
            }
            val rms = sqrt(sumSq / max(1, totalSamples))
            val startGain = currentGain
            val endGain = computeNextGain(startGain, rms, count.toDouble() / sampleRate)
            currentGain = endGain

            val denom = max(1, count - 1).toFloat()
            for (f in 0 until count) {
                val g = startGain + (endGain - startGain) * (f / denom)
                for (c in 0 until channels) {
                    val idx = startPos + ((frameOffset + f) * channels + c) * 4
                    val raw = input.getFloat(idx)
                    val normalized = if (raw.isFinite()) raw * g else 0f
                    output.putFloat(softLimit(normalized))
                }
            }
            frameOffset += count
        }

        val consumedBytes = totalFrames * bytesPerFrame
        input.position(startPos + consumedBytes)
        if (input.hasRemaining()) {
            output.put(input)
        }
    }

    companion object {
        const val TARGET_RMS_DB: Double = -16.0
        const val NOISE_GATE_DB: Double = -48.0
        const val MIN_GAIN_DB: Double = -14.0
        const val MAX_GAIN_DB: Double = 14.0
        const val ATTACK_TIME_SEC: Double = 0.08
        const val RELEASE_TIME_SEC: Double = 1.2
        const val BLOCK_DURATION_SEC: Double = 0.02
        const val LIMITER_THRESHOLD: Float = 0.8912509f // -1.0 dBFS

        internal fun computeTargetGain(rms: Double): Float {
            if (!rms.isFinite() || rms <= 1e-6) return 1.0f
            val rmsDb = 20.0 * log10(rms)
            if (rmsDb < NOISE_GATE_DB) {
                // Below noise gate: avoid boosting silence/hiss; gently drift toward unity.
                return 1.0f
            }
            val desiredGainDb = (TARGET_RMS_DB - rmsDb).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            return 10.0.pow(desiredGainDb / 20.0).toFloat()
        }

        internal fun computeNextGain(currentGain: Float, rms: Double, blockSeconds: Double): Float {
            val targetGain = computeTargetGain(rms)
            val dt = blockSeconds.coerceAtLeast(0.001)
            val tau = if (targetGain < currentGain) ATTACK_TIME_SEC else RELEASE_TIME_SEC
            val alpha = (dt / (tau + dt)).toFloat().coerceIn(0f, 1f)
            return currentGain + (targetGain - currentGain) * alpha
        }

        internal fun softLimit(sample: Float): Float {
            val absSample = abs(sample)
            if (absSample <= LIMITER_THRESHOLD) return sample
            val headroom = 1.0f - LIMITER_THRESHOLD
            val excess = (absSample - LIMITER_THRESHOLD) / headroom
            val limited = LIMITER_THRESHOLD + headroom * tanh(excess.toDouble()).toFloat()
            return if (sample < 0f) -limited else limited
        }
    }
}
