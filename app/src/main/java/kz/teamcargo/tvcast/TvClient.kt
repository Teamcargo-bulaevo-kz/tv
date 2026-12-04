package kz.teamcargo.tvcast

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** HTTP-клиент телефона → ТВ. */
object TvClient {
    private val exec = Executors.newFixedThreadPool(3)
    private val fast = Executors.newSingleThreadExecutor() // курсор/скролл — строго по порядку

    fun host(ctx: Context): String? = ctx.getSharedPreferences("remote", Context.MODE_PRIVATE).getString("host", null)
    fun name(ctx: Context): String? = ctx.getSharedPreferences("remote", Context.MODE_PRIVATE).getString("name", null)
    fun save(ctx: Context, host: String, name: String) {
        ctx.getSharedPreferences("remote", Context.MODE_PRIVATE).edit().putString("host", host).putString("name", name).apply()
    }

    fun request(host: String, path: String, body: JSONObject?, timeout: Int = 4000): JSONObject {
        val c = URL("http://${Util.hostPort(host)}$path").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeout
            c.readTimeout = timeout
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val txt = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return if (txt.isBlank()) JSONObject() else JSONObject(txt)
        } finally {
            c.disconnect()
        }
    }

    fun post(host: String, path: String, body: JSONObject, cb: ((JSONObject?) -> Unit)? = null) {
        exec.execute {
            val r = try { request(host, path, body) } catch (e: Exception) { null }
            if (cb != null) Util.main.post { cb(r) }
        }
    }

    fun get(host: String, path: String, timeout: Int = 2500, cb: (JSONObject?) -> Unit) {
        exec.execute {
            val r = try { request(host, path, null, timeout) } catch (e: Exception) { null }
            Util.main.post { cb(r) }
        }
    }

    /** Синхронно в отдельном последовательном потоке (для движения курсора). */
    fun postFast(host: String, body: JSONObject, done: () -> Unit) {
        fast.execute {
            try { request(host, "/api/cmd", body, 2000) } catch (_: Exception) {}
            Util.main.post(done)
        }
    }
}
