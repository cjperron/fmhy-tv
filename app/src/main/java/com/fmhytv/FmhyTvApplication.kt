package com.fmhytv

import android.app.Application
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class FmhyTvApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Carga la blocklist en segundo plano para que el primer sitio ya navegue filtrado.
        container.appScope.launch(Dispatchers.IO) { container.adBlocker.preload() }
    }
}

/** Acceso al contenedor de dependencias desde cualquier Context. */
val Context.appContainer: AppContainer
    get() = (applicationContext as FmhyTvApplication).container
