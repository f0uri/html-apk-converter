package com.f0uri.htmlapk

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var builtApk: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
        }
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val intent = params.createIntent()
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, 42); true
                } catch (e: Exception) { fileCallback = null; false }
            }
        }
        web.addJavascriptInterface(Bridge(), "AndroidBridge")
        setContentView(web)
        web.loadUrl("file:///android_asset/ui.html")
        checkUpdate()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) {
            val uris = if (resultCode == RESULT_OK && data?.data != null) arrayOf(data.data!!) else null
            fileCallback?.onReceiveValue(uris)
            fileCallback = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.__back && window.__back()") { }
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    inner class Bridge {
        @JavascriptInterface
        fun build(json: String) {
            thread {
                try {
                    val req = JSONObject(json)
                    val apk = ApkBuilder.build(this@MainActivity, req) { i ->
                        js("window.onBuildStep && window.onBuildStep($i,'done')")
                    }
                    builtApk = apk
                    js("window.onBuildDone && window.onBuildDone(${JSONObject.quote(apk.name)})")
                } catch (e: Exception) {
                    js("window.onBuildError && window.onBuildError(${JSONObject.quote(e.message ?: "خطأ")})")
                }
            }
        }

        @JavascriptInterface
        fun install() {
            val apk = builtApk ?: return
            runOnUiThread {
                val uri = FileProvider.getUriForFile(this@MainActivity, "com.f0uri.htmlapk.files", apk)
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }

        @JavascriptInterface
        fun share() {
            val apk = builtApk ?: return
            runOnUiThread {
                val uri = FileProvider.getUriForFile(this@MainActivity, "com.f0uri.htmlapk.files", apk)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "application/vnd.android.package-archive"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, apk.name))
            }
        }
    }

    private fun checkUpdate() {
        thread {
            try {
                val text = URL("https://raw.githubusercontent.com/f0uri/html-apk-converter/main/version.json")
                    .openStream().bufferedReader().readText()
                val json = JSONObject(text)
                @Suppress("DEPRECATION")
                val installed = packageManager.getPackageInfo(packageName, 0).versionCode
                if (json.optInt("versionCode", 0) > installed) {
                    val apkUrl = json.optString("apkUrl")
                    val version = json.optString("version")
                    runOnUiThread {
                        AlertDialog.Builder(this)
                            .setTitle("تحديث متاح")
                            .setMessage("الإصدار $version متاح الآن.")
                            .setPositiveButton("تحديث") { _, _ -> downloadUpdate(apkUrl) }
                            .setNegativeButton("لاحقاً", null)
                            .show()
                    }
                }
            } catch (e: Exception) { /* offline: stay silent */ }
        }
    }

    private fun downloadUpdate(apkUrl: String) {
        thread {
            try {
                val file = File(cacheDir, "update.apk")
                URL(apkUrl).openStream().use { input -> file.outputStream().use { input.copyTo(it) } }
                builtApk = file
                runOnUiThread {
                    val uri = FileProvider.getUriForFile(this, "com.f0uri.htmlapk.files", file)
                    startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            } catch (e: Exception) { }
        }
    }
}
