package com.example.weblauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.provider.Settings
import android.util.Base64
import android.webkit.*
import android.widget.EditText
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        WebView.setWebContentsDebuggingEnabled(true)

        web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        setContentView(web)

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)      // target="_blank" / window.open
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = client
        web.webChromeClient = chrome
        web.setDownloadListener { url, ua, cd, mime, _ -> download(url, ua, cd, mime) }
        web.loadUrl(BuildConfig.HOME_URL)
        askNotifPermission()
        scheduleJob()
        startWatch()
        if (intent.getBooleanExtra("stop_ring", false)) Ringer.stop(this)
        handleLink(intent.getStringExtra("link"))
    }

    private fun startWatch() {
        try {
            val i = Intent(this, WatchService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        } catch (e: Exception) { }
    }

    private fun askNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    // background check for new notifications (~every 15 min)
    private fun scheduleJob() {
        try {
            val js = getSystemService(JOB_SCHEDULER_SERVICE) as JobScheduler
            if (js.allPendingJobs.none { it.id == 1 }) {
                js.schedule(JobInfo.Builder(1, ComponentName(this, PollJob::class.java))
                    .setPeriodic(15 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true).build())
            }
        } catch (e: Exception) { }
    }

    // tapping a notification: "app:com.pkg" opens an app, anything else opens as a page
    private fun handleLink(link: String?) {
        if (link.isNullOrBlank()) return
        if (link.startsWith("app:")) {
            val i = packageManager.getLaunchIntentForPackage(link.removePrefix("app:"))
            if (i != null) startActivity(i)
        } else open(link)
    }

    /** Open any URL: web pages stay inside, everything else goes to Android. */
    private fun open(url: String) {
        val u = Uri.parse(url)
        when (u.scheme) {
            "http", "https", "file", "about", "data", "javascript", "blob" -> web.loadUrl(url)
            "intent" -> {
                var fallback: String? = null
                try {
                    val i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    fallback = i.getStringExtra("browser_fallback_url")
                    startActivity(i)
                } catch (e: Exception) {
                    fallback?.let { web.loadUrl(it) }
                }
            }
            else -> try { startActivity(Intent(Intent.ACTION_VIEW, u)) }   // tel:, mailto:, market:, whatsapp:, ...
            catch (e: Exception) { Toast.makeText(this, "Can't open link", Toast.LENGTH_SHORT).show() }
        }
    }

    private val client = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
            val s = r.url.scheme
            if (s == "http" || s == "https" || s == "file" || s == "about" || s == "data" || s == "blob") return false
            open(r.url.toString()); return true
        }

        override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
            if (!r.isForMainFrame) return
            val failing = JSONObject.quote(r.url.toString())
            v.loadDataWithBaseURL(null,
                "<meta name=viewport content='width=device-width,initial-scale=1'>" +
                "<body style='background:#111;color:#eee;font-family:sans-serif;text-align:center;padding-top:25vh'>" +
                "<h2>Can't load page</h2><p style='opacity:.6'>${e.description}</p>" +
                "<script>function r(){location.href=$failing}</script>" +
                "<button onclick='r()' style='font-size:18px;padding:12px 28px;border-radius:12px;border:0'>Retry</button></body>",
                "text/html", "utf-8", null)
        }
    }

    private val chrome = object : WebChromeClient() {
        // target="_blank" and window.open() -> load in the same WebView
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            val temp = WebView(this@MainActivity)
            temp.webViewClient = object : WebViewClient() {
                private fun forward(v: WebView, url: String) {
                    if (url.isBlank() || url == "about:blank") return
                    open(url); v.stopLoading(); v.post { v.destroy() }
                }
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    forward(v, r.url.toString()); return true
                }
                override fun onPageStarted(v: WebView, url: String, f: Bitmap?) = forward(v, url)
            }
            (resultMsg.obj as WebView.WebViewTransport).webView = temp
            resultMsg.sendToTarget()
            return true
        }

        // alert() / confirm() / prompt() so buttons using them work
        override fun onJsAlert(v: WebView, url: String, msg: String, r: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity).setMessage(msg)
                .setPositiveButton("OK") { _, _ -> r.confirm() }
                .setOnCancelListener { r.cancel() }.show()
            return true
        }
        override fun onJsConfirm(v: WebView, url: String, msg: String, r: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity).setMessage(msg)
                .setPositiveButton("OK") { _, _ -> r.confirm() }
                .setNegativeButton("Cancel") { _, _ -> r.cancel() }
                .setOnCancelListener { r.cancel() }.show()
            return true
        }
        override fun onJsPrompt(v: WebView, url: String, msg: String, def: String?, r: JsPromptResult): Boolean {
            val input = EditText(this@MainActivity).apply { setText(def) }
            AlertDialog.Builder(this@MainActivity).setMessage(msg).setView(input)
                .setPositiveButton("OK") { _, _ -> r.confirm(input.text.toString()) }
                .setNegativeButton("Cancel") { _, _ -> r.cancel() }
                .setOnCancelListener { r.cancel() }.show()
            return true
        }

        // <input type="file">
        override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = cb
            return try { startActivityForResult(p.createIntent(), 1); true }
            catch (e: Exception) { fileCallback = null; false }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == 1) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data))
            fileCallback = null
        } else super.onActivityResult(req, res, data)
    }

    private fun download(url: String, ua: String, cd: String, mime: String) {
        if (!url.startsWith("http")) {
            Toast.makeText(this, "Download not supported for this link", Toast.LENGTH_SHORT).show(); return
        }
        try {
            val req = DownloadManager.Request(Uri.parse(url))
                .setMimeType(mime)
                .addRequestHeader("User-Agent", ua)
                .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, URLUtil.guessFileName(url, cd, mime))
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            Toast.makeText(this, "Downloading…", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Download failed", Toast.LENGTH_SHORT).show()
        }
    }

    /** Functions your HTML can call as  Android.something()  */
    inner class Bridge {
        @JavascriptInterface fun getApps(): String {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val arr = JSONArray()
            pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .sortedBy { it.loadLabel(pm).toString().lowercase() }
                .forEach {
                    arr.put(JSONObject()
                        .put("name", it.loadLabel(pm).toString())
                        .put("package", it.activityInfo.packageName))
                }
            return arr.toString()
        }

        @JavascriptInterface fun getIcon(pkg: String): String = try {
            val d = packageManager.getApplicationIcon(pkg)
            val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 96, 96); d.draw(Canvas(bmp))
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) { "" }

        @JavascriptInterface fun openApp(pkg: String): Boolean {
            val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
            runOnUiThread { startActivity(i) }
            return true
        }
        @JavascriptInterface fun openUrl(url: String) = runOnUiThread { open(url) }
        @JavascriptInterface fun pollNotifications() { Thread { try { Notifier.poll(applicationContext); Notifier.checkCommands(applicationContext) } catch (e: Exception) { } }.start() }
        @JavascriptInterface fun deviceId(): String = Notifier.deviceId(applicationContext)
        @JavascriptInterface fun deviceModel(): String = Build.MODEL
        @JavascriptInterface fun isRinging(): Boolean = Ringer.ringing
        @JavascriptInterface fun stopRing() { Ringer.stop(applicationContext) }
        @JavascriptInterface fun battery(): String {
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).toString() + "," + (if (bm.isCharging) "1" else "0")
        }
        @JavascriptInterface fun openSettings() = runOnUiThread { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        @JavascriptInterface fun toast(msg: String) = runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("stop_ring", false)) Ringer.stop(this)
        handleLink(intent.getStringExtra("link"))
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            web.evaluateJavascript("window.dispatchEvent(new Event('homepressed'))", null)
            if (web.url != BuildConfig.HOME_URL) web.loadUrl(BuildConfig.HOME_URL)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onPause() { web.onPause(); super.onPause() }
}
