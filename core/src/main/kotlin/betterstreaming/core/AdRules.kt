package betterstreaming.core

import java.io.BufferedReader
import java.net.URI

/**
 * Regeln im EasyList-Format, soweit sie ohne Kenntnis der Anfrageart sicher sind: ganze Adressen, feste Pfade und
 * auszublendende Flächen. Alles andere wird übergangen, lieber eine Anzeige zu viel als eine kaputte Seite.
 */
class AdRules private constructor(
    private val always: AdHosts, private val foreign: AdHosts, private val paths: Map<String, List<Path>>,
    private val generic: List<String>, private val special: Map<String, List<String>>, private val spared: Map<String, Set<String>>, private val plain: Set<String>,
) {
    /** [sites]: gilt nur dort; leer heißt überall. */
    private class Path(val start: String, val sites: List<String>, val foreign: Boolean)

    val size get() = always.size + foreign.size + paths.size + special.size + generic.size

    /** [page]: Adresse der Seite, die [url] lädt. Ohne sie zählen nur Regeln, die überall gelten. */
    fun blocks(url: String, page: String = ""): Boolean {
        val target = url.substringAfter("://", "").ifEmpty { return false }
        val host = target.takeWhile { it !in "/?#:" }.lowercase(); val path = target.drop(host.length).let { if (it.startsWith(":")) it.dropWhile { c -> c != '/' } else it }
        val own = host(page)
        // Die eigene Seite eines Werbenetzes soll sich öffnen lassen.
        val other = own.isNotEmpty() && AdHosts.site(own) != AdHosts.site(host)
        if ((own.isEmpty() || other) && always.blocks(host) || other && foreign.blocks(host)) return true
        return up(host).any { h -> paths[h]?.any { p -> path.startsWith(p.start) && (!p.foreign || other) && (p.sites.isEmpty() || up(own).any { it in p.sites }) } == true }
    }

    /** Stilregeln, die Werbeflächen auf [host] ausblenden. */
    fun css(host: String): String {
        val names = up(host.lowercase()).toList()
        val not = names.flatMap { spared[it].orEmpty() }.toSet()
        val own = names.flatMap { special[it].orEmpty() }
        return ((if (names.any { it in plain }) emptyList() else generic) + own).filter { it !in not }.joinToString("\n") { "$it{display:none!important}" }
    }

    companion object {
        val NONE = read(emptyList())
        private val HOST = Regex("""\|\|([a-z0-9.-]+)\^(?:\$(third-party))?""")
        private val PATH = Regex("""\|\|([a-z0-9.-]+)(/[^*^$|]{3,})(?:\$(.+))?""")
        private val PLAIN = Regex("""@@\|\|([a-z0-9.-]+)\^?\$(?:generichide|elemhide)""")
        private val TYPES = setOf("script", "image", "subdocument", "xmlhttprequest", "stylesheet", "third-party")
        /** Nur was jeder Browser versteht; Textsuche und Skripte kann eine Stilregel nicht. */
        private val ODD = Regex(""":-abp-|:has-text|:matches|:upward|:remove|:style|:xpath|:min-text|[{}]|^\+js|^\^""")
        /** IMDbs eigene Werbeflächen, die in den Listen fehlen. */
        private val EXTRA = mapOf("imdb.com" to listOf("""[class*="AdhesionAdSlot"]""", """[aria-label="Sponsored Content"]""", """[aria-label*="Sponsored Advertisement"]""", """[class*="nas-slot"]""", """div[id^="IMDB_ADS_"]"""))

        private fun host(url: String) = runCatching { URI(url.takeWhile { it !in "?#" }).host }.getOrNull().orEmpty().lowercase()
        private fun up(host: String) = generateSequence(host.ifEmpty { null }) { it.substringAfter('.', "").ifEmpty { null } }.filter { '.' in it }

        fun read(lists: List<BufferedReader>): AdRules {
            val always = StringBuilder(); val foreign = StringBuilder(); val paths = HashMap<String, MutableList<Path>>()
            val generic = LinkedHashSet<String>(); val special = HashMap<String, MutableList<String>>(); val spared = HashMap<String, MutableSet<String>>(); val plain = HashSet<String>()
            fun line(line: String) {
                if (line.isEmpty() || line[0] == '!' || line[0] == '[') return
                val hide = line.indexOf("##"); val keep = line.indexOf("#@#")
                if (keep >= 0) { val rule = line.substring(keep + 3); line.substring(0, keep).split(',').filter { it.isNotEmpty() && it[0] != '~' }.forEach { spared.getOrPut(it) { HashSet() } += rule }; return }
                if (hide >= 0) {
                    val rule = line.substring(hide + 2); if (ODD.containsMatchIn(rule)) return
                    val sites = line.substring(0, hide).split(',').filter { it.isNotEmpty() }
                    sites.filter { it[0] == '~' }.forEach { spared.getOrPut(it.drop(1)) { HashSet() } += rule }
                    val on = sites.filter { it[0] != '~' }
                    if (on.isEmpty()) generic += rule else on.forEach { special.getOrPut(it) { ArrayList() } += rule }
                    return
                }
                if (line.startsWith("@@")) { PLAIN.matchEntire(line)?.let { plain += it.groupValues[1] }; return }
                if (!line.startsWith("||")) return
                HOST.matchEntire(line)?.let { (if (it.groupValues[2].isEmpty()) always else foreign).append(it.groupValues[1]).append('\n'); return }
                val (host, path, options) = PATH.matchEntire(line)?.destructured ?: return
                var sites = emptyList<String>(); var far = false
                for (option in options.split(',').filter { it.isNotEmpty() }) when {
                    option == "third-party" -> far = true
                    option in TYPES -> Unit
                    option.startsWith("domain=") && '~' !in option -> sites = option.removePrefix("domain=").split('|')
                    else -> return
                }
                paths.getOrPut(host) { ArrayList(1) } += Path(path, sites, far)
            }
            lists.forEach { list -> list.useLines { all -> all.forEach { line(it.trim()) } } }
            if (lists.isNotEmpty()) EXTRA.forEach { (site, rules) -> special.getOrPut(site) { ArrayList() } += rules }
            fun hosts(text: StringBuilder) = AdHosts.read(listOf(text.toString().reader().buffered()))
            return AdRules(hosts(always), hosts(foreign), paths, generic.toList(), special, spared, plain)
        }
    }
}
