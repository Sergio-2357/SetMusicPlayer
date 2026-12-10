package app.setmusicplayer.data.media

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore

/**
 * Calls [onChange] (debounced by 2 s) when audio files are added or changed.
 * Registered only while the app is in the foreground (ARCHITECTURE §3.5).
 */
class MediaObserver(private val context: Context, private val onChange: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val fire = Runnable { onChange() }
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.removeCallbacks(fire)
            handler.postDelayed(fire, 2000)
        }
    }
    private var registered = false

    fun register() {
        if (registered) return
        context.contentResolver.registerContentObserver(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
        registered = true
    }

    fun unregister() {
        if (!registered) return
        context.contentResolver.unregisterContentObserver(observer)
        handler.removeCallbacks(fire)
        registered = false
    }
}
