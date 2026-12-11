package app.setmusicplayer.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import java.io.ByteArrayOutputStream

/** Made-up cover images for tests: a diagonal gradient, different per [seed]. */
object TestCovers {
    fun png(seed: Int, size: Int = 800): ByteArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val colors = listOf(Color.rgb(233, 84, 32) to Color.rgb(119, 33, 111), Color.rgb(32, 120, 233) to Color.rgb(20, 200, 160))
        val (from, to) = colors[seed % colors.size]
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), from, to, Shader.TileMode.CLAMP) }
        Canvas(bitmap).drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        return ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
    }
}
