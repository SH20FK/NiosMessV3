package ru.nios.mess

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import ru.nios.mess.notifications.PushController
import javax.inject.Inject

@HiltAndroidApp
class NiosMessApplication : Application() {
    @Inject lateinit var push: PushController

    override fun onCreate() {
        super.onCreate()
        push.start()
    }
}
