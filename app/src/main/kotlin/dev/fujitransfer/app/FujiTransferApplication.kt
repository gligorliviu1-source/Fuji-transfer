package dev.fujitransfer.app

import android.app.Application

class FujiTransferApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
