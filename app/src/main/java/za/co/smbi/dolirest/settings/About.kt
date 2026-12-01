package za.co.smbi.dolirest.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import za.co.smbi.dolirest.BuildConfig
import za.co.smbi.dolirest.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onClose: () -> Unit) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("About Dolirest") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
            Image(painterResource(R.drawable.logo), contentDescription = null,
                modifier = Modifier.size(64.dp).align(Alignment.CenterHorizontally))
            Spacer(Modifier.height(20.dp))
            Text("Dolirest", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            Text(
                "Dolirest ${BuildConfig.VERSION_NAME} is a major native Android rewrite and client for Dolibarr ERP/CRM. Work with customers, " +
                    "invoices, payments, and reports, including access to cached data while offline.",
                Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(28.dp))
            Text("Developer", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text("Tendai Shoko")
            Spacer(Modifier.height(24.dp))
            Text("License", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text("Dolirest is licensed under the MIT License. Copyright (c) 2026 Dolirest contributors.")
            Spacer(Modifier.height(24.dp))
            Text("Credits", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Dolirest is built with Jetpack Compose and connects to Dolibarr. Thanks to the Android, Kotlin and " +
                    "Dolibarr projects and the authors of the open-source libraries used by this app.",
            )
            Spacer(Modifier.height(16.dp))
            Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
