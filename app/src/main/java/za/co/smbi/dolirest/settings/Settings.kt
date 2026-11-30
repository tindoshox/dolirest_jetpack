package za.co.smbi.dolirest

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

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

    init { UppercaseSetting.enabled = uppercase }

    fun updateDarkMode(value: Boolean) { darkMode = value; prefs.edit().putBoolean("dark_mode", value).apply() }
    fun updateUppercase(value: Boolean) {
        uppercase = value
        UppercaseSetting.enabled = value
        prefs.edit().putBoolean("uppercase_text", value).apply()
    }
    fun updateBiometric(value: Boolean) { biometric = value; prefs.edit().putBoolean("biometric_unlock", value).apply() }
    fun updateShowInvoiceProduct(value: Boolean) {
        showInvoiceProduct = value
        prefs.edit().putBoolean("show_invoice_product", value).apply()
    }

    /** Restores defaults, as the original does on logout. */
    fun reset() {
        prefs.edit().clear().apply()
        darkMode = false
        uppercase = false
        biometric = false
        showInvoiceProduct = false
        UppercaseSetting.enabled = false
    }
}

/** Read from composition so text fields recompose when the preference changes. */
object UppercaseSetting {
    var enabled by mutableStateOf(false)
}

fun applyCase(text: String): String = if (UppercaseSetting.enabled) text.uppercase() else text
