package com.example.handcontrol

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import android.util.Size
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
import kotlin.math.abs
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 120, 60, 60)
        }

        val info = TextView(this).apply {
            text = "• Chụm 2 ngón + kéo lên: Kéo màn hình lên (video mới)\n" +
                   "• Chụm 2 ngón + kéo xuống: Kéo màn hình xuống (video trước)\n" +
                   "• Chụm rồi thả nhanh: Dừng / Phát video\n" +
                   "• Vuốt nhanh (dự phòng): 1 ngón (lên) / 2 ngón (xuống)\n" +
                   "• Tắt app: Bấm nút Dừng lại hoặc nút Tắt trên thông báo\n\n" +
                   "Bấm các nút dưới theo thứ tự:"
            textSize = 16f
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
                    Toast.makeText(this@MainActivity, "Đã bật! Thoát ra dùng thôi.", Toast.LENGTH_SHORT).show()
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
    companion object {
        const val ACTION_STOP = "com.example.handcontrol.ACTION_STOP"
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var handLandmarker: HandLandmarker? = null
    private var currentToast: Toast? = null

    private var isPinching = false
    private var pinchStartTime = 0L
    private var pinchStartY = 0f
    private var hasDragged = false
    private var emptyFrames = 0

    private var lastActionTime = 0L
    private var lastPinchReleaseTime = 0L

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        startForegroundNotification()
        setupMediaPipe()
        startCamera()
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            showToast("Đã tắt HandControl")
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun showToast(msg: String) {
        mainHandler.post {
            currentToast?.cancel()
            currentToast = Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT)
            currentToast?.show()
        }
    }

    private fun startForegroundNotification() {
        val channelId = "hand_control_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "HandControl", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, HandTrackingService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("HandControl đang chạy")
            .setContentText("Chụm 2 ngón để kéo hoặc chạm nhanh Play/Pause.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tắt", stopPendingIntent)
            .build()
        startForeground(1, notification)
    }

    private fun setupMediaPipe() {
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setMinHandDetectionConfidence(0.45f)
            .setMinHandPresenceConfidence(0.45f)
            .setMinTrackingConfidence(0.45f)
            .setResultListener { result, _ ->
                val now = System.currentTimeMillis()
                if (result.landmarks().isEmpty()) {
                    // Nếu mất dấu tay vài khung hình liên tiếp thì tự thả màn hình tránh kẹt
                    if (isPinching) {
                        emptyFrames++
                        if (emptyFrames >= 5) {
                            GestureService.instance?.endDrag()
                            isPinching = false
                            lastPinchReleaseTime = now
                            emptyFrames = 0
                        }
                    }
                    return@setResultListener
                }

                emptyFrames = 0
                val lm = result.landmarks()[0]

                // Khoảng cách chụm chuẩn hóa theo cỡ bàn tay để đưa gần/xa vẫn nhạy
                val handScale = hypot(lm[0].x() - lm[9].x(), lm[0].y() - lm[9].y())
                val rawPinchDist = hypot(lm[4].x() - lm[8].x(), lm[4].y() - lm[8].y())
                val pinchRatio = if (handScale > 0.01f) rawPinchDist / handScale else rawPinchDist * 5f
                val midY = (lm[4].y() + lm[8].y()) / 2f

                if (!isPinching) {
                    if (pinchRatio < 0.40f) {
                        isPinching = true
                        pinchStartTime = now
                        pinchStartY = midY
                        hasDragged = false
                        GestureService.instance?.beginDrag()
                    } else if (pinchRatio > 0.65f && now - lastActionTime > 650 && now - lastPinchReleaseTime > 600) {
                        val indexUp = lm[8].y() < lm[6].y()
                        val middleUp = lm[12].y() < lm[10].y()
                        val ringUp = lm[16].y() < lm[14].y()
                        val pinkyUp = lm[20].y() < lm[18].y()

                        if (indexUp && !middleUp && !ringUp && !pinkyUp) {
                            GestureService.instance?.swipeDownLong()
                            showToast("☝️ Video trước")
                            lastActionTime = now
                        } else if (indexUp && middleUp && !ringUp && !pinkyUp) {
                            GestureService.instance?.swipeUpLong()
                            showToast("✌️ Video mới")
                            lastActionTime = now
                        }
                    }
                } else {
                    if (pinchRatio > 0.54f) {
                        val holdTime = now - pinchStartTime
                        GestureService.instance?.endDrag()
                        isPinching = false
                        lastPinchReleaseTime = now
                        if (!hasDragged && holdTime < 600) {
                            showToast("👌 Chạm (Play/Pause)")
                        } else if (hasDragged) {
                            if (midY < pinchStartY) showToast("⬆️ Kéo lên (video mới)")
                            else showToast("⬇️ Kéo xuống (video trước)")
                        }
                    } else {
                        val deltaY = midY - pinchStartY
                        // Vùng chết 3% chống rung khi chỉ muốn chạm nhanh Play/Pause
                        if (abs(deltaY) > 0.03f) {
                            hasDragged = true
                            val sign = if (deltaY > 0f) 1f else -1f
                            GestureService.instance?.updateDrag(deltaY - sign * 0.03f)
                        }
                    }
                }
            }
            .build()
        handLandmarker = HandLandmarker.createFromOptions(this, options)
    }

    @Suppress("DEPRECATION")
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val imageAnalysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(480, 360))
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
        GestureService.instance?.endDrag()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        handLandmarker?.close()
        cameraExecutor.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
