package kz.teamcargo.tvcast

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLEncoder

object Util {
    const val PORT = 8765
    const val NSD_TYPE = "_tvcast._tcp"

    val main = Handler(Looper.getMainLooper())

    const val DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val MEDIA_RE = Regex(
        """\.(m3u8|mpd|mp4|m4v|mkv|webm|mov|avi|mp3|m4a|aac|flac|ogg)$""",
        RegexOption.IGNORE_CASE
    )
    private val URL_RE = Regex("""https?://[^\s"'<>]+""")

    fun isMedia(url: String): Boolean {
        val path = try { Uri.parse(url).path ?: "" } catch (e: Exception) { "" }
        return MEDIA_RE.containsMatchIn(path) || url.contains(".m3u8", ignoreCase = true)
    }

    fun mimeOf(url: String): String? {
        val u = url.lowercase()
        return when {
            u.contains(".m3u8") -> "application/x-mpegURL"
            u.contains(".mpd") -> "application/dash+xml"
            else -> null
        }
    }

    fun extractUrl(text: String?): String? = text?.let { URL_RE.find(it)?.value }

    fun normalizeUrl(input: String): String {
        val t = input.trim()
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        if (t.contains('.') && !t.contains(' ')) return "https://$t"
        return "https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8")
    }

    fun isTv(ctx: Context): Boolean {
        val um = ctx.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        return um.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    fun localIps(): List<String> {
        val res = mutableListOf<String>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress) a.hostAddress?.let { res.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        // Wi-Fi/Ethernet обычно 192.168.* / 10.* — ставим их первыми
        return res.sortedBy { if (it.startsWith("192.168.") || it.startsWith("10.")) 0 else 1 }
    }

    fun hostPort(host: String): String = if (host.contains(':')) host else "$host:$PORT"

    fun fmtTime(sec: Double): String {
        if (sec.isNaN() || sec < 0) return "0:00"
        val s = sec.toLong()
        val h = s / 3600
        val m = (s % 3600) / 60
        val ss = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, ss) else String.format("%d:%02d", m, ss)
    }

    fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1)
        )
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            px[y * size + x] = if (m[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
