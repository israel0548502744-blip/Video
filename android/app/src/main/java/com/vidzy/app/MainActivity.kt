package com.vidzy.app

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vidzy.app.log.L
import com.vidzy.app.ui.AppRoot
import com.vidzy.app.ui.VidzyTheme

/** The four tabs, and screens opened from them. */
enum class Tab(val he: String) { CREATE("יצירה"), MODELS("מודלים"), BENCH("מדידה"), REPORTS("דוחות") }

object Nav {
    var tab by mutableStateOf(Tab.CREATE)
    /** A run whose timeline is open (reports screen), or null. */
    var openRun by mutableStateOf<String?>(null)
    fun go(t: Tab) { if (t != tab) L.i("ui", "tab ${t.name}"); tab = t; openRun = null }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent {
            VidzyTheme(dark = Prefs.dark) {
                BackHandler(enabled = Nav.openRun != null || Nav.tab != Tab.CREATE) {
                    if (Nav.openRun != null) Nav.openRun = null else Nav.go(Tab.CREATE)
                }
                AppRoot()
            }
        }
    }
}
