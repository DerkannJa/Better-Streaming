package betterstreaming.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import betterstreaming.core.Service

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
        val page = link.url?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE) }
        // Kennt die App den Link nicht, geht wenigstens sie selbst auf; der Browser ist nur ohne App dran.
        return listOfNotNull(
            app?.let { page?.let { p -> Intent(p).setPackage(app) } }, app?.let(packages::getLaunchIntentForPackage),
            page.takeIf { app == null }, Intent(Intent.ACTION_VIEW, Uri.parse(link.service.home)).takeIf { app == null },
        ).any { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }
}
