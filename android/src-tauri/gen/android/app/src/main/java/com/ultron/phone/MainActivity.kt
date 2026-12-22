package com.ultron.phone

import android.graphics.Color
import android.os.Bundle
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import android.view.View
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : TauriActivity() {
  private var documentCallback: ((Uri?) -> Unit)? = null
  private val documentPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    val callback = documentCallback
    documentCallback = null
    callback?.invoke(uri)
  }
  fun selectDocument(callback: (Uri?) -> Unit) {
    check(documentCallback == null) { "Sélection déjà en cours" }
    documentCallback = callback
    try { documentPicker.launch(arrayOf("text/*", "application/json")) }
    catch (e: Exception) { documentCallback = null; throw e }
  }
  override fun onResume() { super.onResume(); WakeService.hudVisible = true }
  override fun onPause() { WakeService.hudVisible = false; super.onPause() }
  override fun onCreate(savedInstanceState: Bundle?) {
    // Ultron is always dark: light status and navigation icons, whatever the phone's theme.
    enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
    super.onCreate(savedInstanceState)
    // Edge to edge, Android no longer makes room for the keyboard: lift Ultron above it.
    ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(android.R.id.content)) { view, insets ->
      view.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
      insets
    }
  }
}
