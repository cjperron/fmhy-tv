package com.fmhytv

import android.app.Application
import com.fmhytv.adblock.AdBlockEngine
import com.fmhytv.adblock.AdBlockProvider
import com.fmhytv.data.FmhyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Service locator mínimo (sin framework de DI para mantener el MVP liviano). */
class AppContainer(app: Application) {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Cliente compartido: directorio FMHY y data source de Media3. */
    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Imágenes que el navegador baja por su cuenta (TMDB "original" → w1280 en modo liviano): lo que
     * entrega shouldInterceptRequest no entra en la caché del WebView, así que la caché va acá.
     */
    val imageClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .cache(Cache(File(app.cacheDir, "images"), 64L * 1024 * 1024))
            .build()
    }

    /** Preferencias del navegador (modo liviano). */
    val browserPrefs: BrowserPrefs by lazy { BrowserPrefs(app) }

    val repository: FmhyRepository by lazy { FmhyRepository(app, httpClient) }

    val adBlocker: AdBlockEngine by lazy { AdBlockProvider.create(app) }
}
