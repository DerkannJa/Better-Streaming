package betterstreaming.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import betterstreaming.core.Service
import betterstreaming.core.crunchyrollLink

/** Was am Handy aufgehen soll; ohne [url] nur die App selbst. */
data class PhoneLink(val service: Service, val url: String? = null) {
    /** Eine Folge könnte sofort losspielen; das passiert am Handy nur auf ausdrücklichen Tipp. */
    val plays get() = url != null && "/watch" in url
}

/** Öffnet die installierte App eines Dienstes statt seiner Webseite. */
object PhoneApps {
    private fun find(context: Context, service: Service): String? {
        val packages = context.packageManager
        return service.phoneApp(packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).associate { it.activityInfo.packageName to it.loadLabel(packages).toString() })
    }

    fun installed(context: Context, service: Service) = find(context, service) != null

    fun open(context: Context, link: PhoneLink): Boolean {
        val app = find(context, link.service)
        if (app != null && link.service == Service.CRUNCHYROLL && link.url != null && crunchyrollLink(link.url) != null) return Crunchyroll.open(context, app, link.url)
        val page = link.url?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE) }
        // Kennt die App den Link nicht, geht wenigstens sie selbst auf; der Browser ist nur ohne App dran.
        return listOfNotNull(
            app?.let { page?.let { p -> Intent(p).setPackage(app) } }, app?.let(context.packageManager::getLaunchIntentForPackage),
            page.takeIf { app == null }, Intent(Intent.ACTION_VIEW, Uri.parse(link.service.home)).takeIf { app == null },
        ).any { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    /**
     * Crunchyroll sagt nirgends, welche Links die Handy-App annimmt, und vergisst die Folge bei der Profilwahl.
     * Ist [ProfileHelper] eingerichtet, erledigt er das. Sonst bietet eine Meldung an, sie noch einmal oder auf einem anderen Weg zu starten,
     * und zwar nur beim ersten Start seit [PAUSE]. Der zuletzt gewählte Weg gilt künftig zuerst.
     */
    object Crunchyroll {
        private const val CHANNEL = "Folge starten"
        private const val NOTE = 79
        private const val PAUSE = 30 * 60_000L

        /** Die Wege, die die installierte App laut Android annimmt. */
        internal fun ways(context: Context, app: String, url: String): List<Pair<String, Intent>> {
            val own = crunchyrollLink(url) ?: return emptyList()
            return listOf("episode" to own, "watch" to own.replace("://episode/", "://watch/"), "web" to url).distinctBy { it.second }
                // Der Zusatz macht jeden Link einmalig: Einen, mit dem sie schon gestartet ist, holt Android nur nach vorn, ohne ihn zuzustellen.
                .map { (name, link) -> name to Intent(Intent.ACTION_VIEW, Uri.parse(link).buildUpon().appendQueryParameter("bs", System.nanoTime().toString()).build()).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app) }
                .filter { context.packageManager.queryIntentActivities(it.second, 0).isNotEmpty() }
        }

        /** [way]: ausdrücklich gewählter Weg. [again]: Wiederholung, danach keine Meldung mehr. */
        fun open(context: Context, app: String, url: String, way: String? = null, again: Boolean = false): Boolean {
            val prefs = context.getSharedPreferences("crunchyweg", Context.MODE_PRIVATE)
            if (way != null) prefs.edit().putString("weg", way).apply()
            val ways = ways(context, app, url)
            val first = way ?: prefs.getString("weg", null)
            val order = ways.sortedByDescending { it.first == first }
            val used = order.firstOrNull { (_, intent) -> runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
            if (used == null) {
                Toast.makeText(context.applicationContext, "Crunchyroll nimmt keine Links an, bitte die Folge dort selbst öffnen", Toast.LENGTH_LONG).show()
                return runCatching { context.startActivity(context.packageManager.getLaunchIntentForPackage(app)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            }
            val now = System.currentTimeMillis()
            val recent = now - prefs.getLong("zuletzt", 0) in 0..PAUSE
            prefs.edit().putLong("zuletzt", now).apply()
            if (again || ProfileHelper.follow(url)) return true
            ProfileHelper.problem(context)?.let { Toast.makeText(context.applicationContext, it, Toast.LENGTH_LONG).show() }
            if (recent) return true
            val at = ways.indexOfFirst { it.first == used.first }
            offer(context.applicationContext, url, used.first, ways[(at + 1) % ways.size].first)
            return true
        }

        private fun offer(app: Context, url: String, used: String, other: String) {
            if (!Updates.mayNotify(app)) return
            val manager = app.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_HIGH))
            fun start(way: String) = PendingIntent.getActivity(
                app, way.hashCode(), Intent(app, CrunchyrollActivity::class.java).setData(Uri.parse(url)).putExtra(CrunchyrollActivity.WAY, way).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val note = Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_play).setContentTitle("Crunchyroll: Folge läuft nicht?")
                .setContentText("Erst Profil wählen, dann hier tippen.").setContentIntent(start(used)).setAutoCancel(true).setTimeoutAfter(180_000)
                .addAction(Notification.Action.Builder(null, "Noch einmal", start(used)).build())
            if (other != used) note.addAction(Notification.Action.Builder(null, "Anderer Weg", start(other)).build())
            Handler(Looper.getMainLooper()).postDelayed({ manager.notify(NOTE, note.build()) }, 3_000)
        }

        /** Derselbe Link noch einmal, nachdem das Profil gewählt ist. */
        internal fun resend(context: Context, url: String) { find(context, Service.CRUNCHYROLL)?.let { open(context, it, url, again = true) } }

        internal fun again(context: Context, url: String, way: String?) {
            context.getSystemService(NotificationManager::class.java).cancel(NOTE)
            find(context, Service.CRUNCHYROLL)?.let { open(context, it, url, way, again = true) }
        }
    }
}

/** Ohne Oberfläche: startet die Folge aus der Meldung heraus. */
class CrunchyrollActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.dataString?.let { PhoneApps.Crunchyroll.again(this, it, intent.getStringExtra(WAY)) }
        finish()
    }

    companion object { const val WAY = "weg" }
}
