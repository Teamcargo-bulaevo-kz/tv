package kz.teamcargo.tvcast

import org.json.JSONObject

/** Связь между фоновым сервером (TvService) и экраном (TvActivity). */
object TvBus {
    @Volatile var activity: TvActivity? = null
    @Volatile var status: JSONObject = JSONObject().put("mode", "idle")
    /** Ссылка, пришедшая пока экран был закрыт. */
    @Volatile var pendingOpen: JSONObject? = null
}
