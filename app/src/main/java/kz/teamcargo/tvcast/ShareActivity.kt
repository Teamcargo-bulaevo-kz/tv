package kz.teamcargo.tvcast

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import org.json.JSONObject

/** «Поделиться → Отправить на ТВ» из любого приложения (браузер, YouTube, Telegram…). */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        val url = Util.extractUrl(raw)
        if (url == null) {
            Toast.makeText(this, "Ссылка не найдена", Toast.LENGTH_SHORT).show()
            finish(); return
        }
        if (Util.isTv(this)) { // сами и есть телевизор
            startActivity(Intent(this, TvActivity::class.java).putExtra("payload", JSONObject().put("url", url).toString()))
            finish(); return
        }
        val host = TvClient.host(this)
        if (host == null) {
            startActivity(Intent(this, RemoteActivity::class.java).putExtra("url", url))
            finish(); return
        }
        val app = applicationContext
        TvClient.post(host, "/api/open", JSONObject().put("url", url).put("mode", "auto")) { r ->
            if (r != null) Toast.makeText(app, "📺 Открываю на ТВ", Toast.LENGTH_SHORT).show()
            else {
                Toast.makeText(app, "ТВ не отвечает — откройте пульт", Toast.LENGTH_LONG).show()
                startActivity(Intent(app, RemoteActivity::class.java).putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        finish()
    }
}
