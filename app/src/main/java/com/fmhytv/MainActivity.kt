package com.fmhytv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.fmhytv.navigation.FmhyTvApp
import com.fmhytv.ui.theme.FmhyTvTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Solo debug: `adb shell am start -n com.fmhytv/.MainActivity --es url https://...` abre el sitio directo.
        val debugUrl = if (BuildConfig.DEBUG && savedInstanceState == null) intent?.getStringExtra(EXTRA_URL) else null
        setContent {
            FmhyTvTheme {
                FmhyTvApp(initialUrl = debugUrl)
            }
        }
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
