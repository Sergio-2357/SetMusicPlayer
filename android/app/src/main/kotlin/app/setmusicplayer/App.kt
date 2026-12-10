package app.setmusicplayer

import android.app.Application

open class App : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = createContainer()
        container.start()
    }

    /** Tests override this to plug in fake files. */
    protected open fun createContainer() = AppContainer(this)
}
