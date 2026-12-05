package io.github.kotaooka.keiba

import android.annotation.SuppressLint
import android.app.Activity
import android.Manifest
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import java.io.File

class MainActivity : Activity() {

    private val scope: CoroutineScope = MainScope()
    private var job: Job? = null
    private var jobKind = ""

    private lateinit var ui: WebView
    private lateinit var work: WebView
    private lateinit var scraper: Scraper
    private lateinit var updater: Updater
    private var updateJob: Job? = null
    private var debug = false
    private var uiDark: Boolean? = null
    private var pendingOpen: String? = null
    private var pageReady = false
    private val pendingJs = mutableListOf<String>()
    private val pendingExportFile get() = File(filesDir, "pending_export.json")

    companion object {
        private const val REQ_EXPORT = 21
        private const val REQ_IMPORT = 22
        private const val MAX_IMPORT = 20 * 1024 * 1024
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        work = WebView(this)
        ui = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.textZoom = Math.round(resources.configuration.fontScale * 100).coerceIn(Config.TEXT_ZOOM_MIN, Config.TEXT_ZOOM_MAX)
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            setBackgroundColor(Color.TRANSPARENT)
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    pageReady = true
                    pendingJs.forEach { view.evaluateJavascript(it, null) }
                    pendingJs.clear()
                    applyTheme()
                    deliverPendingOpen()
                }

                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    recreate()
                    return true
                }
            }
            addJavascriptInterface(Bridge(), "Android")
        }
        val root = FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(work, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(ui, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        setContentView(root)
        applySystemBars()
        updater = Updater(this)

        val ks = assets.open("scraper.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        scraper = Scraper(work, ks,
            log = { line -> js("App.onLog(${JSONObject.quote(line)})") },
            step = { key, s, detail -> js("App.onStep(${JSONObject.quote(key)},${JSONObject.quote(s)},${JSONObject.quote(detail)})") })

        Notifier.ensureChannels(this)
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) readOpenIntent(intent)
        ui.loadUrl("file:///android_asset/ui.html")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readOpenIntent(intent)
        deliverPendingOpen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && pageReady) js("App.onFocus && App.onFocus()")
    }

    override fun onResume() {
        super.onResume()
        Reservations.rescheduleAll(this)
        ResultChecks.rescheduleAll(this)
        PreChecks.rescheduleAll(this)
        if (pageReady) js("App.onResume()")
    }

    private fun readOpenIntent(i: Intent?) {
        val type = i?.getStringExtra("open_type") ?: return
        val r = i.getStringExtra("reservation") ?: return
        pendingOpen = runCatching { JSONObject().put("type", type).put("r", JSONObject(r)).toString() }.getOrNull()
        i.removeExtra("open_type")
    }

    private fun deliverPendingOpen() {
        val p = pendingOpen ?: return
        if (!pageReady) return
        pendingOpen = null
        js("App.onResume(); App.openFromNotification($p)")
    }

    @Deprecated("書き出し先の選択（保存先の画面）から戻ったとき")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMPORT) {
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) { js("App.onImported(null, '')"); return }
            scope.launch {
                val script = withContext(Dispatchers.IO) {
                    try {
                        val bytes = contentResolver.openInputStream(uri)?.use { s ->
                            val b = s.readNBytesCompat(MAX_IMPORT + 1)
                            b
                        } ?: ByteArray(0)
                        if (bytes.size > MAX_IMPORT) "App.onImported(null, ${JSONObject.quote("ファイルが大きすぎます")})"
                        else "App.onImported(${JSONObject.quote(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"))}, null)"
                    } catch (e: Exception) {
                        "App.onImported(null, ${JSONObject.quote(e.message ?: "")})"
                    }
                }
                js(script)
            }
            return
        }
        if (requestCode != REQ_EXPORT) return
        val f = pendingExportFile
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || !f.exists()) { f.delete(); js("App.onExported(false, '')"); return }
        scope.launch {
            val script = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
                    "App.onExported(true, '')"
                } catch (e: Exception) {
                    "App.onExported(false, ${JSONObject.quote(e.message ?: "")})"
                } finally {
                    f.delete()
                }
            }
            js(script)
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    override fun onDestroy() {
        scope.cancel()
        ui.destroy()
        work.destroy()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyTheme()
        applySystemBars()
    }

    @Deprecated("戻る操作は UI 側で判断する")
    override fun onBackPressed() {
        ui.evaluateJavascript("App.back()") { handled ->
            if (handled != "true") {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    private fun isDark(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun applyTheme() = js("App.setSystemDark(${isDark()})")

    @Suppress("DEPRECATION")
    private fun applySystemBars() {
        val dark = uiDark ?: isDark()
        val bg = if (dark) Color.parseColor("#12100e") else Color.parseColor("#f2ebdf")
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.setBackgroundColor(bg)
        var flags = window.decorView.systemUiVisibility
        flags = if (dark) flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() else flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags = if (dark) flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv() else flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
    }

    private fun js(script: String) {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (pageReady) ui.evaluateJavascript(script, null) else pendingJs.add(script)
        }
    }

    private fun setBusy(busy: Boolean) {
        if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun applyDebug() {
        val h = resources.displayMetrics.heightPixels
        ui.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, if (debug) h / 2 else MATCH_PARENT, Gravity.TOP)
        work.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, if (debug) h / 2 else MATCH_PARENT,
            if (debug) Gravity.BOTTOM else Gravity.TOP)
    }


    inner class Bridge {
        @JavascriptInterface
        fun loadRaceList(date: String, patMonth: String) = runOnUiThread {
            val prev = job
            prev?.cancel()
            jobKind = "list"
            job = scope.launch {
                prev?.cancelAndJoin()
                val locked = withTimeoutOrNull(90_000L) { CollectLock.mutex.lock(); true } ?: false
                if (!locked) { js("App.onRaceList(null)"); return@launch }
                try {
                    val list = try { scraper.fetchRaceList(date) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                    js("App.onRaceList(${list ?: "null"})")
                    if (patMonth.isNotEmpty()) {
                        val cal = try { scraper.fetchPatCalendar(patMonth) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                        js("App.onPatCalendar(${JSONObject.quote(patMonth)}, ${cal ?: "null"})")
                    }
                } finally {
                    CollectLock.mutex.unlock()
                }
            }
        }

        @JavascriptInterface
        fun collect(keibajo: String, date: String, raceNo: Int, lastStarted: Int) = runOnUiThread {
            val prev = job
            prev?.cancel()
            jobKind = "collect"
            job = scope.launch {
                val me = coroutineContext[Job]
                prev?.cancelAndJoin()
                if (!CollectLock.mutex.tryLock()) {
                    js("App.onResult(null, ${JSONObject.quote("自動収集の実行中です。終わってからもう一度試してください。")})")
                    return@launch
                }
                setBusy(true)
                try {
                    val out = scraper.collectRace(keibajo, date, raceNo, lastStarted)
                    if (out.json != null) {
                        js("App.onResult(${out.json})")
                    } else {
                        js("App.onResult(null, ${JSONObject.quote(out.error ?: "")})")
                    }
                } catch (e: CancellationException) {
                    if (job === me) js("App.onResult(null, 'cancel')")
                    throw e
                } catch (e: Exception) {
                    ErrorLog.add(this@MainActivity, "収集：$keibajo ${raceNo}R", e)
                    js("App.onResult(null, ${JSONObject.quote("エラー: ${e.message}")})")
                } finally {
                    CollectLock.mutex.unlock()
                    setBusy(false)
                }
            }
        }

        @JavascriptInterface
        fun cancel() = runOnUiThread { job?.cancel() }


        @JavascriptInterface
        fun clipStamp(): Long {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            return cm.primaryClipDescription?.timestamp ?: -1L
        }

        @JavascriptInterface
        fun readClipboard(): String {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: return ""
            if (clip.itemCount == 0) return ""
            return clip.getItemAt(0).coerceToText(this@MainActivity)?.toString() ?: ""
        }

        @JavascriptInterface
        fun fetchResults(idsJson: String) = runOnUiThread {
            val prev = job
            if (prev?.isActive == true && jobKind != "list") { js("App.onResultsDone('busy')"); return@runOnUiThread }
            val ids = runCatching { org.json.JSONArray(idsJson) }.getOrNull() ?: org.json.JSONArray()
            jobKind = "results"
            job = scope.launch {
                try { prev?.join() } catch (e: CancellationException) { js("App.onResultsDone('cancel')"); throw e }
                if (!CollectLock.mutex.tryLock()) { js("App.onResultsDone('busy')"); return@launch }
                setBusy(true)
                try {
                    for (i in 0 until ids.length()) {
                        val id = ids.getString(i)
                        val res = try { scraper.fetchResult(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                        js("App.onRaceResult(${JSONObject.quote(id)}, ${res ?: "null"})")
                    }
                    js("App.onResultsDone(null)")
                } catch (e: CancellationException) {
                    js("App.onResultsDone('cancel')")
                    throw e
                } finally {
                    CollectLock.mutex.unlock()
                    setBusy(false)
                }
            }
        }

        @JavascriptInterface
        fun scheduleResultCheck(json: String): String = try {
            ResultChecks.set(this@MainActivity, JSONObject(json))
            JSONObject().put("ok", true).put("exact", Reservations.exactAllowed(this@MainActivity)).toString()
        } catch (e: Exception) {
            ErrorLog.add(this@MainActivity, "結果の自動取得の予約", e)
            JSONObject().put("ok", false).toString()
        }

        @JavascriptInterface
        fun cancelResultCheck(key: String) {
            ResultChecks.remove(this@MainActivity, key)
            PreChecks.remove(this@MainActivity, key)
        }

        @JavascriptInterface
        fun schedulePreCheck(json: String): Boolean = runCatching { PreChecks.set(this@MainActivity, JSONObject(json)) }
            .onFailure { ErrorLog.add(this@MainActivity, "締切前の確認の予約", it) }.getOrDefault(false)

        @JavascriptInterface
        fun errorLog(): String = ErrorLog.read(this@MainActivity)

        @JavascriptInterface
        fun clearErrorLog() = ErrorLog.clear(this@MainActivity)

        @JavascriptInterface
        fun testNotify() {
            val r = JSONObject().put("key", "test|動作確認|0").put("date", Jst.format("yyyyMMdd")).put("venue", "").put("no", 0)
            Notifier.post(this@MainActivity, "test".hashCode(), "動作確認", "通知が出ています。下のボタンも押して確かめてください",
                Notifier.openIntent(this@MainActivity, "open", r),
                listOf("AI へ送る" to Notifier.openIntent(this@MainActivity, "send", r), "即PAT を開く" to Notifier.patIntent(this@MainActivity)))
        }

        @JavascriptInterface
        fun cancelPreCheck(key: String) = PreChecks.remove(this@MainActivity, key)

        @JavascriptInterface
        fun autoBackup(json: String, name: String) {
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { Backup.write(this@MainActivity, json, name) } }
                r.exceptionOrNull()?.let { ErrorLog.add(this@MainActivity, "自動バックアップ", it) }
                js("App.onAutoBackup(${r.isSuccess}, ${JSONObject.quote(r.getOrElse { it.message ?: "エラー" })})")
            }
        }

        @JavascriptInterface
        fun takeRaceResults(): String = RaceResults.take(this@MainActivity)

        @JavascriptInterface
        fun importRecords() = runOnUiThread {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_IMPORT)
        }

        @JavascriptInterface
        fun exportRecords(json: String, fileName: String) = runOnUiThread {
            pendingExportFile.writeText(json)
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, fileName)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_EXPORT)
        }

        @JavascriptInterface
        fun copy(text: String) = runOnUiThread { copyText(text) }

        @JavascriptInterface
        fun share(text: String, choose: Boolean) = runOnUiThread {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val target = ShareTarget.get(this@MainActivity)
            if (!choose && target != null) {
                try {
                    startActivity(Intent(send).setComponent(target))
                    return@runOnUiThread
                } catch (e: ActivityNotFoundException) {
                } catch (e: SecurityException) {
                }
            }
            val chosen = PendingIntent.getBroadcast(this@MainActivity, 0,
                Intent(this@MainActivity, ShareChosenReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            startActivity(Intent.createChooser(send, "AI アプリへ送る（選んだアプリを次から使います）", chosen.intentSender))
        }

        @JavascriptInterface
        fun shareTarget(): String = ShareTarget.label(this@MainActivity)


        @JavascriptInterface
        fun getReservations(): String = org.json.JSONArray(Reservations.list(this@MainActivity)).toString()

        @JavascriptInterface
        fun setReservation(json: String): String {
            return try {
                Reservations.set(this@MainActivity, JSONObject(json))
                JSONObject().put("ok", true).put("exact", Reservations.exactAllowed(this@MainActivity))
                    .put("notif", Notifier.allowed(this@MainActivity)).toString()
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message).toString()
            }
        }

        @JavascriptInterface
        fun removeReservation(key: String) = Reservations.remove(this@MainActivity, key)

        @JavascriptInterface
        fun takeBackgroundResults(): String = BackgroundResults.take(this@MainActivity)

        @JavascriptInterface
        fun exactAlarmAllowed(): Boolean = Reservations.exactAllowed(this@MainActivity)

        @JavascriptInterface
        fun openExactAlarmSettings() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName")))
            }
        }

        @JavascriptInterface
        fun notificationsAllowed(): Boolean = Notifier.allowed(this@MainActivity)

        @JavascriptInterface
        fun requestNotifications() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        @JavascriptInterface
        fun setBarsDark(dark: Boolean) = runOnUiThread {
            uiDark = dark
            applySystemBars()
        }


        @JavascriptInterface
        fun appInfo(): String = updater.currentInfo().toString()

        @JavascriptInterface
        fun checkUpdate() = runOnUiThread {
            scope.launch {
                try {
                    val latest = updater.fetchLatest()
                    js("App.onUpdateInfo($latest, null)")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    js("App.onUpdateInfo(null, ${JSONObject.quote(e.message ?: e.javaClass.simpleName)})")
                }
            }
        }

        @JavascriptInterface
        fun installUpdate(versionName: String) = runOnUiThread {
            if (updateJob?.isActive == true) return@runOnUiThread
            if (!updater.canInstall()) {
                updater.openInstallPermissionSettings()
                js("App.onUpdateState('permission', '')")
                return@runOnUiThread
            }
            updateJob = scope.launch {
                try {
                    js("App.onUpdateState('download', '0')")
                    updater.downloadAndInstall(versionName) { pct -> js("App.onUpdateState('download', '$pct')") }
                    js("App.onUpdateState('install', '')")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    js("App.onUpdateState('error', ${JSONObject.quote(e.message ?: e.javaClass.simpleName)})")
                }
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) = runOnUiThread {
            val uri = android.net.Uri.parse(url)
            if (uri.scheme != "https") return@runOnUiThread
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (e: ActivityNotFoundException) {
                android.widget.Toast.makeText(this@MainActivity, "ブラウザが見つかりません", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun openLive(track: String) = runOnUiThread { LiveActivity.start(this@MainActivity, track) }

        @JavascriptInterface
        fun setDebug(on: Boolean) = runOnUiThread {
            debug = on
            applyDebug()
        }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("地方競馬データ収集", text))
    }
}
