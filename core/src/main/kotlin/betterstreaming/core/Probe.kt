package betterstreaming.core

import java.util.UUID
import kotlin.concurrent.thread

/** Echter Test ohne App: `probe <TV-Code> <Link> <Link>` spielt beide Videos nacheinander am Fernseher. */
fun main(args: Array<String>) {
    require(args.size >= 3) { "Aufruf: <TV-Code> <YouTube-Link> <YouTube-Link>" }
    val links = args.drop(1).map { requireNotNull(YouTubeLink.parse(it)) { "Kein YouTube-Link: $it" } }
    val client = LoungeClient("Better Streaming", UUID.randomUUID().toString(), onState = { println("TV meldet: $it") })
    // "screen:<Kennung>" überspringt den TV-Code, z. B. mit einer Kennung vom Chromecast.
    val screen = if (args[0].startsWith("screen:")) Screen(args[0].removePrefix("screen:"), "Direkt") else client.pair(args[0])
    println("Gekoppelt mit ${screen.name}")
    client.use(screen)
    client.connect()
    thread(isDaemon = true) {
        while (true) runCatching { if (!client.listen()) Thread.sleep(500) }.onFailure { println("Meldungen: $it"); Thread.sleep(2_000) }
    }
    for (link in links) {
        client.play(link)
        Thread.sleep(System.getenv("PROBE_SECONDS")?.toLongOrNull()?.times(1000) ?: 20_000)
        val ok = client.state.videoId == link.videoId && client.state.status == PlayerState.Status.PLAYING
        println("${link.videoId}: ${if (ok) "läuft am Fernseher" else "NICHT bestätigt, ${client.state}"}")
    }
    client.pause()
    Thread.sleep(3_000)
    println("Nach Pause: ${client.state.status}")
    client.close()
}
