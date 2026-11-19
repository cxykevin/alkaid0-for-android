package top.cxykevin.alkaid0.android

import android.app.Application

class Alkaid0App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}
