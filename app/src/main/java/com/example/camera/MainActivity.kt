package com.example.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.UnavailableException
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var surfaceView: GLSurfaceView
    private lateinit var renderer: ArCameraRenderer
    private lateinit var statusText: TextView
    private lateinit var helpText: TextView
    private lateinit var scanButton: Button
    private lateinit var shareButton: Button
    private var arSession: Session? = null
    private var installRequested = false
    private var lastScan: File? = null

    private val requestCameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            resumeArSession()
        } else {
            statusText.text = "Для сканирования требуется доступ к камере."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createScanScreen()
    }

    override fun onResume() {
        super.onResume()
        surfaceView.onResume()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            resumeArSession()
        } else {
            requestCameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onPause() {
        surfaceView.onPause()
        arSession?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        renderer.close()
        arSession?.close()
        arSession = null
        super.onDestroy()
    }

    private fun createScanScreen() {
        renderer = ArCameraRenderer(
            displayRotation = { windowManager.defaultDisplay.rotation },
            onCaptureCount = { count ->
                runOnUiThread { statusText.text = "Собрано кадров глубины: $count / 24" }
            },
            onScanReady = { file ->
                runOnUiThread {
                    lastScan = file
                    statusText.text = "GLB сохранён: ${file.name}"
                    scanButton.isEnabled = true
                    scanButton.text = "Начать новый скан"
                    shareButton.visibility = View.VISIBLE
                }
            },
            onScanError = { message ->
                runOnUiThread {
                    statusText.text = message
                    scanButton.isEnabled = true
                    scanButton.text = "Начать сканирование"
                }
            }
        )

        surfaceView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        statusText = TextView(this).apply {
            text = "Сканирование использует ARCore Depth на поддерживаемом устройстве."
            textSize = 16f
            setTextColor(0xffffffff.toInt())
            setPadding(20, 16, 20, 16)
            setBackgroundColor(0xaa000000.toInt())
        }
        helpText = TextView(this).apply {
            text = "1. Нажмите «Начать сканирование».\n" +
                "2. Медленно обойдите объект, не убирая его из кадра.\n" +
                "3. Нажмите «Завершить» и поделитесь готовым GLB."
            textSize = 14f
            setTextColor(0xffffffff.toInt())
            setPadding(16, 8, 16, 8)
        }
        scanButton = Button(this).apply {
            text = "Начать сканирование"
            isEnabled = false
            setOnClickListener { onScanButtonPressed() }
        }
        shareButton = Button(this).apply {
            text = "Поделиться GLB"
            visibility = View.GONE
            setOnClickListener { shareLastScan() }
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(12, 12, 12, 24)
            setBackgroundColor(0x66000000)
            addView(
                statusText,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 8 }
            )
            addView(helpText)
            addView(scanButton)
            addView(shareButton)
        }

        setContentView(
            FrameLayout(this).apply {
                addView(
                    surfaceView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                addView(
                    controls,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM
                    )
                )
            }
        )
    }

    private fun resumeArSession() {
        try {
            if (arSession == null) {
                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALLED -> installRequested = true
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                        installRequested = true
                        statusText.text = "Установите или обновите Google Play Services for AR."
                        return
                    }
                }

                val newSession = Session(this)
                val depthConfig = newSession.getSupportedCameraConfigs(
                    CameraConfigFilter(newSession)
                ).sortedByDescending { cameraConfig ->
                    cameraConfig.imageSize.width.toLong() * cameraConfig.imageSize.height
                }.firstOrNull { cameraConfig ->
                    newSession.cameraConfig = cameraConfig
                    newSession.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
                }
                if (depthConfig == null) {
                    newSession.close()
                    statusText.text = "На этом телефоне ARCore Depth не поддерживается."
                    return
                }
                newSession.cameraConfig = depthConfig
                newSession.configure(
                    Config(newSession).apply {
                        depthMode = Config.DepthMode.AUTOMATIC
                    }
                )
                arSession = newSession
                renderer.setSession(newSession)
            }
            arSession?.resume()
            val resolution = arSession?.cameraConfig?.imageSize
            statusText.text = if (resolution == null) {
                "Наведите камеру на объект и медленно обойдите его."
            } else {
                "Камера ${resolution.width}×${resolution.height}. Медленно обойдите объект."
            }
            scanButton.isEnabled = true
        } catch (error: UnavailableException) {
            statusText.text = "ARCore недоступен: ${error.message ?: error.javaClass.simpleName}"
        } catch (error: Exception) {
            statusText.text = "Не удалось запустить камеру: ${error.message ?: error.javaClass.simpleName}"
        }
    }

    private fun onScanButtonPressed() {
        if (scanButton.text == "Начать сканирование" ||
            scanButton.text == "Начать новый скан"
        ) {
            shareButton.visibility = View.GONE
            renderer.startScan()
            scanButton.text = "Завершить и создать GLB"
            statusText.text = "Медленно обойдите объект; держите его в кадре."
        } else {
            scanButton.isEnabled = false
            statusText.text = "Обрабатываю глубину и создаю GLB…"
            val outputDirectory = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            if (outputDirectory == null) {
                scanButton.isEnabled = true
                statusText.text = "Не удалось найти папку для сохранения модели."
                return
            }
            renderer.stopScan(outputDirectory)
        }
    }

    private fun shareLastScan() {
        val file = lastScan ?: return
        val uri = FileProvider.getUriForFile(
            this,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            file
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "model/gltf-binary"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Поделиться 3D-моделью"))
    }
}
