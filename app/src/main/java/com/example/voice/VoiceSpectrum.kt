package com.example.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin spectrum analyzer using a Hann window + iterative radix-2 FFT
 * mapped into 5 logarithmic voice frequency bands (~200 Hz to 5 kHz).
 * Safe to call directly from the existing mic/reply PCM loop with zero extra AudioRecord.
 */
object VoiceSpectrum {
    const val BAND_COUNT = 5
    private const val FFT_SIZE = 512

    // Precomputed Hann window for 512 samples
    private val hannWindow = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }

    // Log-spaced voice frequency band edges covering ~200 Hz .. 5000 Hz
    private val bandEdgesHz = floatArrayOf(200f, 380f, 720f, 1380f, 2630f, 5000f)

    /**
     * Computes 5 normalized band energies in [0f, 1f] from little-endian PCM16 mono bytes.
     */
    fun analyzePcm16Mono(pcmBytes: ByteArray, length: Int, sampleRateHz: Int): List<Float> {
        val sampleCount = (length / 2).coerceAtMost(pcmBytes.size / 2)
        if (sampleCount < 16 || sampleRateHz <= 0) return List(BAND_COUNT) { 0f }

        val samples = FloatArray(FFT_SIZE)
        val take = sampleCount.coerceAtMost(FFT_SIZE)
        // Use the most recent samples from the buffer for lowest visual latency
        val startSample = (sampleCount - take).coerceAtLeast(0)
        for (i in 0 until take) {
            val byteIdx = (startSample + i) * 2
            val lo = pcmBytes[byteIdx].toInt() and 0xFF
            val hi = pcmBytes[byteIdx + 1].toInt()
            val s = ((hi shl 8) or lo).toShort()
            samples[i] = (s / 32768f) * hannWindow[i]
        }
        return analyzeWindowedSamples(samples, sampleRateHz)
    }

    /**
     * Computes 5 normalized band energies from raw normalized mono float samples in [-1, 1].
     */
    fun analyzeFloatSamples(input: FloatArray, sampleRateHz: Int): List<Float> {
        if (input.size < 16 || sampleRateHz <= 0) return List(BAND_COUNT) { 0f }
        val samples = FloatArray(FFT_SIZE)
        val take = input.size.coerceAtMost(FFT_SIZE)
        val start = (input.size - take).coerceAtLeast(0)
        for (i in 0 until take) {
            samples[i] = input[start + i].coerceIn(-1f, 1f) * hannWindow[i]
        }
        return analyzeWindowedSamples(samples, sampleRateHz)
    }

    private fun analyzeWindowedSamples(realIn: FloatArray, sampleRateHz: Int): List<Float> {
        val re = realIn.copyOf(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)
        fftRadix2(re, im)

        val binHz = sampleRateHz.toFloat() / FFT_SIZE.toFloat()
        val halfBins = FFT_SIZE / 2
        val bands = MutableList(BAND_COUNT) { 0f }

        for (b in 0 until BAND_COUNT) {
            val lowBin = (bandEdgesHz[b] / binHz).toInt().coerceIn(1, halfBins - 1)
            val highBin = (bandEdgesHz[b + 1] / binHz).toInt().coerceIn(lowBin, halfBins - 1)
            var sumPower = 0f
            var count = 0
            for (k in lowBin..highBin) {
                val mag = sqrt(re[k] * re[k] + im[k] * im[k]) / (FFT_SIZE / 2f)
                sumPower += mag * mag
                count++
            }
            val rms = if (count > 0) sqrt(sumPower / count) else 0f
            // Convert RMS energy to perceptual [0, 1] range (-56 dB floor .. -6 dB ceiling)
            val db = if (rms > 1e-6f) 20f * log10(rms) else -80f
            val norm = ((db + 56f) / 50f).coerceIn(0f, 1f)
            // Slight gamma lift so soft speech remains visible without clipping shouts
            bands[b] = sqrt(norm)
        }
        return bands
    }

    private fun fftRadix2(re: FloatArray, im: FloatArray) {
        val n = re.size
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        // Cooley-Tukey butterfly stages
        var len = 2
        while (len <= n) {
            val angle = (-2.0 * PI / len)
            val wLenRe = cos(angle).toFloat()
            val wLenIm = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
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
