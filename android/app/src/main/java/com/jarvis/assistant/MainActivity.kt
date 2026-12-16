package com.jarvis.assistant

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingNativeSpeechStart = false
    private var nativeSpeechActive = false
    private var pendingAssistantVoiceStart = false
    private var speechRecognizer: SpeechRecognizer? = null
    private val trustedHost = "pablogutiiii.github.io"
    private val webAppUrl = "https://pablogutiiii.github.io/JARVIS/"

    companion object {
        private const val CONTACT_PICK_REQUEST = 4102
        private const val MICROPHONE_PERMISSION_REQUEST = 4103
        const val EXTRA_START_ASSISTANT_VOICE = "com.jarvis.assistant.START_ASSISTANT_VOICE"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val uri = request.url
                    return uri.scheme != "https" || uri.host != trustedHost
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (Uri.parse(url).host != trustedHost) {
                        view.loadUrl(webAppUrl)
                    } else {
                        startAssistantVoiceIfNeeded()
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    runOnUiThread {
                        val trustedOrigin = request.origin.scheme == "https" && request.origin.host == trustedHost
                        val asksForMicrophone = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                        if (!trustedOrigin || !asksForMicrophone) {
                            request.deny()
                            return@runOnUiThread
                        }
                        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                        } else {
                            pendingWebPermissionRequest?.deny()
                            pendingWebPermissionRequest = request
                            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), MICROPHONE_PERMISSION_REQUEST)
                        }
                    }
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest) {
                    if (pendingWebPermissionRequest == request) pendingWebPermissionRequest = null
                }
            }
            addJavascriptInterface(JarvisAndroidBridge(), "JarvisAndroid")
        }

        setContentView(webView)
        pendingAssistantVoiceStart = intent?.getBooleanExtra(EXTRA_START_ASSISTANT_VOICE, false) == true
        if (savedInstanceState == null) {
            webView.loadUrl(webAppUrl)
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    private fun startAssistantVoiceIfNeeded() {
        if (!pendingAssistantVoiceStart || !::webView.isInitialized) return
        pendingAssistantVoiceStart = false
        webView.evaluateJavascript(
            "window.startJarvisVoiceMode && window.startJarvisVoiceMode();",
            null
        )
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_START_ASSISTANT_VOICE, false) == true) {
            pendingAssistantVoiceStart = true
            startAssistantVoiceIfNeeded()
        }
    }

    private fun readPickedContact(uri: Uri): Pair<String, String>? {
        var cursor: Cursor? = null
        return try {
            cursor = contentResolver.query(
                uri,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )
            if (cursor != null && cursor.moveToFirst()) {
                val name = cursor.getString(0) ?: ""
                val phone = cursor.getString(1) ?: ""
                name to phone
            } else null
        } catch (_: Exception) {
            null
        } finally {
            cursor?.close()
        }
    }

    private fun notifyWeb(method: String, value: String) {
        if (!::webView.isInitialized) return
        val safeValue = JSONObject.quote(value)
        runOnUiThread {
            webView.evaluateJavascript(
                "window.$method && window.$method($safeValue);",
                null
            )
        }
    }

    private fun startNativeSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            nativeSpeechActive = false
            notifyWeb("onJarvisNativeSpeechError", "unavailable")
            return
        }
        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}

                        override fun onError(error: Int) {
                            nativeSpeechActive = false
                            notifyWeb("onJarvisNativeSpeechError", error.toString())
                        }

                        override fun onResults(results: Bundle?) {
                            nativeSpeechActive = false
                            val text = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                .orEmpty()
                            notifyWeb("onJarvisNativeSpeechResult", text)
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val text = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                .orEmpty()
                            if (text.isNotBlank()) notifyWeb("onJarvisNativeSpeechPartial", text)
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }
            nativeSpeechActive = true
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-ES")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            nativeSpeechActive = false
            notifyWeb("onJarvisNativeSpeechError", "start_failed")
        }
    }

    private inner class JarvisAndroidBridge {
        @JavascriptInterface
        fun startSpeechRecognition() {
            runOnUiThread {
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    pendingNativeSpeechStart = true
                    requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), MICROPHONE_PERMISSION_REQUEST)
                } else {
                    startNativeSpeechRecognition()
                }
            }
        }

        @JavascriptInterface
        fun stopSpeechRecognition() {
            runOnUiThread {
                pendingNativeSpeechStart = false
                nativeSpeechActive = false
                speechRecognizer?.cancel()
            }
        }

        @JavascriptInterface
        fun getLaunchableApplications(): String {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(launcherIntent, 0)
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != this@MainActivity.packageName }
                .map { info ->
                    JSONObject().apply {
                        put("label", info.loadLabel(packageManager).toString())
                        put("packageName", info.activityInfo.packageName)
                    }
                }
                .sortedBy { it.optString("label").lowercase() }
            return org.json.JSONArray(apps).toString()
        }

        @JavascriptInterface
        fun pickContact() {
            runOnUiThread {
                val intent = Intent(
                    Intent.ACTION_PICK,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                )
                try {
                    startActivityForResult(intent, CONTACT_PICK_REQUEST)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No se ha podido abrir la agenda.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun launchApplication(packageName: String): Boolean {
            if (!packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) {
                return false
            }
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
            return try {
                runOnUiThread {
                    try {
                        startActivity(launchIntent)
                    } catch (_: Exception) {
                        Toast.makeText(
                            this@MainActivity,
                            "Android no ha podido abrir esa aplicación.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MICROPHONE_PERMISSION_REQUEST) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            val request = pendingWebPermissionRequest
            pendingWebPermissionRequest = null
            if (request != null) {
                if (granted) request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                else request.deny()
            }
            if (pendingNativeSpeechStart) {
                pendingNativeSpeechStart = false
                if (granted) startNativeSpeechRecognition()
                else notifyWeb("onJarvisNativeSpeechError", "permission_denied")
            }
            if (!granted) Toast.makeText(this, "El micrófono no está autorizado.", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated by Android, retained for broad platform compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CONTACT_PICK_REQUEST && resultCode == RESULT_OK) {
            val contactUri: Uri? = data?.data
            val contact = contactUri?.let { readPickedContact(it) }
            val payload = JSONObject().apply {
                put("name", contact?.first ?: "")
                put("phone", contact?.second ?: "")
            }
            webView.evaluateJavascript(
                "window.onJarvisContactPicked && window.onJarvisContactPicked($payload);",
                null
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        pendingWebPermissionRequest?.deny()
        pendingWebPermissionRequest = null
        nativeSpeechActive = false
        pendingNativeSpeechStart = false
        speechRecognizer?.destroy()
        speechRecognizer = null
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.removeJavascriptInterface("JarvisAndroid")
            webView.destroy()
        }
        super.onDestroy()
    }
}
