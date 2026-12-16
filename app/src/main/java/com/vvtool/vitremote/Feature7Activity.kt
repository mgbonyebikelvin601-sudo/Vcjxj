package com.vvtool.vitremote

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/** Transparent, Kita-owned full-screen website activity for Admin-configured Feature 7 tasks. */
class Feature7Activity : Activity() {
    companion object {
        @Volatile var active: Feature7Activity? = null
        fun closeFromAccessibility() { active?.runOnUiThread { active?.finishTask("Configured close phrase matched") } }
        fun closeFromAdmin() { active?.runOnUiThread { active?.finishTask("Closed by Admin command") } }
    }
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private var previousPackage = ""
    private var taskName = "Feature 7 website"

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        active = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        val url = intent.getStringExtra("url").orEmpty()
        previousPackage = intent.getStringExtra("previousPackage").orEmpty()
        taskName = intent.getStringExtra("taskName") ?: taskName
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(12, 8, 12, 8); setBackgroundColor(Color.rgb(18, 32, 50)) }
        header.addView(TextView(this).apply { text = "Kita · $taskName"; setTextColor(Color.WHITE); textSize = 14f }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply { text = "Close"; setOnClickListener { finishTask("Closed by user") } })
        root.addView(header)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(progress, LinearLayout.LayoutParams(-1, 4))
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.databaseEnabled = true
        web.settings.loadsImagesAutomatically = true
        web.settings.javaScriptCanOpenWindowsAutomatically = false
        web.settings.setSupportMultipleWindows(false)
        web.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        CookieManager.getInstance().setAcceptCookie(true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { progress.progress = 100 }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) { progress.progress = newProgress }
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (url.startsWith("https://") || url.startsWith("http://")) web.loadUrl(url) else { Toast.makeText(this, "Feature 7 URL is invalid", Toast.LENGTH_LONG).show(); finish() }
    }

    fun finishTask(reason: String) {
        if (isFinishing) return
        try { RemoteService.instance?.reportFeature7Status(intent.getStringExtra("taskId").orEmpty(), "completed", reason) } catch (_: Exception) {}
        val launch = previousPackage.takeIf { it.isNotBlank() && it != packageName }?.let { packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) { launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED); startActivity(launch) }
        finish()
    }
    override fun onBackPressed() { finishTask("Closed with Back") }
    override fun onDestroy() { if (::web.isInitialized) { web.stopLoading(); web.loadUrl("about:blank"); web.removeAllViews(); web.destroy() }; if (active === this) active = null; super.onDestroy() }
}
