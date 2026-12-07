package za.co.smbi.dolirest.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/** User preferences. Changing a value updates the UI immediately and persists it. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var darkMode by mutableStateOf(prefs.getBoolean("dark_mode", false))
        private set
    var uppercase by mutableStateOf(prefs.getBoolean("uppercase_text", false))
        private set
    var biometric by mutableStateOf(prefs.getBoolean("biometric_unlock", false))
        private set
    var showInvoiceProduct by mutableStateOf(prefs.getBoolean("show_invoice_product", false))
        private set
    var showReturnCreditButton by mutableStateOf(prefs.getBoolean("show_return_credit_button", false))
        private set

    var showStateFilter by mutableStateOf(prefs.getBoolean("show_state_filter", false))
        private set
    var automaticUpdateChecks by mutableStateOf(prefs.getBoolean("automatic_update_checks", true))
        private set
    var automaticUpdateDownloads by mutableStateOf(prefs.getBoolean("automatic_update_downloads", true))
        private set

    init { UppercaseSetting.enabled = uppercase }

    fun updateDarkMode(value: Boolean) { darkMode = value; prefs.edit {
        putBoolean(
            "dark_mode",
            value
        )
    } }
    fun updateUppercase(value: Boolean) {
        uppercase = value
        UppercaseSetting.enabled = value
        prefs.edit { putBoolean("uppercase_text", value) }
    }
    fun updateBiometric(value: Boolean) { biometric = value; prefs.edit {
        putBoolean(
            "biometric_unlock",
            value
        )
    } }
    fun updateShowInvoiceProduct(value: Boolean) {
        showInvoiceProduct = value
        prefs.edit {
            putBoolean(
                "show_invoice_product",
                value
            )
        }
    }

    fun updateShowReturnCreditButton(value: Boolean) {
        showReturnCreditButton = value
        prefs.edit { putBoolean("show_return_credit_button", value) }
    }

    fun updateShowStateFilter(value: Boolean){
        showStateFilter = value
        prefs.edit {
            putBoolean(
                "show_state_filter",
                value
            )
        }

    }

    fun updateAutomaticUpdateChecks(value: Boolean) {
        automaticUpdateChecks = value
        prefs.edit { putBoolean("automatic_update_checks", value) }
    }

    fun updateAutomaticUpdateDownloads(value: Boolean) {
        automaticUpdateDownloads = value
        prefs.edit { putBoolean("automatic_update_downloads", value) }
    }

    /** Restores defaults, as the original does on logout. */
    fun reset() {
        prefs.edit { clear() }
        darkMode = false
        uppercase = false
        biometric = false
        showInvoiceProduct = false
        showReturnCreditButton = false
        automaticUpdateChecks = true
        automaticUpdateDownloads = true
        UppercaseSetting.enabled = false
    }
}

/** Read from composition so text fields recompose when the preference changes. */
object UppercaseSetting {
    var enabled by mutableStateOf(false)
}

fun applyCase(text: String): String = if (UppercaseSetting.enabled) text.uppercase() else text
