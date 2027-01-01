package com.example.handcontrol

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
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
import android.widget.ScrollView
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
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

object GestureModel {
    private const val PREF_NAME = "hand_ai_samples"
    private const val KEY_DATA = "samples_data"

    data class Sample(val label: String, val features: FloatArray)

    val samples = mutableListOf<Sample>()
    @Volatile var recordingLabel: String? = null
    @Volatile var onSampleRecorded: ((String, Int) -> Unit)? = null

    fun extractFeatures(lm: List<NormalizedLandmark>): FloatArray {
        val originX = lm[0].x()
        val originY = lm[0].y()
        val originZ = lm[0].z()
        val scale = hypot(lm[9].x() - originX, lm[9].y() - originY).coerceAtLeast(0.05f)

        val feat = FloatArray(63)
        for (i in 0 until 21) {
            feat[i * 3] = (lm[i].x() - originX) / scale
            feat[i * 3 + 1] = (lm[i].y() - originY) / scale
            feat[i * 3 + 2] = (lm[i].z() - originZ) / scale
        }
        return feat
    }

    fun addSample(context: Context, label: String, features: FloatArray) {
        synchronized(samples) {
            samples.add(Sample(label, features))
        }
        save(context)
        val count = getCount(label)
        onSampleRecorded?.invoke(label, count)
    }

    fun getCount(label: String): Int = synchronized(samples) {
        samples.count { it.label == label }
    }

    fun clearAll(context: Context) {
        synchronized(samples) {
            samples.clear()
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_DATA).apply()
    }

    fun save(context: Context) {
        val sb = StringBuilder()
        synchronized(samples) {
            for (s in samples) {
                sb.append(s.label).append(":")
                sb.append(s.features.joinToString(","))
                sb.append(";")
            }
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_DATA, sb.toString()).apply()
    }

    fun load(context: Context) {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DATA, "") ?: ""
        synchronized(samples) {
            samples.clear()
            if (raw.isBlank()) return
            for (item in raw.split(";")) {
                if (item.isBlank()) continue
                val parts = item.split(":")
                if (parts.size != 2) continue
                val label = parts[0]
                val nums = parts[1].split(",").mapNotNull { it.toFloatOrNull() }
                if (nums.size == 63) {
                    samples.add(Sample(label, nums.toFloatArray()))
                }
            }
        }
    }

    fun predict(features: FloatArray): String? {
        val snapshot = synchronized(samples) { samples.toList() }
        if (snapshot.isEmpty()) return null

        val distances = snapshot.map { sample ->
            var sum = 0f
            for (i in 0 until 63) {
                val d = features[i] - sample.features[i]
                sum += d * d
            }
            sample.label to sqrt(sum)
        }.sortedBy { it.second }

        val k = minOf(5, distances.size)
        val topK = distances.take(k)
        if (topK.first().second > 2.2f) return null

        return topK.groupingBy { it.first }.eachCount().maxByOrNull { it.value }?.key
    }
}

class MainActivity : AppCompatActivity() {
    private lateinit var tvStatus: TextView
    private val uiHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GestureModel.load(this)

        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 80, 50, 80)
        }

        val title = TextView(this).apply {
            text = "HandControl AI (Tự học cử chỉ)"
            textSize = 22f
            setPadding(0, 0, 0, 20)
        }

        val info = TextView(this).apply {
            text = "Cách dùng:\n" +
                   "1. Cấp quyền Camera & bật Hỗ trợ tiếp cận.\n" +
                   "2. Bấm 'Bắt đầu chạy ngầm' để mở camera.\n" +
                   "3. Giơ tay trước camera, bấm từng nút Học bên dưới (mỗi nút học ~2.5 giây).\n" +
                   "4. Thoát ra lướt TikTok/Chrome luôn!"
            textSize = 15f
            setPadding(0, 0, 0, 24)
        }

        tvStatus = TextView(this).apply {
            textSize = 16f
            setPadding(0, 0, 0, 24)
        }
        updateStatusText()

        GestureModel.onSampleRecorded = { _, _ ->
            uiHandler.post { updateStatusText() }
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
            text = "3. Bắt đầu chạy ngầm (Mở AI)"
            setOnClickListener {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    val intent = Intent(this@MainActivity, HandTrackingService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                    Toast.makeText(this@MainActivity, "Đã bật AI! Giờ có thể học mẫu hoặc thoát ra dùng.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Hãy cấp quyền Camera trước!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnTrainRest = makeTrainButton("Học mẫu: Nghỉ / Bình thường", "rest")
        val btnTrainPinch = makeTrainButton("Học mẫu: Chụm / Kéo (Giữ kéo & Chạm)", "pinch")
        val btnTrainUp = makeTrainButton("Học mẫu: Lướt lên (Video trước)", "up")
        val btnTrainDown = makeTrainButton("Học mẫu: Lướt xuống (Video mới)", "down")

        val btnClear = Button(this).apply {
            text = "Xóa toàn bộ mẫu đã học"
            setOnClickListener {
                GestureModel.clearAll(this@MainActivity)
                updateStatusText()
                Toast.makeText(this@MainActivity, "Đã xóa sạch mẫu AI", Toast.LENGTH_SHORT).show()
            }
        }

        val btnStop = Button(this).apply {
            text = "Dừng chạy ngầm"
            setOnClickListener {
                stopService(Intent(this@MainActivity, HandTrackingService::class.java))
                Toast.makeText(this@MainActivity, "Đã dừng HandControl", Toast.LENGTH_SHORT).show()
            }
        }

        layout.addView(title)
        layout.addView(info)
        layout.addView(tvStatus)
        layout.addView(btnPerm)
        layout.addView(btnAccess)
        layout.addView(btnStart)
        layout.addView(btnTrainRest)
        layout.addView(btnTrainPinch)
        layout.addView(btnTrainUp)
        layout.addView(btnTrainDown)
        layout.addView(btnClear)
        layout.addView(btnStop)

        scroll.addView(layout)
        setContentView(scroll)
    }

    private fun makeTrainButton(title: String, label: String): Button {
        return Button(this).apply {
            text = title
            setOnClickListener {
                GestureModel.recordingLabel = label
                Toast.makeText(this@MainActivity, "Đang ghi mẫu '$label'... Giữ tay trong 2.5 giây!", Toast.LENGTH_SHORT).show()
                uiHandler.postDelayed({
                    if (GestureModel.recordingLabel == label) {
                        GestureModel.recordingLabel = null
                        Toast.makeText(this@MainActivity, "Đã xong ghi mẫu '$label'!", Toast.LENGTH_SHORT).show()
                    }
                }, 2500)
            }
        }
    }

    private fun updateStatusText() {
        tvStatus.text = "Số mẫu AI đã học:\n" +
            "• Nghỉ: ${GestureModel.getCount("rest")} mẫu\n" +
            "• Chụm / Kéo: ${GestureModel.getCount("pinch")} mẫu\n" +
            "• Lướt lên: ${GestureModel.getCount("up")} mẫu\n" +
            "• Lướt xuống: ${GestureModel.getCount("down")} mẫu"
    }

    override fun onDestroy() {
        super.onDestroy()
        GestureModel.onSampleRecorded = null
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
    private var lastRecordTime = 0L

    private val recentLabels = ArrayDeque<String>()

    override fun onCreate() {
        super.onCreate()
        GestureModel.load(this)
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
            val channel = NotificationChannel(channelId, "HandControl AI", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, HandTrackingService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("HandControl AI đang chạy")
            .setContentText("Đang nhận diện cử chỉ bạn đã dạy.")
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
                    recentLabels.clear()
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
                val features = GestureModel.extractFeatures(lm)

                val recLabel = GestureModel.recordingLabel
                if (recLabel != null) {
                    if (now - lastRecordTime > 100) {
                        GestureModel.addSample(applicationContext, recLabel, features)
                        lastRecordTime = now
                    }
                    return@setResultListener
                }

                val rawPred = GestureModel.predict(features) ?: "rest"
                recentLabels.addLast(rawPred)
                if (recentLabels.size > 3) recentLabels.removeFirst()
                val label = recentLabels.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "rest"

                val midY = (lm[4].y() + lm[8].y()) / 2f

                if (!isPinching) {
                    when (label) {
                        "pinch" -> {
                            isPinching = true
                            pinchStartTime = now
                            pinchStartY = midY
                            hasDragged = false
                            GestureService.instance?.beginDrag()
                        }
                        "up" -> {
                            if (now - lastActionTime > 700 && now - lastPinchReleaseTime > 500) {
                                GestureService.instance?.swipeDownLong()
                                showToast("AI: Lướt lên (video trước)")
                                lastActionTime = now
                            }
                        }
                        "down" -> {
                            if (now - lastActionTime > 700 && now - lastPinchReleaseTime > 500) {
                                GestureService.instance?.swipeUpLong()
                                showToast("AI: Lướt xuống (video mới)")
                                lastActionTime = now
                            }
                        }
                    }
                } else {
                    if (label != "pinch") {
                        val holdTime = now - pinchStartTime
                        GestureService.instance?.endDrag()
                        isPinching = false
                        lastPinchReleaseTime = now
                        if (!hasDragged && holdTime < 650) {
                            showToast("AI: Chạm (Play/Pause)")
                        } else if (hasDragged) {
                            if (midY < pinchStartY) showToast("AI: Kéo lên (video mới)")
                            else showToast("AI: Kéo xuống (video trước)")
                        }
                    } else {
                        val deltaY = midY - pinchStartY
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
