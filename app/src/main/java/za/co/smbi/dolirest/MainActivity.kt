package za.co.smbi.dolirest

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import za.co.smbi.dolirest.settings.AppSettings
import za.co.smbi.dolirest.ui.theme.DolirestTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = AppSettings(this)
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        setContent {
            SideEffect {
                insetsController.isAppearanceLightStatusBars = !settings.darkMode
            }
            DolirestTheme(darkTheme = settings.darkMode) {
                DolirestApp(settings)
            }
        }
    }
}
