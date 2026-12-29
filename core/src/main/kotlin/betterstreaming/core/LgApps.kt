package betterstreaming.core

import org.json.JSONArray
import org.json.JSONObject

/** Startet Apps auf LG-Fernsehern (webOS, SSAP). Die Leitung selbst kommt von außen, damit sich der Ablauf ohne Fernseher testen lässt. */
class LgApps(private val line: Line, private var key: String, private val onKey: (String) -> Unit) {
    interface Line {
        fun send(text: String)
        /** Nächste Nachricht oder null nach Ablauf von [seconds]. */
        fun receive(seconds: Long): String?
    }

    /** Gibt den Namen der gestarteten App zurück. */
    fun open(service: Service, url: String?): String {
        register()
        val apps = request("com.webos.applicationManager/listLaunchPoints", JSONObject()).optJSONArray("launchPoints") ?: JSONArray()
        val app = (0 until apps.length()).map { apps.getJSONObject(it) }.firstOrNull { app ->
            val names = (app.optString("id") + " " + app.optString("title")).lowercase()
            service.packages.any { it in names } || service.label.lowercase() in names
        } ?: throw IllegalStateException("${service.label} ist dort nicht installiert")
        val start = JSONObject().put("id", app.getString("id"))
        if (url != null) content(service, url)?.let { (name, value) -> start.put(name, value) }
        val answer = request("system.launcher/launch", start)
        check(answer.optBoolean("returnValue", true)) { "${service.label} lässt sich dort nicht starten" }
        return app.optString("title", service.label)
    }

    /** Spielt eine Videoadresse im Mediaplayer des Fernsehers. */
    fun video(url: String, type: String, title: String) {
        register()
        val answer = request("media.viewer/open", JSONObject().put("target", url).put("title", title).put("mimeType", type))
        check(answer.optBoolean("returnValue", true)) { "Das Video lässt sich dort nicht öffnen" }
    }

    /** „play“, „pause“ oder „stop“. */
    fun media(command: String) { register(); request("media.controls/$command", JSONObject()) }

    private fun content(service: Service, url: String): Pair<String, Any>? {
        if (service != Service.NETFLIX) return "params" to JSONObject().put("contentTarget", url)
        val id = Regex("""/(?:title|watch)/(\d+)""").find(url)?.groupValues?.get(1) ?: return null
        return "contentId" to "m=http%3A%2F%2Fapi.netflix.com%2Fcatalog%2Ftitles%2Fmovies%2F$id&source_type=4"
    }

    private fun register(signed: Boolean = true) {
        // Öffentlich bekannte Anmeldung der LG-Fernbedienungs-App, wie sie auch Home Assistant nutzt.
        val payload = JSONObject(LgApps::class.java.getResource("/lg-anmeldung.json")!!.readText())
        if (!signed) payload.getJSONObject("manifest").apply { remove("signatures"); remove("signed") }
        if (key.isNotEmpty()) payload.put("client-key", key)
        line.send(JSONObject().put("type", "register").put("id", "register").put("payload", payload).toString())
        while (true) {
            // Beim ersten Mal wartet der Fernseher auf die Fernbedienung.
            val answer = line.receive(60)?.let(::JSONObject) ?: throw IllegalStateException("Bitte die Anfrage am Fernseher mit der Fernbedienung bestätigen")
            when (answer.optString("type")) {
                "registered" -> {
                    val fresh = answer.optJSONObject("payload")?.optString("client-key").orEmpty()
                    if (fresh.isNotEmpty() && fresh != key) { key = fresh; onKey(fresh) }
                    return
                }
                // Neuere Geräte lehnen die Signatur ab.
                "error" -> if (signed) return register(false) else throw IllegalStateException("Der Fernseher hat die Verbindung abgelehnt (${answer.optString("error")})")
            }
        }
    }

    private var count = 0
    private fun request(path: String, payload: JSONObject): JSONObject {
        val id = "r${++count}"
        line.send(JSONObject().put("type", "request").put("id", id).put("uri", "ssap://$path").put("payload", payload).toString())
        while (true) {
            val answer = line.receive(10)?.let(::JSONObject) ?: throw LoungeException("Der Fernseher antwortet nicht")
            if (answer.optString("id") != id) continue
            if (answer.optString("type") == "error") throw IllegalStateException("Der Fernseher meldet: ${answer.optString("error")}")
            return answer.optJSONObject("payload") ?: JSONObject()
        }
    }
}
