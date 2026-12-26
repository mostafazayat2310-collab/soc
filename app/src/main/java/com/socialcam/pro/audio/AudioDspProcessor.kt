package com.socialcam.pro.audio

import com.socialcam.pro.video.AudioMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

data class AudioTelemetry(
    val inputDb: Float = -60f,
    val outputDb: Float = -60f,
    val noiseReductionDb: Float = 0f,
    val estimatedLufs: Float = -60f,
    val limiterActive: Boolean = false
)

/**
 * Real-time 48kHz PCM voice processor implementing:
 *  - 50Hz / 60Hz electrical & AC hum dual-notch removal
 *  - Butterworth High-Pass Filter (wind & traffic rumble removal)
 *  - Adaptive noise-floor tracker & smooth expander/gate (Street & Home isolation)
 *  - Presence EQ (mud cut 300Hz, clarity 3.2kHz, air shelf 9.5kHz)
 *  - Dynamic De-Esser (6.2kHz sibilance band)
 *  - Optical-style Speech Compressor
 *  - Auphonic-style Loudness Leveler (-16 LUFS target) & True-Peak Limiter (-1.0 dBTP)
 */
class AudioDspProcessor(
    private val sampleRate: Double = 48_000.0
) {
    private val hpf = BiquadFilter()
    private val notch50 = BiquadFilter()
    private val notch60 = BiquadFilter()
    private val eqMudCut = BiquadFilter()
    private val eqPresence = BiquadFilter()
    private val eqAir = BiquadFilter()
    private val deEsserBand = BiquadFilter()

    @Volatile
    private var currentMode: AudioMode = AudioMode.STREET_AUPHONIC

    // Adaptive noise floor (in dBFS)
    private var noiseFloorDb = -52f
    private var envRms = 0f
    private var gateGain = 1f
    private var compGain = 1f
    private var deEsserEnv = 0f
    private var lufsPower = 1e-6
    private var autoGain = 1f
    private var limiterGain = 1f

    // Reusable buffers to avoid GC jitter inside AudioRecord loop
    private var sampleBuffer = FloatArray(2048)

    @Volatile
    var latestTelemetry: AudioTelemetry = AudioTelemetry()
        private set

    init {
        configureFilters(currentMode)
    }

    fun setMode(mode: AudioMode) {
        if (currentMode != mode) {
            currentMode = mode
            configureFilters(mode)
        }
    }

    private fun configureFilters(mode: AudioMode) {
        hpf.setHighPass(sampleRate, mode.hpfHz, q = 0.7071)
        notch50.setNotch(sampleRate, 50.0, q = 10.0)
        notch60.setNotch(sampleRate, 60.0, q = 10.0)

        // Subtle broadcast voice shaping
        eqMudCut.setPeaking(sampleRate, 300.0, q = 1.4, gainDb = -2.2)
        eqPresence.setPeaking(sampleRate, 3200.0, q = 1.1, gainDb = 2.6)
        eqAir.setHighShelf(sampleRate, 9500.0, slope = 0.75, gainDb = 1.5)

        deEsserBand.setBandPass(sampleRate, 6200.0, q = 2.2)

        hpf.reset()
        notch50.reset()
        notch60.reset()
        eqMudCut.reset()
        eqPresence.reset()
        eqAir.reset()
        deEsserBand.reset()
        noiseFloorDb = -52f
        gateGain = 1f
        compGain = 1f
        autoGain = 1f
        limiterGain = 1f
    }

    /**
     * Processes 16-bit little-endian PCM in-place.
     * Returns actual sample count processed.
     */
    fun processPcm16(pcm: ShortArray, sampleCount: Int): AudioTelemetry {
        val mode = currentMode
        if (sampleCount <= 0) return latestTelemetry

        if (sampleBuffer.size < sampleCount) {
            sampleBuffer = FloatArray(sampleCount)
        }

        // 1. Convert to float [-1, 1] and measure input RMS
        var inSumSq = 0.0
        for (i in 0 until sampleCount) {
            val s = pcm[i] / 32768f
            sampleBuffer[i] = s
            inSumSq += s * s
        }
        val inRms = sqrt(inSumSq / sampleCount).toFloat()
        val inDb = linearToDb(inRms)

        // RAW bypass mode
        if (mode == AudioMode.RAW) {
            val telemetry = AudioTelemetry(
                inputDb = inDb,
                outputDb = inDb,
                noiseReductionDb = 0f,
                estimatedLufs = inDb,
                limiterActive = false
            )
            latestTelemetry = telemetry
            return telemetry
        }

        // 2. Filter chain: HPF -> 50/60Hz Hum Notch
        for (i in 0 until sampleCount) {
            var x = sampleBuffer[i]
            x = hpf.process(x)
            if (mode.useHumNotch) {
                x = notch50.process(x)
                x = notch60.process(x)
            }
            sampleBuffer[i] = x
        }

        // 3. Adaptive noise floor & smooth soft-knee expander/gate
        var nrDbApplied = 0f
        if (mode.useNoiseReduction) {
            var filteredSumSq = 0.0
            for (i in 0 until sampleCount) {
                val x = sampleBuffer[i]
                filteredSumSq += x * x
            }
            val blockRms = sqrt(filteredSumSq / sampleCount).toFloat()
            val blockDb = linearToDb(blockRms)

            // Fast drop when signal is quieter than floor, very slow rise to track steady street/fan noise
            if (blockDb < noiseFloorDb) {
                noiseFloorDb = noiseFloorDb * 0.72f + blockDb * 0.28f
            } else if (blockDb < noiseFloorDb + 10f) {
                noiseFloorDb = noiseFloorDb * 0.992f + blockDb * 0.008f
            }
            noiseFloorDb = noiseFloorDb.coerceIn(-70f, -24f)

            val thresholdDb = noiseFloorDb + mode.gateThresholdOffsetDb
            val targetAttenuationDb = if (blockDb < thresholdDb) {
                val below = (thresholdDb - blockDb).coerceAtLeast(0f)
                // Soft-knee downward expansion (avoids harsh choppy cutoffs)
                max(mode.maxNoiseAttenuationDb, -below * 2.2f)
            } else {
                0f
            }
            val targetGate = dbToLinear(targetAttenuationDb)
            // Fast attack to catch voice syllables, smooth release between words
            val coeff = if (targetGate > gateGain) 0.55f else 0.16f
            gateGain += (targetGate - gateGain) * coeff
            nrDbApplied = -linearToDb(gateGain).coerceAtMost(0f)

            for (i in 0 until sampleCount) {
                sampleBuffer[i] *= gateGain
            }
        }

        // 4. Auphonic-style Voice Mastering Chain
        var limiterTriggered = false
        var outSumSq = 0.0
        val targetCeiling = dbToLinear(-1.0f) // -1.0 dBTP true-peak ceiling
        val compThresholdDb = -18f
        val ratio = mode.compressorRatio

        // Attack/release smoothing constants per sample
        val rmsCoeff = exp(-1.0 / (0.015 * sampleRate)).toFloat()
        val deEsserCoeff = exp(-1.0 / (0.006 * sampleRate)).toFloat()
        val limReleaseCoeff = exp(-1.0 / (0.080 * sampleRate)).toFloat()

        for (i in 0 until sampleCount) {
            var x = sampleBuffer[i]

            if (mode.useAuphonicMastering) {
                // Presence EQ
                x = eqMudCut.process(x)
                x = eqPresence.process(x)
                x = eqAir.process(x)

                // Dynamic De-Esser (tame sharp S/SH/T sounds)
                val sib = abs(deEsserBand.process(x))
                deEsserEnv = deEsserEnv * deEsserCoeff + sib * (1f - deEsserCoeff)
                if (deEsserEnv > 0.08f) {
                    val over = (deEsserEnv - 0.08f) / deEsserEnv
                    val reduction = (1f - over * 0.45f).coerceIn(0.45f, 1f)
                    x *= reduction
                }

                // Optical Speech Compressor
                val sq = x * x
                envRms = envRms * rmsCoeff + sq * (1f - rmsCoeff)
                val curDb = linearToDb(sqrt(envRms))
                val targetCompDb = if (curDb > compThresholdDb) {
                    val over = curDb - compThresholdDb
                    -over * (1f - 1f / ratio)
                } else {
                    0f
                }
                val targetCompGain = dbToLinear(targetCompDb)
                val cCoeff = if (targetCompGain < compGain) 0.02f else 0.003f
                compGain += (targetCompGain - compGain) * cCoeff
                x *= compGain
            }

            // Auphonic auto-leveling gain (computed smoothly per block below)
            x *= autoGain

            // True-Peak Safety Limiter (-1.0 dBTP)
            val absX = abs(x)
            if (absX > targetCeiling) {
                val desired = targetCeiling / absX
                if (desired < limiterGain) {
                    limiterGain = desired
                }
                limiterTriggered = true
            } else {
                limiterGain = limiterGain * limReleaseCoeff + 1f * (1f - limReleaseCoeff)
            }
            x *= limiterGain

            // Soft saturation guard before Int16 quantization
            val clamped = x.coerceIn(-0.99f, 0.99f)
            sampleBuffer[i] = clamped
            outSumSq += clamped * clamped
            pcm[i] = (clamped * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }

        val outRms = sqrt(outSumSq / sampleCount).toFloat()
        val outDb = linearToDb(outRms)

        // 5. Update Auphonic-style short-term LUFS leveler (-16 LUFS target)
        if (mode.useAuphonicMastering && outRms > dbToLinear(noiseFloorDb + 10f)) {
            val blockPower = (outSumSq / sampleCount).coerceAtLeast(1e-9)
            lufsPower = lufsPower * 0.92 + blockPower * 0.08
            val estLufs = (-0.691 + 10.0 * log10(lufsPower)).toFloat()
            val errorDb = (mode.targetLufs - estLufs).coerceIn(-6f, 10f)
            val desiredGain = dbToLinear(errorDb).coerceIn(0.6f, 3.8f)
            autoGain = autoGain * 0.95f + desiredGain * 0.05f
        } else if (!mode.useAuphonicMastering) {
            autoGain = 1f
        }

        val estLufsDisplay = (-0.691 + 10.0 * log10(lufsPower.coerceAtLeast(1e-9))).toFloat()
            .coerceIn(-60f, 0f)

        val telemetry = AudioTelemetry(
            inputDb = inDb,
            outputDb = outDb,
            noiseReductionDb = nrDbApplied.coerceIn(0f, 30f),
            estimatedLufs = estLufsDisplay,
            limiterActive = limiterTriggered
        )
        latestTelemetry = telemetry
        return telemetry
    }

    private fun linearToDb(value: Float): Float {
        if (value <= 1e-6f) return -60f
        return (20f * log10(value.toDouble()).toFloat()).coerceIn(-60f, 0f)
    }

    private fun dbToLinear(db: Float): Float {
        return 10.0.pow(db.toDouble() / 20.0).toFloat()
    }
}
