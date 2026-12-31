package betterstreaming.app
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import betterstreaming.core.*
import coil3.request.allowHardware
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
@RunWith(RobolectricTestRunner::class) @Config(sdk = [35], qualifiers = "w411dp-h891dp-night-xhdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
class BilderTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun bilder() {
        val app = ApplicationProvider.getApplicationContext<Context>() as StreamingApp
        coil3.SingletonImageLoader.setSafe { c -> coil3.ImageLoader.Builder(c).components { add(run { coil3.intercept.Interceptor { chain -> chain.withRequest(with(coil3.request.ImageRequest.Builder(chain.request)) { allowHardware(false); build() }).proceed() } }) }.build() }
        app.lists.open(FilmList("x", "Die besten Fantasyfilme", TitleSearch().best(Ranking(50, genre = "fnt")))); app.lists.save(); app.lists.close()
        app.lists.ui.value.saved.single().titles.take(3).forEach(app.seen::toggle)
        TitleSearch().search("Dune").take(1).forEach(app.watchlist::toggle)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            var n = 0
            fun shot(name: String) {
                repeat(25) { Thread.sleep(200); compose.waitForIdle(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
                s.onActivity { a -> val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b)); java.io.File("build/bilder").mkdirs(); java.io.FileOutputStream("build/bilder/${n++}-$name.png").use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
            }
            compose.onNodeWithText("Filme & Serien").performClick(); shot("start")
            compose.onNodeWithText("Filme").performClick(); shot("filme")
            compose.onNodeWithText("Serien").performClick(); shot("serien")
            compose.onNodeWithText("Listen").performClick(); shot("listen")
            compose.onNodeWithText("Die besten Fantasyfilme").performClick(); shot("liste")
            compose.onAllNodesWithContentDescription("Einstellungen")[0].performClick(); shot("einstellungen")
        }
    }
}
