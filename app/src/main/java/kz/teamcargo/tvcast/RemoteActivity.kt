package kz.teamcargo.tvcast

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

/** Телефон: пульт управления ТВ. */
class RemoteActivity : AppCompatActivity() {

    private lateinit var tvName: TextView
    private lateinit var status: TextView
    private lateinit var seek: SeekBar
    private lateinit var urlEdit: EditText
    private lateinit var textEdit: EditText
    private lateinit var speedBtn: Button

    private var host: String? = null
    private var discovery: Discovery? = null
    private var seeking = false
    private var speed = 1.0
    private var resumed = false

    // накопление движений курсора
    private var accDx = 0f
    private var accDy = 0f
    private var accScroll = 0f
    private var sending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Util.isTv(this)) { // на телевизоре сразу открываем экран-приёмник
            startActivity(Intent(this, TvActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_remote)
        title = "TV Cast — пульт"
        tvName = findViewById(R.id.tvName)
        status = findViewById(R.id.status)
        seek = findViewById(R.id.seek)
        urlEdit = findViewById(R.id.url)
        textEdit = findViewById(R.id.text)
        speedBtn = findViewById(R.id.btnSpeed)

        host = TvClient.host(this)
        updateName()

        findViewById<View>(R.id.btnFind).setOnClickListener { showFindDialog() }
        findViewById<View>(R.id.btnSend).setOnClickListener { sendUrl("auto") }
        findViewById<View>(R.id.btnSend).setOnLongClickListener { chooseModeAndSend(); true }
        urlEdit.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_GO) { sendUrl("auto"); true } else false
        }
        findViewById<View>(R.id.btnBrowser).setOnClickListener {
            startActivity(Intent(this, BrowserActivity::class.java).putExtra("url", urlEdit.text.toString()))
        }
        findViewById<View>(R.id.btnPaste).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            urlEdit.setText(Util.extractUrl(t) ?: t ?: "")
        }

        bind(R.id.btnHome, "home")
        bind(R.id.btnRw60, "seek", -60)
        bind(R.id.btnRw10, "seek", -10)
        bind(R.id.btnToggle, "toggle")
        bind(R.id.btnFf10, "seek", 10)
        bind(R.id.btnFf60, "seek", 60)
        bind(R.id.btnStop, "stop")
        bind(R.id.btnVolDown, "vol_down")
        bind(R.id.btnMute, "mute")
        bind(R.id.btnVolUp, "vol_up")
        bind(R.id.btnFull, "fullscreen")
        bind(R.id.btnBack, "back")
        bind(R.id.btnReload, "reload")
        bind(R.id.btnCursor, "cursor")
        bind(R.id.btnZoomIn, "zoom_in")
        bind(R.id.btnZoomOut, "zoom_out")
        bindKey(R.id.btnUp, "up")
        bindKey(R.id.btnDown, "down")
        bindKey(R.id.btnLeft, "left")
        bindKey(R.id.btnRight, "right")
        bindKey(R.id.btnOk, "ok")
        speedBtn.setOnClickListener {
            speed = when (speed) { 1.0 -> 1.25; 1.25 -> 1.5; 1.5 -> 2.0; 2.0 -> 0.75; else -> 1.0 }
            speedBtn.text = "${speed}x"
            cmd(JSONObject().put("cmd", "speed").put("value", speed))
        }

        findViewById<View>(R.id.btnText).setOnClickListener { sendText() }
        textEdit.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) { sendText(); cmd(JSONObject().put("cmd", "enter")); true } else false
        }
        bind(R.id.btnBksp, "backspace")
        bind(R.id.btnEnter, "enter")

        val pad = findViewById<TouchpadView>(R.id.pad)
        pad.onMove = { dx, dy -> accDx += dx; accDy += dy; flushMoves() }
        pad.onScroll = { d -> accScroll += d; flushMoves() }
        pad.onClick = { cmd(JSONObject().put("cmd", "click")) }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(s: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(s: SeekBar) {
                seeking = false
                cmd(JSONObject().put("cmd", "seekto").put("value", s.progress))
            }
        })

        handleIntent(intent)
        if (host == null) showFindDialog()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        i?.getStringExtra("url")?.let { urlEdit.setText(it) }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Util.main.post(poll)
    }

    override fun onPause() {
        resumed = false
        Util.main.removeCallbacks(poll)
        super.onPause()
    }

    override fun onDestroy() {
        discovery?.stop()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Этот телефон как экран (приёмник)")
        menu.add(0, 2, 0, "Ввести IP телевизора")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> startActivity(Intent(this, TvActivity::class.java))
            2 -> askIp()
        }
        return true
    }

    /** Кнопки громкости телефона → громкость ТВ. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (host != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> { cmd(JSONObject().put("cmd", "vol_up")); return true }
                KeyEvent.KEYCODE_VOLUME_DOWN -> { cmd(JSONObject().put("cmd", "vol_down")); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------------- Команды ----------------

    private fun bind(id: Int, c: String, value: Int? = null) {
        findViewById<View>(id).setOnClickListener {
            val j = JSONObject().put("cmd", c)
            if (value != null) j.put("value", value)
            cmd(j)
        }
    }

    private fun bindKey(id: Int, k: String) = findViewById<View>(id).setOnClickListener {
        cmd(JSONObject().put("cmd", "key").put("value", k))
    }

    private fun requireHost(): String? {
        val h = host
        if (h == null) {
            Toast.makeText(this, "Сначала выберите телевизор", Toast.LENGTH_SHORT).show()
            showFindDialog()
        }
        return h
    }

    private fun cmd(j: JSONObject) {
        val h = requireHost() ?: return
        TvClient.post(h, "/api/cmd", j) { r ->
            if (r == null) Toast.makeText(this, "ТВ не отвечает", Toast.LENGTH_SHORT).show()
        }
    }

    private fun flushMoves() {
        val h = host ?: return
        if (sending) return
        val j = when {
            accScroll != 0f -> JSONObject().put("cmd", "scroll").put("dy", accScroll.toDouble()).also { accScroll = 0f }
            accDx != 0f || accDy != 0f -> JSONObject().put("cmd", "move").put("dx", accDx.toDouble()).put("dy", accDy.toDouble())
                .also { accDx = 0f; accDy = 0f }
            else -> return
        }
        sending = true
        TvClient.postFast(h, j) {
            sending = false
            if (accDx != 0f || accDy != 0f || accScroll != 0f) flushMoves()
        }
    }

    private fun sendUrl(mode: String) {
        val raw = urlEdit.text.toString().trim()
        if (raw.isEmpty()) { Toast.makeText(this, "Вставьте ссылку", Toast.LENGTH_SHORT).show(); return }
        val h = requireHost() ?: return
        val url = Util.normalizeUrl(Util.extractUrl(raw) ?: raw)
        TvClient.post(h, "/api/open", JSONObject().put("url", url).put("mode", mode)) { r ->
            Toast.makeText(this, if (r != null) "Открываю на ТВ" else "ТВ не отвечает", Toast.LENGTH_SHORT).show()
        }
    }

    private fun chooseModeAndSend() {
        AlertDialog.Builder(this)
            .setTitle("Как открыть на ТВ?")
            .setItems(arrayOf("Автоматически", "Как сайт (браузер)", "Как видеопоток (плеер)")) { _, w ->
                sendUrl(arrayOf("auto", "web", "player")[w])
            }.show()
    }

    private fun sendText() {
        val t = textEdit.text.toString()
        if (t.isEmpty()) return
        cmd(JSONObject().put("cmd", "text").put("value", t))
        textEdit.setText("")
    }

    // ---------------- Статус ----------------

    private val poll = object : Runnable {
        override fun run() {
            val h = host
            if (h != null) {
                TvClient.get(h, "/api/status") { s -> if (resumed) showStatus(s) }
            }
            if (resumed) Util.main.postDelayed(this, 1500)
        }
    }

    @SuppressLint("SetTextI18n")
    private fun showStatus(s: JSONObject?) {
        if (s == null) {
            status.text = "⚠ Нет связи с ТВ. Откройте TV Cast на телевизоре."
            return
        }
        val modeName = when (s.optString("mode")) {
            "web" -> "🌐"
            "player" -> "🎬"
            else -> "💤 ожидание"
        }
        val title = s.optString("title").ifBlank { s.optString("url") }
        val pos = s.optDouble("position", 0.0)
        val dur = s.optDouble("duration", 0.0)
        val time = if (dur > 0) "  ${Util.fmtTime(pos)} / ${Util.fmtTime(dur)}" else ""
        val play = if (s.has("playing")) (if (s.optBoolean("playing")) " ▶" else " ⏸") else ""
        status.text = "$modeName$play$time  $title"
        if (dur > 0) {
            seek.visibility = View.VISIBLE
            if (!seeking) {
                seek.max = dur.toInt()
                seek.progress = pos.toInt()
            }
        } else seek.visibility = View.INVISIBLE
    }

    // ---------------- Выбор ТВ ----------------

    private fun updateName() {
        tvName.text = if (host == null) "ТВ не выбран" else "📺 ${TvClient.name(this) ?: host}"
    }

    private fun select(name: String, h: String) {
        host = h
        TvClient.save(this, h, name)
        updateName()
        Toast.makeText(this, "Подключено: $name", Toast.LENGTH_SHORT).show()
    }

    private fun showFindDialog() {
        val names = ArrayList<String>()
        val hosts = ArrayList<String>()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        fun add(n: String, h: String) {
            if (hosts.contains(h)) return
            hosts.add(h); names.add("$n  ($h)"); adapter.notifyDataSetChanged()
        }
        val d = AlertDialog.Builder(this)
            .setTitle("Телевизоры в сети (Wi-Fi)")
            .setAdapter(adapter) { _, w -> select(names[w].substringBefore("  ("), hosts[w]) }
            .setPositiveButton("Ввести IP") { _, _ -> askIp() }
            .setNeutralButton("Сканировать", null)
            .setNegativeButton("Закрыть", null)
            .create()
        discovery?.stop()
        val disc = Discovery(this) { n, h -> add(n, h) }
        discovery = disc
        disc.start()
        d.setOnDismissListener { disc.stop() }
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { b ->
                b.isEnabled = false
                (b as Button).text = "Ищу…"
                disc.scan {
                    b.isEnabled = true
                    b.text = "Сканировать"
                    if (hosts.isEmpty()) Toast.makeText(this, "Не найдено. ТВ включён и TV Cast на нём открыт?", Toast.LENGTH_LONG).show()
                }
            }
        }
        d.show()
    }

    private fun askIp() {
        val e = EditText(this).apply {
            hint = "например 192.168.1.50"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(host ?: "")
        }
        AlertDialog.Builder(this)
            .setTitle("IP телевизора (показан на экране ТВ)")
            .setView(e)
            .setPositiveButton("OK") { _, _ ->
                val h = e.text.toString().trim().removePrefix("http://").substringBefore('/')
                    .removeSuffix(":${Util.PORT}")
                if (h.isNotEmpty()) select(h, h)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
