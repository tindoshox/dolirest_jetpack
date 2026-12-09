package za.co.smbi.dolirest

import android.os.SystemClock
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.Image
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusEvent
import kotlinx.coroutines.delay
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.clients.ClientDetails
import za.co.smbi.dolirest.clients.ClientForm
import za.co.smbi.dolirest.clients.ClientList
import za.co.smbi.dolirest.clients.invoicesForClient
import za.co.smbi.dolirest.dashboard.DashboardIdentity
import za.co.smbi.dolirest.dashboard.dashboardIdentity
import za.co.smbi.dolirest.dashboard.invoiceAmount
import za.co.smbi.dolirest.dashboard.invoiceStatus
import za.co.smbi.dolirest.dashboard.invoicesNewestFirst
import za.co.smbi.dolirest.dashboard.isOverdue
import za.co.smbi.dolirest.dashboard.paymentsReceivedThisMonth
import za.co.smbi.dolirest.invoices.InvoiceDetails
import za.co.smbi.dolirest.invoices.InvoiceForm
import za.co.smbi.dolirest.invoices.InvoiceList
import za.co.smbi.dolirest.invoices.InvoiceOutcome
import za.co.smbi.dolirest.invoices.invoiceBadgeLabel
import za.co.smbi.dolirest.invoices.invoiceBadgeStatus
import za.co.smbi.dolirest.invoices.payableInvoices
import za.co.smbi.dolirest.invoices.withCustomerNames
import za.co.smbi.dolirest.payments.InvoicePaymentPicker
import za.co.smbi.dolirest.payments.PaymentForm
import za.co.smbi.dolirest.payments.PaymentList
import za.co.smbi.dolirest.payments.PendingPayments
import za.co.smbi.dolirest.payments.paymentMonthAt
import za.co.smbi.dolirest.quotations.QuotationDetails
import za.co.smbi.dolirest.quotations.QuotationForm
import za.co.smbi.dolirest.quotations.QuotationList
import za.co.smbi.dolirest.reports.Reports
import za.co.smbi.dolirest.settings.AboutScreen
import za.co.smbi.dolirest.settings.AppSettings
import za.co.smbi.dolirest.settings.SettingsScreen
import za.co.smbi.dolirest.settings.applyCase
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.workspace.CredentialStore
import za.co.smbi.dolirest.workspace.Credentials
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.SyncService
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

internal fun errorText(error: Exception): String = when (error) {
    is IOException -> "Could not reach Dolibarr. Check your internet connection and try again."
    is ApiException, is IllegalArgumentException, is IllegalStateException ->
        error.message ?: "An error occurred."
    else -> "Could not complete the request. Please try again."
}

@Composable
fun DolirestApp(settings: AppSettings) {
    val context = LocalContext.current
    val updateScope = rememberCoroutineScope()
    val store = remember { CredentialStore(context) }
    var credentials by remember { mutableStateOf<Credentials?>(null) }
    var ready by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var pausedAt by remember { mutableLongStateOf(0L) }
    var opened by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var downloadedUpdate by remember { mutableStateOf<DownloadedUpdate?>(null) }
    val cache = remember(credentials) { OfflineCache(context) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(store) {
        try {
            credentials = store.load()
            locked = credentials != null
        } catch (error: Exception) {
            notice = "Could not read saved credentials. Reset the app to reconnect."
            locked = true
        }
        ready = true
    }

    LaunchedEffect(Unit) {
        if (settings.automaticUpdateChecks) {
            val update = runCatching { UpdateManager.checkForUpdate() }.getOrNull()
            if (update != null) {
                availableUpdate = update
                if (settings.automaticUpdateDownloads) {
                    updateBusy = true
                    runCatching { UpdateManager.download(context, update) }
                        .onSuccess { downloadedUpdate = DownloadedUpdate(update, it); availableUpdate = null }
                        .onFailure { updateError = "Update download failed. ${it.message ?: "Try again later."}" }
                    updateBusy = false
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> pausedAt = SystemClock.elapsedRealtime()
                Lifecycle.Event.ON_START -> {
                    if (pausedAt != 0L && SystemClock.elapsedRealtime() - pausedAt >= 60_000 &&
                        credentials != null
                    ) locked = true
                    pausedAt = 0L
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val canBiometric = remember {
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }
    val promptBiometric: () -> Unit = {
        val activity = context as? FragmentActivity
        if (activity != null && canBiometric && credentials != null) {
            val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(context),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        opened = true
                        locked = false
                        notice = null
                    }
                })
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Unlock Dolirest")
                    .setNegativeButtonText("Use PIN")
                    .setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
                    )
                    .build()
            )
        }
    }
    LaunchedEffect(locked, ready) {
        if (ready && locked && credentials != null && notice == null && settings.biometric) promptBiometric()
    }

    fun expire() {
        try { cache.clear(); store.clear() } catch (_: Exception) {}
        credentials = null
        opened = false
        locked = false
        notice = "Your Dolibarr connection expired. Please reconnect. Saved data was cleared."
    }

    fun reset() {
        try {
            cache.clear()
            store.clear()
            settings.reset()
            credentials = null
            opened = false
            locked = false
            notice = "Local credentials were removed."
        } catch (error: Exception) {
            notice = errorText(error)
        }
    }

    AppSafeArea {
        val lockScreen: @Composable () -> Unit = {
            PinScreen(notice, credentials != null, canBiometric && settings.biometric, promptBiometric, onUnlock = { pin ->
                if (pin == credentials?.pin) {
                    opened = true
                    locked = false
                    notice = null
                } else notice = "Incorrect PIN."
            }, onReset = ::reset)
        }
        when {
            !ready -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            locked && !opened -> lockScreen()
            credentials == null -> ConnectScreen(notice) { value ->
                store.save(value)
                credentials = value
                opened = true
                notice = null
            }
            else -> {
                val workspaceCredentials = credentials!!
                WorkspaceScreen(workspaceCredentials, settings, canBiometric, cache, locked, lockScreen,
                    onCheckForUpdates = {
                        updateError = null
                        updateBusy = true
                        updateScope.launch {
                            try {
                                availableUpdate = UpdateManager.checkForUpdate()
                                if (availableUpdate == null) updateError = "Dolirest is up to date."
                            } catch (error: Exception) {
                                updateError = "Could not check for updates. ${error.message ?: "Try again later."}"
                            } finally {
                                updateBusy = false
                            }
                        }
                    },
                    onLogout = ::reset, onUnauthorized = { if (credentials == workspaceCredentials) expire() })
            }
        }

        if (ready && !locked && (availableUpdate != null || downloadedUpdate != null || updateError != null)) {
            val update = availableUpdate ?: downloadedUpdate?.update
            AlertDialog(
                onDismissRequest = {
                    if (!updateBusy) {
                        availableUpdate = null
                        downloadedUpdate = null
                        updateError = null
                    }
                },
                title = { Text(if (downloadedUpdate != null) "Update downloaded" else "Update notification") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (update != null) {
                            Text("${update.name} is ready to install.")
                            if (update.notes.isNotBlank()) {
                                Text(update.notes, maxLines = 6, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        updateError?.let { Text(it, color = if (it.contains("up to date")) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !updateBusy && update != null,
                        onClick = {
                            val downloaded = downloadedUpdate
                            if (downloaded != null) {
                                if (!UpdateManager.canInstallPackages(context)) {
                                    UpdateManager.openInstallPermissionSettings(context)
                                } else {
                                    UpdateManager.install(context, downloaded.apk)
                                }
                            } else if (update != null) {
                                updateBusy = true
                                updateError = null
                                updateScope.launch {
                                    try {
                                        downloadedUpdate = DownloadedUpdate(update, UpdateManager.download(context, update))
                                        availableUpdate = null
                                    } catch (error: Exception) {
                                        updateError = "Could not download the update: ${error.message ?: "try again later"}"
                                    } finally { updateBusy = false }
                                }
                            }
                        },
                    ) { Text(if (downloadedUpdate != null) "Install" else "Download") }
                },
                dismissButton = {
                    TextButton(enabled = !updateBusy, onClick = {
                        availableUpdate = null
                        downloadedUpdate = null
                        updateError = null
                    }) { Text(if (update != null && downloadedUpdate == null) "Later" else "Close") }
                },
            )
        }
    }
}

@Composable
internal fun AppSafeArea(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) { content() }
    }
}

@Composable
private fun ScrollableCenter(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = maxHeight).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) { content() }
    }
}

internal fun Modifier.revealOnFocus(): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    this.bringIntoViewRequester(requester).onFocusEvent { state ->
        if (state.isFocused) scope.launch { delay(300.milliseconds); requester.bringIntoView() }
    }
}

@Composable
private fun BrandLogo(height: Int = 72) {
    Image(painterResource(R.drawable.logo_full), contentDescription = "Dolirest", modifier = Modifier.height(height.dp))
}

@Composable
private fun ConnectScreen(notice: String?, onConnect: (Credentials) -> Unit) {
    var domain by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val submit: () -> Unit = {
        if (!busy) {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                val normalizedDomain = DolibarrApi.validateDomain(domain.trim())
                                require(key.isNotBlank() && key.none(Char::isWhitespace)) { "Enter an API key without spaces." }
                                require(pin.matches(Regex("[0-9]{4,12}"))) { "Choose a PIN with 4–12 digits." }
                                require(pin == confirm) { "PINs do not match." }
                                val value = Credentials(normalizedDomain, key, pin)
                                withContext(Dispatchers.IO) { DolibarrApi(value).get("thirdparties", "?limit=1") }
                                onConnect(value)
                            } catch (failure: CancellationException) {
                                throw failure
                            } catch (failure: Exception) {
                                error = errorText(failure)
                            } finally {
                                busy = false
                            }
                        }
        }
    }
    ScrollableCenter {
        Column(Modifier.widthIn(max = 500.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BrandLogo()
            Spacer(Modifier.height(6.dp))
            Text("Your business, in sync.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(28.dp))
            Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Connect your workspace", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                    Text("Use your Dolibarr domain and API key to get started.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(domain, { domain =
                        applyCase(it.filterNot(Char::isWhitespace))
                    }, Modifier.fillMaxWidth().revealOnFocus(), label = { Text("Dolibarr domain *") },
                        placeholder = { Text("crm.example.com") }, supportingText = { Text("Enter the domain only — /api/index.php is added automatically.") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
                    OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth().revealOnFocus(), label = { Text("API key *") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                    OutlinedTextField(pin, { pin = it.take(12) }, Modifier.fillMaxWidth().revealOnFocus(), label = { Text("Create an app PIN *") },
                        supportingText = { Text("4–12 digits, stored securely") }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next), singleLine = true)
                    OutlinedTextField(confirm, { confirm = it.take(12) }, Modifier.fillMaxWidth().revealOnFocus(), label = { Text("Confirm app PIN *") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }), singleLine = true)
                    (error ?: notice)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = submit, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                        shape = RoundedCornerShape(14.dp)) {
                        Text(if (busy) "Connecting…" else "Connect securely", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun PinScreen(notice: String?, canUnlock: Boolean, canBiometric: Boolean, onBiometric: () -> Unit, onUnlock: (String) -> Unit, onReset: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var confirmReset by remember { mutableStateOf(false) }
    ScrollableCenter {
        Card(Modifier.widthIn(max = 400.dp), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                BrandLogo()
                Text("Welcome back", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
                Text("Enter your device PIN to open Dolirest.", textAlign = TextAlign.Center)
                OutlinedTextField(pin, { pin = it.take(12) }, Modifier.fillMaxWidth().revealOnFocus(), label = { Text("App PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onUnlock(pin) }), singleLine = true, enabled = canUnlock)
                notice?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
                Button(onClick = { onUnlock(pin) }, enabled = canUnlock, modifier = Modifier.fillMaxWidth()) { Text("Unlock Dolirest") }
                if (canBiometric && canUnlock) OutlinedButton(onClick = onBiometric, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Fingerprint, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Use biometrics")
                }
                TextButton(onClick = { confirmReset = true }) { Text("Forgot PIN? Reset app") }
            }
        }
    }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Reset Dolirest?") },
        text = { Text("This clears your app PIN and API credentials from this device. You will need to connect again.") },
        confirmButton = { TextButton(onClick = { confirmReset = false; onReset() }) { Text("Clear data and reset") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
    )
}

private data class Tab(
    val title: String,
    val endpoint: String,
    val label: String = title,
    val icon: ImageVector = Icons.Outlined.Dashboard,
    val selectedIcon: ImageVector = Icons.Rounded.Dashboard,
)

private val homeTab = Tab("Overview", "", "Home", Icons.Outlined.SpaceDashboard, Icons.Rounded.SpaceDashboard)
private val clientsTab = Tab("Clients", "thirdparties", icon = Icons.Outlined.Groups, selectedIcon = Icons.Rounded.Groups)
private val quotationsTab = Tab("Quotations", "proposals", icon = Icons.Outlined.RequestQuote, selectedIcon = Icons.Rounded.RequestQuote)
private val invoicesTab = Tab("Invoices", "invoices", icon = Icons.AutoMirrored.Outlined.ReceiptLong, selectedIcon = Icons.AutoMirrored.Rounded.ReceiptLong)
private val paymentsTab = Tab("Payments", "paiements", icon = Icons.Outlined.Payments, selectedIcon = Icons.Rounded.Payments)
private val reportsTab = Tab("Reports", "reports", icon = Icons.Outlined.BarChart, selectedIcon = Icons.Rounded.BarChart)
private val baseTabs = listOf(homeTab, clientsTab, invoicesTab, paymentsTab)
private const val PENDING_PAYMENT_CHECK_INTERVAL_MS = 30_000L

@Composable
private fun BrandMark(size: Int) {
    Image(painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.size(size.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceScreen(
    credentials: Credentials, settings: AppSettings, canBiometric: Boolean, cache: OfflineCache,
    locked: Boolean, lockScreen: @Composable () -> Unit, onCheckForUpdates: () -> Unit,
    onLogout: () -> Unit, onUnauthorized: () -> Unit,
) {
    val currentUnauthorized by rememberUpdatedState(onUnauthorized)
    val api = remember(credentials) {
        DolibarrApi(credentials).also { client ->
            client.onUnauthorized = { android.os.Handler(android.os.Looper.getMainLooper()).post { currentUnauthorized() } }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var appStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> appStarted = true
                Lifecycle.Event.ON_STOP -> appStarted = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var about by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var tabs by remember { mutableStateOf(baseTabs) }
    var selected by remember { mutableStateOf(homeTab) }
    val history = remember { mutableStateListOf<Tab>() }
    var confirmLogout by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<JSONObject?>(null) }
    val listStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var creatingClient by remember { mutableStateOf(false) }
    var invoiceForm by remember { mutableStateOf<JSONObject?>(null) }
    var editingClient by remember { mutableStateOf<JSONObject?>(null) }
    var paymentFor by remember { mutableStateOf<Pair<JSONObject, Double>?>(null) }
    var pendingPaymentsPage by remember { mutableStateOf(false) }
    var creatingInvoice by remember { mutableStateOf(false) }
    var creatingQuotation by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var syncing by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var syncLabel by remember { mutableStateOf("") }
    var syncFraction by remember { mutableFloatStateOf(0f) }
    var lastSynced by remember { mutableStateOf(cache.lastSynced()) }
    var lastBack by remember { mutableLongStateOf(0L) }
    val pendingSubmissionLock = remember { AtomicBoolean(false) }
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val useRail = windowWidth >= 600.dp

    suspend fun submitPendingPaymentsWhenReachable(): SyncService.PendingPaymentSyncResult? {
        if (!pendingSubmissionLock.compareAndSet(false, true)) return null
        try {
            return withContext(Dispatchers.IO) {
                if (cache.readPendingPayments().isEmpty()) return@withContext null
                api.checkConnection()
                SyncService.submitPendingPayments(api, cache)
            }
        } finally {
            pendingSubmissionLock.set(false)
        }
    }

    fun pendingPaymentResultMessage(result: SyncService.PendingPaymentSyncResult): String? {
        val details = buildList {
            if (result.submitted > 0) add("${result.submitted} saved payment(s) submitted")
            if (result.duplicates > 0) add("${result.duplicates} held as possible duplicates")
            if (result.failed > 0) add("${result.failed} still pending")
        }
        return details.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    fun reportPendingPaymentResult(result: SyncService.PendingPaymentSyncResult) {
        pendingPaymentResultMessage(result)?.let { message ->
            scope.launch { snackbar.showSnackbar(message) }
        }
    }

    fun enableBiometric() {
        val activity = context as? FragmentActivity
        if (activity == null || !canBiometric) {
            scope.launch { snackbar.showSnackbar("Biometric authentication is not supported or set up on this device.") }
            return
        }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = settings.updateBiometric(true)
            })
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
            .setTitle("Enable biometric unlock")
            .setSubtitle("Authenticate to enable biometric unlock")
            .setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)
            .build())
    }

    fun select(tab: Tab) {
        if (tab == selected) return
        history.remove(tab)
        history.add(selected)
        selected = tab
        detail = null
    }

    fun runSync(manual: Boolean) {
        if (syncing) return
        syncing = true
        scope.launch {
            syncFraction = 0f
            var progressStep = -1
            var pendingResult: SyncService.PendingPaymentSyncResult? = null
            val job = coroutineContext[Job]
            try {
                pendingResult = submitPendingPaymentsWhenReachable()
                withContext(Dispatchers.IO) {
                    SyncService.sync(api, cache, manual = manual, checkActive = { job?.ensureActive() }) { step, total, label ->
                        scope.launch {
                            if (progressStep != step) {
                                progressStep = step
                                refresh++
                            }
                            syncLabel = label
                            syncFraction = step / total.toFloat()
                        }
                    }
                }
                lastSynced = cache.lastSynced()
                refresh++
                if (manual) scope.launch { snackbar.showSnackbar("Sync complete") }
                pendingResult?.let(::reportPendingPaymentResult)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                refresh++
                val offline = failure is IOException
                val message = if (offline && cache.lastSynced() != null) "You're offline. Showing data saved on this device."
                else errorText(failure)
                scope.launch { snackbar.showSnackbar(message) }
            } finally {
                syncing = false
            }
        }
    }

    LaunchedEffect(api, locked, appStarted) {
        if (locked || !appStarted) return@LaunchedEffect
        while (true) {
            if (!syncing && withContext(Dispatchers.IO) { cache.readPendingPayments().isNotEmpty() }) {
                try {
                    submitPendingPaymentsWhenReachable()?.let { result ->
                        refresh++
                        reportPendingPaymentResult(result)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("DolirestHttp", "Pending payments remain queued; server probe failed.", e)
                }
            }
            delay(PENDING_PAYMENT_CHECK_INTERVAL_MS)
        }
    }

    /** Pull-to-refresh: re-fetches only the data one screen shows. */
    fun scopedRefresh(work: () -> Unit) {
        if (syncing || refreshing) return
        scope.launch {
            refreshing = true
            var message: String? = null
            try {
                withContext(Dispatchers.IO) { work() }
                refresh++
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                message = if (failure is IOException) "You're offline. Showing data saved on this device." else errorText(failure)
            }
            refreshing = false
            message?.let { snackbar.showSnackbar(it) }
        }
    }

    LaunchedEffect(api, locked) {
        val stale = cache.lastSynced()?.let { System.currentTimeMillis() - it > 15 * 60_000 } ?: true
        if (!locked && stale) runSync(manual = false)
    }

    LaunchedEffect(refresh) {
        val modules = withContext(Dispatchers.IO) { cache.readModules() }
        tabs = buildList {
            addAll(listOf(homeTab, clientsTab))
            if (modules?.any { it in SyncService.moduleNames } == true) add(quotationsTab)
            addAll(listOf(invoicesTab, paymentsTab))
            if (modules?.contains("reports") == true) add(reportsTab)
        }
    }

    if (locked) {
        lockScreen()
        return
    }

    BackHandler(enabled = about || showSettings) {
        if (about) about = false else showSettings = false
    }

    BackHandler(enabled = !about && !showSettings) {
        when {
            drawerState.isOpen -> scope.launch { drawerState.close() }
            detail != null -> detail = null
            selected != homeTab -> {
                selected = history.removeLastOrNull() ?: homeTab
            }
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBack > 2_000) {
                    lastBack = now
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar("Press back again to exit", duration = SnackbarDuration.Short)
                    }
                } else (context as? Activity)?.finish()
            }
        }
    }

    val content: @Composable () -> Unit = {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BrandMark(38)
                            Spacer(Modifier.width(11.dp))
                            Column {
                                Text("Dolirest", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    selected.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        if (detail != null) {
                            IconButton(onClick = { detail = null }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                            }
                        } else if (!useRail) {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Rounded.Menu, contentDescription = "Open navigation menu")
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { runSync(manual = true) }, enabled = !syncing) {
                            Icon(Icons.Rounded.Sync, contentDescription = "Sync now")
                        }
                        Spacer(Modifier.width(4.dp))
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            },
        ) { padding ->
            Row(Modifier.padding(padding).fillMaxSize()) {
                if (useRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        Spacer(Modifier.height(14.dp))
                        Icon(Icons.Rounded.DashboardCustomize, contentDescription = null)
                        Spacer(Modifier.height(18.dp))
                        tabs.forEach { tab ->
                            NavigationRailItem(
                                selected = selected == tab,
                                onClick = { select(tab) },
                                icon = { Icon(if (selected == tab) tab.selectedIcon else tab.icon, contentDescription = null) },
                                label = { Text(tab.label) },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        NavigationRailItem(
                            selected = false,
                            onClick = { showSettings = true },
                            icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                            label = { Text("Settings") },
                        )
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = 1200.dp).fillMaxSize()) {
                        if (syncing) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                LinearProgressIndicator(progress = { syncFraction }, Modifier.fillMaxWidth())
                                Text("Syncing $syncLabel… Completed lists are saved as they finish.", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (detail != null && selected.endpoint == "thirdparties") ClientDetails(
                            detail!!,
                            cache,
                            refresh,
                            syncing || refreshing,
                            quotationsTab in tabs,
                            {
                                scopedRefresh {
                                    SyncService.refreshClient(
                                        api,
                                        cache,
                                        detail!!.optString("id")
                                    )
                                }
                            },
                            { row -> select(invoicesTab); detail = row },
                            { row -> select(quotationsTab); detail = row },
                            api,
                            { m -> scope.launch { snackbar.showSnackbar(m) } },
                            { party -> invoiceForm = party; creatingInvoice = true },
                            { party -> editingClient = party },
                            { party ->
                                val id = party.optString("id")
                                try {
                                    withContext(Dispatchers.IO) {
                                        if (invoicesForClient(
                                                cache.readRows("invoices") ?: emptyList(), id
                                            ).isNotEmpty()
                                        )
                                            throw ApiException("This customer or supplier has invoices, so it cannot be deleted.")
                                        api.delete("thirdparties/$id")
                                        cache.deleteRow("thirdparties", id)
                                    }
                                    detail = null
                                    refresh++
                                    snackbar.showSnackbar("Customer deleted.")
                                    null
                                } catch (e: Exception) {
                                    errorText(e)
                                }
                            },
                        )
                        else if (detail != null && selected.endpoint == "invoices") InvoiceDetails(
                            detail!!, cache, api, refresh,
                            showReturnCreditButton = settings.showReturnCreditButton,
                            onChanged = { refresh++ },
                            onDeleted = { detail = null; refresh++ },
                            onMessage = { m -> scope.launch { snackbar.showSnackbar(m) } },
                            onAddPayment = { inv, due -> paymentFor = inv to due })
                        else if (detail != null && selected.endpoint == "proposals") QuotationDetails(
                            detail!!, cache, api, refresh,
                            onChanged = { refresh++ },
                            onDeleted = { detail = null; refresh++ },
                            onMessage = { m -> scope.launch { snackbar.showSnackbar(m) } })
                        else if (detail != null) Details(selected, detail!!)
                        else if (selected.endpoint.isEmpty()) Dashboard(
                            cache, refresh, lastSynced, syncing, { runSync(manual = true) }, { select(it) },
                            onOpenInvoice = { row -> select(invoicesTab); detail = row },
                            onNewClient = { creatingClient = true },
                            onNewInvoice = { invoiceForm = null; creatingInvoice = true },
                            onAddPayment = { invoice, due -> paymentFor = invoice to due },
                        )
                        else if (selected.endpoint == "thirdparties") listStateHolder.SaveableStateProvider(selected.endpoint) {
                            ClientList(
                                cache,
                                refresh,
                                refreshing,
                                showStateFilter = settings.showStateFilter,
                                {
                                    scopedRefresh {
                                        SyncService.refreshEndpoint(
                                            api,
                                            cache,
                                            "thirdparties"
                                        )
                                    }
                                },
                                onAdd = { creatingClient = true }) { detail = it }
                        }
                        else if (selected.endpoint == "invoices") listStateHolder.SaveableStateProvider(selected.endpoint) {
                            InvoiceList(
                                cache,
                                api,
                                settings.showInvoiceProduct,
                                refresh,
                                syncing || refreshing,
                                {
                                    scopedRefresh {
                                        SyncService.refreshInvoiceLists(
                                            api,
                                            cache,
                                        )
                                    }
                                },
                                onAdd = { invoiceForm = null; creatingInvoice = true },
                                onMessage = { m -> scope.launch { snackbar.showSnackbar(m) } }) {
                                detail = it
                            }
                        }
                        else if (selected.endpoint == "proposals") listStateHolder.SaveableStateProvider(selected.endpoint) {
                            QuotationList(
                                cache, refresh, syncing || refreshing,
                                {
                                    scopedRefresh {
                                        SyncService.refreshEndpoint(
                                            api,
                                            cache,
                                            "proposals"
                                        )
                                    }
                                }, onAdd = { creatingQuotation = true }) { detail = it }
                        }
                        else if (selected.endpoint == "paiements") listStateHolder.SaveableStateProvider(selected.endpoint) {
                            if (pendingPaymentsPage) PendingPayments(cache, refresh) { pendingPaymentsPage = false }
                            else PaymentList(
                                cache, api, refresh, syncing || refreshing,
                                onAddPayment = { invoice, due -> paymentFor = invoice to due },
                                onOpenPending = { pendingPaymentsPage = true },
                                onRefresh = { month ->
                                    scopedRefresh {
                                        SyncService.refreshPaymentMonth(
                                            api,
                                            cache,
                                            month
                                        )
                                    }
                                },
                            )
                        }
                        else if (selected.endpoint == "reports") listStateHolder.SaveableStateProvider(selected.endpoint) {
                            Reports(cache, api) { m -> scope.launch { snackbar.showSnackbar(m) } }
                        }
                        else listStateHolder.SaveableStateProvider(selected.endpoint) {
                            RecordList(cache, selected, refresh) { detail = it }
                        }
                    }
                }
            }
        }
    }

    if (about) AboutScreen { about = false }
    else if (showSettings) SettingsScreen(
        settings,
        snackbar,
        onClose = { showSettings = false },
        onEnableBiometric = ::enableBiometric,
        onCheckForUpdates = onCheckForUpdates,
        onAbout = { about = true },
        onLogout = { confirmLogout = true })
    else if (paymentFor != null) PaymentForm(
        api,
        cache,
        paymentFor!!.first,
        paymentFor!!.second,
        onClose = { paymentFor = null },
        onSaved = { id, paymentDate, dueError ->
            val paidInvoice = paymentFor!!.first
            paymentFor = null
            scope.launch {
                val failed = mutableListOf<String>()
                withContext(Dispatchers.IO) {
                    runCatching {
                        SyncService.refreshClientInvoices(
                            api,
                            cache,
                            paidInvoice.optString("socid"),
                            id
                        )
                    }
                        .onFailure { failed += "invoice" }
                    runCatching {
                        SyncService.syncInvoicePayments(
                            api,
                            cache,
                            id
                        )
                    }.onFailure { failed += "payments" }
                    runCatching {
                        SyncService.refreshPaymentMonth(
                            api, cache,
                            paymentMonthAt(paymentDate)
                        )
                    }
                        .onFailure { failed += "payment month" }
                }
                refresh++
                val message = buildString {
                    append("Payment recorded.")
                    if (dueError != null) append(" Invoice due date could not be updated: $dueError. Do not resubmit the payment; update the invoice due date separately.")
                    if (failed.isNotEmpty()) append(" The latest ${failed.joinToString(" and ")} could not be loaded. Sync again to refresh.")
                }
                snackbar.showSnackbar(
                    message,
                    duration = if (dueError != null) SnackbarDuration.Indefinite else SnackbarDuration.Short,
                    actionLabel = if (dueError != null) "Dismiss" else null
                )
            }
        }) else if (creatingQuotation) QuotationForm(
        api,
        cache,
        onClose = { creatingQuotation = false },
        onDone = { created ->
            creatingQuotation = false
            refresh++
            scope.launch {
                snackbar.showSnackbar(
                    if (created) "Quotation draft created."
                    else "Quotation draft saved, but Dolibarr did not return its reference. Sync to update the quotation list."
                )
            }
            if (!created) runSync(manual = false)
        }) else if (creatingInvoice) InvoiceForm(
        api,
        cache,
        invoiceForm,
        onClose = { creatingInvoice = false },
        onDone = { outcome ->
            creatingInvoice = false
            refresh++
            scope.launch {
                snackbar.showSnackbar(
                    when (outcome) {
                        InvoiceOutcome.DraftSaved -> "Invoice draft saved. You can review it in the invoice list."
                        InvoiceOutcome.DraftNeedsRefresh -> "Invoice draft saved, but Dolibarr did not return its reference. Sync to update the invoice list."
                        InvoiceOutcome.Validated -> "Invoice validated successfully."
                    }
                )
            }
            if (outcome == InvoiceOutcome.DraftNeedsRefresh) runSync(manual = false)
        }) else if (editingClient != null) ClientForm(
        api,
        cache,
        editingClient,
        onClose = { editingClient = null },
        onSaved = { cached ->
            val edited = editingClient
            editingClient = null
            refresh++
            scope.launch { snackbar.showSnackbar("Client saved.") }
            if (!cached) runSync(manual = false)
            if (edited != null) scope.launch {
                detail = withContext(Dispatchers.IO) {
                    cache.readRows("thirdparties")
                        ?.firstOrNull { it.optString("id") == edited.optString("id") } ?: edited
                }
            }
        }) else if (creatingClient) ClientForm(
        api,
        cache,
        onClose = { creatingClient = false },
        onSaved = { cached ->
            creatingClient = false
            refresh++
            scope.launch { snackbar.showSnackbar("Client saved.") }
            if (!cached) runSync(manual = false)
        }) else if (useRail) content() else ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = detail == null,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxHeight()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Image(
                            painterResource(R.drawable.logo_full),
                            contentDescription = "Dolirest logo",
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 20.dp).height(110.dp),
                        )

                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        Text("Dolirest", Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        Spacer(Modifier.height(8.dp))
                        tabs.forEach { tab ->
                            NavigationDrawerItem(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                selected = selected == tab,
                                onClick = { select(tab); scope.launch { drawerState.close() } },
                                icon = { Icon(if (selected == tab) tab.selectedIcon else tab.icon, contentDescription = null) },
                                label = { Text(tab.label, fontWeight = if (selected == tab) FontWeight.Bold else FontWeight.Medium) },
                                colors = NavigationDrawerItemDefaults.colors(
                                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ),
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    NavigationDrawerItem(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        selected = false,
                        onClick = { scope.launch { drawerState.close(); showSettings = true } },
                        icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                        label = { Text("Settings", fontWeight = FontWeight.Medium) },
                    )
                }
            }
        },
        content = content,
    )

    if (confirmLogout) AlertDialog(onDismissRequest = { confirmLogout = false }, title = { Text("Clear this device?") },
        text = { Text("Your API key and app PIN will be removed.") },
        confirmButton = { TextButton(onClick = { confirmLogout = false; onLogout() }) { Text("Clear data and log out") } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } })
}

private val warmAccent = Color(0xFFB9683E)
private val slateAccent = Color(0xFF5575A3)
private val paidGreen = Color(0xFF21866C)

@Composable
internal fun SectionHeading(title: String, subtitle: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(3.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun MetricCard(label: String, value: String, icon: ImageVector, accent: Color, modifier: Modifier = Modifier) {
    Card(modifier, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(accent.copy(alpha = 0.11f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = accent)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(2.dp))
                Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

@Composable
private fun QuickAction(icon: ImageVector, title: String, subtitle: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(modifier.clickable(onClick = onClick), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun StatusBadge(label: String, status: String) {
    val color = when (status) {
        "2" -> paidGreen
        "0" -> warmAccent
        "1" -> MaterialTheme.colorScheme.primary
        "overdue" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(label, Modifier.background(color.copy(alpha = 0.11f), RoundedCornerShape(30.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = color)
}

@Composable
private fun WelcomeBanner(identity: DashboardIdentity?, syncing: Boolean, onRefresh: () -> Unit, lastSynced: Long? = null) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
        .background(Brush.linearGradient(listOf(Color(0xFF164372), Color(0xFF4990D7))))) {
        Box(Modifier.align(Alignment.TopEnd).offset(x = 44.dp, y = (-64).dp).size(140.dp)
            .border(28.dp, Color.White.copy(alpha = 0.08f), CircleShape))
        Column(Modifier.padding(horizontal = 22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.WavingHand, contentDescription = null, Modifier.size(17.dp), tint = Color(0xFFE2A85C))
                Spacer(Modifier.width(4.dp))
                Text(identity?.companyName?.uppercase() ?: "YOUR WORKSPACE", Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.78f), letterSpacing = 1.1.sp, fontWeight = FontWeight.Bold)
                FilledIconButton(onClick = onRefresh, enabled = !syncing,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White.copy(alpha = 0.12f), contentColor = Color.White)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh workspace")
                }
            }
            //Spacer(Modifier.height(6.dp))
            Text(identity?.userName?.let { "Welcome, $it." } ?: "Welcome to Dolirest.",
                style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(30.dp))
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(30.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.CloudDone, contentDescription = null, Modifier.size(16.dp), tint = Color.White)
                Spacer(Modifier.width(7.dp))
                  Text(
                    lastSynced?.let { "Last synced " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(it)) }
                        ?: "Not synced yet",
                    style = MaterialTheme.typography.labelMedium, color = Color.White, fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun Dashboard(
    cache: OfflineCache, refresh: Int, lastSynced: Long?, syncing: Boolean,
    onRefresh: () -> Unit, onSelect: (Tab) -> Unit, onOpenInvoice: (JSONObject) -> Unit,
    onNewClient: () -> Unit, onNewInvoice: () -> Unit, onAddPayment: (JSONObject, Double) -> Unit,
) {
    var identity by remember { mutableStateOf<DashboardIdentity?>(null) }
    var invoices by remember { mutableStateOf<List<JSONObject>?>(null) }
    var payments by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var pendingPayments by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var showPaymentPicker by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        withContext(Dispatchers.IO) {
            identity = dashboardIdentity(cache.readObject("company"), cache.readObject("user"))
            payments = cache.readRows("paiements") ?: emptyList()
            pendingPayments = cache.readPendingPayments()
            invoices = withCustomerNames(
                cache.readRows("invoices") ?: emptyList(),
                cache.readRows("thirdparties") ?: emptyList()
            )
        }
    }
    val list = invoices.orEmpty()
    val open = list.count { invoiceStatus(it) == "1" }
    val overdue = list.count { isOverdue(it) }
    val received = String.format(java.util.Locale.US, "%.2f", paymentsReceivedThisMonth(payments))
    PullToRefreshBox(isRefreshing = syncing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 520.dp
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 22.dp, top = 14.dp, end = 22.dp, bottom = 30.dp)) {
                WelcomeBanner(identity, syncing, onRefresh, lastSynced)
                Spacer(Modifier.height(12.dp))
                val metrics: List<@Composable (Modifier) -> Unit> = listOf(
                    { m -> MetricCard("Open invoices", "$open", Icons.Rounded.PendingActions, MaterialTheme.colorScheme.primary, m) },
                    { m -> MetricCard("Overdue", "$overdue", Icons.Rounded.Schedule, warmAccent, m) },
                    { m -> MetricCard("Payments received this month", received, Icons.Rounded.Payments, slateAccent, m) },
                )
                if (wide) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    metrics.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
                } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { metrics.forEach { it(Modifier.fillMaxWidth()) } }
                Spacer(Modifier.height(12.dp))
                SectionHeading("Shortcuts", "Jump back into your work")
                Spacer(Modifier.height(12.dp))
                val shortcuts: List<@Composable (Modifier) -> Unit> = listOf(
                    { m -> QuickAction(Icons.Rounded.Payments, "Add payment", "Record a payment on an open invoice", m) { showPaymentPicker = true } },
                    { m -> QuickAction(Icons.AutoMirrored.Rounded.ReceiptLong, "New invoice", "Create an invoice", m) { onNewInvoice() } },
                    { m -> QuickAction(Icons.Rounded.PersonAdd, "New client", "Add a customer or supplier", m) { onNewClient() } },
                )
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { shortcuts.forEach { it(Modifier.weight(1f)) } }
                else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { shortcuts.forEach { it(Modifier.fillMaxWidth()) } }
                if (showPaymentPicker) InvoicePaymentPicker(
                    invoices = payableInvoices(list, payments, pendingPayments),
                    onDismiss = { showPaymentPicker = false },
                    onSelect = { option ->
                        showPaymentPicker = false
                        onAddPayment(option.invoice, option.outstanding)
                    },
                )
                Spacer(Modifier.height(12.dp))
                SectionHeading("Recent invoices", "Latest invoices available on this device", "View all") { onSelect(invoicesTab) }
                Spacer(Modifier.height(12.dp))
                when {
                    invoices == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    list.isEmpty() -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text("No saved invoices yet", fontWeight = FontWeight.Bold)
                        Text("Your invoices will appear here after syncing.", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                    else -> {
                        val recent = invoicesNewestFirst(list).take(5)
                        Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            recent.forEachIndexed { index, invoice ->
                                ListItem(
                                    modifier = Modifier.clickable { onOpenInvoice(invoice) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    leadingContent = {
                                        Box(Modifier.size(42.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(13.dp)),
                                            contentAlignment = Alignment.Center) {
                                            Icon(Icons.AutoMirrored.Rounded.ReceiptLong, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                        }
                                    },
                                    headlineContent = { Text(invoice.value("ref").ifBlank { "Invoice" }, fontWeight = FontWeight.Bold) },
                                    supportingContent = {
                                        Text(invoice.value("thirdparty_name").ifBlank { "Client ${invoice.value("socid")}" },
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    },
                                    trailingContent = {
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(invoiceAmount(invoice), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                                            Spacer(Modifier.height(5.dp))
                                            StatusBadge(
                                                invoiceBadgeLabel(invoice),
                                                invoiceBadgeStatus(invoice)
                                            )
                                        }
                                    },
                                )
                                if (index < recent.lastIndex) HorizontalDivider(Modifier.padding(start = 70.dp, end = 16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordList(cache: OfflineCache, tab: Tab, refresh: Int, onOpen: (JSONObject) -> Unit) {
    var rows by remember(tab) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember(tab) { mutableStateOf(true) }
    var search by rememberSaveable(tab) { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(cache, tab, refresh) {
        rows = withContext(Dispatchers.IO) { cache.readRows(tab.endpoint) } ?: emptyList()
        loading = false
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(search, { search = applyCase(it) }, Modifier.fillMaxWidth().padding(16.dp),
            label = { Text("Search ${tab.title.lowercase()}") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
        if (loading) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else {
            val visible = rows.filter { recordTitle(tab, it).contains(search, ignoreCase = true) ||
                recordSubtitle(tab, it).contains(search, ignoreCase = true) }
            if (visible.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No ${tab.title.lowercase()} found")
            } else LazyColumn(state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(visible) { row ->
                    Card(Modifier.fillMaxWidth().clickable { onOpen(row) }, shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(recordTitle(tab, row), fontWeight = FontWeight.Bold)
                            recordSubtitle(tab, row).takeIf { it.isNotBlank() }?.let {
                                Spacer(Modifier.height(4.dp))
                                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun JSONObject.value(vararg keys: String): String =
    keys.firstNotNullOfOrNull { key -> opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.takeIf { it.isNotBlank() } } ?: ""

private fun recordTitle(tab: Tab, row: JSONObject): String = when (tab.endpoint) {
    "thirdparties" -> row.value("name", "nom").ifBlank { "Unnamed" }
    "paiements" -> row.value("ref", "num_payment", "id").ifBlank { "Payment" }
    else -> row.value("ref").ifBlank { tab.title.dropLast(1) }
}

private fun recordSubtitle(tab: Tab, row: JSONObject): String = when (tab.endpoint) {
    "thirdparties" -> listOf(row.value("address"), row.value("town"), row.value("country")).filter { it.isNotBlank() }.joinToString(", ")
    "paiements" -> row.value("amount", "montant")
    else -> listOf(row.value("thirdparty_name").ifBlank { row.value("socid").let { if (it.isBlank()) "" else "Client $it" } },
        row.value("total_ttc", "total")).filter { it.isNotBlank() }.joinToString(" · ")
}

@Composable
private fun Details(tab: Tab, row: JSONObject) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(recordTitle(tab, row), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        val fields = when (tab.endpoint) {
            "thirdparties" -> listOf("Address" to "address", "Town" to "town", "Country" to "country", "Email" to "email", "Phone" to "phone")
            "paiements" -> listOf("Amount" to "amount", "Date" to "datep", "Invoice" to "facid")
            else -> listOf("Client" to "thirdparty_name", "Client ID" to "socid", "Status" to "status", "Total" to "total_ttc", "Remaining" to "remaintopay")
        }
        fields.forEach { (label, key) ->
            row.value(key).takeIf { it.isNotBlank() }?.let { value ->
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}
