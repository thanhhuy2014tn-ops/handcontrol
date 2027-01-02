package com.example.handcontrol

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

object AiMemory {
    private const val PREF = "ai_voice_prefs"
    private const val KEY_API = "gemini_api_key"
    private const val KEY_PC_IP = "pc_ip"
    private const val KEY_HISTORY = "chat_history"

    fun saveApiKey(ctx: Context, key: String) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_API, key.trim()).apply()
    fun getApiKey(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_API, "") ?: ""
    fun savePcIp(ctx: Context, ip: String) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_PC_IP, ip.trim()).apply()
    fun getPcIp(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_PC_IP, "") ?: ""
    fun loadHistory(ctx: Context): JSONArray {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_HISTORY, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }
    fun appendHistory(ctx: Context, role: String, text: String) {
        val arr = loadHistory(ctx)
        arr.put(JSONObject().apply {
            put("role", role)
            put("parts", JSONArray().put(JSONObject().put("text", text)))
        })
        val trimmed = JSONArray()
        for (i in maxOf(0, arr.length() - 4) until arr.length()) trimmed.put(arr.getJSONObject(i))
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_HISTORY, trimmed.toString()).apply()
    }
    fun clearHistory(ctx: Context) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_HISTORY, "[]").apply()
}

// Bộ chụp màn hình dùng MediaProjection cho Android 10
object ScreenCapturer {
    var resultCode: Int = Activity.RESULT_CANCELED
    var resultData: Intent? = null
    private var projection: MediaProjection? = null

    fun initProjection(ctx: Context) {
        if (projection != null || resultData == null || resultCode != Activity.RESULT_OK) return
        val mgr = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mgr.getMediaProjection(resultCode, resultData!!)
    }

    fun isReady(): Boolean = projection != null

    fun release() {
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
    }

    fun captureBase64(ctx: Context, callback: (String?) -> Unit) {
        val mp = projection
        if (mp == null) {
            callback(null)
            return
        }
        try {
            val dm = ctx.resources.displayMetrics
            val scale = minOf(1f, 720f / dm.widthPixels)
            val w = (dm.widthPixels * scale).toInt()
            val h = (dm.heightPixels * scale).toInt()
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            val vd = mp.createVirtualDisplay(
                "AiScreenCap", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, null
            )
            Handler(Looper.getMainLooper()).postDelayed({
                var b64: String? = null
                try {
                    val img = reader.acquireLatestImage()
                    if (img != null) {
                        val plane = img.planes[0]
                        val rowStride = plane.rowStride
                        val pixelStride = plane.pixelStride
                        val rowPadding = rowStride - pixelStride * w
                        val bmp = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
                        bmp.copyPixelsFromBuffer(plane.buffer)
                        img.close()
                        val cropped = Bitmap.createBitmap(bmp, 0, 0, w, h)
                        bmp.recycle()
                        val baos = ByteArrayOutputStream()
                        cropped.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                        cropped.recycle()
                        b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    }
                } catch (_: Exception) {
                } finally {
                    try { vd.release() } catch (_: Exception) {}
                    try { reader.close() } catch (_: Exception) {}
                }
                callback(b64)
            }, 220)
        } catch (_: Exception) {
            callback(null)
        }
    }
}

class MainActivity : AppCompatActivity() {
    companion object {
        private const val REQ_SCREEN_CAP = 202
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 70, 50, 70)
        }

        val myIp = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress ?: "Chưa có Wi-Fi"
        } catch (_: Exception) { "Không rõ" }

        val title = TextView(this).apply {
            text = "AI Trợ Lý (Android 10 Vision + Chống nhiễu)"
            textSize = 19f
            setPadding(0, 0, 0, 12)
        }
        val tvMyIp = TextView(this).apply {
            text = "IP điện thoại: $myIp\n(Đang xem video thì gọi 'Ultron / trợ lý / bạn ơi')"
            textSize = 14f
            setPadding(0, 0, 0, 14)
        }
        val edtKey = EditText(this).apply {
            hint = "Dán Gemini API Key vào đây..."
            setText(AiMemory.getApiKey(this@MainActivity))
        }
        val edtPcIp = EditText(this).apply {
            hint = "Nhập IP Máy tính (vd: 192.168.1.10)"
            setText(AiMemory.getPcIp(this@MainActivity))
        }
        val btnSave = Button(this).apply {
            text = "Lưu API Key & IP Máy tính"
            setOnClickListener {
                AiMemory.saveApiKey(this@MainActivity, edtKey.text.toString())
                AiMemory.savePcIp(this@MainActivity, edtPcIp.text.toString())
                Toast.makeText(this@MainActivity, "Đã lưu!", Toast.LENGTH_SHORT).show()
            }
        }
        val btnPerm = Button(this).apply {
            text = "1. Cấp quyền Micro"
            setOnClickListener {
                ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
            }
        }
        val btnAccess = Button(this).apply {
            text = "2. Bật Hỗ trợ tiếp cận (AI Voice Control)"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val btnScreen = Button(this).apply {
            text = "3. Cấp quyền Nhìn màn hình (Android 10)"
            setOnClickListener {
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION")
                startActivityForResult(mgr.createScreenCaptureIntent(), REQ_SCREEN_CAP)
            }
        }
        val btnStart = Button(this).apply {
            text = "4. Bắt đầu chạy ngầm"
            setOnClickListener {
                AiMemory.saveApiKey(this@MainActivity, edtKey.text.toString())
                AiMemory.savePcIp(this@MainActivity, edtPcIp.text.toString())
                if (AiMemory.getApiKey(this@MainActivity).isBlank()) {
                    Toast.makeText(this@MainActivity, "Chưa dán API Key!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this@MainActivity, "Hãy cấp quyền Micro trước!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val intent = Intent(this@MainActivity, VoiceChatService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                Toast.makeText(this@MainActivity, "AI đã bật!", Toast.LENGTH_SHORT).show()
            }
        }
        val btnStop = Button(this).apply {
            text = "Dừng lại"
            setOnClickListener {
                stopService(Intent(this@MainActivity, VoiceChatService::class.java))
                Toast.makeText(this@MainActivity, "Đã tắt AI", Toast.LENGTH_SHORT).show()
            }
        }
        val btnClear = Button(this).apply {
            text = "Xóa trí nhớ AI"
            setOnClickListener {
                AiMemory.clearHistory(this@MainActivity)
                Toast.makeText(this@MainActivity, "Đã xóa trí nhớ!", Toast.LENGTH_SHORT).show()
            }
        }

        listOf(title, tvMyIp, edtKey, edtPcIp, btnSave, btnPerm, btnAccess, btnScreen, btnStart, btnStop, btnClear)
            .forEach { layout.addView(it) }
        scroll.addView(layout)
        setContentView(scroll)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCREEN_CAP && resultCode == Activity.RESULT_OK && data != null) {
            ScreenCapturer.resultCode = resultCode
            ScreenCapturer.resultData = data
            Toast.makeText(this, "Đã cấp quyền nhìn màn hình! Hãy bấm Bắt đầu chạy ngầm.", Toast.LENGTH_SHORT).show()
        }
    }
}

class VoiceChatService : Service(), TextToSpeech.OnInitListener {
    companion object {
        const val ACTION_STOP = "com.example.handcontrol.STOP_VOICE"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val pcExecutor = Executors.newCachedThreadPool()
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var serverSocket: ServerSocket? = null
    private var isRunning = false
    private var isSpeaking = false
    private var pendingAck = false

    private val wakeWords = listOf("ultron", "trợ lý", "bạn ơi", "máy ơi", "cho hỏi", "hỏi nè", "ê ", "này ")
    private val visionWords = listOf(
        "đây là ai", "ai đây", "cái này là gì", "gì đây", "nhìn màn hình",
        "xem màn hình", "trên màn hình", "quan sát", "ảnh này", "hình này", "video này", "đọc giúp"
    )

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundNotification()
        ScreenCapturer.initProjection(this)
        startPhoneServer()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        ScreenCapturer.initProjection(this)
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "ai_voice_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "AI Voice Control", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val stopIntent = Intent(this, VoiceChatService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("AI Agent (Android 10 Vision)")
            .setContentText("Lọc tiếng video & nhìn màn hình khi hỏi.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tắt", stopPending)
            .build()
        startForeground(2, notification)
    }

    private fun startPhoneServer() {
        Thread {
            try {
                serverSocket = ServerSocket(5001)
                while (isRunning) {
                    val client = serverSocket?.accept() ?: break
                    Thread {
                        try {
                            val reader = client.getInputStream().bufferedReader()
                            var contentLen = 0
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.lowercase().startsWith("content-length:")) {
                                    contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                                }
                            }
                            if (contentLen > 0) {
                                val buf = CharArray(contentLen)
                                reader.read(buf, 0, contentLen)
                                val cmd = String(buf).trim()
                                if (cmd.isNotEmpty()) askGemini(cmd, 0)
                            }
                            client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\nOK".toByteArray())
                            client.close()
                        } catch (_: Exception) {}
                    }.start()
                }
            } catch (_: Exception) {}
        }.start()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("vi", "VN")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts?.voices?.firstOrNull {
                    it.locale.language == "vi" && (it.name.contains("vif", true) || it.name.contains("male", true))
                }?.let { tts?.voice = it }
            }
            tts?.setPitch(0.68f)
            tts?.setSpeechRate(1.18f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { isSpeaking = true }
                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    if (pendingAck) { pendingAck = false; return }
                    if (isRunning) mainHandler.postDelayed({ startListening() }, 150)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeaking = false; pendingAck = false
                    if (isRunning) mainHandler.postDelayed({ startListening() }, 250)
                }
            })
            speak("Mình sẵn sàng rồi.")
        } else startListening()
    }

    private fun speakAck(text: String = "Ok, mình làm ngay.") {
        pendingAck = true
        mainHandler.post {
            val p = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, p, "ack_${System.currentTimeMillis()}")
        }
    }

    private fun speak(text: String) {
        pendingAck = false
        mainHandler.post {
            val p = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, p, "ai_${System.currentTimeMillis()}")
        }
    }

    private fun tryFastLocalCommand(spokenText: String): Boolean {
        val lower = spokenText.lowercase(Locale("vi", "VN"))
        val pcCmd = when {
            lower.contains("máy tính") && (lower.contains("youtube") || lower.contains("du túp")) -> "mở YouTube"
            lower.contains("máy tính") && lower.contains("google") -> "mở Google"
            lower.contains("máy tính") && lower.contains("khóa") -> "khóa máy"
            else -> null
        }
        if (pcCmd != null) {
            speakAck("Ok, gửi máy tính ngay.")
            runSingleTag("PC_CMD:$pcCmd")
            return true
        }
        val phoneApp = when {
            lower.contains("mở youtube") -> "youtube"
            lower.contains("mở tiktok") -> "tiktok"
            lower.contains("mở chrome") -> "chrome"
            lower.contains("mở zalo") -> "zalo"
            else -> null
        }
        if (phoneApp != null) {
            speakAck("Ok, mở ngay.")
            openApp(phoneApp)
            mainHandler.postDelayed({ startListening() }, 600)
            return true
        }
        return false
    }

    private fun openApp(appName: String): Boolean {
        val pkgs = when (appName.lowercase()) {
            "youtube" -> listOf("com.google.android.youtube")
            "tiktok" -> listOf("com.ss.android.ugc.trill", "com.zhiliaoapp.musically")
            "chrome" -> listOf("com.android.chrome")
            "facebook" -> listOf("com.facebook.katana")
            "zalo" -> listOf("com.zing.zalo")
            else -> emptyList()
        }
        val ctx = GestureService.instance ?: applicationContext
        for (pkg in pkgs) {
            ctx.packageManager.getLaunchIntentForPackage(pkg)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                ctx.startActivity(it)
                return true
            }
        }
        return false
    }

    private fun runSingleTag(tag: String): Pair<Boolean, String> = when {
        tag == "SWIPE_NEXT" -> { GestureService.instance?.swipeNext(); true to "" }
        tag == "SWIPE_PREV" -> { GestureService.instance?.swipePrev(); true to "" }
        tag == "TAP" -> { GestureService.instance?.tapCenter(); true to "" }
        tag == "HOME" -> { GestureService.instance?.goHome(); true to "" }
        tag == "BACK" -> { GestureService.instance?.goBack(); true to "" }
        tag == "ENTER" -> { GestureService.instance?.pressEnter(); true to "" }
        tag == "FOCUS_INPUT" -> (GestureService.instance?.focusInputBox() ?: false) to "Không thấy ô nhập chữ."
        tag == "CLEAR" -> (GestureService.instance?.clearText() ?: false) to "Không thấy ô chữ để xóa."
        tag.startsWith("OPEN:") -> openApp(tag.removePrefix("OPEN:").trim()) to "Không tìm thấy app."
        tag.startsWith("CLICK_ID:") -> {
            val id = tag.removePrefix("CLICK_ID:").trim().toIntOrNull()
            (if (id != null) GestureService.instance?.clickById(id) ?: false else false) to "Không bấm được."
        }
        tag.startsWith("CLICK:") -> (GestureService.instance?.clickByText(tag.removePrefix("CLICK:").trim()) ?: false) to "Không thấy nút."
        tag.startsWith("TYPE:") -> (GestureService.instance?.typeText(tag.removePrefix("TYPE:").trim()) ?: false) to "Không thấy ô chữ."
        tag.startsWith("PC_CMD:") -> {
            val cmd = tag.removePrefix("PC_CMD:").trim()
            val pcIp = AiMemory.getPcIp(applicationContext)
            if (pcIp.isBlank()) false to "Chưa nhập IP máy tính." else {
                pcExecutor.execute {
                    try {
                        val c = URL("http://$pcIp:5000/cmd").openConnection() as HttpURLConnection
                        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 3000; c.readTimeout = 4000
                        OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(cmd) }
                        c.responseCode
                    } catch (_: Exception) {}
                }
                true to ""
            }
        }
        else -> true to ""
    }

    private fun executeTagSequence(tags: List<String>, shouldContinue: Boolean, replyText: String, goal: String, step: Int) {
        var idx = 0; var lastFail = ""
        fun runNext() {
            if (idx < tags.size) {
                val (ok, msg) = runSingleTag(tags[idx])
                if (!ok) lastFail = msg
                idx++
                mainHandler.postDelayed({ runNext() }, 180)
            } else {
                if (lastFail.isNotEmpty() && !shouldContinue) speak(lastFail)
                else if (shouldContinue && step < 3 && isRunning) mainHandler.postDelayed({ askGemini(goal, step + 1) }, 1100)
                else if (replyText.isNotEmpty()) speak(replyText)
                else if (isRunning) mainHandler.postDelayed({ startListening() }, 150)
            }
        }
        mainHandler.post { runNext() }
    }

    private fun startListening() {
        if (!isRunning || isSpeaking) return
        mainHandler.post {
            try {
                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        if (isRunning && !isSpeaking) mainHandler.postDelayed({ startListening() }, 350)
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                        if (!spoken.isNullOrEmpty()) {
                            val lower = spoken.lowercase(Locale("vi", "VN"))
                            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            if (am.isMusicActive && wakeWords.none { lower.contains(it) }) {
                                if (isRunning) mainHandler.postDelayed({ startListening() }, 250)
                                return
                            }
                            if (lower.contains("tạm biệt") || lower.contains("tắt đi") || lower.contains("ngủ đi")) {
                                speak("Oke, khi nào cần cứ gọi mình nhé.")
                                mainHandler.postDelayed({ stopSelf() }, 1800)
                                return
                            }
                            if (!tryFastLocalCommand(spoken)) askGemini(spoken, 0)
                        } else if (isRunning) mainHandler.postDelayed({ startListening() }, 200)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                if (isRunning) mainHandler.postDelayed({ startListening() }, 600)
            }
        }
    }

    private fun askGemini(userGoal: String, step: Int) {
        val lower = userGoal.lowercase(Locale("vi", "VN"))
        val needsVision = step == 0 && visionWords.any { lower.contains(it) }
        if (step == 0) speakAck(if (needsVision) "Để mình nhìn màn hình xem." else "Ok, mình làm ngay.")

        if (needsVision) {
            if (ScreenCapturer.isReady()) {
                ScreenCapturer.captureBase64(applicationContext) { b64 -> sendToGemini(userGoal, step, b64) }
                return
            } else {
                speak("Bạn mở app bấm nút 3 cấp quyền nhìn màn hình giúp mình nhé.")
                return
            }
        }
        sendToGemini(userGoal, step, null)
    }

    private fun sendToGemini(userGoal: String, step: Int, imageBase64: String?) {
        networkExecutor.execute {
            try {
                val apiKey = AiMemory.getApiKey(applicationContext).trim()
                val history = if (step == 0) AiMemory.loadHistory(applicationContext) else JSONArray()
                val screenSummary = GestureService.instance?.scanScreenElements() ?: ""
                val promptText = if (step == 0) "$userGoal\n(Chữ trên màn hình: $screenSummary)"
                else "Tiếp tục: '$userGoal' (${step + 1}/3). Màn hình: $screenSummary. Xong thì bỏ [CONTINUE]."

                val userParts = JSONArray().put(JSONObject().put("text", promptText))
                if (imageBase64 != null) {
                    userParts.put(JSONObject().put("inline_data", JSONObject().apply {
                        put("mime_type", "image/jpeg"); put("data", imageBase64)
                    }))
                }
                history.put(JSONObject().apply { put("role", "user"); put("parts", userParts) })

                val sys = "Bạn là trợ lý AI thân thiện trên Android, xưng 'mình', gọi 'bạn', trả lời 1-2 câu ngắn, không dấu sao. " +
                    "Nếu có ảnh chụp màn hình đính kèm, hãy quan sát kỹ ảnh để trả lời. " +
                    "Thẻ ở ĐẦU câu: [PC_CMD:lệnh], [TYPE:chữ], [ENTER], [CLEAR], [FOCUS_INPUT], [CLICK_ID:số], [CLICK:tên], " +
                    "[SWIPE_NEXT], [SWIPE_PREV], [TAP], [HOME], [BACK], [OPEN:youtube|tiktok|chrome|facebook|zalo], [CONTINUE]."

                val body = JSONObject().apply {
                    put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                    put("contents", history)
                }
                val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-lite-latest:generateContent?key=$apiKey")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    doOutput = true; connectTimeout = 10000; readTimeout = 15000
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                val code = conn.responseCode
                val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""

                if (code in 200..299) {
                    val raw = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                        .getString("text").replace("*", "").trim()
                    val regex = Regex("\\[([^\\]]+)\\]")
                    val allTags = regex.findAll(raw).map { it.groupValues[1].trim() }.toList()
                    val shouldContinue = allTags.contains("CONTINUE")
                    val actionTags = allTags.filter { it != "CONTINUE" }
                    val clean = raw.replace(regex, "").trim()

                    if (step == 0) {
                        AiMemory.appendHistory(applicationContext, "user", userGoal)
                        AiMemory.appendHistory(applicationContext, "model", clean)
                    }
                    if (actionTags.isNotEmpty() || shouldContinue) executeTagSequence(actionTags, shouldContinue, clean, userGoal, step)
                    else if (clean.isNotEmpty()) speak(clean)
                    else if (isRunning) mainHandler.postDelayed({ startListening() }, 150)
                } else speak("Bị lỗi mã $code rồi bạn ơi.")
            } catch (_: Exception) {
                speak("Mạng hơi yếu, bạn nói lại nhé.")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        ScreenCapturer.release()
        try { serverSocket?.close() } catch (_: Exception) {}
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.destroy()
        tts?.stop(); tts?.shutdown()
        networkExecutor.shutdown(); pcExecutor.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
