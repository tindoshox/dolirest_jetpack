package za.co.smbi.dolirest

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import za.co.smbi.dolirest.settings.AppSettings
import za.co.smbi.dolirest.settings.SettingsScreen
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var preferencesName: String
    private lateinit var context: Context
    private lateinit var settings: AppSettings

    @Before
    fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        preferencesName = "settings-test-${UUID.randomUUID()}"
        context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences(preferencesName, mode)
        }
        settings = AppSettings(context)
    }

    @After
    fun tearDown() {
        settings.reset()
        context.deleteSharedPreferences(preferencesName)
    }

    @Test
    fun settingsTogglesAndNavigationCallbacks() {
        var biometricRequests = 0
        var aboutRequests = 0
        var logoutRequests = 0
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    settings, remember { SnackbarHostState() }, onClose = {},
                    onEnableBiometric = { biometricRequests++ },
                    onAbout = { aboutRequests++ }, onLogout = { logoutRequests++ },
                )
            }
        }

        compose.onNodeWithText("Dark theme").performClick()
        compose.runOnIdle { assertEquals(true, settings.darkMode) }
        compose.onNodeWithText("Uppercase text fields").performClick()
        compose.runOnIdle { assertEquals(true, settings.uppercase) }
        compose.onNodeWithText("Show product in open invoice list").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(true, settings.showInvoiceProduct)
            assertEquals(true, AppSettings(context).showInvoiceProduct)
        }
        compose.onNodeWithText("Fingerprint / Face unlock").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, biometricRequests); assertEquals(false, settings.biometric) }
        compose.onNodeWithText("About Dolirest").performScrollTo().performClick()
        compose.onNodeWithText("Log out and clear data").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, aboutRequests); assertEquals(1, logoutRequests) }
        compose.runOnIdle {
            settings.reset()
            assertEquals(false, settings.showInvoiceProduct)
            assertEquals(false, AppSettings(context).showInvoiceProduct)
        }
    }
}
