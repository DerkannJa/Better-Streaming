package betterstreaming.app

import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Farbe eines Covers, abgedunkelt: [row] für Zeilen und Karten, [page] für den Grund der Seite. Helle Schrift bleibt auf beiden lesbar. */
internal data class PosterTone(val row: Color, val page: Color)

/** Der Farbton, den die Startseite gerade trägt; null ist der normale Grund. */
internal object PageTone {
    var color by mutableStateOf<Color?>(null)
    /** Zuletzt gezeigte Startfarbe, damit die Seite sie beim Zurückkommen gleich wieder trägt. */
    var last: Color? = null
}

private val tones = HashMap<String, PosterTone>()

/** Farbton des Covers unter [url], null bis es geladen ist oder wenn es nicht geht. */
@Composable
internal fun posterTone(url: String?): PosterTone? {
    val context = LocalContext.current
    return produceState(tones[url], url) {
        value = tones[url] ?: url?.let {
            val request = ImageRequest.Builder(context).data(it).size(32, 48).allowHardware(false).build()
            val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image ?: return@let null
            withContext(Dispatchers.Default) { toneOf(image.toBitmap(32, 48)) }.also { tone -> tones[it] = tone }
        }
    }.value
}

/** Mittelt die Bildpunkte; kräftige zählen mehr, Grau und Schwarz fast gar nicht. */
internal fun toneOf(bitmap: Bitmap): PosterTone {
    val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    var r = 0L; var g = 0L; var b = 0L; var n = 0L
    for (c in pixels) {
        val red = c shr 16 and 255; val green = c shr 8 and 255; val blue = c and 255
        val w = maxOf(red, green, blue) - minOf(red, green, blue) + 4L
        r += red * w; g += green * w; b += blue * w; n += w
    }
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), hsv)
    // Ein graues Cover bleibt grau, statt eine zufällige Farbe zu bekommen.
    val strength = if (hsv[1] < 0.08f) hsv[1] else hsv[1].coerceIn(0.45f, 0.75f)
    return PosterTone(Color.hsv(hsv[0], strength, 0.27f), Color.hsv(hsv[0], strength, 0.18f))
}

/** Malt den Seitengrund und gleitet zum Ton von [PageTone], solange [on]. */
@Composable
internal fun Modifier.pageGround(on: Boolean): Modifier {
    val color = animateColorAsState(PageTone.color?.takeIf { on } ?: MaterialTheme.colorScheme.background, tween(450), label = "Seitengrund")
    return drawBehind { drawRect(color.value) }
}

/** Zeile oder Karte im Farbton ihres Covers. */
@Composable
internal fun Modifier.toned(tone: PosterTone?): Modifier {
    val color = animateColorAsState(tone?.row ?: MaterialTheme.colorScheme.surfaceContainer, tween(300), label = "Coverfarbe")
    return drawBehind { drawRect(color.value) }
}

/**
 * Leiste zum Wischen, die auf einer Karte einrastet. Die Karte in der Mitte färbt den Grund der ganzen Seite.
 * [card] bekommt die Breite und den Versatz zur Mitte (-1 bis 1), mit dem sich das Bild gegen die Karte verschiebt.
 */
@Composable
internal fun <T> CoverStrip(items: List<T>, key: (T) -> Any, image: (T) -> String?, card: @Composable (T, Dp, () -> Float) -> Unit) = BoxWithConstraints {
    val state = rememberLazyListState()
    val width = (maxWidth * 0.86f).coerceAtMost(360.dp)
    val front by remember(state) { derivedStateOf { state.front() } }
    val tone = posterTone(items.getOrNull(front)?.let(image))
    var swiped by remember { mutableStateOf(false) }
    if (state.isScrollInProgress) SideEffect { swiped = true }
    // Bei zwei Leisten gilt die zuletzt gewischte, am Anfang die erste mit Farbe.
    LaunchedEffect(tone, swiped) { if (tone != null && (swiped || PageTone.color == null)) { PageTone.color = tone.page; PageTone.last = tone.page } }
    val resolver = LocalContext.current.contentResolver
    val still = remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    LazyRow(Modifier.bleed(16.dp), state, PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), flingBehavior = rememberSnapFlingBehavior(state)) {
        items(items.size, { key(items[it]) }) { i -> card(items[i], width) { if (still) 0f else state.shift(i) } }
    }
}

/** Reicht um [by] über beide Seitenränder, damit die Karten erst am Bildschirmrand verschwinden. */
internal fun Modifier.bleed(by: Dp) = layout { measurable, limits ->
    val extra = by.roundToPx()
    val placed = measurable.measure(limits.copy(minWidth = limits.maxWidth + 2 * extra, maxWidth = limits.maxWidth + 2 * extra))
    layout(limits.maxWidth, placed.height) { placed.place(-extra, 0) }
}

/** Die Karte in der Mitte; an den Enden die erste oder letzte, die es sonst nie bis zur Mitte schaffen. */
private fun LazyListState.front(): Int {
    if (!canScrollBackward) return 0
    if (!canScrollForward) return layoutInfo.totalItemsCount - 1
    val middle = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
    return layoutInfo.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - middle) }?.index ?: 0
}

private fun LazyListState.shift(index: Int): Float {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return 0f
    val middle = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
    return ((item.offset + item.size / 2 - middle).toFloat() / item.size).coerceIn(-1f, 1f)
}
