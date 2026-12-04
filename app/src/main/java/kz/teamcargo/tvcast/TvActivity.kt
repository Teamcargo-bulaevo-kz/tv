package kz.teamcargo.tvcast

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Экран телевизора: веб-страницы (WebView) и прямые видеопотоки (ExoPlayer), курсор, команды пульта. */
@OptIn(UnstableApi::class)
class TvActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private lateinit var idle: ScrollView
    private lateinit var idleInfo: TextView
    private lateinit var qrView: ImageView
    private lateinit var recentBox: LinearLayout
    private lateinit var overlayBtn: Button
    private lateinit var web: WebView
    private lateinit var playerView: PlayerView
    private lateinit var cursor: CursorView

    private var player: ExoPlayer? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    private var mode = "idle" // idle | web | player
    private var webLoaded = false
    private var playerTitle = ""
    private var playerUrl = ""
    private var playerReferer = ""
    private var webStatus: JSONObject? = null

    private var cx = 0f
    private var cy = 0f
    private var cursorMode = false

    private val prefs by lazy { getSharedPreferences("tv", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        cursorMode = Util.isTv(this)
        buildUi()
        TvBus.activity = this
        ContextCompat.startForegroundService(this, Intent(this, TvService::class.java))
        onBackPressedDispatcher.addCallback(this) { goBack() }
        handleIntent(intent)
        TvBus.pendingOpen?.let { TvBus.pendingOpen = null; openPayload(it) }
        Util.main.post(tick)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        TvBus.pendingOpen?.let { TvBus.pendingOpen = null; openPayload(it) }
    }

    override fun onResume() {
        super.onResume()
        refreshIdle()
    }

    override fun onDestroy() {
        Util.main.removeCallbacks(tick)
        Util.main.removeCallbacks(hideCursor)
        if (TvBus.activity === this) TvBus.activity = null
        player?.release()
        player = null
        web.destroy()
        TvBus.status = JSONObject().put("mode", "idle")
        super.onDestroy()
    }

    private fun handleIntent(i: Intent?) {
        i ?: return
        i.getStringExtra("payload")?.let { openPayload(JSONObject(it)); return }
        if (i.action == Intent.ACTION_VIEW) i.dataString?.let { openPayload(JSONObject().put("url", it)) }
    }

    // ---------------- UI ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("SetTextI18n")
    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#111318")) }

        // --- Ожидание ---
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(24), dp(32), dp(24))
        }
        box.addView(TextView(this).apply {
            text = "📺 TV Cast"
            textSize = 34f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        idleInfo = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.parseColor("#C8CCD8"))
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        box.addView(idleInfo)
        qrView = ImageView(this)
        box.addView(qrView, LinearLayout.LayoutParams(dp(200), dp(200)))
        overlayBtn = Button(this).apply {
            text = "Разрешить открывать ссылки поверх других приложений"
            setOnClickListener {
                try {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                } catch (e: Exception) {
                    Toast.makeText(this@TvActivity, "На этом ТВ нет такого экрана настроек", Toast.LENGTH_LONG).show()
                }
            }
        }
        box.addView(overlayBtn)
        box.addView(TextView(this).apply {
            text = "Недавние:"
            textSize = 16f
            setTextColor(Color.parseColor("#8A90A0"))
            setPadding(0, dp(16), 0, dp(4))
        })
        recentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(recentBox, LinearLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT))
        idle = ScrollView(this).apply { addView(box) }
        root.addView(idle, FrameLayout.LayoutParams(-1, -1))

        // --- Браузер ---
        web = WebView(this)
        WebTools.setup(web, desktop = Util.isTv(this))
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme ?: return true
                return s != "http" && s != "https" // intent://, market:// и т.п. — блок
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (WebTools.isAd(request.url.host)) WebTools.empty() else null

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(WebTools.SCRIPT, null)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                hideCustom()
                customView = view
                customCallback = callback
                root.addView(view, FrameLayout.LayoutParams(-1, -1))
                cursor.bringToFront()
            }

            override fun onHideCustomView() = hideCustom()

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?) = false
        }
        web.visibility = View.GONE
        root.addView(web, FrameLayout.LayoutParams(-1, -1))

        // --- Плеер ---
        playerView = PlayerView(this).apply {
            visibility = View.GONE
            setShowNextButton(false)
            setShowPreviousButton(false)
            keepScreenOn = true
        }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))

        // --- Курсор ---
        cursor = CursorView(this).apply { visibility = View.GONE }
        root.addView(cursor, FrameLayout.LayoutParams(dp(28), dp(28)))

        setContentView(root)
        root.post {
            cx = root.width / 2f
            cy = root.height / 2f
            placeCursor()
        }
    }

    private fun refreshIdle() {
        val ip = Util.localIps().firstOrNull() ?: "нет сети"
        val url = "http://$ip:${Util.PORT}"
        idleInfo.text = "Откройте TV Cast на телефоне — телевизор найдётся сам.\n" +
            "Или пульт в любом браузере (ПК, iPhone): $url\n" +
            "Сканируйте QR-код камерой телефона:"
        try { qrView.setImageBitmap(Util.qr(url, 400)) } catch (_: Exception) {}
        overlayBtn.visibility =
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) View.VISIBLE else View.GONE

        recentBox.removeAllViews()
        val arr = recent()
        for (i in 0 until arr.length()) {
            val u = arr.optString(i)
            recentBox.addView(Button(this).apply {
                text = u
                isAllCaps = false
                maxLines = 1
                setOnClickListener { openPayload(JSONObject().put("url", u)) }
            })
        }
    }

    private fun recent(): JSONArray = try { JSONArray(prefs.getString("recent", "[]")) } catch (e: Exception) { JSONArray() }

    private fun addRecent(url: String) {
        val old = recent()
        val n = JSONArray().put(url)
        for (i in 0 until old.length()) {
            if (n.length() >= 8) break
            if (old.optString(i) != url) n.put(old.optString(i))
        }
        prefs.edit().putString("recent", n.toString()).apply()
    }

    private fun show(m: String) {
        mode = m
        idle.visibility = if (m == "idle") View.VISIBLE else View.GONE
        web.visibility = if (m == "web") View.VISIBLE else View.GONE
        playerView.visibility = if (m == "player") View.VISIBLE else View.GONE
        if (m != "web") cursor.visibility = View.GONE
        when (m) {
            "web" -> web.requestFocus()
            "player" -> playerView.requestFocus()
            "idle" -> refreshIdle()
        }
    }

    private fun hideCustom() {
        customView?.let { root.removeView(it) }
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
    }

    // ---------------- Открытие ----------------

    fun openPayload(j: JSONObject) {
        val url = j.optString("url").trim()
        if (url.isEmpty()) return
        val m = j.optString("mode", "auto")
        val asPlayer = m == "player" || (m != "web" && Util.isMedia(url))
        if (asPlayer) playMedia(url, j.optString("referer"), j.optString("title"))
        else openWeb(url)
        addRecent(url)
    }

    private fun openWeb(url: String) {
        stopPlayer()
        hideCustom()
        webLoaded = true
        webStatus = null
        web.loadUrl(url)
        show("web")
    }

    private fun playMedia(url: String, referer: String, title: String) {
        if (mode == "web") jsCmd(JSONObject().put("cmd", "pause"))
        hideCustom()
        player?.release()
        val headers = HashMap<String, String>()
        if (referer.isNotBlank()) {
            headers["Referer"] = referer
            try {
                val u = Uri.parse(referer)
                headers["Origin"] = "${u.scheme}://${u.host}"
            } catch (_: Exception) {
            }
        }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Util.DESKTOP_UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
            .setDefaultRequestProperties(headers)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .build()
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title.ifBlank { url }).build())
        Util.mimeOf(url)?.let { item.setMimeType(it) }
        p.setMediaItem(item.build())
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(this@TvActivity, "Ошибка видео: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
                // Не играет напрямую — пробуем открыть страницу-источник в браузере
                if (referer.isNotBlank()) openWeb(referer)
            }
        })
        p.prepare()
        p.playWhenReady = true
        player = p
        playerView.player = p
        playerTitle = title
        playerUrl = url
        playerReferer = referer
        show("player")
    }

    private fun stopPlayer() {
        player?.release()
        player = null
        playerView.player = null
    }

    private fun goBack() {
        when {
            customView != null -> hideCustom()
            mode == "player" -> {
                stopPlayer()
                show(if (webLoaded) "web" else "idle")
            }
            mode == "web" && web.canGoBack() -> web.goBack()
            mode == "web" -> show("idle")
            else -> moveTaskToBack(true)
        }
    }

    // ---------------- Команды пульта ----------------

    fun onCommand(j: JSONObject) {
        val v = j.optDouble("value", 0.0)
        when (val cmd = j.optString("cmd")) {
            "toggle", "play", "pause", "seek", "seekto", "speed", "stop" -> media(cmd, v, j)
            "key" -> key(j.optString("value"))
            "back" -> goBack()
            "home" -> { stopPlayer(); hideCustom(); show("idle") }
            "reload" -> if (mode == "web") web.reload() else player?.let { it.prepare(); it.play() }
            "move" -> moveCursor(j.optDouble("dx", 0.0).toFloat(), j.optDouble("dy", 0.0).toFloat())
            "click" -> click()
            "scroll" -> scroll(j.optDouble("dy", v).toFloat())
            "zoom_in" -> if (mode == "web") web.zoomIn()
            "zoom_out" -> if (mode == "web") web.zoomOut()
            "cursor" -> {
                cursorMode = !cursorMode
                Toast.makeText(this, if (cursorMode) "Пульт ТВ: режим курсора" else "Пульт ТВ: обычная навигация", Toast.LENGTH_SHORT).show()
            }
            "text", "backspace", "enter", "fullscreen" ->
                if (mode == "web" || customView != null) jsCmd(j)
                else if (cmd == "enter") key("ok")
        }
    }

    private fun media(cmd: String, v: Double, j: JSONObject) {
        val p = player
        if (mode == "player" && p != null) {
            when (cmd) {
                "toggle" -> {
                    if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                    p.playWhenReady = !p.playWhenReady
                }
                "play" -> p.play()
                "pause" -> p.pause()
                "seek" -> p.seekTo((p.currentPosition + (v * 1000).toLong()).coerceAtLeast(0))
                "seekto" -> p.seekTo((v * 1000).toLong())
                "speed" -> p.setPlaybackSpeed(v.toFloat().coerceIn(0.25f, 4f))
                "stop" -> goBack()
            }
            playerView.showController()
        } else if (mode == "web") {
            jsCmd(j)
        }
    }

    private fun jsCmd(j: JSONObject) {
        web.evaluateJavascript(WebTools.SCRIPT + ";window.__tvrApply&&window.__tvrApply($j);", null)
    }

    private fun key(name: String) {
        val code = when (name) {
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "ok" -> KeyEvent.KEYCODE_DPAD_CENTER
            "menu" -> KeyEvent.KEYCODE_MENU
            "tab" -> KeyEvent.KEYCODE_TAB
            "back" -> { goBack(); return }
            else -> return
        }
        val now = SystemClock.uptimeMillis()
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    /** Физический пульт ТВ: в режиме курсора стрелки двигают курсор, OK — клик. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (mode == "web" && customView == null) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (event.action == KeyEvent.ACTION_DOWN) jsCmd(JSONObject().put("cmd", "toggle"))
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (event.action == KeyEvent.ACTION_DOWN) jsCmd(JSONObject().put("cmd", "seek").put("value", 10))
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (event.action == KeyEvent.ACTION_DOWN) jsCmd(JSONObject().put("cmd", "seek").put("value", -10))
                    return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    if (event.action == KeyEvent.ACTION_UP) onCommand(JSONObject().put("cmd", "cursor"))
                    return true
                }
            }
            if (cursorMode) {
                val step = (dp(14) + event.repeatCount * dp(6)).coerceAtMost(dp(70)).toFloat()
                val handled = when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> { if (event.action == KeyEvent.ACTION_DOWN) moveCursor(0f, -step, raw = true); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { if (event.action == KeyEvent.ACTION_DOWN) moveCursor(0f, step, raw = true); true }
                    KeyEvent.KEYCODE_DPAD_LEFT -> { if (event.action == KeyEvent.ACTION_DOWN) moveCursor(-step, 0f, raw = true); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { if (event.action == KeyEvent.ACTION_DOWN) moveCursor(step, 0f, raw = true); true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.action == KeyEvent.ACTION_UP) click(); true
                    }
                    else -> false
                }
                if (handled) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------------- Курсор ----------------

    private val hideCursor = Runnable { cursor.visibility = View.GONE }

    private fun placeCursor() {
        val c = dp(28) / 3.5f + 2f // центр кружка = точка клика
        cursor.translationX = cx - c
        cursor.translationY = cy - c
    }

    private fun moveCursor(dx: Float, dy: Float, raw: Boolean = false) {
        val k = if (raw) 1f else 1.6f
        val w = root.width.toFloat()
        val h = root.height.toFloat()
        val nx = cx + dx * k
        val ny = cy + dy * k
        // Упёрлись в край — прокручиваем страницу
        if (mode == "web") {
            if (ny < 0) scroll(ny)
            if (ny > h) scroll(ny - h)
        }
        cx = nx.coerceIn(0f, w - 1)
        cy = ny.coerceIn(0f, h - 1)
        placeCursor()
        if (mode == "web" || customView != null) {
            cursor.visibility = View.VISIBLE
            cursor.bringToFront()
            Util.main.removeCallbacks(hideCursor)
            Util.main.postDelayed(hideCursor, 6000)
        }
    }

    private fun click() {
        if (mode == "player" && customView == null) {
            playerView.showController(); return
        }
        cursor.visibility = View.VISIBLE
        Util.main.removeCallbacks(hideCursor)
        Util.main.postDelayed(hideCursor, 6000)
        cursor.pulse()
        val loc = IntArray(2)
        root.getLocationInWindow(loc)
        val x = cx + loc[0]
        val y = cy + loc[1]
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        superDispatchTouch(down)
        Util.main.postDelayed({ superDispatchTouch(up); up.recycle(); down.recycle() }, 60)
    }

    private fun superDispatchTouch(e: MotionEvent) {
        window.superDispatchTouchEvent(e)
    }

    private fun scroll(dy: Float) {
        if (mode != "web" && customView == null) return
        val d = resources.displayMetrics.density
        @Suppress("DEPRECATION") val scale = web.scale.takeIf { it > 0 } ?: d
        val x = (cx / scale).toInt()
        val y = (cy / scale).toInt()
        val amount = (dy * 2.5f / d).toInt()
        web.evaluateJavascript(
            "(function(x,y,d){var e=document.elementFromPoint(x,y);" +
                "while(e&&e!==document.body&&e!==document.documentElement){var s=getComputedStyle(e);" +
                "if(/(auto|scroll)/.test(s.overflowY)&&e.scrollHeight>e.clientHeight){e.scrollBy(0,d);return;}e=e.parentElement;}" +
                "window.scrollBy(0,d);})($x,$y,$amount)", null
        )
    }

    // ---------------- Статус ----------------

    private val tick = object : Runnable {
        override fun run() {
            updateStatus()
            Util.main.postDelayed(this, 1000)
        }
    }

    private fun updateStatus() {
        val s = JSONObject().put("mode", mode).put("cursorMode", cursorMode)
        val p = player
        if (mode == "player" && p != null) {
            s.put("url", playerUrl).put("title", playerTitle.ifBlank { playerUrl })
            s.put("playing", p.isPlaying)
            s.put("position", p.currentPosition / 1000.0)
            s.put("duration", if (p.duration > 0) p.duration / 1000.0 else 0.0)
            s.put("speed", p.playbackParameters.speed.toDouble())
        } else if (mode == "web") {
            s.put("url", web.url ?: "").put("title", web.title ?: "")
            webStatus?.let {
                s.put("playing", it.optBoolean("playing"))
                s.put("position", it.optDouble("p", 0.0))
                s.put("duration", it.optDouble("d", 0.0))
            }
            web.evaluateJavascript("JSON.stringify(window.__tvrStatus||null)") { r ->
                webStatus = try {
                    val str = JSONTokener(r).nextValue() as? String
                    if (str == null || str == "null") null else JSONObject(str)
                } catch (e: Exception) {
                    null
                }
            }
        }
        TvBus.status = s
    }
}

/** Кружок-курсор для управления сайтом с телефона или пульта ТВ. */
class CursorView(ctx: Context) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private var pressed = false

    fun pulse() {
        pressed = true
        invalidate()
        postDelayed({ pressed = false; invalidate() }, 180)
    }

    override fun onDraw(canvas: Canvas) {
        val r = width / 3.5f
        val c = width / 3.5f + 2f
        fill.color = if (pressed) Color.parseColor("#3D7BFF") else Color.WHITE
        canvas.drawCircle(c, c, r, fill)
        canvas.drawCircle(c, c, r, stroke)
    }
}
