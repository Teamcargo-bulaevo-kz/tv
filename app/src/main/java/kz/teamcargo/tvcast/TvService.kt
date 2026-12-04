package kz.teamcargo.tvcast

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject

/** Фоновый приёмник команд: HTTP-сервер на порту 8765 + объявление в сети (NSD/mDNS). */
class TvService : Service() {

    private var http: HttpServer? = null
    private var nsd: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private lateinit var audio: AudioManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        startFg()
        try {
            http = HttpServer(Util.PORT, ::handle).also { it.start() }
        } catch (e: Exception) {
            Log.e("TvCast", "server start failed", e)
        }
        registerNsd()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        try { regListener?.let { nsd?.unregisterService(it) } } catch (_: Exception) {}
        http?.stop()
        super.onDestroy()
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("tvcast", "TV Cast", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, TvActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val ip = Util.localIps().firstOrNull() ?: "?"
        val n = NotificationCompat.Builder(this, "tvcast")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("TV Cast ждёт команды")
            .setContentText("http://$ip:${Util.PORT}")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, 1, n, type)
    }

    private fun registerNsd() {
        try {
            val m = getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = m
            val info = NsdServiceInfo().apply {
                serviceName = "TV Cast ${Build.MODEL}"
                serviceType = Util.NSD_TYPE
                port = Util.PORT
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(s: NsdServiceInfo?, e: Int) { Log.w("TvCast", "nsd reg failed $e") }
                override fun onUnregistrationFailed(s: NsdServiceInfo?, e: Int) {}
                override fun onServiceRegistered(s: NsdServiceInfo?) {}
                override fun onServiceUnregistered(s: NsdServiceInfo?) {}
            }
            regListener = l
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Exception) {
            Log.e("TvCast", "nsd", e)
        }
    }

    // ---------- HTTP API ----------

    private fun handle(req: HttpServer.Request): HttpServer.Response {
        return when (req.path) {
            "/", "/index.html" -> HttpServer.Response(
                200, "text/html; charset=utf-8", assets.open("remote.html").use { it.readBytes() }
            )
            "/api/status" -> HttpServer.Response.json(status())
            "/api/open" -> {
                val j = req.json()
                val url = j.optString("url").trim()
                if (url.isEmpty()) return HttpServer.Response.json(JSONObject().put("error", "no url"), 400)
                j.put("url", Util.normalizeUrl(url))
                open(j)
                if (req.query.containsKey("redirect")) {
                    HttpServer.Response.html(
                        "<html><head><meta charset=utf-8><meta name=viewport content='width=device-width'></head>" +
                            "<body style='font:20px sans-serif;text-align:center;padding:40px'>✅ Отправлено на ТВ" +
                            "<script>setTimeout(function(){window.close();history.back()},800)</script></body></html>"
                    )
                } else HttpServer.Response.json(JSONObject().put("ok", true))
            }
            "/api/cmd" -> {
                cmd(req.json())
                HttpServer.Response.json(JSONObject().put("ok", true))
            }
            else -> HttpServer.Response.json(JSONObject().put("error", "not found"), 404)
        }
    }

    private fun status(): JSONObject {
        val s = JSONObject(TvBus.status.toString())
        s.put("name", "TV Cast ${Build.MODEL}")
        s.put("volume", audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        s.put("maxVolume", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        s.put("screen", TvBus.activity != null)
        return s
    }

    private fun open(j: JSONObject) {
        Util.main.post {
            val a = TvBus.activity
            if (a != null && !a.isFinishing) a.openPayload(j) else TvBus.pendingOpen = j
            bringToFront()
        }
    }

    private fun bringToFront() {
        try {
            startActivity(
                Intent(this, TvActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (e: Exception) {
            Log.w("TvCast", "cannot bring to front", e)
        }
    }

    private fun cmd(j: JSONObject) {
        when (j.optString("cmd")) {
            "vol_up" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "vol_down" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            "volume" -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, j.optInt("value"), AudioManager.FLAG_SHOW_UI)
            "show" -> Util.main.post { bringToFront() }
            else -> Util.main.post { TvBus.activity?.onCommand(j) }
        }
    }
}
