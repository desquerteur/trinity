package dev.trinity

import android.app.Application

class TrinityApp : Application() {
    lateinit var runtime: TrinityRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        runtime = TrinityRuntime(this)
    }

    companion object {
        lateinit var instance: TrinityApp
            private set
        val runtime get() = instance.runtime
    }
}
