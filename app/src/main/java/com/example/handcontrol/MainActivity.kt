package com.example.handcontrol

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var statusText: TextView
    private lateinit var ipInput: EditText
    private lateinit var tts: TextToSpeech
    private var speechRecognizer: SpeechRecognizer? = null

    private var isRunning = false
    private var isSpeaking = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val chatHistory = mutableListOf<Pair<String, String>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "AI Voice Control"

        val prefs = getSharedPreferences("ultron_prefs", Context.MODE_PRIVATE)
        tts = TextToSpeech(this, this)

        // ================== GIAO DIỆN CHÍNH ==================
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 36)
        }

        statusText = TextView(this).apply {
            text = "Trạng thái: Sẵn sàng (Không cần API Key)"
            textSize = 15f
            setTextColor(Color.parseColor("#0077CC"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }
        layout.addView(statusText)

        ipInput = EditText(this).apply {
            hint = "IP máy tính (ví dụ: 192.168.1.6)"
            setText(prefs.getString("pc_ip", "192.168.1.6"))
        }
        layout.addView(ipInput)

        fun addBtn(label: String, onClick: () -> Unit) {
            val btn = Button(this).apply {
                text = label
                setOnClickListener { onClick() }
            }
            layout.addView(btn)
        }

        addBtn("LƯU IP MÁY TÍNH") {
            prefs.edit().putString("pc_ip", ipInput.text.toString().trim()).apply()
            updateStatus("Đã lưu IP máy tính!")
        }

        addBtn("1. CẤP QUYỀN MICRO") {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        }

        addBtn("2. BẬT HỖ TRỢ TIẾP CẬN (ĐIỀU KHIỂN)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        addBtn("3. BẮT ĐẦU CHẠY NGẦM (IM LẶNG)") {
            startVoiceLoop()
        }

        addBtn("DỪNG LẠI") {
            stopVoiceLoop()
        }

        addBtn("XÓA TRÍ NHỚ AI") {
            chatHistory.clear()
            updateStatus("Đã xóa trí nhớ cũ.")
        }

        // ================== CỤM NÚT TEST ĐIỀU KHIỂN ==================
        val ctrlLabel = TextView(this).apply {
            text = "— KIỂM TRA ĐIỀU KHIỂN NHANH —"
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 12)
        }
        layout.addView(ctrlLabel)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }
        val btnUp = Button(this).apply {
            text = "LƯỚT LÊN"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { runGesture("vuốt lên") }
        }
        val btnDown = Button(this).apply {
            text = "LƯỚT XUỐNG"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { runGesture("vuốt xuống") }
        }
        row.addView(btnUp)
        row.addView(btnDown)
        layout.addView(row)

        scroll.addView(layout)
        setContentView(scroll)

        initSpeechRecognizer()
    }

    private fun updateStatus(msg: String) {
        runOnUiThread { statusText.text = msg }
    }

    // ================== TẮT / BẬT TIẾNG BÍP HỆ THỐNG ==================
    private fun setBeepMute(mute: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dir = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        try {
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, dir, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, 0)
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
        } catch (_: Exception) {}
    }

    // ================== KHỞI TẠO MIC CHẠY NGẦM ==================
    private fun initSpeechRecognizer() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                updateStatus("Đang nghe ngầm...")
            }

            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.trim() ?: ""
                if (spoken.isNotEmpty()) {
                    handleCommand(spoken)
                } else if (isRunning && !isSpeaking) {
                    scheduleRestartListening(300)
                }
            }

            override fun onError(error: Int) {
                if (isRunning && !isSpeaking) {
                    // Tự bật lại êm ái, không phát tiếng bíp
                    scheduleRestartListening(400)
                }
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun startVoiceLoop() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            updateStatus("Hãy bấm nút 1 để cấp quyền Micro trước!")
            return
        }
        isRunning = true
        speak("Mình sẵn sàng rồi, bạn nói đi.")
    }

    private fun stopVoiceLoop() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.cancel()
        tts.stop()
        setBeepMute(false) // Trả lại âm lượng bình thường cho máy
        updateStatus("Đã dừng.")
    }

    private fun scheduleRestartListening(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (isRunning && !isSpeaking) startListeningSilent()
        }, delayMs)
    }

    private fun startListeningSilent() {
        setBeepMute(true) // Tắt tiếng bíp trước khi mở Mic
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            initSpeechRecognizer()
            scheduleRestartListening(500)
        }
    }

    // ================== XỬ LÝ LỆNH ĐIỀU KHIỂN & HỎI AI ==================
    private fun handleCommand(spoken: String) {
        val lower = spoken.lowercase(Locale.getDefault())
        updateStatus("Bạn nói: $spoken")

        if (lower.contains("tắt đi") || lower.contains("ngủ đi") || lower.contains("tạm biệt")) {
            isRunning = false
            speak("Oke, khi nào cần cứ gọi mình nhé.")
            return
        }

        // Lệnh gửi sang máy tính
        if (lower.startsWith("máy tính ")) {
            val pcCmd = lower.removePrefix("máy tính ").trim()
            sendToPC(pcCmd)
            speak("Đã gửi lệnh $pcCmd sang máy tính.")
            return
        }

        // Lệnh điều khiển điện thoại trực tiếp
        if (lower.contains("lướt lên") || lower.contains("vuốt lên")) {
            runGesture("vuốt lên"); scheduleRestartListening(500); return
        }
package com.example.handcontrol

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.hypot

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var statusText: TextView
    private lateinit var ipInput: EditText
    private lateinit var tts: TextToSpeech
    private var speechRecognizer: SpeechRecognizer? = null

    // Trạng thái AI Voice
    private var isVoiceRunning = false
    private var isSpeaking = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val chatHistory = mutableListOf<Pair<String, String>>()

    // Trạng thái Camera & MediaPipe Hand Tracking
    private var isHandRunning = false
    private var handLandmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private lateinit var cameraExecutor: ExecutorService

    // 2 nút/con trỏ nổi di chuyển theo 2 tay
    private lateinit var windowManager: WindowManager
    private var cursor1: View? = null
    private var cursor2: View? = null
    private var params1: WindowManager.LayoutParams? = null
    private var params2: WindowManager.LayoutParams? = null
    private var screenW = 1080
    private var screenH = 2280

    // Chống rung & chống click lặp cho 2 tay
    private val smoothX = floatArrayOf(540f, 540f)
    private val smoothY = floatArrayOf(1000f, 1000f)
    private val isPinching = booleanArrayOf(false, false)
    private val lastClickTime = longArrayOf(0L, 0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Ultron Hand & Voice"

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels

        cameraExecutor = Executors.newSingleThreadExecutor()
        tts = TextToSpeech(this, this)
        val prefs = getSharedPreferences("ultron_prefs", Context.MODE_PRIVATE)

        // ================== GIAO DIỆN ==================
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 36)
        }

        statusText = TextView(this).apply {
            text = "Trạng thái: Sẵn sàng (AI miễn phí, không cần Key)"
            textSize = 15f
            setTextColor(Color.parseColor("#0077CC"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 20)
        }
        layout.addView(statusText)

        ipInput = EditText(this).apply {
            hint = "IP máy tính (VD: 192.168.1.6)"
            setText(prefs.getString("pc_ip", "192.168.1.6"))
        }
        layout.addView(ipInput)

        fun addBtn(label: String, onClick: () -> Unit) {
            layout.addView(Button(this).apply {
                text = label
                setOnClickListener { onClick() }
            })
        }

        addBtn("LƯU IP MÁY TÍNH") {
            prefs.edit().putString("pc_ip", ipInput.text.toString().trim()).apply()
            updateStatus("Đã lưu IP máy tính!")
        }

        addBtn("1. CẤP QUYỀN MICRO & CAMERA") {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA),
                101
            )
        }

        addBtn("2. CẤP QUYỀN HIỂN THỊ TRÊN APP KHÁC (2 NÚT TAY)") {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(intent)
            } else {
                updateStatus("Đã có quyền hiển thị nổi!")
            }
        }

        addBtn("3. BẬT HỖ TRỢ TIẾP CẬN (CLICK / VUỐT)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        addBtn("4. BẬT THEO DÕI TAY (2 NÚT DI CHUYỂN)") {
            startHandTracking()
        }

        addBtn("5. BẬT AI VOICE CHẠY NGẦM (IM LẶNG)") {
            startVoiceLoop()
        }

        addBtn("DỪNG TẤT CẢ") {
            stopVoiceLoop()
            stopHandTracking()
            updateStatus("Đã dừng toàn bộ.")
        }

        addBtn("XÓA TRÍ NHỚ AI") {
            chatHistory.clear()
            updateStatus("Đã xóa trí nhớ AI.")
        }

        scroll.addView(layout)
        setContentView(scroll)

        initSpeechRecognizer()
    }

    private fun updateStatus(msg: String) {
        runOnUiThread { statusText.text = msg }
    }

    // ================== TẠO 2 NÚT NỔI DI CHUYỂN THEO 2 TAY ==================
    private fun createCursorView(colorHex: String): View {
        return View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(colorHex))
                setStroke(5, Color.WHITE)
            }
            visibility = View.GONE
        }
    }

    private fun createOverlayParams(): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            64, 64, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW / 2
            y = screenH / 2
        }
    }

    private fun setupOverlays() {
        if (!Settings.canDrawOverlays(this)) return
        removeOverlays()
        cursor1 = createCursorView("#AA00D4FF") // Nút tay 1: Xanh Cyan
        cursor2 = createCursorView("#AA00FF88") // Nút tay 2: Xanh lá
        params1 = createOverlayParams()
        params2 = createOverlayParams()
        windowManager.addView(cursor1, params1)
        windowManager.addView(cursor2, params2)
    }

    private fun removeOverlays() {
        try { cursor1?.let { windowManager.removeView(it) } } catch (_: Exception) {}
        try { cursor2?.let { windowManager.removeView(it) } } catch (_: Exception) {}
        cursor1 = null
        cursor2 = null
    }

    // ================== CAMERA + MEDIAPIPE HAND TRACKING ==================
    private fun startHandTracking() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            updateStatus("Hãy bấm nút 1 để cấp quyền Camera trước!")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            updateStatus("Hãy bấm nút 2 để cấp quyền Hiển thị trên app khác!")
            return
        }

        setupOverlays()
        isHandRunning = true

        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setNumHands(2)
                .setMinHandDetectionConfidence(0.6f)
                .setMinTrackingConfidence(0.6f)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setResultListener { result, _ -> handleHandResult(result) }
                .build()
            handLandmarker = HandLandmarker.createFromOptions(this, options)
        } catch (e: Exception) {
            updateStatus("Thiếu file assets/hand_landmarker.task: ${e.message}")
            return
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            cameraProvider = providerFuture.get()
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()

            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                processFrame(imageProxy)
            }

            try {
                cameraProvider?.unbindAll()
                cameraProvider?.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                updateStatus("Đang theo dõi 2 tay! Chụm cái + trỏ để Click.")
            } catch (e: Exception) {
                updateStatus("Lỗi mở Camera: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processFrame(imageProxy: ImageProxy) {
        if (!isHandRunning || handLandmarker == null) {
            imageProxy.close()
            return
        }
        val bitmap = Bitmap.createBitmap(imageProxy.width, imageProxy.height, Bitmap.Config.ARGB_8888)
        imageProxy.use { proxy ->
            bitmap.copyPixelsFromBuffer(proxy.planes[0].buffer)
            val matrix = Matrix().apply {
                postRotate(proxy.imageInfo.rotationDegrees.toFloat())
                postScale(-1f, 1f, bitmap.width / 2f, bitmap.height / 2f) // Lật gương camera trước
            }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            val mpImage = BitmapImageBuilder(rotated).build()
            handLandmarker?.detectAsync(mpImage, System.currentTimeMillis())
        }
    }

    private fun handleHandResult(result: HandLandmarkerResult) {
        val hands = result.landmarks()
        runOnUiThread {
            if (!isHandRunning) return@runOnUiThread
            updateSingleHandCursor(0, hands.getOrNull(0), cursor1, params1, "#AA00D4FF")
            updateSingleHandCursor(1, hands.getOrNull(1), cursor2, params2, "#AA00FF88")
        }
    }

    private fun updateSingleHandCursor(
        idx: Int,
        lm: List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>?,
        view: View?,
        params: WindowManager.LayoutParams?,
        normalColor: String
    ) {
        if (view == null || params == null) return
        if (lm == null || lm.size < 21) {
            view.visibility = View.GONE
            isPinching[idx] = false
            return
        }

        val indexTip = lm[8]
        val thumbTip = lm[4]
        val wrist = lm[0]
        val midMcp = lm[9]

        val nx = ((indexTip.x() - 0.15f) / 0.70f).coerceIn(0f, 1f)
        val ny = ((indexTip.y() - 0.15f) / 0.70f).coerceIn(0f, 1f)

        // Làm mượt chuyển động nút
        smoothX[idx] = smoothX[idx] * 0.65f + (nx * screenW) * 0.35f
        smoothY[idx] = smoothY[idx] * 0.65f + (ny * screenH) * 0.35f

        params.x = (smoothX[idx] - 32).toInt()
        params.y = (smoothY[idx] - 32).toInt()
        view.visibility = View.VISIBLE

        // Kiểm tra chụm ngón cái + ngón trỏ để Click
        val handSize = hypot(wrist.x() - midMcp.x(), wrist.y() - midMcp.y()).coerceAtLeast(0.05f)
        val pinchRatio = hypot(thumbTip.x() - indexTip.x(), thumbTip.y() - indexTip.y()) / handSize
        val now = System.currentTimeMillis()

        val bg = view.background as? GradientDrawable
        if (pinchRatio < 0.32f && !isPinching[idx]) {
            isPinching[idx] = true
            bg?.setColor(Color.parseColor("#EEFF6B00")) // Đổi sang màu cam khi Click
            if (now - lastClickTime[idx] > 450) {
                lastClickTime[idx] = now
                sendGestureBroadcast("click", smoothX[idx], smoothY[idx])
            }
        } else if (pinchRatio > 0.44f && isPinching[idx]) {
            isPinching[idx] = false
            bg?.setColor(Color.parseColor(normalColor))
        }

        try { windowManager.updateViewLayout(view, params) } catch (_: Exception) {}
    }

    private fun stopHandTracking() {
        isHandRunning = false
        cameraProvider?.unbindAll()
        handLandmarker?.close()
        handLandmarker = null
        removeOverlays()
    }

    private fun sendGestureBroadcast(action: String, x: Float = 0f, y: Float = 0f) {
        val intent = Intent("com.example.handcontrol.ACTION_GESTURE").apply {
            putExtra("cmd", action)
            putExtra("x", x)
            putExtra("y", y)
        }
        sendBroadcast(intent)
    }

    // ================== AI VOICE CHẠY NGẦM KHÔNG TIẾNG BÍP ==================
    private fun setBeepMute(mute: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dir = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        try {
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, dir, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, 0)
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
        } catch (_: Exception) {}
    }

    private fun initSpeechRecognizer() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { updateStatus("Mic đang nghe ngầm (im lặng)...") }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                if (spoken.isNotEmpty()) handleVoiceCommand(spoken)
                else if (isVoiceRunning && !isSpeaking) scheduleRestartListening(300)
            }
            override fun onError(error: Int) {
                if (isVoiceRunning && !isSpeaking) scheduleRestartListening(400)
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun startVoiceLoop() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            updateStatus("Hãy bấm nút 1 để cấp quyền Micro trước!")
            return
        }
        isVoiceRunning = true
        speak("Mình sẵn sàng rồi, bạn nói đi.")
    }

    private fun stopVoiceLoop() {
        isVoiceRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.cancel()
        tts.stop()
        setBeepMute(false)
    }

    private fun scheduleRestartListening(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (isVoiceRunning && !isSpeaking) startListeningSilent()
        }, delayMs)
    }

    private fun startListeningSilent() {
        setBeepMute(true)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            initSpeechRecognizer()
            scheduleRestartListening(500)
        }
    }

    private fun handleVoiceCommand(spoken: String) {
        val lower = spoken.lowercase(Locale.getDefault())
        updateStatus("Bạn nói: $spoken")

        if (lower.contains("tắt đi") || lower.contains("ngủ đi") || lower.contains("tạm biệt")) {
            isVoiceRunning = false
            speak("Oke, khi nào cần cứ gọi mình nhé.")
            return
        }
        if (lower.startsWith("máy tính ")) {
            sendToPC(lower.removePrefix("máy tính ").trim())
            speak("Đã gửi lệnh sang máy tính.")
            return
        }
        if (lower.contains("lướt lên") || lower.contains("vuốt lên")) {
            sendGestureBroadcast("vuốt lên"); scheduleRestartListening(500); return
        }
        if (lower.contains("lướt xuống") || lower.contains("vuốt xuống")) {
            sendGestureBroadcast("vuốt xuống"); scheduleRestartListening(500); return
        }

        askFreeAI(spoken) { reply -> speak(reply) }
    }

    private fun sendToPC(cmd: String) {
        val ip = ipInput.text.toString().trim()
        if (ip.isEmpty()) return
        Thread {
            try {
                val conn = (URL("http://$ip:5000/").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 3000
                    doOutput = true
                }
                conn.outputStream.use { it.write(cmd.toByteArray(Charsets.UTF_8)) }
                conn.responseCode
            } catch (_: Exception) {}
        }.start()
    }

    private fun askFreeAI(prompt: String, onReply: (String) -> Unit) {
        updateStatus("AI đang suy nghĩ...")
        Thread {
            try {
                val conn = (URL("https://text.pollinations.ai/openai").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    connectTimeout = 15000
                    readTimeout = 25000
                    doOutput = true
                }
                val messages = JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", "Bạn là trợ lý AI tên Ultron, xưng 'mình', gọi 'bạn', trả lời cực ngắn 1-2 câu, không dùng dấu sao.")
                    })
                    chatHistory.takeLast(4).forEach { (r, t) ->
                        put(JSONObject().apply { put("role", r); put("conte      super.onDestroy()
    }
}
