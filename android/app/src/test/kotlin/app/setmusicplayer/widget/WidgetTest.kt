package app.setmusicplayer.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.setmusicplayer.R
import app.setmusicplayer.library.TestCovers
import app.setmusicplayer.ui.TestApp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The home-screen widget's views, as a launcher would show them (4 × 2 cells). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w393dp-h851dp-xhdpi")
class WidgetTest {
    private val context get() = ApplicationProvider.getApplicationContext<TestApp>()

    private fun place(state: WidgetState, withCover: Boolean): View {
        val cover = if (withCover) TestCovers.png(0, 192).let { BitmapFactory.decodeByteArray(it, 0, it.size) } else null
        val host = FrameLayout(context).apply { setBackgroundColor(Color.rgb(70, 80, 90)) }
        val view = PlayerWidget.views(context, state, cover).apply(context, host)
        val density = context.resources.displayMetrics.density
        host.setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())
        host.addView(view, FrameLayout.LayoutParams((361 * density).toInt(), (170 * density).toInt()))
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        host.measure(spec, spec)
        host.layout(0, 0, host.measuredWidth, host.measuredHeight)
        return host
    }

    @Test
    fun `shows the song with its cover and the right play button`() {
        val playing = place(WidgetState("2", "Canción de la noche", "Luna Roja", playing = true), withCover = true)
        assertEquals("Canción de la noche", playing.findViewById<TextView>(R.id.widgetTitle).text.toString())
        assertEquals(View.VISIBLE, playing.findViewById<View>(R.id.widgetCover).visibility)
        assertEquals(context.getString(R.string.pause), playing.findViewById<View>(R.id.widgetPlayPause).contentDescription)
        // Not attached to an activity: draw it, then save the picture.
        val picture = Bitmap.createBitmap(playing.width, playing.height, Bitmap.Config.ARGB_8888)
        playing.draw(Canvas(picture))
        picture.captureRoboImage("27_widget.png")

        val empty = place(WidgetState.EMPTY, withCover = false)
        assertEquals(context.getString(R.string.widget_nothing_played), empty.findViewById<TextView>(R.id.widgetTitle).text.toString())
        assertEquals(View.GONE, empty.findViewById<View>(R.id.widgetCover).visibility)
        assertEquals(context.getString(R.string.play), empty.findViewById<View>(R.id.widgetPlayPause).contentDescription)
    }
}
