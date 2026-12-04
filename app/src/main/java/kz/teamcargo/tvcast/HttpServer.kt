package kz.teamcargo.tvcast

import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/** Крошечный HTTP-сервер без зависимостей (LAN, JSON API + веб-пульт). */
class HttpServer(private val port: Int, private val handler: (Request) -> Response) {

    class Request(val method: String, val path: String, val query: Map<String, String>, val body: String) {
        /** Тело JSON или параметры строки запроса (для GET-ссылок и букмарклета). */
        fun json(): JSONObject {
            if (body.isNotBlank()) return try { JSONObject(body) } catch (e: Exception) { JSONObject() }
            val o = JSONObject()
            for ((k, v) in query) {
                val d = v.toDoubleOrNull()
                if (d != null && k != "url" && k != "referer") o.put(k, d) else o.put(k, v)
            }
            return o
        }
    }

    class Response(val code: Int, val type: String, val body: ByteArray) {
        companion object {
            fun json(o: JSONObject, code: Int = 200) =
                Response(code, "application/json; charset=utf-8", o.toString().toByteArray())

            fun html(s: String, code: Int = 200) = Response(code, "text/html; charset=utf-8", s.toByteArray())
        }
    }

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        server = ss
        Thread({
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    pool.execute { serve(s) }
                } catch (_: IOException) {
                }
            }
        }, "tvcast-http").apply { isDaemon = true }.start()
    }

    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 16384) return null
        }
        return sb.toString()
    }

    private fun parseQuery(q: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        if (q.isEmpty()) return m
        for (part in q.split('&')) {
            if (part.isEmpty()) continue
            val i = part.indexOf('=')
            val k = if (i < 0) part else part.substring(0, i)
            val v = if (i < 0) "" else part.substring(i + 1)
            try {
                m[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
            } catch (_: Exception) {
            }
        }
        return m
    }

    private fun serve(s: Socket) {
        try {
            s.use { sock ->
                sock.soTimeout = 10000
                val inp = BufferedInputStream(sock.getInputStream())
                val line = readLine(inp) ?: return
                val parts = line.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val target = parts[1]
                val headers = HashMap<String, String>()
                while (true) {
                    val h = readLine(inp) ?: break
                    if (h.isEmpty()) break
                    val i = h.indexOf(':')
                    if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
                }
                val len = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 1 shl 20)
                val buf = ByteArray(len)
                var read = 0
                while (read < len) {
                    val r = inp.read(buf, read, len - read)
                    if (r < 0) break
                    read += r
                }
                val qi = target.indexOf('?')
                val path = if (qi < 0) target else target.substring(0, qi)
                val query = if (qi < 0) emptyMap() else parseQuery(target.substring(qi + 1))
                val req = Request(method, path, query, String(buf, 0, read, Charsets.UTF_8))

                val resp = if (method == "OPTIONS") Response(204, "text/plain", ByteArray(0)) else try {
                    handler(req)
                } catch (e: Exception) {
                    Log.e("TvCast", "handler", e)
                    Response.json(JSONObject().put("error", e.toString()), 500)
                }
                val head = "HTTP/1.1 ${resp.code} ${if (resp.code < 400) "OK" else "Error"}\r\n" +
                    "Content-Type: ${resp.type}\r\n" +
                    "Content-Length: ${resp.body.size}\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Allow-Headers: *\r\n" +
                    "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n\r\n"
                val out = sock.getOutputStream()
                out.write(head.toByteArray())
                out.write(resp.body)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }
}
