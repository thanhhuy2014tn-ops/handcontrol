package com.example.handcontrol

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.util.concurrent.Executors
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 120, 60, 60)
        }

        val info = TextView(this).apply {
            text = "• 1 ngón trỏ: Lướt lên\n" +
                   "• 2 ngón (trỏ + giữa): Lướt xuống\n" +
                   "• Chụm ngón cái + trỏ: Chạm (Play/Pause)\n" +
                   "• Xòe 4-5 ngón: Tắt nhận diện\n\n" +
                   "Bấm các nút dưới theo thứ tự:"
            textSize = 17f
        }

        val btnPerm = Button(this).apply {
            text = "1. Cấp quyền Camera"
            setOnClickListener {
                ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.CAMERA), 100)
            }
        }

        val btnAccess = Button(this).apply {
            text = "2. Bật Hỗ trợ tiếp cận (HandControl)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnStart = Button(this).apply {
            text = "3. Bắt đầu chạy ngầm"
            setOnClickListener {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    val intent = Intent(this@MainActivity, HandTrackingService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                    Toast.makeText(this@MainActivity, "Đã bật! Giờ thoát ra lướt web nhé.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Hãy cấp quyền Camera trước!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnStop = Button(this).apply {
            text = "Dừng lại"
            setOnClickListener {
                stopService(Intent(this@MainActivity, HandTrackingService::class.java))
                Toast.makeText(this@MainActivity, "Đã dừng nhận diện tay", Toast.LENGTH_SHORT).show()
            }
        }

        layout.addView(info)
        layout.addView(btnPerm)
        layout.addView(btnAccess)
        layout.addView(btnStart)
        layout.addView(btnStop)
        setContentView(layout)
    }
}

class HandTrackingService : Service(), LifecycleOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var handLandmarker: HandLandmarker? = null
    private var lastActionTime = 0L

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        startForegroundNotification()
        setupMediaPipe()
        startCamera()
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    private fun showToast(msg: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startForegroundNotification() {
        val channelId = "hand_control_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "HandControl", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("HandControl đang chạy")
            .setContentText("Xòe bàn tay bất kỳ lúc nào để tắt.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
        startForeground(1, notification)
    }

    private fun setupMediaPipe() {
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setResultListener { result, _ ->
                if (result.landmarks().isNotEmpty()) {
                    val lm = result.landmarks()[0]

                    val pinchDist = hypot(lm[4].x() - lm[8].x(), lm[4].y() - lm[8].y())
                    val isPinch = pinchDist < 0.06f

                    val indexUp = lm[8].y() < lm[6].y()
                    val middleUp = lm[12].y() < lm[10].y()
                    val ringUp = lm[16].y() < lm[14].y()
                    val pinkyUp = lm[20].y() < lm[18].y()

                    val now = System.currentTimeMillis()
                    if (now - lastActionTime > 1200) {
                        when {
                            isPinch -> {
                                GestureService.instance?.tapCenter()
                                showToast("👌 Chạm (Play/Pause)")
                                lastActionTime = now
                            }
                            indexUp && middleUp && ringUp && pinkyUp -> {
                                showToast("✋ Đã tắt HandControl!")
                                lastActionTime = now
                                mainHandler.post { stopSelf() }
                            }
                            indexUp && !middleUp && !ringUp -> {
                                GestureService.instance?.swipeDown()
                                showToast("☝️ Lướt lên")
                                lastActionTime = now
                            }
                            indexUp && middleUp && !ringUp -> {
                                GestureService.instance?.swipeUp()
                                showToast("✌️ Lướt xuống")
                                lastActionTime = now
                            }
                        }
                    }
                }
            }
            .build()
        handLandmarker = HandLandmarker.createFromOptions(this, options)
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                val rotation = imageProxy.imageInfo.rotationDegrees.toFloat()
                val rawBitmap = imageProxy.toBitmap()
                val matrix = Matrix().apply { postRotate(rotation) }
                val rotatedBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)

                val mpImage = BitmapImageBuilder(rotatedBitmap).build()
                handLandmarker?.detectAsync(mpImage, SystemClock.uptimeMillis())
                imageProxy.close()
            }

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, imageAnalysis)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        super.onDestroy()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        handLandmarker?.close()
        cameraExecutor.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
