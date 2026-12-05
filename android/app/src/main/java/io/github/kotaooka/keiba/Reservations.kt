package io.github.kotaooka.keiba

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object Reservations {
    private const val PREFS = "reservations"
    private const val KEY_LIST = "list"

    val NOTIFY_BEFORE = mapOf("weight" to 110, "m20" to 20, "m5" to 5)
    private val NOTIFY_TITLE = mapOf("weight" to "馬体重の発表ごろです", "m20" to "発走20分前です", "m5" to "発走5分前です")

    fun list(ctx: Context): List<JSONObject> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun save(ctx: Context, items: List<JSONObject>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LIST, JSONArray(items).toString()).apply()
    }

    fun get(ctx: Context, key: String): JSONObject? = list(ctx).firstOrNull { it.optString("key") == key }

    @Synchronized
    fun set(ctx: Context, r: JSONObject) {
        val key = r.getString("key")
        cancelAlarms(ctx, key)
        val keep = prunedList(ctx).filter { it.optString("key") != key } + r
        save(ctx, keep)
        schedule(ctx, r)
    }

    @Synchronized
    fun remove(ctx: Context, key: String) {
        cancelAlarms(ctx, key)
        save(ctx, prunedList(ctx).filter { it.optString("key") != key })
    }

    @Synchronized
    fun rescheduleAll(ctx: Context) {
        val items = prunedList(ctx)
        save(ctx, items)
        items.forEach { schedule(ctx, it) }
    }

    private fun prunedList(ctx: Context): List<JSONObject> {
        val limit = System.currentTimeMillis() - 3600_000L
        return list(ctx).filter { it.optLong("start") > limit }
    }

    fun exactAllowed(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
    }

    private fun schedule(ctx: Context, r: JSONObject) {
        val start = r.getLong("start")
        val now = System.currentTimeMillis()
        val notify = r.optJSONArray("notify") ?: JSONArray()
        for (i in 0 until notify.length()) {
            val kind = notify.getString(i)
            val before = NOTIFY_BEFORE[kind] ?: continue
            val at = start - before * 60_000L
            if (at > now) setAlarm(ctx, r, kind, at, exact = exactAllowed(ctx))
        }
        val auto = r.optInt("auto", 0)
        if (auto > 0) {
            val at = start - auto * 60_000L
            if (at > now) setAlarm(ctx, r, "collect", at, exact = exactAllowed(ctx))
        }
    }

    private fun alarmIntent(ctx: Context, key: String, kind: String, r: JSONObject?, exact: Boolean): PendingIntent {
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            action = "io.github.kotaooka.keiba.ALARM"
            putExtra("key", key)
            putExtra("kind", kind)
            putExtra("exact", exact)
            if (r != null) putExtra("reservation", r.toString())
        }
        return PendingIntent.getBroadcast(ctx, "$key|$kind".hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun setAlarm(ctx: Context, r: JSONObject, kind: String, at: Long, exact: Boolean) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(ctx, r.getString("key"), kind, r, exact)
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private fun cancelAlarms(ctx: Context, key: String) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        for (kind in NOTIFY_BEFORE.keys + "collect") {
            for (exact in listOf(true, false)) am.cancel(alarmIntent(ctx, key, kind, null, exact))
        }
    }

    fun titleOf(r: JSONObject): String =
        "${r.optString("venue")} ${r.optInt("no")}R ${r.optString("title")}".trim()

    fun notifyTitle(kind: String): String = NOTIFY_TITLE[kind] ?: ""
}

object Notifier {
    const val CHANNEL = "race"
    const val CHANNEL_RUN = "collecting"

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "レースの通知・自動収集の結果", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RUN, "自動収集の実行中", NotificationManager.IMPORTANCE_LOW))
    }

    fun allowed(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun openIntent(ctx: Context, type: String, r: JSONObject): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_type", type)
            putExtra("reservation", r.toString())
        }
        return PendingIntent.getActivity(ctx, "${r.optString("key")}|$type".hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun post(ctx: Context, id: Int, title: String, text: String, tap: PendingIntent,
             actions: List<Pair<String, PendingIntent>> = emptyList()) {
        if (!allowed(ctx)) return
        ensureChannels(ctx)
        val b = android.app.Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(tap)
            .setAutoCancel(true)
        for ((label, pi) in actions) {
            @Suppress("DEPRECATION")
            b.addAction(android.app.Notification.Action.Builder(null, label, pi).build())
        }
        ctx.getSystemService(NotificationManager::class.java).notify(id, b.build())
    }

    fun patIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, "pat".hashCode(),
        Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://n.ipat.jra.go.jp/sp/index.cgi")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

fun writeAtomic(f: File, text: String) {
    val tmp = File(f.parentFile, f.name + ".tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
}

object BackgroundResults {
    private fun file(ctx: Context) = File(ctx.filesDir, "background_results.json")

    @Synchronized
    fun add(ctx: Context, key: String, outcome: JSONObject) {
        val arr = runCatching { JSONArray(file(ctx).readText()) }.getOrDefault(JSONArray())
        arr.put(JSONObject().put("key", key).put("at", outcome.getString("at"))
            .put("text", outcome.getString("text")).put("info", outcome.getJSONObject("info")))
        writeAtomic(file(ctx), arr.toString())
    }

    @Synchronized
    fun take(ctx: Context): String {
        val f = file(ctx)
        if (!f.exists()) return "[]"
        val text = f.readText()
        f.delete()
        return text
    }
}

object CollectLock {
    val mutex = Mutex()
}

object ResultChecks {
    private const val PREFS = "result_checks"
    private const val KEY_LIST = "list"
    const val FIRST_DELAY = Config.RESULT_DELAY_MINUTES * 60_000L
    const val RETRY_DELAY = Config.RESULT_DELAY_MINUTES * 60_000L
    const val MAX_TRIES = 3

    fun list(ctx: Context): List<JSONObject> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun save(ctx: Context, items: List<JSONObject>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, JSONArray(items).toString()).apply()
    }

    @Synchronized
    fun set(ctx: Context, r: JSONObject) {
        val key = r.getString("key")
        val others = pruned(ctx).filter { it.optString("key") != key }
        if (r.getLong("start") <= System.currentTimeMillis() - 24 * 3600_000L) { save(ctx, others); return }
        val at = maxOf(r.getLong("start") + FIRST_DELAY, System.currentTimeMillis() + 60_000L)
        r.put("tries", 0).put("next_at", at)
        save(ctx, others + r)
        schedule(ctx, r, at)
    }

    @Synchronized
    fun has(ctx: Context, key: String): Boolean = pruned(ctx).any { it.optString("key") == key }

    @Synchronized
    fun remove(ctx: Context, key: String) {
        ctx.getSystemService(AlarmManager::class.java).cancel(intent(ctx, key, null, Reservations.exactAllowed(ctx)))
        ctx.getSystemService(AlarmManager::class.java).cancel(intent(ctx, key, null, !Reservations.exactAllowed(ctx)))
        save(ctx, pruned(ctx).filter { it.optString("key") != key })
    }

    @Synchronized
    fun retry(ctx: Context, key: String, countTry: Boolean = true): Boolean {
        val items = pruned(ctx)
        val r = items.firstOrNull { it.optString("key") == key } ?: return false
        val tries = r.optInt("tries", 0) + (if (countTry) 1 else 0)
        if (tries >= MAX_TRIES) { remove(ctx, key); return false }
        val at = System.currentTimeMillis() + (if (countTry) RETRY_DELAY else 5 * 60_000L)
        r.put("tries", tries).put("next_at", at)
        save(ctx, items)
        schedule(ctx, r, at)
        return true
    }

    @Synchronized
    fun rescheduleAll(ctx: Context) {
        val items = pruned(ctx)
        save(ctx, items)
        val now = System.currentTimeMillis()
        for (r in items) schedule(ctx, r, maxOf(r.optLong("next_at", r.getLong("start") + FIRST_DELAY), now + 60_000L))
    }

    private fun pruned(ctx: Context): List<JSONObject> {
        val limit = System.currentTimeMillis() - 24 * 3600_000L
        return list(ctx).filter { it.optLong("start") > limit }
    }

    private fun intent(ctx: Context, key: String, r: JSONObject?, exact: Boolean): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).apply {
            action = "io.github.kotaooka.keiba.RESULT"
            putExtra("key", key)
            putExtra("kind", "result")
            putExtra("exact", exact)
            if (r != null) putExtra("reservation", r.toString())
        }
        return PendingIntent.getBroadcast(ctx, "$key|result".hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun schedule(ctx: Context, r: JSONObject, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val exact = Reservations.exactAllowed(ctx)
        val pi = intent(ctx, r.getString("key"), r, exact)
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }
}

object PreChecks {
    private const val PREFS = "pre_checks"
    private const val KEY_LIST = "list"
    const val BEFORE = Config.PRECHECK_MINUTES * 60_000L

    private fun list(ctx: Context): List<JSONObject> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optLong("start") > System.currentTimeMillis() }
    }

    private fun save(ctx: Context, items: List<JSONObject>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, JSONArray(items).toString()).apply()
    }

    @Synchronized
    fun set(ctx: Context, r: JSONObject): Boolean {
        val key = r.getString("key")
        val others = list(ctx).filter { it.optString("key") != key }
        val at = r.getLong("start") - BEFORE
        cancelAlarm(ctx, key)
        if (at < System.currentTimeMillis() + 60_000L) { save(ctx, others); return false }
        save(ctx, others + r)
        schedule(ctx, r, at)
        return true
    }

    @Synchronized
    fun remove(ctx: Context, key: String) {
        cancelAlarm(ctx, key)
        save(ctx, list(ctx).filter { it.optString("key") != key })
    }

    @Synchronized
    fun rescheduleAll(ctx: Context) {
        val now = System.currentTimeMillis()
        val items = list(ctx).filter { it.getLong("start") - BEFORE > now }
        save(ctx, items)
        for (r in items) schedule(ctx, r, r.getLong("start") - BEFORE)
    }

    private fun intent(ctx: Context, key: String, r: JSONObject?): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).apply {
            action = "io.github.kotaooka.keiba.PRECHECK"
            putExtra("key", key)
            putExtra("kind", "precheck")
            putExtra("exact", true)
            if (r != null) putExtra("reservation", r.toString())
        }
        return PendingIntent.getBroadcast(ctx, "$key|precheck".hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun cancelAlarm(ctx: Context, key: String) {
        ctx.getSystemService(AlarmManager::class.java).cancel(intent(ctx, key, null))
    }

    private fun schedule(ctx: Context, r: JSONObject, at: Long) {
        if (!Reservations.exactAllowed(ctx)) return
        ctx.getSystemService(AlarmManager::class.java)
            .setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(ctx, r.getString("key"), r))
    }
}

object RaceResults {
    private fun file(ctx: Context) = File(ctx.filesDir, "race_results.json")

    @Synchronized
    fun add(ctx: Context, raceId: String, result: JSONObject, at: String) {
        val arr = runCatching { JSONArray(file(ctx).readText()) }.getOrDefault(JSONArray())
        arr.put(JSONObject().put("race_id", raceId).put("result", result).put("at", at))
        writeAtomic(file(ctx), arr.toString())
    }

    @Synchronized
    fun take(ctx: Context): String {
        val f = file(ctx)
        if (!f.exists()) return "[]"
        val text = f.readText()
        f.delete()
        return text
    }
}
