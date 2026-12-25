@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessNormalizerAudioProcessorTest {

    private fun makeSinePcm16(
        dbFs: Double,
        durationSec: Double,
        sampleRate: Int = 48_000,
        freqHz: Double = 440.0,
    ): ByteBuffer {
        val frames = (sampleRate * durationSec).toInt()
        val amplitude = 10.0.pow(dbFs / 20.0)
        val buffer = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val sample = amplitude * sin(2.0 * PI * freqHz * i / sampleRate)
            val pcm = (sample * 32767.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buffer.putShort(pcm.toShort())
        }
        buffer.flip()
        return buffer
    }

    private fun rmsDbPcm16(buffer: ByteBuffer): Double {
        val pos = buffer.position()
        val samples = buffer.remaining() / 2
        if (samples == 0) return -120.0
        var sumSq = 0.0
        for (i in 0 until samples) {
            val s = buffer.getShort(pos + i * 2) / 32768.0
            sumSq += s * s
        }
        val rms = sqrt(sumSq / samples)
        return if (rms <= 1e-9) -120.0 else 20.0 * log10(rms)
    }

    @Test
    fun quietStreamIsBoostedSmoothlyTowardTargetLoudness() {
        val processor = LoudnessNormalizerAudioProcessor(initialEnabled = true)
        processor.configure(AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        val input = makeSinePcm16(dbFs = -32.0, durationSec = 2.0)
        val inDb = rmsDbPcm16(input)

        // Feed in 200ms chunks and inspect final chunk
        var lastOutDb = -120.0
        val chunkBytes = (48_000 * 0.2).toInt() * 2
        val slice = ByteArray(chunkBytes)
        while (input.remaining() >= chunkBytes) {
            input.get(slice)
            val chunk = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
            chunk.put(slice).flip()
            processor.queueInput(chunk)
            val out = processor.output
            lastOutDb = rmsDbPcm16(out)
            out.position(out.limit())
        }

        // Expect significant upward lift (+6 dB or more) without overshooting target
        assertTrue("Expected quiet signal ($inDb dBFS) to be boosted, got $lastOutDb dBFS", lastOutDb > inDb + 6.0)
        assertTrue("Expected output ($lastOutDb dBFS) to stay near or below target", lastOutDb < -12.0)
    }

    @Test
    fun loudStreamIsAttenuatedWithoutClipping() {
        val processor = LoudnessNormalizerAudioProcessor(initialEnabled = true)
        processor.configure(AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        val input = makeSinePcm16(dbFs = -1.0, durationSec = 1.0)
        processor.queueInput(input)
        val out = processor.output

        var maxAbs = 0
        val count = out.remaining() / 2
        val pos = out.position()
        for (i in 0 until count) {
            maxAbs = maxOf(maxAbs, abs(out.getShort(pos + i * 2).toInt()))
        }
        assertTrue("Expected soft-limited output to stay <= 32767, got $maxAbs", maxAbs <= 32767)
        assertTrue("Expected gain to attenuate loud stream below unity, got ${processor.currentGainForTest()}", processor.currentGainForTest() < 0.7f)
    }

    @Test
    fun silenceBelowNoiseGateIsNotBoosted() {
        val processor = LoudnessNormalizerAudioProcessor(initialEnabled = true)
        processor.configure(AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        val silence = makeSinePcm16(dbFs = -60.0, durationSec = 1.5)
        processor.queueInput(silence)
        assertEquals(1.0f, processor.currentGainForTest(), 0.01f)
    }

    @Test
    fun disabledProcessorPassesBytesThroughBitForBit() {
        val processor = LoudnessNormalizerAudioProcessor(initialEnabled = false)
        processor.configure(AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        val input = makeSinePcm16(dbFs = -32.0, durationSec = 0.2)
        val original = ByteArray(input.remaining())
        input.duplicate().get(original)

        processor.queueInput(input)
        val out = processor.output
        val actual = ByteArray(out.remaining())
        out.get(actual)

        assertTrue(original.contentEquals(actual))
    }
}
