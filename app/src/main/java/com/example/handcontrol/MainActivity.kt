package com.example.handcontrol

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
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

    fun saveApiKey(ctx: Context, key: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_API, key.trim()).apply()
    }

    fun getApiKey(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_API, "") ?: ""

    fun savePcIp(ctx: Context, ip: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_PC_IP, ip.trim()).apply()
    }

    fun getPcIp(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_PC_IP, "") ?: ""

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
        val start = maxOf(0, arr.length() - 4)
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
            text = "AI Trợ Lý Giọng Nói (Fast + PC)"
            textSize = 22f
            setPadding(0, 0, 0, 16)
        }

        val myIp = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress ?: "Chưa có Wi-Fi"
        } catch (e: Exception) {
            "Không rõ"
        }

        val tvMyIp = TextView(this).apply {
            text = "IP điện thoại này: $myIp\n(Điền số này vào PHONE_IP trên máy tính)"
            textSize = 15f
            setPadding(0, 0, 0, 16)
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
                Toast.makeText(this@MainActivity, "Đã lưu cấu hình!", Toast.LENGTH_SHORT).show()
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
                AiMemory.savePcIp(this@MainActivity, edtPcIp.text.toString())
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
                Toast.makeText(this@MainActivity, "AI đã quên hết chuyện cũ!", Toast.LENGTH_SHORT).show()
            }
        }

        layout.addView(title)
        layout.addView(tvMyIp)
        layout.addView(edtKey)
        layout.addView(edtPcIp)
        layout.addView(btnSave)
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
    private val pcExecutor = Executors.newCachedThreadPool()
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var serverSocket: ServerSocket? = null
    private var isRunning = false
    private var isSpeaking = false
    private var pendingAck = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundNotification()
        startPhoneServer()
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
            .setContentTitle("AI Agent phản hồi nhanh")
            .setContentText("Cầu nối PC (5001) + phản hồi tức thì.")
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
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                tts?.setAudioAttributes(attrs)

                val maleVoice = tts?.voices?.firstOrNull {
                    it.locale.language == "vi" && (
                        it.name.contains("vif", true) ||
                        it.name.contains("male", true) ||
                        it.name.contains("vnm", true)
                    )
                }
                if (maleVoice != null) tts?.voice = maleVoice
            }
            tts?.setPitch(0.68f)
            tts?.setSpeechRate(1.18f)

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { isSpeaking = true }
                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    if (pendingAck) {
                        pendingAck = false
                        return
                    }
                    if (isRunning) mainHandler.postDelayed({ startListening() }, 150)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeaking = false
                    pendingAck = false
                    if (isRunning) mainHandler.postDelayed({ startListening() }, 250)
                }
            })
            speak("Mình sẵn sàng rồi.")
        } else {
            startListening()
        }
    }

    private fun speakAck(text: String = "Ok, mình làm ngay.") {
        pendingAck = true
        mainHandler.post {
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "ack_${System.currentTimeMillis()}")
        }
    }

    private fun speak(text: String) {
        pendingAck = false
        mainHandler.post {
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "ai_${System.currentTimeMillis()}")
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
            lower.startsWith("mở youtube") -> "youtube"
            lower.startsWith("mở tiktok") -> "tiktok"
            lower.startsWith("mở chrome") -> "chrome"
            lower.startsWith("mở zalo") -> "zalo"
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

    private fun runSingleTag(tag: String): Pair<Boolean, String> {
        return when {
            tag == "SWIPE_NEXT" -> { GestureService.instance?.swipeNext(); true to "" }
            tag == "SWIPE_PREV" -> { GestureService.instance?.swipePrev(); true to "" }
            tag == "TAP" -> { GestureService.instance?.tapCenter(); true to "" }
            tag == "HOME" -> { GestureService.instance?.goHome(); true to "" }
            tag == "BACK" -> { GestureService.instance?.goBack(); true to "" }
            tag == "ENTER" -> { GestureService.instance?.pressEnter(); true to "" }
            tag == "FOCUS_INPUT" -> (GestureService.instance?.focusInputBox() ?: false) to "Không thấy ô nhập chữ."
            tag == "CLEAR" -> (GestureService.instance?.clearText() ?: false) to "Không thấy ô chữ để xóa."
            tag.startsWith("OPEN:") -> {
                val app = tag.removePrefix("OPEN:").trim()
                openApp(app) to "Không tìm thấy app $app."
            }
            tag.startsWith("CLICK_ID:") -> {
                val id = tag.removePrefix("CLICK_ID:").trim().toIntOrNull()
                val ok = if (id != null) GestureService.instance?.clickById(id) ?: false else false
                ok to "Không bấm được nút đó."
            }
            tag.startsWith("CLICK:") -> {
                val target = tag.removePrefix("CLICK:").trim()
                (GestureService.instance?.clickByText(target) ?: false) to "Không thấy nút $target."
            }
            tag.startsWith("TYPE:") -> {
                val content = tag.removePrefix("TYPE:").trim()
                (GestureService.instance?.typeText(content) ?: false) to "Không thấy ô nhập chữ đang mở."
            }
            tag.startsWith("PC_CMD:") -> {
                val cmd = tag.removePrefix("PC_CMD:").trim()
                val pcIp = AiMemory.getPcIp(applicationContext)
                if (pcIp.isBlank()) {
                    false to "Bạn chưa nhập IP máy tính."
                } else {
                    pcExecutor.execute {
                        try {
                            val c = URL("http://$pcIp:5000/cmd").openConnection() as HttpURLConnection
                            c.requestMethod = "POST"
                            c.doOutput = true
                            c.connectTimeout = 3000
                            c.readTimeout = 4000
                            OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(cmd) }
                            c.responseCode
                        } catch (_: Exception) {}
                    }
                    true to ""
                }
            }
            else -> true to ""
        }
    }

    private fun executeTagSequence(
        tags: List<String>,
        shouldContinue: Boolean,
        replyText: String,
        originalGoal: String,
        step: Int
    ) {
        var idx = 0
        var lastFail = ""

        fun runNext() {
            if (idx < tags.size) {
                val (ok, failMsg) = runSingleTag(tags[idx])
                if (!ok) lastFail = failMsg
                idx++
                mainHandler.postDelayed({ runNext() }, 180)
            } else {
                if (lastFail.isNotEmpty() && !shouldContinue) {
                    Toast.makeText(applicationContext, lastFail, Toast.LENGTH_SHORT).show()
                    speak(lastFail)
                } else if (shouldContinue && step < 3 && isRunning) {
                    mainHandler.postDelayed({ askGemini(originalGoal, step + 1) }, 1100)
                } else if (replyText.isNotEmpty()) {
                    speak(replyText)
                } else if (isRunning) {
                    mainHandler.postDelayed({ startListening() }, 150)
                }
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
                        if (isRunning && !isSpeaking) {
                            mainHandler.postDelayed({ startListening() }, 350)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spokenText = matches?.firstOrNull()?.trim()
                        if (!spokenText.isNullOrEmpty()) {
                            val lower = spokenText.lowercase(Locale("vi", "VN"))
                            if (lower.contains("tạm biệt") || lower.contains("tắt đi") || lower.contains("ngủ đi")) {
                                speak("Oke, khi nào cần cứ gọi mình nhé.")
                                mainHandler.postDelayed({ stopSelf() }, 1800)
                                return
                            }
                            if (!tryFastLocalCommand(spokenText)) {
                                askGemini(spokenText, 0)
                            }
                        } else if (isRunning) {
                            mainHandler.postDelayed({ startListening() }, 200)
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
                if (isRunning) mainHandler.postDelayed({ startListening() }, 600)
            }
        }
    }

    private fun askGemini(userGoal: String, step: Int) {
        if (step == 0) speakAck()
        networkExecutor.execute {
            try {
                val apiKey = AiMemory.getApiKey(applicationContext).trim()
                val history = if (step == 0) AiMemory.loadHistory(applicationContext) else JSONArray()

                val screenSummary = GestureService.instance?.scanScreenElements() ?: ""
                val promptText = if (step == 0) {
                    "$userGoal\n(Màn hình: $screenSummary)"
                } else {
                    "Tiếp tục mục tiêu: '$userGoal' (${step + 1}/3). Màn hình: $screenSummary. Xong thì bỏ [CONTINUE]."
                }

                history.put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", promptText)))
                })

                val systemPrompt =
                    "Bạn là trợ lý AI thân thiện trên Android, xưng 'mình', gọi 'bạn', trả lời 1 câu cực ngắn, không dấu sao. " +
                    "Thẻ ở ĐẦU câu: [PC_CMD:lệnh], [TYPE:chữ], [ENTER], [CLEAR], [FOCUS_INPUT], " +
                    "[CLICK_ID:số], [CLICK:tên], [SWIPE_NEXT], [SWIPE_PREV], [TAP], [HOME], [BACK], " +
                    "[OPEN:youtube|tiktok|chrome|facebook|zalo], [CONTINUE]."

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
                    connectTimeout = 8000
                    readTimeout = 12000
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val responseStr = stream?.bufferedReader()?.use { it.readText() } ?: ""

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
                    val allTags = regex.findAll(rawReply).map { it.groupValues[1].trim() }.toList()
                    val shouldContinue = allTags.contains("CONTINUE")
                    val actionTags = allTags.filter { it != "CONTINUE" }
                    val cleanReply = rawReply.replace(regex, "").trim()

                    if (step == 0) {
                        AiMemory.appendHistory(applicationContext, "user", userGoal)
                        AiMemory.appendHistory(applicationContext, "model", cleanReply)
                    }

                    if (actionTags.isNotEmpty() || shouldContinue) {
                        executeTagSequence(actionTags, shouldContinue, cleanReply, userGoal, step)
                    } else if (cleanReply.isNotEmpty()) {
                        speak(cleanReply)
                    } else if (isRunning) {
                        mainHandler.postDelayed({ startListening() }, 150)
                    }
                } else {
                    speak("Bị lỗi mã $code rồi bạn ơi.")
                }
            } catch (e: Exception) {
                speak("Mạng hơi yếu, bạn nói lại nhé.")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        try { serverSocket?.close() } catch (_: Exception) {}
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        networkExecutor.shutdown()
        pcExecutor.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
