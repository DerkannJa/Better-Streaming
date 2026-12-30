package betterstreaming.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import betterstreaming.core.Service
import betterstreaming.core.crunchyrollLink

/** Was am Handy aufgehen soll; ohne [url] nur die App selbst. */
data class PhoneLink(val service: Service, val url: String? = null) {
    /** Eine Folge könnte sofort losspielen; das passiert am Handy nur auf ausdrücklichen Tipp. */
    val plays get() = url != null && "/watch" in url
}

/** Öffnet die installierte App eines Dienstes statt seiner Webseite. */
object PhoneApps {
    fun open(context: Context, link: PhoneLink): Boolean {
        val packages = context.packageManager
        val installed = packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .associate { it.activityInfo.packageName to it.loadLabel(packages).toString() }
        val app = link.service.phoneApp(installed)
        // Die Crunchyroll-App versteht nur eigene Links. Ohne Neubeginn käme sie bloß nach vorn, ohne den Link zu lesen.
        val own = link.url?.takeIf { link.service == Service.CRUNCHYROLL }?.let(::crunchyrollLink)?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(app).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK) }
        val page = link.url?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE) }
        // Kennt die App den Link nicht, geht wenigstens sie selbst auf; der Browser ist nur ohne App dran.
        val open = listOfNotNull(
            own.takeIf { app != null },
            app?.let { page?.let { p -> Intent(p).setPackage(app) } }, app?.let(packages::getLaunchIntentForPackage),
            page.takeIf { app == null }, Intent(Intent.ACTION_VIEW, Uri.parse(link.service.home)).takeIf { app == null },
        ).any { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
        if (open && own != null && app != null) askAgain(context.applicationContext, own)
        return open
    }

    private var lastAt = 0L

    /** Frisch gestartet fragt Crunchyroll erst nach dem Profil und vergisst dabei die Folge. Ein Tipp auf die Meldung holt sie zurück. */
    private fun askAgain(app: Context, link: Intent) {
        val now = SystemClock.elapsedRealtime()
        val fresh = lastAt == 0L || now - lastAt > 10 * 60_000L
        lastAt = now
        if (!fresh || !Updates.mayNotify(app)) return
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_HIGH))
        val start = PendingIntent.getActivity(app, 79, link, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val note = Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_play).setContentTitle("Profil gewählt? Folge starten")
            .setContentText("Nur nötig, wenn Crunchyroll auf der Startseite stehen bleibt.").setContentIntent(start).setAutoCancel(true).setTimeoutAfter(120_000).build()
        Handler(Looper.getMainLooper()).postDelayed({ manager.notify(79, note) }, 3_000)
    }

    private const val CHANNEL = "Folge starten"
}
