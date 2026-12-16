package com.jarvis.assistant

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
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
    private val trustedHost = "pablogutiiii.github.io"
    private val webAppUrl = "https://pablogutiiii.github.io/JARVIS/"

    companion object {
        private const val CONTACT_PICK_REQUEST = 4102
        private const val MICROPHONE_PERMISSION_REQUEST = 4103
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
        if (savedInstanceState == null) {
            webView.loadUrl(webAppUrl)
        } else {
            webView.restoreState(savedInstanceState)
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

    private inner class JarvisAndroidBridge {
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
            val request = pendingWebPermissionRequest
            pendingWebPermissionRequest = null
            if (request != null) {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                } else {
                    request.deny()
                    Toast.makeText(this, "El micrófono no está autorizado.", Toast.LENGTH_SHORT).show()
                }
            }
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
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.removeJavascriptInterface("JarvisAndroid")
            webView.destroy()
        }
        super.onDestroy()
    }
}
