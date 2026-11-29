package za.co.smbi.dolirest

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import za.co.smbi.dolirest.ui.theme.DolirestTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = AppSettings(this)
        setContent {
            DolirestTheme(darkTheme = settings.darkMode) {
                DolirestApp(settings)
            }
        }
    }
}
