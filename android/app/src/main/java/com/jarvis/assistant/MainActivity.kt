package com.jarvis.assistant

import android.app.Activity
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private val trustedHost = "pablogutiiii.github.io"
    private val webAppUrl = "https://pablogutiiii.github.io/JARVIS/"

    private val contactPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val contactUri: Uri? = result.data?.data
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
            webChromeClient = WebChromeClient()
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
        fun pickContact() {
            runOnUiThread {
                val intent = Intent(
                    Intent.ACTION_PICK,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                )
                contactPicker.launch(intent)
            }
        }

        @JavascriptInterface
        fun launchApplication(packageName: String): Boolean {
            if (!packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) {
                return false
            }
            return try {
                runOnUiThread {
                    val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
                    if (launchIntent != null) {
                        startActivity(launchIntent)
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "No encuentro esa aplicación.",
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
}
