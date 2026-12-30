package betterstreaming.app

import android.app.Activity
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/** Lage und Breite des kleinen Videos als Anteil am freien Platz, damit beides auch nach dem Drehen passt. */
internal data class FloatWindow(val width: Float = 0.62f, val x: Float = 1f, val y: Float = 1f) {
    private fun size(area: Size, ratio: Float): Size {
        val short = minOf(area.width, area.height)
        // Hochkant-Videos dürfen das Fenster nicht über den Bildschirm hinaus ziehen.
        val w = (short * width).coerceAtMost(area.height * 0.8f / ratio)
        return Size(w, w * ratio)
    }

    /** [ratio]: Höhe durch Breite des Bildes. [floor]: darunter liegt ein Menü, das Fenster rückt darüber. */
    fun place(area: Size, ratio: Float, floor: Float? = null): Rect {
        val s = size(area, ratio)
        val top = (area.height - s.height).coerceAtLeast(0f) * y
        return Rect(Offset((area.width - s.width).coerceAtLeast(0f) * x, if (floor == null) top else top.coerceAtMost(floor - s.height).coerceAtLeast(0f)), s)
    }

    /** Ein Finger schiebt, zwei ziehen es um [center] (im Fenster gemessen) größer oder kleiner. */
    fun moved(area: Size, ratio: Float, pan: Offset, zoom: Float, center: Offset, floor: Float? = null): FloatWindow {
        val old = place(area, ratio, floor)
        val next = copy(width = (width * zoom).coerceIn(0.35f, 1f))
        val s = next.size(area, ratio)
        val real = s.width / old.width
        fun part(at: Float, room: Float) = if (room <= 1f) 0f else (at / room).coerceIn(0f, 1f)
        // Weicht es gerade einem Menü aus und wird nur seitlich bewegt, bleibt seine eigentliche Höhe gemerkt.
        val shifted = floor != null && old.top < (area.height - old.height) * y - 1 && pan.y >= 0 && zoom == 1f
        return next.copy(
            x = part(old.left + pan.x - center.x * (real - 1), area.width - s.width),
            y = if (shifted) y else part(old.top + pan.y - center.y * (real - 1), area.height - s.height),
        )
    }

    fun save(context: Context) = prefs(context).edit().putFloat("breite", width).putFloat("x", x).putFloat("y", y).apply()

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("fenster", Context.MODE_PRIVATE)
        fun load(context: Context) = prefs(context).run { FloatWindow().let { FloatWindow(getFloat("breite", it.width), getFloat("x", it.x), getFloat("y", it.y)) } }
    }
}

/** Schneidet aus der ganzen Videoseite nach und nach nur das Bild aus. [part]: 0 ganze Seite, 1 nur das Bild. */
internal class FloatShape(private val top: Float, private val height: Float, private val part: () -> Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val p = part()
        return Outline.Rounded(RoundRect(0f, lerp(0f, top, p), size.width, lerp(size.height, top + height, p), CornerRadius(with(density) { 20.dp.toPx() } * p)))
    }
}

/** Bittet das Display um seine höchste Bildrate; WebViews mit Video halten es sonst gern bei 60 oder weniger. */
internal fun smooth(activity: Activity?, on: Boolean) {
    val window = activity?.window ?: return
    @Suppress("DEPRECATION") val display = window.windowManager.defaultDisplay
    val now = display.mode
    val best = if (on) display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }.maxOfOrNull { it.refreshRate } ?: 0f else 0f
    window.attributes = window.attributes.apply { preferredRefreshRate = best }
}
