package com.ultron.phone

import android.app.*
import android.content.Intent
import android.os.*
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.media.AudioManager
import android.content.Context
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date
import java.net.URL
import java.net.HttpURLConnection
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Explicitly enabled microphone foreground service. Uses ONLY the on-device
 * recognizer. Never records files, sends audio to a server or starts on boot.
 * Pending requests are held in memory until the visible HUD consumes them.
 */
class WakeService : Service() {
    companion object {
        const val CHANNEL = "ultron_wake"
        const val ID = 731
        @Volatile var active = false
        @Volatile var status = "Arrêté"
        val pending = AtomicReference<String?>(null)
        @Volatile var paused = false
        @Volatile var hudVisible = false
        @Volatile var followUntil = 0L
        val interruption = AtomicBoolean(false)
    }
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var lang = "fr-FR"
    private var word = "ultron"
    private var tts: TextToSpeech? = null
    private var voiceReady = false
    private var speaking = false
    private var remoteHub = ""
    private var remoteKey = ""
    private var remoteBusy = false
    private var barge = true
    private val remoteCancelled = AtomicBoolean(false)
    @Volatile private var connection: HttpURLConnection? = null
    private var errors = 0
    private var generation = 0
    private val tick = Runnable { listen() }
    // Some vendor recognizers never deliver a final callback after interruption.
    private val watchdog = Runnable {
        if (active) {
            generation++
            recognizer?.cancel()
            recognizer?.destroy()
            recognizer = null
            schedule(500)
        }
    }
    private var speechId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (active) return START_NOT_STICKY
        lang = intent?.getStringExtra("lang") ?: "fr-FR"
        remoteHub = intent?.getStringExtra("hub")?.trimEnd('/')?.takeIf { it.startsWith("https://") }.orEmpty()
        remoteKey = intent?.getStringExtra("key").orEmpty()
        barge = intent?.getBooleanExtra("barge", true) ?: true
        word = intent?.getStringExtra("word")?.trim()?.lowercase()?.take(40)?.ifBlank { "ultron" } ?: "ultron"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Écoute Ultron", NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, notification("Écoute locale : « $word »"))
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            status = "Reconnaissance hors ligne indisponible sur cet appareil."
            stopSelf()
            return START_NOT_STICKY
        }
        active = true
        paused = false
        pending.set(null)
        status = "À l'écoute de « $word »"
        followUntil = 0
        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) {
                val engine = tts
                val locale = Locale.forLanguageTag(lang)
                val offline = engine?.voices?.filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                    ?.maxByOrNull { it.quality }
                if (offline != null) {
                    engine?.voice = offline
                    voiceReady = true
                    engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String) {}
                        override fun onDone(id: String) { handler.post { if (id == "wake-$speechId") { speaking = false; schedule() } } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String) { handler.post { if (id == "wake-$speechId") { speaking = false; schedule() } } }
                    })
                }
            }
        }
        listen()
        return START_NOT_STICKY
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, WakeService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Ultron — écoute permanente").setContentText(message)
            .setContentIntent(open).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Arrêter", stop).build()).build()
    }

    private fun schedule(delay: Long = 350) {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(watchdog)
        if (active) handler.postDelayed(tick, delay)
    }

    private fun listen() {
        if (!active) return
        if ((!barge && (paused || speaking || remoteBusy)) || pending.get() != null) { schedule(800); return }
        if (Build.VERSION.SDK_INT < 31) return
        try {
            recognizer?.destroy()
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            recognizer = r
            val epoch = ++generation
            r.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle) {
                    if (!active || epoch != generation) return
                    errors = 0
                    if (!paused && !speaking && !remoteBusy) status = "À l’écoute de « $word »"
                    val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (paused || speaking || remoteBusy) {
                        if (barge && Regex("(?i)^" + Regex.escape(word) + "[,.!?\\s]+(?:stop|arr[eê]te|silence)[.!?]*$").matches(text)) {
                            interruption.set(true)
                            if (speaking) { speechId++; tts?.stop(); speaking = false }
                            if (remoteBusy) { remoteCancelled.set(true); connection?.disconnect() }
                        }
                        schedule(); return
                    }
                    val match = Regex("(?i)(?:^|\\s)" + Regex.escape(word) + "(?:[,.!?\\s]+|$)").find(text)
                    if (match != null) {
                        val command = text.substring(match.range.last + 1).trim()
                        followUntil = SystemClock.elapsedRealtime() + 30_000
                        if (command.isNotEmpty()) accept(command)
                        else { status = "Je vous écoute"; if (!hudVisible) speakLocal("Je vous écoute") }
                    } else if (SystemClock.elapsedRealtime() < followUntil && text.isNotEmpty()) {
                        accept(text)
                        followUntil = SystemClock.elapsedRealtime() + 30_000
                    }
                    if (pending.get() != null) {
                        status = "Commande reçue"
                        getSystemService(NotificationManager::class.java).notify(ID, notification("Commande prête : ouvrir Ultron"))
                    }
                    schedule()
                }
                override fun onError(error: Int) {
                    if (!active || epoch != generation) return
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                        status = "Microphone ou langue hors ligne indisponible ($error)."
                        stopSelf()
                        return
                    }
                    errors = if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 0 else errors + 1
                    if (errors >= 8) status = "Reconnaissance interrompue : nouvelle tentative automatique."
                    schedule((500L * (errors + 1).coerceAtMost(60)).coerceAtMost(30_000))
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            handler.postDelayed(watchdog, 25_000)
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            })
        } catch (_: Exception) {
            errors++
            status = "Reconnaissance momentanément indisponible : nouvelle tentative."
            schedule((2000L * errors.coerceAtMost(15)).coerceAtMost(30_000))
        }
    }

    /** Whitelist only non-sensitive, local actions when the screen is locked. */
    private fun accept(command: String) {
        val locked = getSystemService(KeyguardManager::class.java).isDeviceLocked
        if (hudVisible && !locked) { pending.set(command); return }
        val s = java.text.Normalizer.normalize(command.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").trim().trimEnd('.', '?', '!')
        val level = Regex("^(?:regle|mets) (?:le )?volume (?:a )?(\\d{1,3}) ?(?:%|pour cent)?$").matchEntire(s)
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when {
            s.matches(Regex("^(?:quelle heure est il|quelle heure est-il|donne moi l heure|l heure)$")) ->
                speakLocal("Il est " + SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date()))
            s.matches(Regex("^(?:niveau de batterie|batterie|combien de batterie)$")) ->
                speakLocal("Batterie à " + getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) + " pour cent")
            level != null && level.groupValues[1].toInt() in 0..100 -> {
                val n = level.groupValues[1].toInt()
                try {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, (audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * n + 50) / 100, 0)
                    speakLocal("Volume réglé à $n pour cent")
                } catch (_: Exception) { speakLocal("Volume indisponible") }
            }
            s.matches(Regex("^(?:arrete|coupe|pause) (?:la )?musique$")) -> {
                audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
                audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
                speakLocal("Musique en pause")
            }
            s.startsWith("question ") && remoteHub.isNotEmpty() && remoteKey.isNotEmpty() -> answerRemote(command.substringAfter(' ').trim())
            else -> pending.set(command)
        }
    }

    // Explicit "question …" after activation: query the paired PC's local model, no tools.
    // The full assistant, personal data and side-effecting requests remain in the HUD.
    private fun answerRemote(question: String) {
        if (question.isBlank()) return
        remoteBusy = true
        remoteCancelled.set(false)
        status = "Question au modèle du serveur"
        Thread {
            var answer = ""
            try {
                if (!active) return@Thread
                val url = URL(remoteHub + "/v1/ultron/background/question")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 130000
                    doOutput = true
                    setRequestProperty("Content-Type","application/json")
                    setRequestProperty("X-Ultron-Phone",remoteKey)
                }
                connection = conn
                val messages = JSONArray().put(JSONObject().put("role","user").put("content", question.take(1000)))
                val body = JSONObject().put("messages",messages)
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode == 200) {
                    val raw = conn.inputStream.bufferedReader().use { reader ->
                        val buffer = CharArray(16384)
                        val result = StringBuilder()
                        while (result.length < 32768) {
                            val n = reader.read(buffer, 0, minOf(buffer.size, 32768-result.length))
                            if (n < 0) break
                            result.append(buffer,0,n)
                        }
                        result.toString()
                    }
                    answer = JSONObject(raw).optString("text").take(1200)
                }
            } catch (_: Exception) { /* queue once instead of automatic retries */ }
            finally { connection?.disconnect(); connection = null }
            val result = answer
            handler.post {
                remoteBusy = false
                if (!active) return@post
                if (remoteCancelled.get()) { schedule(); return@post }
                if (result.isNotBlank() && voiceReady) speakLocal(result)
                else {
                    pending.set(question)
                    status = "Question prête dans Ultron"
                    getSystemService(NotificationManager::class.java).notify(ID, notification("Question prête : ouvrir Ultron"))
                }
                followUntil = SystemClock.elapsedRealtime() + 30_000
                schedule()
            }
        }.start()
    }

    private fun speakLocal(text: String) {
        if (!voiceReady) return
        speaking = true
        val id = ++speechId
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "wake-$id") != TextToSpeech.SUCCESS) speaking = false
        // Some TTS engines fail to issue a completion callback.
        handler.postDelayed({ if (speaking && speechId == id) { speaking = false; schedule() } }, 60_000)
    }

    override fun onDestroy() {
        active = false
        paused = false
        pending.set(null)
        handler.removeCallbacksAndMessages(null)
        generation++
        recognizer?.destroy()
        tts?.shutdown()
        connection?.disconnect()
        remoteKey = ""
        if (!status.contains("indisponible") && !status.contains("interrompue")) status = "Arrêté"
        super.onDestroy()
    }
}
