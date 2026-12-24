package betterstreaming.core

import java.util.Base64

/**
 * YouTube-Anmeldung für Geräte ohne eigenes Konto (Chromecast). Aufbau wie in YouTubes Webversion.
 * Enthält Zugangsdaten: nur an YouTube senden, nie speichern oder protokollieren.
 */
class Account private constructor(
    private val cookies: String,
    private val identityToken: String,
    private val userAgent: String,
    private val proof: String,
    /** Welches Google-Konto und welcher Kanal gemeint ist, falls im Handy mehrere angemeldet sind. */
    internal val parameters: Map<String, Any>,
) {
    /** Cookies erneuern sich laufend; verglichen wird nur, was das Konto ausmacht. */
    internal fun sameAs(other: Account?) = other != null && proof == other.proof && parameters == other.parameters

    internal fun headers() = buildMap {
        put("Cookie", cookies)
        put("Origin", ORIGIN)
        put("Referer", "$ORIGIN/")
        put("User-Agent", userAgent)
        put("x-youtube-lounge-xsrf-token", proof)
        if (identityToken.isNotEmpty()) put("x-youtube-identity-token", identityToken)
    }

    override fun toString() = "Account"

    companion object {
        const val ORIGIN = "https://www.youtube.com"

        /** Liefert null, wenn in den Cookies keine Anmeldung steckt. */
        fun from(cookies: String?, index: String, channel: String, identityToken: String, userAgent: String): Account? {
            val values = cookies.orEmpty().split(';').associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
            fun value(vararg names: String) = names.firstNotNullOfOrNull { n -> values[n]?.ifEmpty { null } }.orEmpty()
            val first = value("SAPISID", "__Secure-1PAPISID")
            val third = value("__Secure-3PAPISID")
            if (first.isEmpty() && third.isEmpty()) return null
            fun encode(s: String) = Base64.getUrlEncoder().encodeToString(s.toByteArray())
            return Account(
                cookies.orEmpty(), identityToken, userAgent, encode("," + encode(first) + "," + encode(third)),
                buildMap { put("authuser", index.ifEmpty { "0" }); if (channel.isNotEmpty()) put("pageId", channel) },
            )
        }
    }
}
