package com.example.handcontrol

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

object AiMemory {
    private const val PREF = "ai_voice_prefs"
    private const val KEY_API = "gemini_api_key"
    private const val KEY_HISTORY = "chat_history"

    fun saveApiKey(ctx: Context, key: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_API, key.trim()).apply()
    }

    fun getApiKey(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_API, "") ?: ""

    fun loadHistory(ctx: Context): JSONArray {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_HISTORY, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
    }

    fun appendHistory(ctx: Context, role: String, text: String) {
        val arr = loadHistory(ctx)
        val msg = JSONObject().apply {
            put("role", role)
            put("parts", JSONArray().put(JSONObject().put("text", text)))
        }
        arr.put(msg)

        val trimmed = JSONArray()
        val start = maxOf(0, arr.length() - 30)
        for (i in start until arr.length()) {
            trimmed.put(arr.getJSONObject(i))
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, trimmed.toString()).apply()
    }

    fun clearHistory(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, "[]").apply()
    }
}

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 80, 50, 80)
        }

        val title = TextView(this).apply {
            text = "AI Trợ Lý Giọng Nói"
            textSize = 22f
            setPadding(0, 0, 0, 20)
        }

        val info = TextView(this).apply {
            text = "AI tự đọc màn hình để bấm mọi nút/icon, gõ chữ, lướt video, mở app:\n" +
                   "1. Dán Gemini API Key (lấy tại aistudio.google.com).\n" +
                   "2. Cấp quyền Micro & bật Hỗ trợ tiếp cận.\n" +
                   "3. Bấm Bắt đầu rồi thoát ra nói chuyện bình thường!"
            textSize = 15f
            setPadding(0, 0, 0, 20)
        }

        val edtKey = EditText(this).apply {
            hint = "Dán Gemini API Key vào đây..."
            setText(AiMemory.getApiKey(this@MainActivity))
        }

        val btnSaveKey = Button(this).apply {
            text = "Lưu API Key"
            setOnClickListener {
                AiMemory.saveApiKey(this@MainActivity, edtKey.text.toString())
                Toast.makeText(this@MainActivity, "Đã lưu API Key!", Toast.LENGTH_SHORT).show()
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
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnStart = Button(this).apply {
            text = "3. Bắt đầu chạy ngầm"
            setOnClickListener {
                AiMemory.saveApiKey(this@MainActivity, edtKey.text.toString())
                if (AiMemory.getApiKey(this@MainActivity).isBlank()) {
                    Toast.makeText(this@MainActivity, "Bạn chưa dán API Key!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this@MainActivity, "Hãy cấp quyền Micro trước!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val intent = Intent(this@MainActivity, VoiceChatService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                Toast.makeText(this@MainActivity, "AI đã bật! Giờ thoát ra nói chuyện hoặc ra lệnh nhé.", Toast.LENGTH_SHORT).show()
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
            text = "Xóa trí nhớ AI (Quên chuyện cũ)"
            setOnClickListener {
                AiMemory.clearHistory(this@MainActivity)
                Toast.makeText(this@MainActivity, "AI đã quên hết chuyện cũ!", Toast.LENGTH_SHORT).show()
            }
        }

        layout.addView(title)
        layout.addView(info)
        layout.addView(edtKey)
        layout.addView(btnSaveKey)
        layout.addView(btnPerm)
        layout.addView(btnAccess)
        layout.addView(btnStart)
        layout.addView(btnStop)
        layout.addView(btnClear)

        scroll.addView(layout)
        setContentView(scroll)
    }
}

class VoiceChatService : Service(), TextToSpeech.OnInitListener {
    companion object {
        const val ACTION_STOP = "com.example.handcontrol.STOP_VOICE"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isRunning = false
    private var isSpeaking = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundNotification()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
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
            .setContentTitle("AI đang lắng nghe...")
            .setContentText("Tự đọc màn hình để bấm mọi nút, gõ chữ, lướt, mở app.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tắt", stopPending)
            .build()
        startForeground(2, notification)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("vi", "VN")
            tts?.setSpeechRate(1.1f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { isSpeaking = true }
                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    if (isRunning) mainHandler.postDelayed({ startListening() }, 400)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeaking = false
                    if (isRunning) mainHandler.postDelayed({ startListening() }, 500)
                }
            })
            speak("Chào bạn, mình sẵn sàng rồi, bạn cần gì cứ nói nhé!")
        } else {
            startListening()
        }
    }

    private fun speak(text: String) {
        mainHandler.post {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ai_reply_${System.currentTimeMillis()}")
        }
    }

    private fun openApp(appName: String): Boolean {
        val packages = when (appName.lowercase()) {
            "youtube" -> listOf("com.google.android.youtube")
            "tiktok" -> listOf("com.ss.android.ugc.trill", "com.zhiliaoapp.musically")
            "chrome" -> listOf("com.android.chrome")
            "facebook" -> listOf("com.facebook.katana")
            "zalo" -> listOf("com.zing.zalo")
            else -> emptyList()
        }
        val ctx = GestureService.instance ?: applicationContext
        for (pkg in packages) {
            val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                ctx.startActivity(intent)
                return true
            }
        }
        return false
    }

    private fun executeCommandAndSpeak(tag: String, replyText: String) {
        mainHandler.post {
            var ok = true
            var failMsg = ""

            when {
                tag == "SWIPE_NEXT" -> GestureService.instance?.swipeNext()
                tag == "SWIPE_PREV" -> GestureService.instance?.swipePrev()
                tag == "TAP" -> GestureService.instance?.tapCenter()
                tag == "HOME" -> GestureService.instance?.goHome()
                tag == "BACK" -> GestureService.instance?.goBack()
                tag == "FOCUS_INPUT" -> {
                    ok = GestureService.instance?.focusInputBox() ?: false
                    failMsg = "Mình không thấy ô nhập chữ nào trên màn hình."
                }
                tag == "CLEAR" -> {
                    ok = GestureService.instance?.clearText() ?: false
                    failMsg = "Mình không thấy ô chữ nào để xóa."
                }
                tag.startsWith("OPEN:") -> {
                    val app = tag.removePrefix("OPEN:").trim()
                    ok = openApp(app)
                    failMsg = "Mình không tìm thấy ứng dụng $app trên máy."
                }
                tag.startsWith("CLICK_ID:") -> {
                    val id = tag.removePrefix("CLICK_ID:").trim().toIntOrNull()
                    ok = if (id != null) GestureService.instance?.clickById(id) ?: false else false
                    failMsg = "Mình không bấm được nút đó trên màn hình."
                }
                tag.startsWith("CLICK:") -> {
                    val target = tag.removePrefix("CLICK:").trim()
                    ok = GestureService.instance?.clickByText(target) ?: false
                    failMsg = "Mình không thấy nút $target trên màn hình."
                }
                tag.startsWith("TYPE:") -> {
                    val content = tag.removePrefix("TYPE:").trim()
                    ok = GestureService.instance?.typeText(content) ?: false
                    failMsg = "Mình không thấy ô nhập chữ nào đang mở."
                }
            }

            if (!ok) {
                Toast.makeText(applicationContext, failMsg, Toast.LENGTH_SHORT).show()
                speak(failMsg)
            } else if (replyText.isNotEmpty()) {
                speak(replyText)
            } else if (isRunning) {
                mainHandler.postDelayed({ startListening() }, 400)
            }
        }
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
                        if (isRunning && !isSpeaking) {
                            mainHandler.postDelayed({ startListening() }, 800)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spokenText = matches?.firstOrNull()?.trim()
                        if (!spokenText.isNullOrEmpty()) {
                            val lower = spokenText.lowercase(Locale("vi", "VN"))
                            if (lower.contains("tạm biệt") || lower.contains("tắt đi") || lower.contains("ngủ đi")) {
                                speak("Oke, khi nào cần cứ gọi mình nhé!")
                                mainHandler.postDelayed({ stopSelf() }, 2500)
                                return
                            }
                            askGemini(spokenText)
                        } else if (isRunning) {
                            mainHandler.postDelayed({ startListening() }, 500)
                        }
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
            } catch (e: Exception) {
                if (isRunning) mainHandler.postDelayed({ startListening() }, 1500)
            }
        }
    }

    private fun askGemini(userText: String) {
        networkExecutor.execute {
            try {
                val apiKey = AiMemory.getApiKey(applicationContext).trim()
                val history = AiMemory.loadHistory(applicationContext)

                val screenSummary = GestureService.instance?.scanScreenElements() ?: ""
                val enrichedText = if (screenSummary.isNotEmpty()) {
                    "$userText\n(Các nút đang hiện trên màn hình: $screenSummary)"
                } else {
                    userText
                }

                history.put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", enrichedText)))
                })

                val systemPrompt =
                    "Bạn là trợ lý AI thân thiện trên điện thoại Android, nói chuyện tự nhiên bằng tiếng Việt, trả lời thật ngắn gọn (1-2 câu), không dùng dấu sao. " +
                    "Nếu người dùng yêu cầu điều khiển điện thoại, hãy gắn ĐÚNG 1 thẻ lệnh sau vào ĐẦU câu trả lời: " +
                    "[CLICK_ID:số] (ƯU TIÊN DÙNG: chọn số thứ tự của nút/biểu tượng phù hợp nhất trong danh sách 'Các nút đang hiện trên màn hình' dù tên nút là tiếng Anh hay tiếng Việt, ví dụ [CLICK_ID:3]), " +
                    "[SWIPE_NEXT] (lướt xuống/qua video mới), " +
                    "[SWIPE_PREV] (lướt lên/video trước), " +
                    "[TAP] (dừng/phát video), " +
                    "[HOME] (về màn hình chính), " +
                    "[BACK] (quay lại), " +
                    "[OPEN:youtube], [OPEN:tiktok], [OPEN:chrome], [OPEN:facebook], [OPEN:zalo], " +
                    "[FOCUS_INPUT] (bấm vào ô nhắn tin hoặc ô nhập chữ), " +
                    "[CLEAR] (xóa chữ đang gõ), " +
                    "[TYPE:nội dung] (gõ chữ vào ô đang mở, ví dụ [TYPE:nhạc chill]). " +
                    "Nếu chỉ trò chuyện bình thường thì không gắn thẻ."

                val body = JSONObject().apply {
                    put("system_instruction", JSONObject().put(
                        "parts", JSONArray().put(JSONObject().put("text", systemPrompt))
                    ))
                    put("contents", history)
                }

                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-lite-latest:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    doOutput = true
                    connectTimeout = 30000
                    readTimeout = 45000
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val responseStr = stream?.bufferedReader()?.use { it.readText() } ?: "Không có phản hồi"

                if (code in 200..299) {
                    val json = JSONObject(responseStr)
                    val rawReply = json.getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")
                        .replace("*", "")
                        .trim()

                    val regex = Regex("\\[([^\\]]+)\\]")
                    val match = regex.find(rawReply)
                    val cleanReply = if (match != null) {
                        rawReply.replace(regex, "").trim()
                    } else {
                        rawReply
                    }

                    AiMemory.appendHistory(applicationContext, "user", userText)
                    AiMemory.appendHistory(applicationContext, "model", cleanReply)

                    if (match != null) {
                        executeCommandAndSpeak(match.groupValues[1], cleanReply)
                    } else if (cleanReply.isNotEmpty()) {
                        speak(cleanReply)
                    } else if (isRunning) {
                                                mainHandler.postDelayed({ startListening() }, 400)
                    }
                } else {
                    val shortErr = responseStr.take(120)
                    mainHandler.post {
                        Toast.makeText(applicationContext, "Lỗi HTTP $code: $shortErr", Toast.LENGTH_LONG).show()
                    }
                    speak("Bị lỗi mã $code rồi bạn ơi.")
                }
            } catch (e: Exception) {
                mainHandler.post {
                    Toast.makeText(applicationContext, "Lỗi: ${e.message}", Toast.LENGTH_LONG).show()
                }
                speak("Mạng hơi yếu, bạn nói lại giúp mình nhé.")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        networkExecutor.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
