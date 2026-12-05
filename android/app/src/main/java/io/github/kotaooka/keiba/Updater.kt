package io.github.kotaooka.keiba

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class Updater(private val context: Context) {

    companion object {
        private const val BASE = "https://github.com/kotaooka/keiba-scraper/releases/download/android-latest/"
        const val VERSION_URL = BASE + "version.json"
        const val APK_URL = BASE + "keiba-collector.apk"
        const val RELEASE_PAGE = "https://github.com/kotaooka/keiba-scraper/releases/tag/android-latest"
    }

    fun currentInfo(): JSONObject = JSONObject()
        .put("versionCode", BuildConfig.VERSION_CODE)
        .put("versionName", BuildConfig.VERSION_NAME)
        .put("commit", BuildConfig.COMMIT)
        .put("builtAt", BuildConfig.BUILT_AT)

    suspend fun fetchLatest(): JSONObject = withContext(Dispatchers.IO) {
        val conn = URL(VERSION_URL + "?t=" + System.currentTimeMillis()).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.instanceFollowRedirects = true
        try {
            if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
            JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings() {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    suspend fun downloadAndInstall(versionName: String, progress: (Int) -> Unit) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.listFiles()
            ?.filter { it.name.endsWith(".apk") }?.forEach { it.delete() }

        val req = DownloadManager.Request(Uri.parse(APK_URL + "?t=" + System.currentTimeMillis()))
            .setTitle("地方競馬データ収集 v$versionName")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "keiba-collector-$versionName.apk")
        val id = dm.enqueue(req)

        try {
            while (true) {
                delay(400)
                dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                    if (!c.moveToFirst()) throw IllegalStateException("ダウンロードが見つかりません")
                    val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    if (total > 0) progress((done * 100 / total).toInt())
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            progress(100)
                            val uri = dm.getUriForDownloadedFile(id) ?: throw IllegalStateException("ファイルを開けません")
                            context.startActivity(Intent(Intent.ACTION_VIEW)
                                .setDataAndType(uri, "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                            return
                        }
                        DownloadManager.STATUS_FAILED -> {
                            val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            throw IllegalStateException("ダウンロードに失敗しました（理由コード $reason）")
                        }
                        else -> Unit
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            dm.remove(id)
            throw e
        }
    }
}
