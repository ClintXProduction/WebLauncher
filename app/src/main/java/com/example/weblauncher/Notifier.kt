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
import android.os.Build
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
            if (forMe && str(r, "kind") != "popup") {
                show(ctx, id, str(r, "title"), str(r, "body"), str(r, "link_url"), str(r, "priority") == "high")
            }
            sp.edit().putLong("last_id", id).apply()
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
            try { Notifier.poll(applicationContext) } catch (e: Exception) { }
            jobFinished(params, false)
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters?): Boolean = true
}
