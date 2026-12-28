package sui.k.als

import android.app.Application

class ALSApplication : Application() {
    internal fun attachRoot(context: android.content.Context) {
        RootHost.requireRoot()
        attachBaseContext(context)
        instance = this
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        if (getProcessName() == packageName) {
            AppPaths.ensureLayout(this)
            Log.install(this)
        } else {
            AppPaths.createDirectories(this)
        }
    }

    companion object {
        lateinit var instance: ALSApplication
            private set
    }
}
