package betterstreaming.app

import android.content.Context
import android.view.ViewGroup.LayoutParams
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebView

/**
 * WebView mit fester Höhe. Compose bettet sie sonst mit „so hoch wie der Inhalt“ ein; Seiten rechnen dann mit
 * Fensterhöhe 0, und alles, was sich danach richtet (Dialoge, Menüs), klappt auf wenige Pixel zusammen.
 */
internal fun fullPage(context: Context) = WebView(context).apply { layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT) }
