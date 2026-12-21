package dev.decibelle.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import dev.decibelle.app.data.DecibelleStateHolder
import dev.decibelle.app.data.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class DecibelleApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var stateHolder: DecibelleStateHolder
        private set

    override fun onCreate() {
        super.onCreate()
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = activityManager?.isLowRamDevice == true
        stateHolder = DecibelleStateHolder(
            repository = ProfileRepository(applicationContext),
            scope = appScope,
            initialLowRamDevice = isLowRam,
        )
    }
}
