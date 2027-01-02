package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Only live movie pixels are reduced. Dashboard text, lamps, static posters and previews stay native. */
internal fun videoRasterSize(size: Int, tier: Int): Int = when (tier) {
    0 -> size
    1 -> (size * 3 + 2) / 4
    else -> (size + 1) / 2
}

/** Precompute the texture coordinates once per movie. Opaque crops can be prepared directly
 * on the GPU; letterboxing, translucent layers and complex colour effects use the shared painter. */
internal class WallpaperSampling(private val info: WallpaperVideoInfo, projection: WallpaperProjection?) {
    private val target = projection?.takeIf {
        val s = it.style
        (s.fit == "crop" || s.fit == "stretch") && s.opacity == 100 && s.blur == 0 &&
            s.brightness == 0 && s.saturation == 0 && s.temperature == 0 && s.contrast == 0 &&
            s.hue % 360 == 0 && s.vignette == 0 && s.overlayOpacity == 0 &&
            (s.shade == "none" || s.shadeAmount == 0)
    }
    val direct = projection == null || target != null
    val gain = 1f - ((target?.style?.dim ?: 0) * 255 + 50) / 100 / 255f
    private val scale = target?.let {
        minOf(1f, 1280f / maxOf(it.width, it.height), 720f / minOf(it.width, it.height))
    } ?: 1f
    val width = target?.let { (it.width * scale).roundToInt().coerceAtLeast(1) } ?: info.outputWidth
    val height = target?.let { (it.height * scale).roundToInt().coerceAtLeast(1) } ?: info.outputHeight
    // A standard YUV image can skip the Surface entirely only if one source pixel maps to one output pixel.
    val nativeSize = target != null && target.width == width && target.height == height &&
        width == info.width && height == info.height && width % 2 == 0 && height % 2 == 0 &&
        info.rotation == 0 && target.style.run {
            rotation == 0 && zoom == 1f && offsetX == 0f && offsetY == 0f && !flipX && !flipY
        }
    // Native-size positioning depends on the decoded dimensions; keep these unchanged for center.
    val reduceSource = projection != null && projection.style.fit != "center"
    private val geometry = target?.let {
        WallpaperGeometry.calculate(it.style, info.outputWidth, info.outputHeight, it.width, it.height)
    }

    fun texel(x: Float, y: Float): Pair<Float, Float> {
        var u = x
        var v = y
        if (target != null && geometry != null) {
            val dx = (x * target.width - geometry.centerX) / geometry.scaleX
            val dy = (y * target.height - geometry.centerY) / geometry.scaleY
            // Invert the painter's transform in display space, then undo container rotation.
            val (sx, sy) = when (target.style.rotation) {
                90 -> dy to -dx
                180 -> -dx to -dy
                270 -> -dy to dx
                else -> dx to dy
            }
            u = (.5f + sx / info.outputWidth).coerceIn(0f, 1f)
            v = (.5f + sy / info.outputHeight).coerceIn(0f, 1f)
        }
        return when (info.rotation) {
            90 -> v to u
            180 -> 1f - u to v
            270 -> 1f - v to 1f - u
            else -> u to 1f - v
        }
    }

    fun toGpuQuad(): GpuWallpaperQuad {
        val (tlU, tlV) = texel(0f, 0f)
        val (trU, trV) = texel(1f, 0f)
        val (blU, blV) = texel(0f, 1f)
        val (brU, brV) = texel(1f, 1f)
        return GpuWallpaperQuad(tlU, tlV, trU, trV, blU, blV, brU, brV, gain)
    }
}

/**
 * Surface decoding keeps vendor-specific YUV strides and colour conversion out of Kotlin.
 * Scale before readback. All GL calls, including teardown, run on the video worker.
 */
internal class WallpaperVideoSurface(
    private val sampling: WallpaperSampling,
    private val stats: WallpaperVideoStats?,
) : AutoCloseable {
    private val width = sampling.width
    private val height = sampling.height
    private val pixels = ByteBuffer.allocateDirect(width * height * 4)
    private val matrix = FloatArray(16)
    private val available = Semaphore(0)
    private val callbacks = HandlerThread("WallpaperFrameReady")
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var pbuffer = EGL14.EGL_NO_SURFACE
    private var initialized = false
    private var texture: SurfaceTexture? = null
    private var output: Surface? = null
    private var transform = 0

    fun create(): Surface {
        check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, null, 0, null, 0))
        initialized = true
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0))
        val config = checkNotNull(configs[0])
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        check(context != EGL14.EGL_NO_CONTEXT)
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE), 0,
        )
        check(pbuffer != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context))
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        val textureId = id[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, textureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val program = GLES20.glCreateProgram()
        fun attach(type: Int, source: String) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            GLES20.glAttachShader(program, shader)
            GLES20.glDeleteShader(shader)
        }
        attach(GLES20.GL_VERTEX_SHADER, """
            attribute vec2 position;
            attribute vec2 tex;
            varying vec2 sampleCoord;
            uniform mat4 transform;
            void main() {
                gl_Position = vec4(position, 0., 1.);
                sampleCoord = (transform * vec4(tex, 0., 1.)).xy;
            }
        """.trimIndent())
        attach(GLES20.GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 sampleCoord;
            uniform samplerExternalOES video;
            uniform float gain;
            void main() { gl_FragColor = vec4(texture2D(video, sampleCoord).rgb * gain, 1.); }
        """.trimIndent())
        GLES20.glLinkProgram(program)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, id, 0)
        check(id[0] != 0) { GLES20.glGetProgramInfoLog(program) }
        GLES20.glUseProgram(program)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "video"), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "gain"), sampling.gain)
        transform = GLES20.glGetUniformLocation(program, "transform")
        val vertices = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (y in 0..1) for (x in 0..1) {
            vertices.put(2f * x - 1f).put(2f * y - 1f)
            // glReadPixels starts at the bottom row. Write the top of the movie there.
            val (u, v) = sampling.texel(x.toFloat(), y.toFloat())
            vertices.put(u).put(v)
        }
        vertices.rewind()
        GLES20.glGenBuffers(1, id, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 64, vertices, GLES20.GL_STATIC_DRAW)
        for ((name, offset) in listOf("position" to 0, "tex" to 8)) {
            val attribute = GLES20.glGetAttribLocation(program, name)
            GLES20.glEnableVertexAttribArray(attribute)
            GLES20.glVertexAttribPointer(attribute, 2, GLES20.GL_FLOAT, false, 16, offset)
        }
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
        val targetTexture = SurfaceTexture(textureId).also { texture = it }
        // This worker has no Looper. Dispatching via the UI thread can time out a
        // healthy decoder during a slow Activity layout or an expensive preview.
        callbacks.start()
        targetTexture.setOnFrameAvailableListener({ available.release() }, Handler(callbacks.looper))
        return Surface(targetTexture).also { output = it }
    }

    fun read(reuse: Bitmap?, tier: Int): Bitmap {
        val start = System.nanoTime()
        check(available.tryAcquire(750, TimeUnit.MILLISECONDS)) { "等待视频帧超时" }
        val source = checkNotNull(texture)
        source.updateTexImage()
        source.getTransformMatrix(matrix)
        GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0)
        val w = if (sampling.reduceSource) videoRasterSize(width, tier) else width
        val h = if (sampling.reduceSource) videoRasterSize(height, tier) else height
        GLES20.glViewport(0, 0, w, h)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        val drawn = System.nanoTime()
        pixels.clear()
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
        pixels.rewind()
        val before = System.nanoTime()
        val bitmap = videoBitmap(reuse, w, h)
        bitmap.copyPixelsFromBuffer(pixels)
        stats?.record(drawn - start, before - drawn, System.nanoTime() - before, "SYNC")
        return bitmap
    }

    override fun close() {
        texture?.setOnFrameAvailableListener(null)
        callbacks.quitSafely()
        output?.release()
        texture?.release()
        if (!initialized) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
        // All program, buffer and texture names belong exclusively to this context.
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }
}
