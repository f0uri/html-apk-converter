package com.htmlapk.generated

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        var mode = "html"; var url = ""
        try {
            val cfg = JSONObject(assets.open("config.json").bufferedReader().readText())
            mode = cfg.optString("mode", "html"); url = cfg.optString("url", "")
            requestedOrientation = when (cfg.optString("orientation")) {
                "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            if (cfg.optBoolean("keepOn")) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (cfg.optBoolean("fullscreen")) {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
            web = WebView(this)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                loadWithOverviewMode = true
                useWideViewPort = true
                setSupportZoom(!cfg.optBoolean("noZoom", true))
                builtInZoomControls = !cfg.optBoolean("noZoom", true)
                displayZoomControls = false
            }
        } catch (e: Exception) {
            web = WebView(this); web.settings.javaScriptEnabled = true; web.settings.domStorageEnabled = true
        }
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        setContentView(web)
        if (mode == "url" && url.isNotBlank()) web.loadUrl(url)
        else web.loadUrl("file:///android_asset/index.html")
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
}
