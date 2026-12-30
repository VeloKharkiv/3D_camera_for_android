package com.example.camera

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.SystemClock
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class ArCameraRenderer(
    private val displayRotation: () -> Int,
    private val onCaptureCount: (Int) -> Unit,
    private val onScanReady: (File) -> Unit,
    private val onScanError: (String) -> Unit
) : GLSurfaceView.Renderer {
    @Volatile
    private var session: Session? = null

    @Volatile
    private var surfaceWidth = 0

    @Volatile
    private var surfaceHeight = 0

    private val collecting = AtomicBoolean(false)
    private val queuedCaptures = AtomicInteger(0)
    private val worker = Executors.newSingleThreadExecutor()
    private val meshes = mutableListOf<MeshFrame>()
    private val meshLock = Any()
    private var cameraTextureId = 0
    private var textureSession: Session? = null
    private var shaderProgram = 0
    @Volatile
    private var lastCaptureTime = 0L

    private val quad = floatBuffer(
        floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    )
    private val textureCoordinates = floatBuffer(FloatArray(8))

    fun setSession(value: Session) {
        session = value
    }

    fun startScan() {
        synchronized(meshLock) {
            meshes.clear()
        }
        queuedCaptures.set(0)
        lastCaptureTime = 0
        collecting.set(true)
        onCaptureCount(0)
    }

    fun stopScan(outputDirectory: File) {
        collecting.set(false)
        worker.execute {
            val captured = synchronized(meshLock) { meshes.toList() }
            if (captured.size < MIN_SCAN_FRAMES) {
                onScanError("Для построения модели нужно не менее $MIN_SCAN_FRAMES кадров с глубиной.")
                return@execute
            }
            try {
                val file = File(
                    outputDirectory,
                    "scan-${System.currentTimeMillis()}.glb"
                )
                GlbExporter.write(captured, file)
                onScanReady(file)
            } catch (error: Exception) {
                onScanError("Не удалось создать GLB: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    fun close() {
        collecting.set(false)
        worker.shutdown()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        cameraTextureId = createCameraTexture()
        shaderProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        textureSession = null
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val currentSession = session ?: return
        if (cameraTextureId == 0 || surfaceWidth == 0 || surfaceHeight == 0) return

        try {
            if (textureSession !== currentSession) {
                currentSession.setCameraTextureNames(intArrayOf(cameraTextureId))
                textureSession = currentSession
            }
            currentSession.setDisplayGeometry(
                displayRotation(),
                surfaceWidth,
                surfaceHeight
            )
            val frame = currentSession.update()
            drawCamera(frame)
            captureDepth(frame)
        } catch (error: Exception) {
            onScanError("Ошибка ARCore: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun captureDepth(frame: Frame) {
        if (!collecting.get() || frame.camera.trackingState != TrackingState.TRACKING) return
        if (queuedCaptures.get() >= MAX_SCAN_FRAMES) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastCaptureTime < CAPTURE_INTERVAL_MS) return
        lastCaptureTime = now

        val processor = try {
            DepthFrameProcessor.capture(frame)
        } catch (_: NotYetAvailableException) {
            null
        }
        if (processor == null) return

        queuedCaptures.incrementAndGet()
        worker.execute {
            try {
                val mesh = processor.createMeshFrame()
                if (mesh != null) {
                    val count = synchronized(meshLock) {
                        meshes.add(mesh)
                        meshes.size
                    }
                    onCaptureCount(count)
                }
            } catch (error: Exception) {
                collecting.set(false)
                onScanError("Не удалось обработать кадр: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun drawCamera(frame: Frame) {
        val transformed = textureCoordinates
        quad.position(0)
        transformed.position(0)
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
            quad,
            Coordinates2d.TEXTURE_NORMALIZED,
            transformed
        )

        GLES20.glUseProgram(shaderProgram)
        val positionAttribute = GLES20.glGetAttribLocation(shaderProgram, "a_Position")
        val textureAttribute = GLES20.glGetAttribLocation(shaderProgram, "a_TexCoord")
        val textureUniform = GLES20.glGetUniformLocation(shaderProgram, "u_Texture")

        quad.position(0)
        GLES20.glEnableVertexAttribArray(positionAttribute)
        GLES20.glVertexAttribPointer(
            positionAttribute,
            2,
            GLES20.GL_FLOAT,
            false,
            0,
            quad
        )
        transformed.position(0)
        GLES20.glEnableVertexAttribArray(textureAttribute)
        GLES20.glVertexAttribPointer(
            textureAttribute,
            2,
            GLES20.GL_FLOAT,
            false,
            0,
            transformed
        )

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glUniform1i(textureUniform, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(positionAttribute)
        GLES20.glDisableVertexAttribArray(textureAttribute)
    }

    private fun createCameraTexture(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0])
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE
        )
        return textures[0]
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        return GLES20.glCreateProgram().also { program ->
            GLES20.glAttachShader(program, vertexShader)
            GLES20.glAttachShader(program, fragmentShader)
            GLES20.glLinkProgram(program)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val message = GLES20.glGetProgramInfoLog(program)
                GLES20.glDeleteProgram(program)
                throw IllegalStateException("Camera shader link failed: $message")
            }
            GLES20.glDeleteShader(vertexShader)
            GLES20.glDeleteShader(fragmentShader)
        }
    }

    private fun compileShader(type: Int, source: String): Int =
        GLES20.glCreateShader(type).also { shader ->
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val message = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Camera shader compile failed: $message")
            }
        }

    private fun floatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(values); position(0) }

    companion object {
        private const val CAPTURE_INTERVAL_MS = 500L
        private const val MAX_SCAN_FRAMES = 24
        private const val MIN_SCAN_FRAMES = 3
        private val VERTEX_SHADER = """
            attribute vec4 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() {
                gl_Position = a_Position;
                v_TexCoord = a_TexCoord;
            }
        """.trimIndent()
        private val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES u_Texture;
            varying vec2 v_TexCoord;
            void main() {
                gl_FragColor = texture2D(u_Texture, v_TexCoord);
            }
        """.trimIndent()
    }
}
