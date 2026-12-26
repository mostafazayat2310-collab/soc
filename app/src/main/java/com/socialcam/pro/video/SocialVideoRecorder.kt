package com.socialcam.pro.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.view.Surface
import android.view.TextureView
import com.socialcam.pro.audio.AudioDspProcessor
import com.socialcam.pro.audio.AudioTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class SocialVideoRecorder(
    private val context: Context
) {
    companion object {
        private const val TAG = "SocialVideoRecorder"
        private const val SAMPLE_RATE = 48_000
        private const val AUDIO_BITRATE = 192_000
        private const val AUDIO_CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val ENCODE_WIDTH = 1920
        private const val ENCODE_HEIGHT = 1080
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val dspProcessor = AudioDspProcessor(SAMPLE_RATE.toDouble())

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var textureView: TextureView? = null

    private var currentLensFacing: Int = CameraCharacteristics.LENS_FACING_BACK
    private var currentCameraId: String? = null
    private var sensorOrientation: Int = 90
    private var torchEnabled: Boolean = false

    private var currentPreset: VideoPreset = VideoPreset.REELS_30
    private var currentAudioMode: AudioMode = AudioMode.STREET_AUPHONIC

    // Encoding / Muxing state
    private val muxerLock = Any()
    private val audioEncoderLock = Any()
    private var mediaMuxer: MediaMuxer? = null
    private var videoEncoder: MediaCodec? = null
    @Volatile
    private var audioEncoder: MediaCodec? = null
    private var videoInputSurface: Surface? = null
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false

    // Timestamp rebasing so audio and video always start cleanly at PTS = 0 (fixes HyperOS / MediaTek boot-clock offset)
    private var firstVideoPtsUs = -1L
    private var lastWrittenVideoPtsUs = -1L
    private var firstAudioPtsUs = -1L
    private var lastWrittenAudioPtsUs = -1L
    private var audioSamplesEncoded = 0L

    private var videoDrainThread: Thread? = null
    private var audioLoopThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var hardwareNs: NoiseSuppressor? = null
    private var hardwareAec: AcousticEchoCanceler? = null

    @Volatile
    private var isRecordingFlag = false
    @Volatile
    private var isRunningMonitor = false
    private var recordStartNs = 0L
    private var activeOutputFile: File? = null

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _elapsedSec = MutableStateFlow(0L)
    val elapsedSec: StateFlow<Long> = _elapsedSec.asStateFlow()

    private val _audioTelemetry = MutableStateFlow(AudioTelemetry())
    val audioTelemetry: StateFlow<AudioTelemetry> = _audioTelemetry.asStateFlow()

    private val _statusMessage = MutableStateFlow("")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _lastResult = MutableStateFlow<RecordingResult?>(null)
    val lastResult: StateFlow<RecordingResult?> = _lastResult.asStateFlow()

    fun setPreset(preset: VideoPreset) {
        if (!isRecordingFlag) {
            currentPreset = preset
            _statusMessage.value = ""
            if (cameraDevice != null && previewSurface != null) {
                startPreviewSession()
            }
        }
    }

    fun setAudioMode(mode: AudioMode) {
        currentAudioMode = mode
        dspProcessor.setMode(mode)
    }

    fun toggleTorch(): Boolean {
        if (currentLensFacing != CameraCharacteristics.LENS_FACING_BACK) return false
        torchEnabled = !torchEnabled
        applyCaptureSettings()
        return torchEnabled
    }

    fun switchCamera() {
        if (isRecordingFlag) return
        torchEnabled = false
        currentLensFacing = if (currentLensFacing == CameraCharacteristics.LENS_FACING_BACK) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        closeCamera()
        textureView?.let { openCamera(it) }
    }

    fun clearLastResult() {
        _lastResult.value = null
    }

    /**
     * Prevents stretched preview on tall displays such as Redmi Note 13 Pro+ (20:9 / 2712x1220).
     * Applies center-crop scaling matrix matching the recorded 9:16 / 16:9 orientation.
     */
    fun updatePreviewTransform(view: TextureView, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return

        // On portrait display with 90/270 sensor orientation, buffer height/width are swapped visually
        val bufferW = if (sensorOrientation == 90 || sensorOrientation == 270) ENCODE_HEIGHT.toFloat() else ENCODE_WIDTH.toFloat()
        val bufferH = if (sensorOrientation == 90 || sensorOrientation == 270) ENCODE_WIDTH.toFloat() else ENCODE_HEIGHT.toFloat()

        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val bufferRect = RectF(0f, 0f, bufferW, bufferH)
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()

        val matrix = Matrix()
        bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)

        // Center-crop so preview is never stretched
        val scale = max(
            viewHeight.toFloat() / bufferH,
            viewWidth.toFloat() / bufferW
        )
        val scaleX = (bufferW * scale) / viewWidth.toFloat()
        val scaleY = (bufferH * scale) / viewHeight.toFloat()

        matrix.reset()
        matrix.setScale(scaleX, scaleY, centerX, centerY)

        view.post { view.setTransform(matrix) }
    }

    fun startCameraThread() {
        if (cameraThread != null) return
        cameraThread = HandlerThread("SocialCamThread").also {
            it.start()
            cameraHandler = Handler(it.looper)
        }
    }

    fun onPause() {
        stopAudioLoop()
        closeCamera()
    }

    fun onResume() {
        val view = textureView
        if (view != null && view.isAvailable && cameraDevice == null) {
            openCamera(view)
        }
    }

    fun stopCameraThread() {
        stopAudioLoop()
        closeCamera()
        cameraThread?.quitSafely()
        try {
            cameraThread?.join(500)
        } catch (_: InterruptedException) {}
        cameraThread = null
        cameraHandler = null
    }

    @SuppressLint("MissingPermission")
    fun openCamera(view: TextureView) {
        textureView = view
        startCameraThread()
        if (cameraDevice != null) return

        val id = findCameraId(currentLensFacing) ?: return
        currentCameraId = id

        val chars = cameraManager.getCameraCharacteristics(id)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        updatePreviewTransform(view, view.width, view.height)

        try {
            cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    val st = view.surfaceTexture
                    if (st != null) {
                        st.setDefaultBufferSize(ENCODE_WIDTH, ENCODE_HEIGHT)
                        previewSurface?.release()
                        previewSurface = Surface(st)
                        startPreviewSession()
                    }
                    startAudioMonitorLoop()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    _statusMessage.value = "تعذر فتح الكاميرا (كود $error)"
                }
            }, cameraHandler)
        } catch (e: Exception) {
            Log.e(TAG, "openCamera error", e)
            _statusMessage.value = "خطأ في تشغيل الكاميرا: ${e.message}"
        }
    }

    private fun findCameraId(lensFacing: Int): String? {
        for (id in cameraManager.cameraIdList) {
            val chars = cameraManager.getCameraCharacteristics(id)
            if (chars.get(CameraCharacteristics.LENS_FACING) == lensFacing) {
                return id
            }
        }
        return cameraManager.cameraIdList.firstOrNull()
    }

    private fun startPreviewSession() {
        val device = cameraDevice ?: return
        val pSurface = previewSurface ?: return
        try {
            captureSession?.close()
            captureSession = null

            val targets = listOf(pSurface)
            @Suppress("DEPRECATION")
            device.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    applyCaptureSettings()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    _statusMessage.value = "فشل تهيئة المعاينة"
                }
            }, cameraHandler)
        } catch (e: Exception) {
            Log.e(TAG, "startPreviewSession error", e)
        }
    }

    private fun applyCaptureSettings() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val pSurface = previewSurface ?: return
        val id = currentCameraId ?: return

        try {
            val chars = cameraManager.getCameraCharacteristics(id)
            val template = if (isRecordingFlag) {
                CameraDevice.TEMPLATE_RECORD
            } else {
                CameraDevice.TEMPLATE_PREVIEW
            }

            val builder = device.createCaptureRequest(template).apply {
                addTarget(pSurface)
                if (isRecordingFlag) {
                    videoInputSurface?.let { addTarget(it) }
                }
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)

                // Safe locked CFR check for MediaTek Dimensity / Xiaomi HyperOS
                val fpsRange = pickSupportedFpsRange(chars, currentPreset.fps)
                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)

                // Prefer OIS when available (Redmi Note 13 Pro+ 200MP sensor), otherwise EIS
                val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                val supportsOis = oisModes?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
                val supportsEis = videoStabModes?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true

                if (supportsOis) {
                    set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                } else if (supportsEis) {
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                }

                // Disable aggressive edge over-sharpening that turns blocky after social compression
                val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                if (edgeModes?.contains(CaptureRequest.EDGE_MODE_FAST) == true) {
                    set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                }
                val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                if (nrModes?.contains(CaptureRequest.NOISE_REDUCTION_MODE_FAST) == true) {
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                }

                // Torch / Flash
                if (torchEnabled && currentLensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                } else {
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                }
            }
            session.setRepeatingRequest(builder.build(), null, cameraHandler)
        } catch (e: Exception) {
            Log.e(TAG, "applyCaptureSettings error", e)
        }
    }

    private fun pickSupportedFpsRange(chars: CameraCharacteristics, targetFps: Int): Range<Int> {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return Range(30, 30)

        // Exact locked CFR match first (e.g. [30, 30] or [60, 60])
        ranges.firstOrNull { it.lower == targetFps && it.upper == targetFps }?.let { return it }

        // If 60fps isn't offered as locked CFR on this lens, notify & fall back to locked 30fps cleanly
        if (targetFps == 60) {
            ranges.firstOrNull { it.lower == 30 && it.upper == 30 }?.let {
                _statusMessage.value = "العدسة دي بتدعم 30fps ثابت فقط في الوضع القياسي"
                return it
            }
        }

        // Highest lower bound matching target upper
        ranges.filter { it.upper == targetFps }.maxByOrNull { it.lower }?.let { return it }
        return ranges.firstOrNull { it.upper == 30 } ?: ranges.first()
    }

    private fun createConfiguredVideoEncoder(preset: VideoPreset): MediaCodec {
        val videoFormat = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            ENCODE_WIDTH,
            ENCODE_HEIGHT
        ).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, preset.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            )
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val caps = try {
            encoder.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        } catch (_: Exception) { null }

        val supportsHigh = caps?.profileLevels?.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
        } == true

        if (supportsHigh) {
            videoFormat.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            videoFormat.setInteger(
                MediaFormat.KEY_LEVEL,
                if (preset.fps >= 60) MediaCodecInfo.CodecProfileLevel.AVCLevel42
                else MediaCodecInfo.CodecProfileLevel.AVCLevel4
            )
        }

        try {
            encoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return encoder
        } catch (e: Exception) {
            Log.w(TAG, "High profile configure failed, recreating with safe baseline profile", e)
            encoder.release()
            val safeEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            videoFormat.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            videoFormat.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel4)
            safeEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return safeEncoder
        }
    }

    fun startRecording() {
        if (isRecordingFlag) return
        val device = cameraDevice ?: return
        val pSurface = previewSurface ?: return

        try {
            _statusMessage.value = ""
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outDir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
                "SocialCamPro"
            ).apply { mkdirs() }
            val outFile = File(outDir, "SocialCam_${timestamp}.mp4")
            activeOutputFile = outFile

            val vEncoder = createConfiguredVideoEncoder(currentPreset)
            val vSurface = vEncoder.createInputSurface()
            vEncoder.start()
            videoEncoder = vEncoder
            videoInputSurface = vSurface

            // Configure AAC-LC 48kHz 192kbps Audio Encoder
            val audioFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                SAMPLE_RATE,
                1
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val aEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aEncoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aEncoder.start()

            synchronized(muxerLock) {
                mediaMuxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
                    val rotationHint = if (currentPreset == VideoPreset.YOUTUBE_30) {
                        0
                    } else if (currentLensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
                        270
                    } else {
                        sensorOrientation
                    }
                    setOrientationHint(rotationHint)
                }
                videoTrackIndex = -1
                audioTrackIndex = -1
                muxerStarted = false
                firstVideoPtsUs = -1L
                lastWrittenVideoPtsUs = -1L
                firstAudioPtsUs = -1L
                lastWrittenAudioPtsUs = -1L
                audioSamplesEncoded = 0L
            }

            synchronized(audioEncoderLock) {
                audioEncoder = aEncoder
            }

            recordStartNs = System.nanoTime()
            isRecordingFlag = true
            _isRecording.value = true
            _elapsedSec.value = 0L

            captureSession?.close()
            captureSession = null

            val targets = listOf(pSurface, vSurface)
            @Suppress("DEPRECATION")
            device.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    applyCaptureSettings()
                    startVideoDrainThread()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    _statusMessage.value = "فشل بدء جلسة التسجيل"
                    stopRecording()
                }
            }, cameraHandler)
        } catch (e: Exception) {
            Log.e(TAG, "startRecording error", e)
            _statusMessage.value = "تعذر بدء التسجيل: ${e.message}"
            stopRecording()
        }
    }

    private fun startVideoDrainThread() {
        videoDrainThread = Thread({
            val bufferInfo = MediaCodec.BufferInfo()
            val encoder = videoEncoder ?: return@Thread
            while (isRecordingFlag) {
                drainEncoder(encoder, bufferInfo, isVideo = true, endOfStream = false)
                val elapsed = (System.nanoTime() - recordStartNs) / 1_000_000_000L
                _elapsedSec.value = max(0L, elapsed)
            }
            try {
                encoder.signalEndOfInputStream()
            } catch (_: Exception) {}
            drainEncoder(encoder, bufferInfo, isVideo = true, endOfStream = true)
        }, "SocialCamVideoDrain").apply { start() }
    }

    private fun drainEncoder(
        encoder: MediaCodec,
        bufferInfo: MediaCodec.BufferInfo,
        isVideo: Boolean,
        endOfStream: Boolean
    ) {
        var attempts = 0
        while (true) {
            val status = try {
                encoder.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 5_000L)
            } catch (_: Exception) {
                break
            }

            if (status == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream || ++attempts > 25) break
            } else if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    val muxer = mediaMuxer ?: return
                    if (!muxerStarted) {
                        if (isVideo) {
                            videoTrackIndex = muxer.addTrack(encoder.outputFormat)
                        } else {
                            audioTrackIndex = muxer.addTrack(encoder.outputFormat)
                        }
                        if (videoTrackIndex != -1 && audioTrackIndex != -1) {
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                }
            } else if (status >= 0) {
                val encodedData = encoder.getOutputBuffer(status)
                if (encodedData != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    synchronized(muxerLock) {
                        if (muxerStarted && bufferInfo.size > 0) {
                            val trackIdx = if (isVideo) videoTrackIndex else audioTrackIndex
                            if (trackIdx != -1) {
                                // Rebase presentationTimeUs to start at 0 cleanly for both tracks
                                val rawPts = bufferInfo.presentationTimeUs
                                val normalizedPts = if (isVideo) {
                                    if (firstVideoPtsUs < 0L) firstVideoPtsUs = rawPts
                                    val candidate = max(0L, rawPts - firstVideoPtsUs)
                                    val safePts = if (candidate <= lastWrittenVideoPtsUs) {
                                        lastWrittenVideoPtsUs + 1L
                                    } else candidate
                                    lastWrittenVideoPtsUs = safePts
                                    safePts
                                } else {
                                    if (firstAudioPtsUs < 0L) firstAudioPtsUs = rawPts
                                    val candidate = max(0L, rawPts - firstAudioPtsUs)
                                    val safePts = if (candidate <= lastWrittenAudioPtsUs) {
                                        lastWrittenAudioPtsUs + 1L
                                    } else candidate
                                    lastWrittenAudioPtsUs = safePts
                                    safePts
                                }
                                bufferInfo.presentationTimeUs = normalizedPts

                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                try {
                                    mediaMuxer?.writeSampleData(trackIdx, encodedData, bufferInfo)
                                } catch (e: Exception) {
                                    Log.w(TAG, "writeSampleData failed", e)
                                }
                            }
                        }
                    }
                }
                encoder.releaseOutputBuffer(status, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudioMonitorLoop() {
        if (isRunningMonitor) return
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AUDIO_CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufSize = max(minBuf, 4096)

        try {
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AUDIO_CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufSize * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                _statusMessage.value = "تعذر تهيئة المايكروفون"
                return
            }

            try {
                if (NoiseSuppressor.isAvailable()) {
                    hardwareNs = NoiseSuppressor.create(recorder.audioSessionId)?.apply {
                        enabled = currentAudioMode.useNoiseReduction
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Hardware NS unavailable on this ROM", e)
            }
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    hardwareAec = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply {
                        enabled = true
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Hardware AEC unavailable on this ROM", e)
            }

            audioRecord = recorder
            recorder.startRecording()
            isRunningMonitor = true

            audioLoopThread = Thread({
                val pcmShort = ShortArray(1024)
                val pcmBytes = ByteArray(pcmShort.size * 2)
                val byteBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                val outInfo = MediaCodec.BufferInfo()

                while (isRunningMonitor) {
                    val read = recorder.read(pcmShort, 0, pcmShort.size)
                    if (read <= 0) continue

                    try {
                        hardwareNs?.enabled = currentAudioMode.useNoiseReduction
                    } catch (_: Exception) {}

                    // Run real-time DSP (Street/Home isolation + Auphonic -16 LUFS)
                    val telemetry = dspProcessor.processPcm16(pcmShort, read)
                    _audioTelemetry.value = telemetry

                    // Push processed PCM into AAC hardware encoder safely under lock
                    if (isRecordingFlag) {
                        synchronized(audioEncoderLock) {
                            val aEnc = audioEncoder
                            if (aEnc != null) {
                                byteBuffer.clear()
                                for (i in 0 until read) {
                                    byteBuffer.putShort(pcmShort[i])
                                }
                                val inIdx = try {
                                    aEnc.dequeueInputBuffer(5_000L)
                                } catch (_: Exception) { -1 }

                                if (inIdx >= 0) {
                                    val inBuf = aEnc.getInputBuffer(inIdx)
                                    if (inBuf != null) {
                                        inBuf.clear()
                                        val bytesToWrite = read * 2
                                        inBuf.put(pcmBytes, 0, bytesToWrite)
                                        val pts = (audioSamplesEncoded * 1_000_000L) / SAMPLE_RATE
                                        audioSamplesEncoded += read
                                        aEnc.queueInputBuffer(inIdx, 0, bytesToWrite, pts, 0)
                                    }
                                }
                                drainEncoder(aEnc, outInfo, isVideo = false, endOfStream = false)
                            }
                        }
                    }
                }
            }, "SocialCamAudioDSP").apply { start() }
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord error", e)
            _statusMessage.value = "خطأ في الصوت: ${e.message}"
        }
    }

    private fun stopAudioLoop() {
        isRunningMonitor = false
        try {
            audioLoopThread?.join(500)
        } catch (_: InterruptedException) {}
        audioLoopThread = null

        try {
            hardwareNs?.release()
            hardwareAec?.release()
        } catch (_: Exception) {}
        hardwareNs = null
        hardwareAec = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
    }

    fun stopRecording() {
        if (!isRecordingFlag && mediaMuxer == null) return
        isRecordingFlag = false
        _isRecording.value = false

        try {
            videoDrainThread?.join(2000)
        } catch (_: InterruptedException) {}
        videoDrainThread = null

        // Detach audio encoder under lock, send clean EOS flag, drain & release (prevents race condition)
        val aEncToRelease: MediaCodec?
        synchronized(audioEncoderLock) {
            aEncToRelease = audioEncoder
            audioEncoder = null
        }
        aEncToRelease?.let { aEnc ->
            try {
                val inIdx = aEnc.dequeueInputBuffer(5_000L)
                if (inIdx >= 0) {
                    val pts = (audioSamplesEncoded * 1_000_000L) / SAMPLE_RATE
                    aEnc.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                val outInfo = MediaCodec.BufferInfo()
                drainEncoder(aEnc, outInfo, isVideo = false, endOfStream = true)
            } catch (_: Exception) {}
            try {
                aEnc.stop()
                aEnc.release()
            } catch (_: Exception) {}
        }

        // Release video encoder
        try {
            videoEncoder?.stop()
            videoEncoder?.release()
        } catch (_: Exception) {}
        videoEncoder = null

        videoInputSurface?.release()
        videoInputSurface = null

        // Stop & close muxer
        synchronized(muxerLock) {
            try {
                if (muxerStarted) {
                    mediaMuxer?.stop()
                }
                Unit
            } catch (e: Exception) {
                Log.w(TAG, "muxer stop error", e)
            } finally {
                try {
                    mediaMuxer?.release()
                } catch (_: Exception) {}
                mediaMuxer = null
                muxerStarted = false
                videoTrackIndex = -1
                audioTrackIndex = -1
            }
            Unit
        }

        // Publish result & scan into Android Gallery
        val file = activeOutputFile
        if (file != null && file.exists() && file.length() > 10_000L) {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf("video/mp4"),
                null
            )
            val duration = (System.nanoTime() - recordStartNs) / 1_000_000_000.0
            val sizeMb = file.length().toDouble() / (1024.0 * 1024.0)
            _lastResult.value = RecordingResult(
                filePath = file.absolutePath,
                fileName = file.name,
                durationSec = max(0.5, duration),
                fileSizeMb = sizeMb,
                preset = currentPreset,
                audioMode = currentAudioMode
            )
        }

        // Restore smooth preview
        if (cameraDevice != null && previewSurface != null) {
            startPreviewSession()
        }
    }

    private fun closeCamera() {
        if (isRecordingFlag) {
            stopRecording()
        }
        try {
            captureSession?.close()
        } catch (_: Exception) {}
        captureSession = null

        try {
            cameraDevice?.close()
        } catch (_: Exception) {}
        cameraDevice = null

        previewSurface?.release()
        previewSurface = null
    }
}
