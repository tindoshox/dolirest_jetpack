package za.co.smbi.dolirest.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    snackbar: SnackbarHostState,
    onClose: () -> Unit,
    onEnableBiometric: () -> Unit,
    onAbout: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onLogout: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
        ) {
            SettingsToggle("Dark theme", Icons.Outlined.DarkMode, settings.darkMode, settings::updateDarkMode)
            SettingsToggle("Uppercase text fields", Icons.Outlined.TextFields, settings.uppercase, settings::updateUppercase)
            SettingsToggle("Show product in open invoice list", Icons.AutoMirrored.Outlined.ReceiptLong, settings.showInvoiceProduct, settings::updateShowInvoiceProduct)
            SettingsToggle("Show return credit button", Icons.Outlined.Payments, settings.showReturnCreditButton, settings::updateShowReturnCreditButton)
            SettingsToggle("Show state filter in client list", Icons.Outlined.FilterAlt, settings.showStateFilter, settings::updateShowStateFilter)
            SettingsToggle("Fingerprint / Face unlock", Icons.Outlined.Fingerprint, settings.biometric) { enabled ->
                if (enabled) onEnableBiometric() else settings.updateBiometric(false)
            }
            SettingsToggle("Check for updates automatically", Icons.Outlined.Refresh, settings.automaticUpdateChecks, settings::updateAutomaticUpdateChecks)
            SettingsToggle("Download updates automatically", Icons.Outlined.Download, settings.automaticUpdateDownloads, settings::updateAutomaticUpdateDownloads)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ListItem(
                headlineContent = { Text("Check for updates now") },
                leadingContent = { Icon(Icons.Outlined.SystemUpdate, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onCheckForUpdates),
            )
            ListItem(
                headlineContent = { Text("About Dolirest") },
                leadingContent = { Icon(Icons.Outlined.Info, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onAbout),
            )
            ListItem(
                headlineContent = { Text("Log out and clear data") },
                leadingContent = { Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onLogout),
            )
        }
    }
}

@Composable
private fun SettingsToggle(title: String, icon: ImageVector, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
    )
}
