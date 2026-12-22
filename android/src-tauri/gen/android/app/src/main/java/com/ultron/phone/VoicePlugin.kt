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
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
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
class WakeArgs { var lang: String = "fr-FR"; var word: String = "ultron"; var hub: String = ""; var key: String = ""; var barge: Boolean = true }

@InvokeArg
class WakePollArgs { var consume: Boolean = true }

@InvokeArg
class VaultArgs { var name: String = ""; var value: String = "" }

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
    permissions = [Permission(strings = [Manifest.permission.RECORD_AUDIO], alias = "microphone"), Permission(strings = [Manifest.permission.POST_NOTIFICATIONS], alias = "notifications"), Permission(strings = [Manifest.permission.READ_CONTACTS], alias = "contacts")]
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
                    putExtra("lang", args.lang); putExtra("word", args.word); putExtra("hub", args.hub); putExtra("key", args.key); putExtra("barge", args.barge)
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
        val consume = invoke.parseArgs(WakePollArgs::class.java).consume && !activity.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked
        val next = if (consume) WakeService.pending.getAndSet(null) else null
        out.put("interrupted", WakeService.interruption.getAndSet(false))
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
        WakeService.followUntil = android.os.SystemClock.elapsedRealtime() + 30_000
        invoke.resolve()
    }

    private fun vaultKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "ultron.phone.credentials.v1"
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    @Command
    @Synchronized
    fun vaultread(invoke: Invoke) {
        try {
            val name = invoke.parseArgs(VaultArgs::class.java).name
            require(name in setOf("link", "pcKeys", "memory"))
            val encrypted = activity.getSharedPreferences("ultron_secure", Context.MODE_PRIVATE).getString(name, null)
            val out = JSObject()
            if (encrypted == null) out.put("value", "") else {
                val parts = encrypted.split(":")
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, vaultKey(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
                cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
                out.put("value", String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8))
            }
            invoke.resolve(out)
        } catch (_: Exception) { invoke.reject("Stockage sécurisé indisponible") }
    }

    @Command
    @Synchronized
    fun vaultwrite(invoke: Invoke) {
        try {
            val args = invoke.parseArgs(VaultArgs::class.java)
            require(args.name in setOf("link", "pcKeys", "memory") && args.value.length <= 100_000)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, vaultKey())
            cipher.updateAAD(args.name.toByteArray(Charsets.UTF_8))
            val encrypted = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(cipher.doFinal(args.value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            check(activity.getSharedPreferences("ultron_secure", Context.MODE_PRIVATE).edit().putString(args.name, encrypted).commit())
            invoke.resolve()
        } catch (_: Exception) { invoke.reject("Écriture sécurisée impossible") }
    }

    @Command
    fun device(invoke: Invoke) {
        val args = invoke.parseArgs(DeviceArgs::class.java)
        if (args.action in setOf("dialContact", "smsContact") && getPermissionState("contacts") != PermissionState.GRANTED) {
            requestPermissionForAlias("contacts", invoke, "deviceContactsAnswered")
            return
        }
        activity.runOnUiThread {
            try {
                val value = args.value.trim()
                var result = "Ouverture sur Android."
                val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                when (args.action) {
                    "time" -> result = "Il est " + java.text.SimpleDateFormat("HH:mm", Locale.FRANCE).format(java.util.Date())
                    "battery" -> result = "Batterie à " + activity.getSystemService(android.os.BatteryManager::class.java).getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) + " %."
                    "deviceSettings" -> activity.startActivity(Intent(Settings.ACTION_SETTINGS))
                    "wifiSettings" -> activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    "bluetoothSettings" -> activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    "batterySettings" -> activity.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
                    "displaySettings" -> activity.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
                    "timer" -> {
                        val seconds = value.toIntOrNull() ?: 0
                        require(seconds in 1..86400) { "Durée invalide" }
                        activity.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, false).putExtra(AlarmClock.EXTRA_MESSAGE, "Ultron"))
                        result = "Minuteur préparé. Vérifiez dans l’horloge."
                    }
                    "calendarView" -> activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/" + System.currentTimeMillis())))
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
                    "dialContact", "smsContact" -> {
                        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER)
                        val numbers = mutableSetOf<String>()
                        activity.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " = ? COLLATE NOCASE", arrayOf(value), null)?.use { c ->
                            while (c.moveToNext()) c.getString(0)?.let { numbers.add(android.telephony.PhoneNumberUtils.normalizeNumber(it)) }
                        }
                        require(numbers.size == 1 && numbers.first().isNotBlank()) { "Contact absent ou plusieurs numéros : précisez le numéro." }
                        val number = numbers.first()
                        if (args.action == "dialContact") activity.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
                        else activity.startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)))
                        result = "Contact trouvé. Confirmez dans l'application Android."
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
                    "files" -> {
                        (activity as MainActivity).selectDocument { uri ->
                            if (uri == null) { invoke.reject("Sélection annulée"); return@selectDocument }
                            Thread {
                                try {
                                    val stream = activity.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Fichier inaccessible")
                                    val bytes = stream.use { input -> val buffer = ByteArray(4096); val out = java.io.ByteArrayOutputStream(); var total = 0
                                        while (total < 65536) {
                                            val n = input.read(buffer, 0, minOf(buffer.size, 65536 - total))
                                            if (n <= 0) break
                                            out.write(buffer, 0, n); total += n
                                        }
                                        out.toByteArray()
                                    }
                                    val text = String(bytes, Charsets.UTF_8).take(4000)
                                    val data = JSObject(); data.put("text", if (text.isBlank()) "Fichier vide." else text); invoke.resolve(data)
                                } catch (_: Exception) { invoke.reject("Impossible de lire ce document texte") }
                            }.start()
                        }
                        return@runOnUiThread
                    }
                    "alarm" -> {
                        val alarm = value.split("|", limit = 2)
                        val parts = alarm[0].split(":")
                        val h = parts.getOrNull(0)?.toIntOrNull() ?: -1
                        val m = parts.getOrNull(1)?.toIntOrNull() ?: -1
                        require(h in 0..23 && m in 0..59) { "Heure invalide" }
                        activity.startActivity(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m).putExtra(AlarmClock.EXTRA_SKIP_UI, false).putExtra(AlarmClock.EXTRA_MESSAGE, alarm.getOrNull(1)?.take(100) ?: "Ultron"))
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

    @PermissionCallback
    private fun deviceContactsAnswered(invoke: Invoke) {
        if (getPermissionState("contacts") == PermissionState.GRANTED) device(invoke)
        else invoke.reject("Accès aux contacts refusé")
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
