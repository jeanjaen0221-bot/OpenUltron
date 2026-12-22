package com.ultron.phone

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.media.AudioManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.content.Context
import android.view.KeyEvent
import android.provider.Settings
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.webkit.WebView
import app.tauri.PermissionState
import app.tauri.annotation.Command
import app.tauri.annotation.InvokeArg
import app.tauri.annotation.Permission
import app.tauri.annotation.PermissionCallback
import app.tauri.annotation.TauriPlugin
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@InvokeArg
class WakeArgs { var lang: String = "fr-FR"; var word: String = "ultron" }

@InvokeArg
class DeviceArgs { var action: String = ""; var value: String = "" }

@InvokeArg
class ListenArgs {
    var lang: String = "en-US"
}

@InvokeArg
class SpeakArgs {
    var text: String = ""
    var lang: String = "en-US"
    var rate: Float = 1.0f
}

@InvokeArg
class QrArgs {
    var gray: String = "" // base64, one brightness byte per pixel
    var width: Int = 0
}

/**
 * The phone's own ears and voice for the Ultron HUD (Android's WebView has no
 * Web Speech API). listen: one sentence via SpeechRecognizer. speak: Android
 * TextToSpeech, resolved when the sentence finishes. stop: cut both off.
 * qr: the text of a QR code in one camera picture (Android's web BarcodeDetector
 * needs a Google module many phones lack, and then silently finds nothing).
 * Nothing here talks to the network itself; Android's recognizer may.
 */
@TauriPlugin(
    permissions = [Permission(strings = [Manifest.permission.RECORD_AUDIO], alias = "microphone"), Permission(strings = [Manifest.permission.POST_NOTIFICATIONS], alias = "notifications")]
)
class VoicePlugin(private val activity: Activity) : Plugin(activity) {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val speaking = ConcurrentHashMap<String, Invoke>()

    override fun load(webView: WebView) {
        tts = TextToSpeech(activity) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) { speaking.remove(id)?.resolve() }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String) { speaking.remove(id)?.resolve() }
                override fun onStop(id: String, interrupted: Boolean) { speaking.remove(id)?.resolve() }
            })
        }
    }

    @Command
    fun listen(invoke: Invoke) {
        if (getPermissionState("microphone") != PermissionState.GRANTED) {
            requestPermissionForAlias("microphone", invoke, "micAnswered")
            return
        }
        startListening(invoke)
    }

    @PermissionCallback
    private fun micAnswered(invoke: Invoke) {
        if (getPermissionState("microphone") == PermissionState.GRANTED) startListening(invoke)
        else invoke.reject("Microphone permission denied")
    }

    private fun startListening(invoke: Invoke) {
        val args = invoke.parseArgs(ListenArgs::class.java)
        activity.runOnUiThread {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                invoke.reject("This phone has no speech recognizer")
                return@runOnUiThread
            }
            recognizer?.destroy()
            val r = SpeechRecognizer.createSpeechRecognizer(activity)
            recognizer = r
            var answered = false
            fun heard(text: String) {
                if (answered) return
                answered = true
                val out = JSObject()
                out.put("text", text)
                invoke.resolve(out)
            }
            r.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle) {
                    heard(results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
                }
                override fun onError(error: Int) {
                    if (answered) return
                    when (error) {
                        // silence, nothing matched, or cut off by stop: just listen again
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> heard("")
                        else -> { answered = true; invoke.reject("Speech recognizer error $error") }
                    }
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
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, args.lang)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            })
        }
    }

    @Command
    fun speak(invoke: Invoke) {
        val args = invoke.parseArgs(SpeakArgs::class.java)
        val t = tts
        if (t == null || !ttsReady) {
            invoke.reject("Text-to-speech is not ready")
            return
        }
        t.language = Locale.forLanguageTag(args.lang)
        t.setSpeechRate(args.rate.coerceIn(0.7f, 1.5f))
        val id = UUID.randomUUID().toString()
        speaking[id] = invoke
        t.speak(args.text, TextToSpeech.QUEUE_ADD, null, id)
    }

    @Command
    fun stop(invoke: Invoke) {
        activity.runOnUiThread { recognizer?.cancel() }
        tts?.stop()
        speaking.values.forEach { it.resolve() }
        speaking.clear()
        invoke.resolve()
    }

    @Command
    fun wakestart(invoke: Invoke) {
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) {
            invoke.reject("Reconnaissance locale Android indisponible (Android 12+ requis)")
            return
        }
        if (getPermissionState("microphone") != PermissionState.GRANTED) {
            requestPermissionForAlias("microphone", invoke, "wakeMicAnswered")
        } else wakeNotification(invoke)
    }

    @PermissionCallback
    private fun wakeMicAnswered(invoke: Invoke) {
        if (getPermissionState("microphone") == PermissionState.GRANTED) wakeNotification(invoke)
        else invoke.reject("Microphone refusé")
    }

    private fun wakeNotification(invoke: Invoke) {
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED)
            requestPermissionForAlias("notifications", invoke, "wakeNotificationsAnswered")
        else launchWake(invoke)
    }

    @PermissionCallback
    private fun wakeNotificationsAnswered(invoke: Invoke) {
        if (getPermissionState("notifications") == PermissionState.GRANTED) launchWake(invoke)
        else invoke.reject("Autorisez les notifications pour pouvoir arrêter l'écoute")
    }

    private fun launchWake(invoke: Invoke) {
        val args = invoke.parseArgs(WakeArgs::class.java)
        activity.runOnUiThread {
            try {
                recognizer?.cancel()
                activity.startForegroundService(Intent(activity, WakeService::class.java).apply {
                    putExtra("lang", args.lang); putExtra("word", args.word)
                })
                invoke.resolve()
            } catch (e: Exception) { invoke.reject(e.message ?: "Impossible de démarrer l'écoute") }
        }
    }

    @Command
    fun wakestop(invoke: Invoke) {
        activity.stopService(Intent(activity, WakeService::class.java))
        invoke.resolve()
    }

    @Command
    fun wakepoll(invoke: Invoke) {
        val out = JSObject()
        out.put("active", WakeService.active)
        out.put("status", WakeService.status)
        // Atomically consume only while the HUD explicitly polls for a request.
        val next = WakeService.pending.getAndSet(null)
        if (next != null) WakeService.paused = true
        out.put("text", next ?: "")
        invoke.resolve(out)
    }

    @Command
    fun wakepause(invoke: Invoke) {
        WakeService.paused = true
        invoke.resolve()
    }

    @Command
    fun wakeresume(invoke: Invoke) {
        WakeService.paused = false
        invoke.resolve()
    }

    @Command
    fun device(invoke: Invoke) {
        val args = invoke.parseArgs(DeviceArgs::class.java)
        activity.runOnUiThread {
            try {
                val value = args.value.trim()
                var result = "Ouverture sur Android."
                val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                when (args.action) {
                    "volume" -> {
                        val level = value.toIntOrNull()?.coerceIn(0, 100) ?: throw IllegalArgumentException("Volume invalide")
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (max * level + 50) / 100, AudioManager.FLAG_SHOW_UI)
                        result = "Volume média réglé à $level %."
                    }
                    "volumeUp", "volumeDown" -> {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (args.action == "volumeUp") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                        result = "Volume média ajusté."
                    }
                    "play", "pause", "next", "previous" -> {
                        val code = when (args.action) {
                            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                            else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                        }
                        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                        result = "Commande média transmise."
                    }
                    "notificationSettings" -> activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    "notifications" -> {
                        val listener = UltronNotifications.instance
                        if (listener == null) throw IllegalStateException("Accès aux notifications non autorisé. Dites « autorise les notifications ».")
                        result = listener.summary()
                    }
                    "dial" -> {
                        require(value.matches(Regex("[+0-9 ().-]{3,30}"))) { "Numéro invalide" }
                        activity.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null)))
                        result = "Numéro préparé. Confirmez l'appel dans le téléphone."
                    }
                    "sms" -> {
                        require(value.matches(Regex("[+0-9 ().-]{3,30}"))) { "Numéro invalide" }
                        activity.startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", value, null)))
                        result = "SMS préparé. Rédigez et envoyez dans la messagerie."
                    }
                    "gmail" -> activity.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")))
                    "calendar" -> activity.startActivity(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI))
                    "contacts" -> activity.startActivity(Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI))
                    "files" -> activity.startActivity(Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE))
                    "alarm" -> {
                        val parts = value.split(":")
                        val h = parts.getOrNull(0)?.toIntOrNull() ?: -1
                        val m = parts.getOrNull(1)?.toIntOrNull() ?: -1
                        require(h in 0..23 && m in 0..59) { "Heure invalide" }
                        activity.startActivity(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m).putExtra(AlarmClock.EXTRA_SKIP_UI, false))
                        result = "Alarme préparée. Vérifiez dans l'horloge."
                    }
                    "app" -> {
                        val apps = activity.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                        val found = apps.filter { it.loadLabel(activity.packageManager).toString().equals(value, ignoreCase = true) }
                        require(found.size == 1) { "Application introuvable ou nom ambigu : $value" }
                        val info = found.first().activityInfo
                        activity.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(info.packageName, info.name))
                    }
                    else -> throw IllegalArgumentException("Commande Android inconnue")
                }
                val out = JSObject(); out.put("text", result); invoke.resolve(out)
            } catch (e: Exception) { invoke.reject(e.message ?: "Action Android indisponible") }
        }
    }

    @Command
    fun qr(invoke: Invoke) {
        val args = invoke.parseArgs(QrArgs::class.java)
        val gray = Base64.decode(args.gray, Base64.DEFAULT)
        val w = args.width
        if (w <= 0 || gray.size < w || gray.size > 4_000_000) return invoke.reject("Bad picture")
        val h = gray.size / w
        val out = JSObject()
        val picture = PlanarYUVLuminanceSource(gray, w, h, 0, 0, w, h, false)
        out.put("text", try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(picture))).text
        } catch (_: ReaderException) {
            "" // no code in this picture
        })
        invoke.resolve(out)
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }
}
