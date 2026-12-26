package com.socialcam.pro.video

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Dual-output EGL14 + OpenGL ES 2.0 renderer for real-time GPU camera filtering:
 *  - Receives Camera2 frames on an external OES SurfaceTexture (zero CPU copy).
 *  - Applies edge-preserving Bilateral Skin Smoothing + unsharp detail protection
 *    + exact iPhone/TikTok color grading (WB, exposure, contrast, shadows, highlights, saturation, skin tint).
 *  - Renders simultaneously to:
 *      1) Preview TextureView surface (center-cropped for 20:9 displays like Redmi Note 13 Pro+)
 *      2) MediaCodec H.264 encoder input surface (baked directly into recorded MP4 at Rec.709 / CFR).
 */
class CameraGlRenderer {

    companion object {
        private const val TAG = "CameraGlRenderer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;

            uniform samplerExternalOES uTexture;
            uniform vec2 uTexelSize;
            uniform float uSmoothStrength;
            uniform int uBypass;

            uniform vec3 uWhiteBalance;
            uniform float uExposure;
            uniform float uContrast;
            uniform float uShadows;
            uniform float uHighlights;
            uniform float uSaturation;
            uniform float uSkinWarmth;

            varying vec2 vTexCoord;

            float luma(vec3 c) {
                return dot(c, vec3(0.2126, 0.7152, 0.0722));
            }

            // Soft skin-tone likelihood mask so smoothing targets face/skin while leaving clothes/eyes crisp
            float skinMask(vec3 c) {
                float y = luma(c);
                float cb = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b + 0.5;
                float cr =  0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b + 0.5;
                float cbScore = smoothstep(0.32, 0.40, cb) * (1.0 - smoothstep(0.50, 0.56, cb));
                float crScore = smoothstep(0.50, 0.56, cr) * (1.0 - smoothstep(0.66, 0.74, cr));
                float lumScore = smoothstep(0.16, 0.30, y) * (1.0 - smoothstep(0.92, 0.99, y));
                return clamp(cbScore * crScore * lumScore * 1.4, 0.0, 1.0);
            }

            void main() {
                vec3 center = texture2D(uTexture, vTexCoord).rgb;

                if (uBypass == 1) {
                    gl_FragColor = vec4(center, 1.0);
                    return;
                }

                vec3 color = center;

                // 1) Fast 9-tap Edge-Preserving Bilateral Skin Smoother
                if (uSmoothStrength > 0.01) {
                    float mask = skinMask(center);
                    float effectiveStrength = uSmoothStrength * mix(0.20, 1.0, mask);
                    vec2 step = uTexelSize * (2.2 + uSmoothStrength * 1.4);

                    vec3 sum = center * 1.4;
                    float wSum = 1.4;

                    vec2 offsets[8];
                    offsets[0] = vec2(-step.x, 0.0);
                    offsets[1] = vec2( step.x, 0.0);
                    offsets[2] = vec2(0.0, -step.y);
                    offsets[3] = vec2(0.0,  step.y);
                    offsets[4] = vec2(-step.x * 0.72, -step.y * 0.72);
                    offsets[5] = vec2( step.x * 0.72, -step.y * 0.72);
                    offsets[6] = vec2(-step.x * 0.72,  step.y * 0.72);
                    offsets[7] = vec2( step.x * 0.72,  step.y * 0.72);

                    float rangeSigma = 0.045 + uSmoothStrength * 0.055;
                    for (int i = 0; i < 8; i++) {
                        vec3 s = texture2D(uTexture, vTexCoord + offsets[i]).rgb;
                        vec3 diff = s - center;
                        float dist2 = dot(diff, diff);
                        float w = exp(-dist2 / (rangeSigma * rangeSigma));
                        sum += s * w;
                        wSum += w;
                    }
                    vec3 smoothed = sum / wSum;
                    color = mix(center, smoothed, effectiveStrength);

                    // Subtle micro-detail recovery so eyes, brows, beard & hair stay razor sharp
                    vec3 detail = center - smoothed;
                    float edgeFactor = clamp(length(detail) * 14.0, 0.0, 1.0);
                    color += detail * mix(0.0, 0.28, edgeFactor * (1.0 - mask * 0.55));
                }

                // 2) White Balance (cool clean vs warm titanium)
                color *= uWhiteBalance;

                // 3) Soft Shadow Lift & Highlight Rolloff (prevents dark eyes & blown-out forehead)
                float lum = luma(color);
                float shadowWeight = (1.0 - smoothstep(0.0, 0.52, lum));
                color += vec3(uShadows * shadowWeight * 0.85);

                float highWeight = smoothstep(0.60, 1.0, lum);
                color -= (color - vec3(0.84)) * (highWeight * uHighlights * 1.1);

                // 4) Exposure lift
                color += vec3(uExposure);

                // 5) Smooth Contrast around mid-grey
                color = (color - 0.5) * uContrast + 0.5;

                // 6) Subtle skin-only warmth (rosy cool-pink or healthy peach/gold)
                float sMask = skinMask(clamp(color, 0.0, 1.0));
                if (uSkinWarmth >= 0.0) {
                    // Warm peach glow
                    color.r += uSkinWarmth * sMask * 0.80;
                    color.g += uSkinWarmth * sMask * 0.30;
                    color.b -= uSkinWarmth * sMask * 0.32;
                } else {
                    // Fresh rosy-cool iPhone 17 look
                    float k = -uSkinWarmth * sMask;
                    color.r += k * 0.45;
                    color.g -= k * 0.18;
                    color.b += k * 0.30;
                }

                // 7) Natural Saturation / Vibrance
                float postLum = luma(color);
                color = mix(vec3(postLum), color, uSaturation);

                gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
            }
        """

        private val FULL_QUAD_COORDS = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )

        private val TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )
    }

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null

    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var previewWidth = 1080
    private var previewHeight = 1920
    private var encoderWidth = 1920
    private var encoderHeight = 1080
    private var cameraWidth = 1920
    private var cameraHeight = 1080
    private var sensorOrientation = 90
    private var isFrontCamera = false

    private var oesTextureId = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraInputSurface: Surface? = null

    private var programId = 0
    private var aPositionLoc = 0
    private var aTexCoordLoc = 0
    private var uTexMatrixLoc = 0
    private var uTextureLoc = 0
    private var uTexelSizeLoc = 0
    private var uSmoothStrengthLoc = 0
    private var uBypassLoc = 0
    private var uWhiteBalanceLoc = 0
    private var uExposureLoc = 0
    private var uContrastLoc = 0
    private var uShadowsLoc = 0
    private var uHighlightsLoc = 0
    private var uSaturationLoc = 0
    private var uSkinWarmthLoc = 0

    private val texMatrix = FloatArray(16)
    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(FULL_QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(FULL_QUAD_COORDS); position(0) }

    private val texCoordBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(TEX_COORDS); position(0) }

    @Volatile
    private var activeFilter: SocialFilter = SocialFilter.IPHONE_ICE_CLEAN
    @Volatile
    private var smoothStrength: Float = SocialFilter.IPHONE_ICE_CLEAN.defaultSmooth
    @Volatile
    private var isRecordingEncoder = false

    fun setFilter(filter: SocialFilter) {
        activeFilter = filter
    }

    fun setSmoothStrength(strength: Float) {
        smoothStrength = strength.coerceIn(0f, 1f)
    }

    fun updatePreviewSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            previewWidth = width
            previewHeight = height
        }
    }

    fun updateCameraInfo(width: Int, height: Int, orientation: Int, frontCamera: Boolean) {
        cameraWidth = width
        cameraHeight = height
        sensorOrientation = orientation
        isFrontCamera = frontCamera
    }

    fun start(
        previewSurface: Surface,
        pWidth: Int,
        pHeight: Int,
        onReady: (Surface) -> Unit
    ) {
        previewWidth = pWidth.coerceAtLeast(1)
        previewHeight = pHeight.coerceAtLeast(1)

        if (glThread != null) {
            stop()
        }

        val thread = HandlerThread("SocialCamGL").also { it.start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler

        handler.post {
            try {
                initEgl()
                previewEglSurface = createWindowSurface(previewSurface)
                EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)
                initShaders()
                oesTextureId = createOesTexture()

                val st = SurfaceTexture(oesTextureId).apply {
                    setDefaultBufferSize(cameraWidth, cameraHeight)
                    setOnFrameAvailableListener({ onFrameAvailable() }, handler)
                }
                cameraSurfaceTexture = st
                val surface = Surface(st)
                cameraInputSurface = surface
                onReady(surface)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize GL renderer", e)
            }
        }
    }

    fun attachEncoderSurface(surface: Surface, width: Int, height: Int) {
        val handler = glHandler ?: return
        val latch = CountDownLatch(1)
        handler.post {
            try {
                detachEncoderSurfaceInternal()
                encoderWidth = width
                encoderHeight = height
                encoderEglSurface = createWindowSurface(surface)
                isRecordingEncoder = true
            } catch (e: Exception) {
                Log.e(TAG, "attachEncoderSurface error", e)
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(1, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {}
    }

    fun detachEncoderSurface() {
        val handler = glHandler ?: return
        val latch = CountDownLatch(1)
        handler.post {
            detachEncoderSurfaceInternal()
            latch.countDown()
        }
        try {
            latch.await(1, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {}
    }

    private fun detachEncoderSurfaceInternal() {
        isRecordingEncoder = false
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)
            }
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private fun onFrameAvailable() {
        val st = cameraSurfaceTexture ?: return
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || previewEglSurface == EGL14.EGL_NO_SURFACE) return

        try {
            // 1. Update camera frame texture once
            EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            val timestampNs = st.timestamp

            // 2. Draw filtered preview (center-cropped for tall screens)
            updatePreviewVertices()
            drawFrame(previewWidth, previewHeight)
            EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)

            // 3. If recording, draw exact same filtered frame to MediaCodec encoder surface
            if (isRecordingEncoder && encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)
                resetFullQuadVertices()
                drawFrame(encoderWidth, encoderHeight)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, timestampNs)
                EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Frame render error", e)
        }
    }

    private fun updatePreviewVertices() {
        // Visually swap dimensions for portrait 90/270 camera sensors
        val imgW = if (sensorOrientation == 90 || sensorOrientation == 270) cameraHeight.toFloat() else cameraWidth.toFloat()
        val imgH = if (sensorOrientation == 90 || sensorOrientation == 270) cameraWidth.toFloat() else cameraHeight.toFloat()

        val viewW = previewWidth.toFloat()
        val viewH = previewHeight.toFloat()
        val scale = max(viewW / imgW, viewH / imgH)
        val sx = (imgW * scale) / viewW
        val sy = (imgH * scale) / viewH

        val coords = floatArrayOf(
            -sx, -sy,
             sx, -sy,
            -sx,  sy,
             sx,  sy
        )
        vertexBuffer.clear()
        vertexBuffer.put(coords)
        vertexBuffer.position(0)
    }

    private fun resetFullQuadVertices() {
        vertexBuffer.clear()
        vertexBuffer.put(FULL_QUAD_COORDS)
        vertexBuffer.position(0)
    }

    private fun drawFrame(viewportW: Int, viewportH: Int) {
        GLES20.glViewport(0, 0, viewportW, viewportH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(programId)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniform1i(uTextureLoc, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)

        GLES20.glUniform2f(uTexelSizeLoc, 1f / cameraWidth.toFloat(), 1f / cameraHeight.toFloat())

        val filter = activeFilter
        val bypass = filter == SocialFilter.ORIGINAL && smoothStrength <= 0.01f
        GLES20.glUniform1i(uBypassLoc, if (bypass) 1 else 0)
        GLES20.glUniform1f(uSmoothStrengthLoc, smoothStrength)

        GLES20.glUniform3f(uWhiteBalanceLoc, filter.wbR, filter.wbG, filter.wbB)
        GLES20.glUniform1f(uExposureLoc, filter.exposure)
        GLES20.glUniform1f(uContrastLoc, filter.contrast)
        GLES20.glUniform1f(uShadowsLoc, filter.shadows)
        GLES20.glUniform1f(uHighlightsLoc, filter.highlights)
        GLES20.glUniform1f(uSaturationLoc, filter.saturation)
        GLES20.glUniform1f(uSkinWarmthLoc, filter.skinWarmth)

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)
        eglConfig = configs[0]

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
    }

    private fun createWindowSurface(surface: Surface): EGLSurface {
        val attribs = intArrayOf(EGL14.EGL_NONE)
        return EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attribs, 0)
    }

    private fun initShaders() {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        programId = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
        }
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uTextureLoc = GLES20.glGetUniformLocation(programId, "uTexture")
        uTexelSizeLoc = GLES20.glGetUniformLocation(programId, "uTexelSize")
        uSmoothStrengthLoc = GLES20.glGetUniformLocation(programId, "uSmoothStrength")
        uBypassLoc = GLES20.glGetUniformLocation(programId, "uBypass")
        uWhiteBalanceLoc = GLES20.glGetUniformLocation(programId, "uWhiteBalance")
        uExposureLoc = GLES20.glGetUniformLocation(programId, "uExposure")
        uContrastLoc = GLES20.glGetUniformLocation(programId, "uContrast")
        uShadowsLoc = GLES20.glGetUniformLocation(programId, "uShadows")
        uHighlightsLoc = GLES20.glGetUniformLocation(programId, "uHighlights")
        uSaturationLoc = GLES20.glGetUniformLocation(programId, "uSaturation")
        uSkinWarmthLoc = GLES20.glGetUniformLocation(programId, "uSkinWarmth")
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    private fun createOesTexture(): Int {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return tex[0]
    }

    fun stop() {
        val handler = glHandler
        val thread = glThread
        glHandler = null
        glThread = null

        if (handler != null) {
            val latch = CountDownLatch(1)
            handler.post {
                try {
                    detachEncoderSurfaceInternal()
                    cameraInputSurface?.release()
                    cameraInputSurface = null
                    cameraSurfaceTexture?.release()
                    cameraSurfaceTexture = null

                    if (oesTextureId != 0) {
                        GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
                        oesTextureId = 0
                    }
                    if (programId != 0) {
                        GLES20.glDeleteProgram(programId)
                        programId = 0
                    }
                    if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
                        previewEglSurface = EGL14.EGL_NO_SURFACE
                    }
                    if (eglContext != EGL14.EGL_NO_CONTEXT) {
                        EGL14.eglDestroyContext(eglDisplay, eglContext)
                        eglContext = EGL14.EGL_NO_CONTEXT
                    }
                    if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                        EGL14.eglTerminate(eglDisplay)
                        eglDisplay = EGL14.EGL_NO_DISPLAY
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "GL cleanup error", e)
                } finally {
                    latch.countDown()
                }
            }
            try {
                latch.await(1, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {}
        }
        thread?.quitSafely()
        try {
            thread?.join(500)
        } catch (_: InterruptedException) {}
    }
}
