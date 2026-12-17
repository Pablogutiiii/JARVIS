package com.jarvis.assistant

import android.app.Activity
import android.content.Intent
import android.content.ComponentName
import android.service.voice.VoiceInteractionService
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.WindowInsets
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.sqrt
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingNativeSpeechStart = false
    private var nativeSpeechActive = false
    private var pendingAssistantVoiceStart = false
    private var speechRecognizer: SpeechRecognizer? = null
    private lateinit var speakerEngine: SpeakerVerificationEngine
    private val speakerExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var speakerCaptureCancelled = false
    private var pendingSpeakerEnrollment = false
    private var activeSpeechPipeRead: ParcelFileDescriptor? = null
    private var activeSpeechPipeWrite: ParcelFileDescriptor? = null
    private val trustedHost = "pablogutiiii.github.io"
    // Versioned URL forces WebView to fetch the latest GitHub Pages app.
    private val webAppUrl = "https://pablogutiiii.github.io/JARVIS/?app_build=20261217-2"

    companion object {
        private const val CONTACT_PICK_REQUEST = 4102
        private const val MICROPHONE_PERMISSION_REQUEST = 4103
        const val EXTRA_START_ASSISTANT_VOICE = "com.jarvis.assistant.START_ASSISTANT_VOICE"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speakerEngine = SpeakerVerificationEngine(this)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // Do not reuse stale HTML/JS; this does not clear DOM storage or Supabase session data.
            settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            clearCache(true)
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
                        notifyWebBoolean("onJarvisSpeakerProfileState", speakerEngine.hasProfile())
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

        // Android 15/16 con targetSdk 35 aplica edge-to-edge: respetamos las barras del sistema
        // para que la cabecera de JARVIS no quede debajo del reloj ni de la barra de navegación.
        webView.setOnApplyWindowInsetsListener { view, insets ->
            val values = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                intArrayOf(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                intArrayOf(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
            }
            view.setPadding(values[0], values[1], values[2], values[3])
            insets
        }
        setContentView(webView)
        webView.requestApplyInsets()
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

    private fun notifyWebBoolean(method: String, value: Boolean) {
        if (!::webView.isInitialized) return
        runOnUiThread {
            webView.evaluateJavascript("window.$method && window.$method($value);", null)
        }
    }

    private fun isSpeakerVerificationEnabled(): Boolean =
        getSharedPreferences("jarvis_speaker_settings", MODE_PRIVATE)
            .getBoolean("enabled", false)

    private fun setSpeakerVerificationEnabled(enabled: Boolean): Boolean {
        if (enabled && !speakerEngine.hasProfile()) return false
        getSharedPreferences("jarvis_speaker_settings", MODE_PRIVATE)
            .edit().putBoolean("enabled", enabled).apply()
        return true
    }

    private fun closeSpeechAudioPipe() {
        try { activeSpeechPipeRead?.close() } catch (_: Exception) {}
        try { activeSpeechPipeWrite?.close() } catch (_: Exception) {}
        activeSpeechPipeRead = null
        activeSpeechPipeWrite = null
    }

    private fun recordVoiceSample(minSpeechMs: Int, maxDurationMs: Int): ShortArray {
        val sampleRate = 16000
        val frameSamples = 320
        val minimumBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimumBuffer <= 0) throw IllegalStateException("El micrófono no está disponible.")
        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minimumBuffer, frameSamples * 4))
            .build()

        val captured = ArrayList<Short>(sampleRate * (maxDurationMs / 1000))
        val frame = ShortArray(frameSamples)
        var speechSamples = 0
        var silenceSamples = 0
        var speechStarted = false
        var totalSamples = 0
        val minimumSpeechSamples = sampleRate * minSpeechMs / 1000
        val maximumSamples = sampleRate * maxDurationMs / 1000

        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("Android no ha podido iniciar la grabación.")
            }
            recorder.startRecording()
            while (totalSamples < maximumSamples && !speakerCaptureCancelled) {
                val read = recorder.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                if (read < 0) throw IllegalStateException("Error al leer el micrófono.")
                if (read == 0) continue

                var energy = 0.0
                for (i in 0 until read) {
                    val value = frame[i].toDouble()
                    energy += value * value
                }
                val rms = sqrt(energy / read)
                val hasVoice = rms > 350.0
                if (hasVoice) {
                    speechStarted = true
                    speechSamples += read
                    silenceSamples = 0
                } else if (speechStarted) {
                    silenceSamples += read
                }
                for (i in 0 until read) captured.add(frame[i])
                totalSamples += read

                if (speechStarted && speechSamples >= minimumSpeechSamples &&
                    silenceSamples >= sampleRate * 7 / 10
                ) break
            }
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            recorder.release()
        }

        if (speakerCaptureCancelled) throw InterruptedException("Grabación cancelada.")
        if (!speechStarted || speechSamples < minimumSpeechSamples) {
            throw IllegalArgumentException("No he detectado suficiente voz. Inténtelo de nuevo hablando con claridad.")
        }
        return captured.toShortArray()
    }

    private fun beginSpeakerEnrollment() {
        speakerCaptureCancelled = false
        notifyWeb("onJarvisSpeakerStatus", "Preparando el reconocimiento de voz. La primera descarga ocupa unos 83 MB.")
        speakerExecutor.execute {
            try {
                speakerEngine.prepareModel()
                runOnUiThread { notifyWeb("onJarvisSpeakerStatus", "Modelo preparado. Hable durante unos segundos para registrar su voz.") }
                val pcm = recordVoiceSample(minSpeechMs = 4000, maxDurationMs = 12000)
                speakerEngine.enroll(pcm)
                runOnUiThread {
                    notifyWeb("onJarvisSpeakerStatus", "Voz registrada en este dispositivo. Ya puede activar la verificación.")
                    notifyWebBoolean("onJarvisSpeakerProfileState", true)
                }
            } catch (error: Exception) {
                val message = error.message ?: "No se ha podido registrar la voz."
                notifyWeb("onJarvisSpeakerStatus", message)
            }
        }
    }

    private fun beginSpeechRecognitionWithVerification() {
        if (!isSpeakerVerificationEnabled()) {
            startNativeSpeechRecognition()
            return
        }
        if (!speakerEngine.hasProfile()) {
            notifyWeb("onJarvisSpeakerStatus", "Primero debe registrar su voz en Ajustes.")
            notifyWeb("onJarvisNativeSpeechError", "speaker_not_enrolled")
            return
        }

        speakerCaptureCancelled = false
        notifyWeb("onJarvisSpeakerStatus", "Compruebo su voz…")
        speakerExecutor.execute {
            try {
                speakerEngine.prepareModel()
                val pcm = recordVoiceSample(minSpeechMs = 1300, maxDurationMs = 8000)
                val (accepted, score) = speakerEngine.verify(pcm)
                if (!accepted) {
                    notifyWeb("onJarvisSpeakerStatus", "Voz no reconocida. No aceptaré esa orden.")
                    notifyWeb("onJarvisNativeSpeechError", "speaker_rejected")
                    return@execute
                }
                runOnUiThread {
                    notifyWeb("onJarvisSpeakerStatus", "Voz verificada.")
                    if (Build.VERSION.SDK_INT >= 33) {
                        startNativeSpeechRecognition(pcm)
                    } else {
                        notifyWeb("onJarvisSpeakerStatus", "Voz verificada. Repita ahora su orden.")
                        startNativeSpeechRecognition()
                    }
                }
            } catch (error: Exception) {
                if (error !is InterruptedException) {
                    notifyWeb("onJarvisSpeakerStatus", error.message ?: "No se ha podido verificar la voz.")
                    notifyWeb("onJarvisNativeSpeechError", "speaker_error")
                }
            }
        }
    }

    private fun startNativeSpeechRecognition(audioPcm: ShortArray? = null) {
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
                            closeSpeechAudioPipe()
                            notifyWeb("onJarvisNativeSpeechError", error.toString())
                        }

                        override fun onResults(results: Bundle?) {
                            nativeSpeechActive = false
                            closeSpeechAudioPipe()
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

            var audioPipeWrite: ParcelFileDescriptor? = null
            if (audioPcm != null && Build.VERSION.SDK_INT >= 33) {
                closeSpeechAudioPipe()
                val pipe = ParcelFileDescriptor.createPipe()
                activeSpeechPipeRead = pipe[0]
                activeSpeechPipeWrite = pipe[1]
                audioPipeWrite = pipe[1]
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
            }
            speechRecognizer?.startListening(intent)
            if (audioPipeWrite != null && audioPcm != null) {
                val pcmBytes = ByteArray(audioPcm.size * 2)
                for (i in audioPcm.indices) {
                    val sample = audioPcm[i].toInt()
                    pcmBytes[i * 2] = (sample and 0xff).toByte()
                    pcmBytes[i * 2 + 1] = ((sample shr 8) and 0xff).toByte()
                }
                val writeEnd = audioPipeWrite
                speakerExecutor.execute {
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { stream ->
                            stream.write(pcmBytes)
                            stream.flush()
                        }
                    } catch (error: Exception) {
                        notifyWeb("onJarvisSpeakerStatus", "El reconocedor no ha podido recibir el audio verificado.")
                    } finally {
                        runOnUiThread { activeSpeechPipeWrite = null }
                    }
                }
            }
        } catch (_: Exception) {
            nativeSpeechActive = false
            notifyWeb("onJarvisNativeSpeechError", "start_failed")
        }
    }

    private inner class JarvisAndroidBridge {
        @JavascriptInterface
        fun getDiagnostics(): String {
            val report = JSONObject()
            val checks = org.json.JSONArray()
            fun add(id: String, label: String, status: String, detail: String) {
                checks.put(JSONObject().apply {
                    put("id", id)
                    put("label", label)
                    put("status", status)
                    put("detail", detail)
                })
            }
            val micGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val speechAvailable = try { SpeechRecognizer.isRecognitionAvailable(this@MainActivity) } catch (_: Exception) { false }
            val accessibility = JarvisAccessibilityService.isRunning()
            val brightness = Settings.System.canWrite(this@MainActivity)
            val profile = speakerEngine.hasProfile()
            val verification = this@MainActivity.isSpeakerVerificationEnabled()
            val audio = getSystemService(AUDIO_SERVICE) as? AudioManager
            val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = connectivity?.activeNetwork
            val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
            val internet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val power = getSystemService(POWER_SERVICE) as? PowerManager
            val assistantSelected = try {
                VoiceInteractionService.isActiveService(
                    this@MainActivity,
                    ComponentName(this@MainActivity, JarvisVoiceInteractionService::class.java)
                )
            } catch (_: Exception) { false }
            add("app", "Aplicación Android", "ok", "JARVIS se está ejecutando en Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ").")
            add("internet", "Conexión a Internet", if (internet) "ok" else "warning", if (internet) "Android informa de una conexión validada." else "No se detecta una conexión validada; compruebe Wi-Fi o datos móviles.")
            add("microphone", "Permiso de micrófono", if (micGranted) "ok" else "warning", if (micGranted) "Permiso concedido." else "Falta conceder el permiso de micrófono.")
            add("recognition", "Reconocimiento de voz Android", if (speechAvailable) "ok" else "error", if (speechAvailable) "Hay un servicio de reconocimiento disponible." else "Android no encuentra un servicio de reconocimiento de voz.")
            add("speaker", "Perfil de voz personal", if (profile) "ok" else "warning", if (profile) "Existe un perfil local cifrado." else "Todavía no hay un perfil de voz registrado.")
            add("verification", "Filtro de voz personal", if (verification && profile) "ok" else "warning", if (verification && profile) "La comprobación de voz está activada." else "La comprobación está desactivada o falta registrar la voz.")
            add("accessibility", "Control de otras aplicaciones", if (accessibility) "ok" else "warning", if (accessibility) "El servicio de accesibilidad está activo." else "El permiso de accesibilidad todavía no está activado.")
            add("brightness", "Control del brillo", if (brightness) "ok" else "warning", if (brightness) "Permiso especial concedido." else "Falta el permiso especial para modificar el brillo.")
            add("assistant", "Asistente digital predeterminado", if (assistantSelected) "ok" else "warning", if (assistantSelected) "JARVIS está seleccionado como asistente del sistema." else "JARVIS todavía no está seleccionado como asistente digital. La app sigue pudiendo utilizarse normalmente.")
            val audioOk = audio != null && audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) > 0
            add("audio", "Control de volumen multimedia", if (audioOk) "ok" else "warning", if (audioOk) "El control del volumen multimedia está disponible." else "No se ha podido consultar el volumen multimedia.")
            add("battery", "Ahorro de energía", if (power?.isPowerSaveMode == true) "warning" else "ok", if (power?.isPowerSaveMode == true) "El ahorro de batería está activo y podría limitar tareas en segundo plano." else "El ahorro de batería no está limitando el dispositivo en este momento.")
            report.put("device", Build.MANUFACTURER + " " + Build.MODEL)
            report.put("android", Build.VERSION.RELEASE)
            report.put("api", Build.VERSION.SDK_INT)
            report.put("checks", checks)
            report.put("timestamp", System.currentTimeMillis())
            return report.toString()
        }

        @JavascriptInterface
        fun startSpeechRecognition() {
            runOnUiThread {
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    pendingNativeSpeechStart = true
                    requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), MICROPHONE_PERMISSION_REQUEST)
                } else {
                    beginSpeechRecognitionWithVerification()
                }
            }
        }

        @JavascriptInterface
        fun enrollSpeakerVoice() {
            runOnUiThread {
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    pendingSpeakerEnrollment = true
                    requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), MICROPHONE_PERMISSION_REQUEST)
                } else {
                    beginSpeakerEnrollment()
                }
            }
        }

        @JavascriptInterface
        fun isSpeakerEnrolled(): Boolean = speakerEngine.hasProfile()

        @JavascriptInterface
        fun isSpeakerVerificationEnabled(): Boolean = this@MainActivity.isSpeakerVerificationEnabled()

        @JavascriptInterface
        fun setSpeakerVerificationEnabled(enabled: Boolean): Boolean =
            this@MainActivity.setSpeakerVerificationEnabled(enabled)

        @JavascriptInterface
        fun stopSpeechRecognition() {
            runOnUiThread {
                pendingNativeSpeechStart = false
                nativeSpeechActive = false
                speakerCaptureCancelled = true
                speechRecognizer?.cancel()
                closeSpeechAudioPipe()
            }
        }

        @JavascriptInterface
        fun openExternalSearch(destination: String, query: String): Boolean {
            val cleanQuery = query.trim().take(240)
            if (cleanQuery.isBlank()) return false
            val encoded = Uri.encode(cleanQuery)
            val url = when (destination) {
                "youtube" -> "https://www.youtube.com/results?search_query=$encoded"
                "maps" -> "https://www.google.com/maps/search/?api=1&query=$encoded"
                "google" -> "https://www.google.com/search?q=$encoded"
                else -> return false
            }
            return try {
                runOnUiThread {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                        Toast.makeText(this@MainActivity, "No se ha podido abrir el destino solicitado.", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun playSpotifyPlaylist(playlistName: String, shuffle: Boolean): Boolean {
            val cleanName = playlistName.trim().take(100)
            if (cleanName.isBlank() || !JarvisAccessibilityService.isRunning()) return false

            // Busca la lista solicitada y solo pulsa coincidencias visibles con el nombre exacto.
            val opened = openSpotifySearch("playlist:$cleanName")
            if (!opened) return false

            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            var searchAttempts = 0
            val findPlaylist = object : Runnable {
                override fun run() {
                    searchAttempts++
                    if (JarvisAccessibilityService.clickVisibleText(cleanName)) {
                        if (!shuffle) {
                            Toast.makeText(this@MainActivity, "Lista «$cleanName» seleccionada.", Toast.LENGTH_SHORT).show()
                            return
                        }
                        handler.postDelayed(object : Runnable {
                            var shuffleAttempts = 0
                            override fun run() {
                                shuffleAttempts++
                                val labels = listOf(
                                    "Shuffle", "Shuffle play", "Play in shuffle",
                                    "Aleatorio", "Reproducir aleatoriamente",
                                    "Reproducir en aleatorio", "Reproducir en modo aleatorio",
                                    "Reproducción aleatoria", "Activar reproducción aleatoria",
                                    "Activar modo aleatorio", "Reproducción en modo aleatorio"
                                )
                                val clicked = labels.any { label ->
                                    JarvisAccessibilityService.clickVisibleText(label)
                                }
                                if (clicked) {
                                    Toast.makeText(this@MainActivity, "Reproducción aleatoria activada.", Toast.LENGTH_SHORT).show()
                                } else if (shuffleAttempts < 12) {
                                    handler.postDelayed(this, 600)
                                } else {
                                    Toast.makeText(this@MainActivity, "He abierto la lista, pero Spotify no ha expuesto el control aleatorio.", Toast.LENGTH_LONG).show()
                                }
                            }
                        }, 1600)
                    } else if (searchAttempts < 20) {
                        handler.postDelayed(this, 500)
                    } else {
                        Toast.makeText(this@MainActivity, "No he encontrado una lista llamada «$cleanName» en los resultados de Spotify.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            handler.postDelayed(findPlaylist, 1800)
            return true
        }

        @JavascriptInterface
        fun openSpotifySearch(query: String): Boolean {
            val cleanQuery = query.trim().take(180)
            if (cleanQuery.isBlank()) return false
            runOnUiThread {
                val encoded = Uri.encode(cleanQuery)
                val spotifyIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("spotify:search:$encoded")
                ).setPackage("com.spotify.music")
                try {
                    startActivity(spotifyIntent)
                } catch (_: Exception) {
                    try {
                        val webIntent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://open.spotify.com/search/$encoded")
                        )
                        startActivity(webIntent)
                    } catch (_: Exception) {
                        Toast.makeText(
                            this@MainActivity,
                            "No he podido abrir Spotify ni su búsqueda web.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            return true
        }

        @JavascriptInterface
        fun adjustMediaVolume(delta: Int): Boolean {
            return try {
                val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val next = (current + delta.coerceIn(-max, max)).coerceIn(0, max)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, AudioManager.FLAG_SHOW_UI)
                true
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun setMediaVolume(percent: Int): Boolean {
            return try {
                val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val level = (max * percent.coerceIn(0, 100) / 100f).toInt().coerceIn(0, max)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, AudioManager.FLAG_SHOW_UI)
                true
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun setScreenBrightness(percent: Int): Boolean {
            if (!Settings.System.canWrite(this@MainActivity)) {
                openBrightnessPermissionSettings()
                return false
            }
            return try {
                val level = (255 * percent.coerceIn(1, 100) / 100f).toInt().coerceIn(1, 255)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, level)
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun canChangeScreenBrightness(): Boolean = Settings.System.canWrite(this@MainActivity)

        @JavascriptInterface
        fun openBrightnessPermissionSettings() {
            runOnUiThread {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:" + packageName))
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No se han podido abrir los permisos de brillo.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun openBluetoothSettings() {
            runOnUiThread {
                try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
        }

        @JavascriptInterface
        fun connectBluetoothDevice(deviceName: String): Boolean {
            val cleanName = deviceName.trim().take(80)
            if (cleanName.isBlank() || !JarvisAccessibilityService.isRunning()) return false
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    val handler = android.os.Handler(android.os.Looper.getMainLooper())
                    var attempts = 0
                    val findAndSelect = object : Runnable {
                        override fun run() {
                            attempts++
                            when (JarvisAccessibilityService.selectBluetoothDevice(cleanName)) {
                                2 -> Toast.makeText(
                                    this@MainActivity,
                                    "$cleanName ya aparece conectado.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                1 -> Toast.makeText(
                                    this@MainActivity,
                                    "He seleccionado $cleanName. Si Android solicita confirmación, acéptela.",
                                    Toast.LENGTH_LONG
                                ).show()
                                else -> if (attempts < 14) {
                                    handler.postDelayed(this, 500)
                                } else {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "No he encontrado $cleanName en los dispositivos Bluetooth visibles.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                    handler.postDelayed(findAndSelect, 1200)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No se han podido abrir los ajustes Bluetooth.", Toast.LENGTH_SHORT).show()
                }
            }
            return true
        }

        @JavascriptInterface
        fun connectWifiNetwork(networkName: String): Boolean {
            val cleanName = networkName.trim().take(80)
            if (cleanName.isBlank() || !JarvisAccessibilityService.isRunning()) return false
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    val handler = android.os.Handler(android.os.Looper.getMainLooper())
                    var attempts = 0
                    val findAndSelect = object : Runnable {
                        override fun run() {
                            attempts++
                            when (JarvisAccessibilityService.selectWifiNetwork(cleanName)) {
                                2 -> Toast.makeText(
                                    this@MainActivity,
                                    "La red $cleanName ya aparece conectada.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                1 -> Toast.makeText(
                                    this@MainActivity,
                                    "He seleccionado la red $cleanName. Si solicita contraseña o confirmación, introdúzcala.",
                                    Toast.LENGTH_LONG
                                ).show()
                                else -> if (attempts < 16) {
                                    handler.postDelayed(this, 500)
                                } else {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "No he encontrado la red $cleanName en la lista Wi-Fi.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                    handler.postDelayed(findAndSelect, 1200)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No se han podido abrir los ajustes Wi-Fi.", Toast.LENGTH_SHORT).show()
                }
            }
            return true
        }

        @JavascriptInterface
        fun openInternetSettings() {
            runOnUiThread {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startActivity(Intent(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
                    } else {
                        startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    }
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun openQuickSettings(): Boolean =
            JarvisAccessibilityService.openQuickSettings()

        @JavascriptInterface
        fun isAccessibilityServiceEnabled(): Boolean =
            JarvisAccessibilityService.isRunning()

        @JavascriptInterface
        fun openAccessibilitySettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No se han podido abrir los ajustes de accesibilidad.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun accessibilityClickText(label: String): Boolean =
            JarvisAccessibilityService.clickVisibleText(label.trim().take(100))

        @JavascriptInterface
        fun accessibilitySetFocusedText(value: String): Boolean =
            JarvisAccessibilityService.setFocusedField(value.take(2000))

        @JavascriptInterface
        fun accessibilityScroll(forward: Boolean): Boolean =
            JarvisAccessibilityService.scroll(forward)

        @JavascriptInterface
        fun accessibilityGoBack(): Boolean =
            JarvisAccessibilityService.goBack()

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
                if (granted) beginSpeechRecognitionWithVerification()
                else notifyWeb("onJarvisNativeSpeechError", "permission_denied")
            }
            if (pendingSpeakerEnrollment) {
                pendingSpeakerEnrollment = false
                if (granted) beginSpeakerEnrollment()
                else notifyWeb("onJarvisSpeakerStatus", "Permiso de micrófono denegado.")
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
        speakerCaptureCancelled = true
        closeSpeechAudioPipe()
        speakerExecutor.shutdownNow()
        if (::speakerEngine.isInitialized) speakerEngine.close()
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
