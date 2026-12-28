package betterstreaming.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import betterstreaming.core.PlayerState.Status
import betterstreaming.core.Segment
import betterstreaming.core.SponsorSkip
import betterstreaming.core.VideoInfo
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Läuft neben der Oberfläche mit: Sponsorblöcke, Einschlaftimer, Titel, zuletzt gesehen, Sperrbildschirm und Widget. */
class Watch(private val app: Context, private val remote: TvRemote, private val info: VideoInfo = VideoInfo()) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val segments = MutableStateFlow(emptyMap<String, List<Segment>>())
    private val skips = ConcurrentHashMap<String, SponsorSkip>()

    init {
        // Titel für alles, was angezeigt wird.
        scope.launch {
            remote.ui.map { ui -> (listOfNotNull(ui.player.videoId, ui.last?.id) + ui.queue.map { it.id }).toSet() - ui.titles.keys }.distinctUntilChanged().collectLatest { missing ->
                missing.forEach { id -> quietly { info.title(id) }?.let { remote.named(id, it) } }
            }
        }
        scope.launch {
            remote.ui.map { ui -> if (ui.skipSponsors) ui.links.values.mapNotNull { it.player.videoId }.toSet() else emptySet() }.distinctUntilChanged().collectLatest { videos ->
                videos.filter { it !in segments.value }.forEach { id -> quietly { info.sponsored(id) }?.let { found -> segments.update { it + (id to found) } } }
            }
        }
        scope.launch {
            var before = LinkState()
            remote.ui.map { it.shown }.distinctUntilChanged().collect { now ->
                val id = now.player.videoId
                // Beim Trennen meldet der Fernseher keine Stelle mehr; es zählt die davor.
                val old = before.player.videoId
                if (old != null && old != id) remote.seen(resumeAt(old, before))
                if (id != null && now.player.duration > 0 && now.player.status in setOf(Status.PLAYING, Status.PAUSED)) remote.seen(resumeAt(id, now))
                if (id != null && id != old) remote.started(id)
                before = now
            }
        }
        scope.launch { remote.ui.map { it.player.status == Status.PLAYING }.distinctUntilChanged().collect { if (it) showControls() } }
        scope.launch { remote.ui.map { Triple(it.names, it.title, it.player.status to it.last) }.distinctUntilChanged().collect { TvWidget.refresh(app) } }
        scope.launch { combine(remote.ui, segments, ::needed).distinctUntilChanged().collectLatest { if (it) awake { while (true) { tick(); delay(400) } } } }
    }

    /** Nur dann muss das Handy mitrechnen und wach bleiben. */
    private fun needed(ui: RemoteUi, known: Map<String, List<Segment>>) = ui.sleep?.at != null || ui.links.values.any {
        it.player.status == Status.PLAYING && (ui.sleep != null || ui.skipSponsors && !known[it.player.videoId].isNullOrEmpty())
    }

    private fun tick() {
        val ui = remote.ui.value
        if (ui.skipSponsors) remote.activeLinks().forEach { link ->
            val now = link.state
            val id = now.player.videoId
            if (id == null || now.player.status != Status.PLAYING) return@forEach
            val target = skips.getOrPut(link.tv.key) { SponsorSkip() }.target(id, now.positionNow(), segments.value[id].orEmpty()) ?: return@forEach
            link.control({}) { seekTo(minOf(target, now.player.duration.takeIf { it > 0 } ?: target)) }
        }
        val sleep = ui.sleep ?: return
        val over = if (sleep.at != null) SystemClock.elapsedRealtime() >= sleep.at else ui.player.videoId != sleep.video || atEnd(ui.shown)
        if (!over) return
        remote.stayAwake()
        if (ui.playing) remote.pause()
    }

    private fun atEnd(s: LinkState) = s.player.duration > 0 && s.player.status == Status.PLAYING && s.positionNow() >= s.player.duration - 1.5

    /** Ohne Wecksperre schläft das Handy bei dunklem Bildschirm ein und verpasst Sponsorblock und Timer. */
    @SuppressLint("WakelockTimeout")
    private suspend fun awake(block: suspend () -> Unit) {
        val lock = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterStreaming:Takt")
        lock.acquire(6 * 3_600_000L)
        try { block() } finally { if (lock.isHeld) lock.release() }
    }

    private fun showControls() {
        // Aus dem Hintergrund verbietet Android den Start manchmal; dann fehlt nur die Anzeige.
        runCatching { app.startForegroundService(Intent(app, PlayerService::class.java)) }.onFailure { Log.i("BetterStreaming", "Sperrbildschirm: $it") }
    }

    private fun <T> quietly(block: () -> T): T? = runCatching(block).onFailure { Log.i("BetterStreaming", "Zusatzangaben: $it") }.getOrNull()

    companion object {
        /** Fast zu Ende Gesehenes beginnt wieder vorn. */
        internal fun resumeAt(id: String, s: LinkState): Video {
            val at = s.positionNow()
            return Video(id, if (s.player.duration > 0 && at > s.player.duration * 0.95) 0.0 else at)
        }
    }
}
