package com.ultron.phone

import android.app.*
import android.content.Intent
import android.os.*
import android.speech.*
import java.util.concurrent.atomic.AtomicReference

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
    }
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var lang = "fr-FR"
    private var word = "ultron"
    private var followUntil = 0L
    private var errors = 0
    private var generation = 0
    private val tick = Runnable { listen() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (active) return START_NOT_STICKY
        lang = intent?.getStringExtra("lang") ?: "fr-FR"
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
        if (active) handler.postDelayed(tick, delay)
    }

    private fun listen() {
        if (!active) return
        if (paused || pending.get() != null) { schedule(800); return }
        if (Build.VERSION.SDK_INT < 31) return
        try {
            recognizer?.destroy()
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            recognizer = r
            val epoch = ++generation
            r.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle) {
                    if (!active || epoch != generation) return
                    if (paused) { schedule(); return }
                    errors = 0
                    val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    val match = Regex("(?i)(?:^|\\s)" + Regex.escape(word) + "(?:[,.!?\\s]+|$)").find(text)
                    if (match != null) {
                        val command = text.substring(match.range.last + 1).trim()
                        followUntil = SystemClock.elapsedRealtime() + 30_000
                        if (command.isNotEmpty()) pending.set(command)
                        else status = "Je vous écoute"
                    } else if (SystemClock.elapsedRealtime() < followUntil && text.isNotEmpty()) {
                        pending.set(text)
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
                    if (errors >= 8) { status = "Reconnaissance interrompue : réactivez l'écoute."; stopSelf(); return }
                    schedule((500L * (errors + 1)).coerceAtMost(5000))
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            })
        } catch (_: Exception) {
            errors++
            if (errors >= 8) { status = "Reconnaissance indisponible."; stopSelf() } else schedule(2000)
        }
    }

    override fun onDestroy() {
        active = false
        paused = false
        pending.set(null)
        handler.removeCallbacksAndMessages(null)
        generation++
        recognizer?.destroy()
        if (!status.contains("indisponible") && !status.contains("interrompue")) status = "Arrêté"
        super.onDestroy()
    }
}
