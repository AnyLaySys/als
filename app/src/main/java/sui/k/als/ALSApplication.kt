package sui.k.als

import android.app.Application

class ALSApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        if (getProcessName() == packageName) Log.install(this)
    }

    companion object {
        lateinit var instance: ALSApplication
            private set
    }
}
