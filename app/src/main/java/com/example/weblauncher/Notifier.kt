package com.example.weblauncher

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.app.Service
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Notifier {
    private const val BASE = "https://zimaxfdivtlxzmphlntv.supabase.co"
    private const val KEY = "sb_publishable_gI3YC-jGC-7a7BdFRO6OiQ_BLsI1xPI"

    private fun get(path: String): JSONArray {
        val c = URL("$BASE/rest/v1/$path").openConnection() as HttpURLConnection
        try {
            c.setRequestProperty("apikey", KEY)
            c.connectTimeout = 10000
            c.readTimeout = 10000
            if (c.responseCode != 200) return JSONArray()
            return JSONArray(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    private fun str(o: JSONObject, k: String): String = if (o.isNull(k)) "" else o.getString(k)

    fun deviceId(ctx: Context): String {
        val sp = ctx.getSharedPreferences("notif", Context.MODE_PRIVATE)
        val existing = sp.getString("device_id", null)
        if (existing != null) return existing
        val fresh = java.util.UUID.randomUUID().toString()
        sp.edit().putString("device_id", fresh).apply()
        return fresh
    }

    @Synchronized
    fun poll(ctx: Context) {
        val sp = ctx.getSharedPreferences("notif", Context.MODE_PRIVATE)
        val last = sp.getLong("last_id", -1L)
        if (last < 0) {   // first run: remember the newest one, don't flood old messages
            val newest = get("launcher_notifications?select=id&order=id.desc&limit=1")
            sp.edit().putLong("last_id", if (newest.length() > 0) newest.getJSONObject(0).getLong("id") else 0L).apply()
            return
        }
        val rows = get("launcher_notifications?select=*&id=gt.$last&order=id.asc&limit=10")
        val dev = deviceId(ctx)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val id = r.getLong("id")
            val target = str(r, "target")
            val forMe = target == "" || target == "all" || target == dev
            if (forMe && str(r, "kind") != "popup" && str(r, "kind") != "banner") {
                show(ctx, id, str(r, "title"), str(r, "body"), str(r, "link_url"), str(r, "priority") == "high")
            }
            sp.edit().putLong("last_id", id).apply()
        }
    }

    private fun utcAgo(ms: Long): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return f.format(java.util.Date(System.currentTimeMillis() - ms))
    }

    // "find my phone" commands from the admin panel
    @Synchronized
    fun checkCommands(ctx: Context) {
        val sp = ctx.getSharedPreferences("notif", Context.MODE_PRIVATE)
        val last = sp.getLong("last_cmd", -1L)
        if (last < 0) {
            val newest = get("launcher_commands?select=id&order=id.desc&limit=1")
            sp.edit().putLong("last_cmd", if (newest.length() > 0) newest.getJSONObject(0).getLong("id") else 0L).apply()
            return
        }
        val rows = get("launcher_commands?select=*&id=gt.$last&created_at=gt.${utcAgo(300000)}&order=id.asc&limit=10")
        val dev = deviceId(ctx)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            sp.edit().putLong("last_cmd", r.getLong("id")).apply()
            val target = str(r, "target")
            if (!(target == "" || target == "all" || target == dev)) continue
            when (str(r, "action")) {
                "ring" -> Ringer.start(ctx, if (r.isNull("seconds")) 60 else r.getInt("seconds"))
                "stop" -> Ringer.stop(ctx)
            }
        }
    }

    private fun show(ctx: Context, id: Long, title: String, body: String, link: String, high: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = if (high) "launcher_high" else "launcher_normal"
        if (Build.VERSION.SDK_INT >= 26) {
            val imp = if (high) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
            nm.createNotificationChannel(NotificationChannel(ch, if (high) "Important messages" else "Messages", imp))
        }
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("link", link)
        val pi = PendingIntent.getActivity(ctx, id.toInt(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch) else Notification.Builder(ctx)
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
        if (Build.VERSION.SDK_INT < 26 && high) b.setPriority(Notification.PRIORITY_HIGH)
        nm.notify(id.toInt(), b.build())
    }
}

class PollJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            try { Notifier.poll(applicationContext); Notifier.checkCommands(applicationContext) } catch (e: Exception) { }
            jobFinished(params, false)
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters?): Boolean = true
}

/** Plays a loud alarm (works even on silent) until stopped or the time runs out. */
object Ringer {
    private var player: MediaPlayer? = null
    private var oldVol = -1
    private var gen = 0
    val ringing: Boolean get() = player != null

    @Synchronized
    fun start(ctx: Context, seconds: Int) {
        stop(ctx)
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            oldVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            try { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) } catch (e: Exception) { }
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val p = MediaPlayer()
            p.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            p.setDataSource(ctx, uri)
            p.isLooping = true
            p.prepare()
            p.start()
            player = p
            vibrate(ctx, true)
            notifyRinging(ctx)
            val g = ++gen
            Handler(Looper.getMainLooper()).postDelayed({ if (g == gen) stop(ctx) }, seconds * 1000L)
        } catch (e: Exception) {
            player = null
        }
    }

    @Synchronized
    fun stop(ctx: Context) {
        gen++
        val p = player
        player = null
        if (p == null) return
        try { p.stop() } catch (e: Exception) { }
        try { p.release() } catch (e: Exception) { }
        vibrate(ctx, false)
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (oldVol >= 0) am.setStreamVolume(AudioManager.STREAM_ALARM, oldVol, 0)
        } catch (e: Exception) { }
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(3)
    }

    @Suppress("DEPRECATION")
    private fun vibrate(ctx: Context, on: Boolean) {
        try {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (!on) { v.cancel(); return }
            val pat = longArrayOf(0, 800, 400)
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pat, 0)) else v.vibrate(pat, 0)
        } catch (e: Exception) { }
    }

    private fun notifyRinging(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("launcher_high", "Important messages", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("stop_ring", true)
        val pi = PendingIntent.getActivity(ctx, 3, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, "launcher_high") else Notification.Builder(ctx)
        b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("This phone is ringing")
            .setContentText("Tap to stop")
            .setContentIntent(pi)
            .setOngoing(true)
        nm.notify(3, b.build())
    }
}

/** Keeps the launcher listening for messages and find-phone commands (every ~15 s). */
class WatchService : Service() {
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("watch", "Launcher service", NotificationManager.IMPORTANCE_MIN))
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "watch") else Notification.Builder(this)
        val n = b.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Launcher is active")
            .setContentText("Receiving messages")
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(2, n)
        if (!running) {
            running = true
            Thread {
                while (running) {
                    try { Notifier.poll(applicationContext); Notifier.checkCommands(applicationContext) } catch (e: Exception) { }
                    try { Thread.sleep(15000) } catch (e: InterruptedException) { }
                }
            }.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }
}
