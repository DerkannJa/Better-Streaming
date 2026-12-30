package betterstreaming.core

import java.io.BufferedReader

/** Werbeadressen als sortierte Prüfsummen: rund 170.000 Einträge in 1,4 MB statt vieler Textobjekte. */
class AdHosts(private val sums: LongArray) {
    val size get() = sums.size

    /** Trifft auch alle Unteradressen eines Eintrags. */
    fun blocks(host: String?): Boolean {
        var rest = host?.lowercase()?.trimEnd('.') ?: return false
        while ('.' in rest) {
            if (sums.binarySearch(sum(rest)) >= 0) return true
            rest = rest.substringAfter('.')
        }
        return false
    }

    companion object {
        /** Eine Adresse je Zeile, „#“ leitet Kommentare ein. */
        fun read(lists: List<BufferedReader>): AdHosts {
            val all = HashSet<Long>()
            lists.forEach { list -> list.forEachLine { line -> line.trim().lowercase().let { if (it.isNotEmpty() && it[0] != '#' && '.' in it) all += sum(it) } } }
            return AdHosts(all.toLongArray().apply { sort() })
        }

        private fun sum(text: String): Long {
            var hash = -0x340d631b7bdddcdbL // FNV-1a
            for (c in text) hash = (hash xor c.code.toLong()) * 0x100000001b3L
            return hash
        }

        private val SHARED = setOf("co", "com", "net", "org", "ac", "gov", "edu")

        /** „video.beispiel.de“ und „www.beispiel.de“ sind dieselbe Seite. */
        fun site(host: String?): String {
            val parts = host.orEmpty().lowercase().split('.')
            val keep = if (parts.size > 2 && parts.last().length == 2 && parts[parts.size - 2] in SHARED) 3 else 2
            return parts.takeLast(keep).joinToString(".")
        }
    }
}
