package me.sunzheng.mana.videoplayer.floating

import android.app.Application
import android.content.Context
import androidx.startup.Initializer

/**
 * AndroidX App Startup initializer that installs [AppBackgroundTracker] at process start
 * without modifying utils/App.kt.
 */
class FloatingPlayerInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val application = context.applicationContext as? Application ?: return
        AppBackgroundTracker.install(application)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
