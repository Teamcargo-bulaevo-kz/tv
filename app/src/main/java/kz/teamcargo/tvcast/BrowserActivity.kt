package kz.teamcargo.tvcast

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.util.Collections

/**
 * Браузер на телефоне: находите фильм, жмёте «📺 Страницу» — сайт откроется на ТВ,
 * или «🎬 Видео» — найденный прямой поток уйдёт в плеер ТВ (лучшее качество и перемотка).
 */
class BrowserActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var urlEdit: EditText
    private lateinit var mediaBtn: Button
    private val media: MutableList<String> = Collections.synchronizedList(ArrayList())

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Браузер → ТВ"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#111318")) }
        val bar1 = LinearLayout(this)
        urlEdit = EditText(this).apply {
            hint = "Адрес или поиск"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_GO
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_GO) { go(); true } else false }
        }
        bar1.addView(urlEdit, LinearLayout.LayoutParams(0, -2, 1f))
        bar1.addView(Button(this).apply { text = "Go"; setOnClickListener { go() } })
        val bar2 = LinearLayout(this)
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }
        bar2.addView(btn("◀") { if (web.canGoBack()) web.goBack() }, LinearLayout.LayoutParams(0, -2, 0.6f))
        bar2.addView(btn("📺 Страницу") { send(web.url ?: return@btn, "web", "") }, LinearLayout.LayoutParams(0, -2, 1.4f))
        mediaBtn = btn("🎬 Видео (0)") { chooseMedia() }
        bar2.addView(mediaBtn, LinearLayout.LayoutParams(0, -2, 1.4f))
        web = WebView(this)
        root.addView(bar1)
        root.addView(bar2)
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        WebTools.setup(web, desktop = false)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme ?: return true
                return s != "http" && s != "https"
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url.toString()
                if (WebTools.isAd(request.url.host)) return WebTools.empty()
                if (Util.isMedia(u) && !u.contains(".ts?") && !media.contains(u)) {
                    media.add(u)
                    runOnUiThread { mediaBtn.text = "🎬 Видео (${media.size})" }
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                urlEdit.setText(url)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?) = false
        }
        onBackPressedDispatcher.addCallback(this) { if (web.canGoBack()) web.goBack() else finish() }

        val start = intent.getStringExtra("url")?.takeIf { it.isNotBlank() }
        web.loadUrl(if (start != null) Util.normalizeUrl(start) else "https://www.google.com")
    }

    override fun onDestroy() {
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    private fun go() {
        media.clear()
        mediaBtn.text = "🎬 Видео (0)"
        web.loadUrl(Util.normalizeUrl(urlEdit.text.toString()))
    }

    private fun chooseMedia() {
        val list = synchronized(media) { ArrayList(media) }
        if (list.isEmpty()) {
            Toast.makeText(this, "Запустите видео на странице — поток появится здесь", Toast.LENGTH_LONG).show()
            return
        }
        list.reverse() // свежие сверху; .m3u8 обычно лучший вариант
        list.sortBy { if (it.contains(".m3u8")) 0 else 1 }
        AlertDialog.Builder(this)
            .setTitle("Отправить поток на ТВ")
            .setItems(list.map { it.substringAfterLast('/').take(80).ifBlank { it } }.toTypedArray()) { _, w ->
                web.evaluateJavascript("(function(){var v=document.querySelector('video');if(v)v.pause();})()", null)
                send(list[w], "player", web.url ?: "")
            }.show()
    }

    private fun send(url: String, mode: String, referer: String) {
        val h = TvClient.host(this)
        if (h == null) { Toast.makeText(this, "Сначала выберите ТВ в пульте", Toast.LENGTH_SHORT).show(); return }
        val j = JSONObject().put("url", url).put("mode", mode).put("referer", referer).put("title", web.title ?: "")
        TvClient.post(h, "/api/open", j) { r ->
            Toast.makeText(this, if (r != null) "Отправлено на ТВ" else "ТВ не отвечает", Toast.LENGTH_SHORT).show()
        }
    }
}
