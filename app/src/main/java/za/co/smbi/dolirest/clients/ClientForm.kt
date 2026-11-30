package za.co.smbi.dolirest.clients

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.activeThirdParty
import za.co.smbi.dolirest.settings.applyCase
import za.co.smbi.dolirest.revealOnFocus
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SuggestField(
    value: String, onValueChange: (String) -> Unit, label: String, icon: ImageVector?,
    suggestions: List<String>, modifier: Modifier = Modifier, hint: String? = null, helper: String? = null,
    error: String? = null, onPick: (String) -> Unit = onValueChange, showSimilar: Boolean = true,
    ime: ImeAction = ImeAction.Next,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded && suggestions.isNotEmpty(), { expanded = it }, modifier) {
        OutlinedTextField(
            value, { onValueChange(applyCase(it)); expanded = true },
            Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable).fillMaxWidth().revealOnFocus(),
            singleLine = true, label = { Text(label) }, placeholder = hint?.let { { Text(it) } },
            leadingIcon = icon?.let { { Icon(it, contentDescription = null) } },
            supportingText = (error ?: helper)?.let { { Text(it) } }, isError = error != null,
            keyboardOptions = KeyboardOptions(imeAction = ime),
        )
        ExposedDropdownMenu(expanded && suggestions.isNotEmpty(), { expanded = false }) {

            suggestions.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(option, maxLines = 2)
                            if (showSimilar && isSimilarLocationValue(value, option)) Text("Similar saved value", style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    onClick = { onPick(option); expanded = false },
                )
            }
        }
    }
}

@Composable
internal fun FormField( modifier: Modifier = Modifier,
                        value: String, onValueChange: (String) -> Unit, label: String, icon: ImageVector?,
    keyboard: KeyboardType = KeyboardType.Text, ime: ImeAction = ImeAction.Next, error: String? = null,
   readOnly: Boolean = false,
) {
    OutlinedTextField(
        value, { onValueChange(if (keyboard == KeyboardType.Text) applyCase(it) else it) }, modifier.revealOnFocus(), singleLine = true, label = { Text(label) }, readOnly = readOnly,
        leadingIcon = icon?.let { { Icon(it, contentDescription = null) } },
        supportingText = error?.let { { Text(it) } }, isError = error != null,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ime),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClientForm(api: DolibarrApi, cache: OfflineCache, initial: JSONObject? = null, onClose: () -> Unit, onSaved: (cached: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var countries by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var states by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var places by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    var name by remember { mutableStateOf(initial?.let { partyText(it, "name", "nom") }.orEmpty()) }
    var address by remember { mutableStateOf(initial?.let { partyText(it, "address") }.orEmpty()) }
    var town by remember { mutableStateOf(initial?.let { partyText(it, "town") }.orEmpty()) }
    var countryText by remember { mutableStateOf("") }
    var stateText by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf(initial?.let { partyText(it, "phone", "tel") }.orEmpty()) }
    var mobile by remember { mutableStateOf(initial?.let { partyText(it, "phone_mobile", "mobile") }.orEmpty()) }
    var fax by remember { mutableStateOf(initial?.let { partyText(it, "fax") }.orEmpty()) }
    var email by remember { mutableStateOf(initial?.let { partyText(it, "email") }.orEmpty()) }
    var kind by remember { mutableStateOf(initial?.let(::partyKindOf) ?: PartyKind.Customer) }
    var kindExpanded by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            countries = sortedDictionary(cache.readRows("countries") ?: emptyList())
            states = sortedDictionary(cache.readRows("states") ?: emptyList())
            places = cache.readRows("thirdparties") ?: emptyList()
            val company = cache.readObject("company")
            val home = if (initial != null) {
                resolveCountryId(
                    countries,
                    partyText(initial, "country_id", "fk_pays", "country_code")
                )
            } else company?.let {
                resolveCountryId(countries, it.optString("country_id")) ?: resolveCountryId(
                    countries,
                    it.optString("country_code")
                )
            }
            home?.let { id -> countryText = countries.firstOrNull { c -> c.optString("id") == id }?.let(
                ::dictionaryLabel
            ).orEmpty() }
            val stateId = initial?.let { partyText(it, "state_id") }.orEmpty()
            if (stateId.isNotEmpty()) states.firstOrNull { it.optString("id") == stateId }?.let { stateText = dictionaryLabel(it) }
        }
        loading = false
    }

    val countryId = countries.firstOrNull { dictionaryLabel(it).equals(countryText.trim(), true) }?.optString("id").orEmpty()
    val countryStates = remember(states, countries, countryId) {
        statesForCountry(
            states,
            countries,
            countryId
        )
    }
    val stateId = countryStates.firstOrNull { dictionaryLabel(it).equals(stateText.trim(), true) }?.optString("id").orEmpty()
    val addresses = remember(places) { places.map { it.optString("address").trim() }.filter { it.isNotEmpty() }.toSet() }
    val cities = remember(places) { places.map { it.optString("town").ifBlank { it.optString("city") }.trim() }.filter { it.isNotEmpty() }.toSet() }
    val dirty = if (initial != null) {
        name != partyText(initial, "name", "nom") || address != partyText(
            initial,
            "address"
        ) || town != partyText(initial, "town") ||
            phone != partyText(initial, "phone", "tel") || mobile != partyText(
            initial,
            "phone_mobile",
            "mobile"
        ) ||
            fax != partyText(initial, "fax") || email != partyText(initial, "email") || kind != partyKindOf(initial)
    } else name.isNotBlank() || address.isNotBlank() || town.isNotBlank() || phone.isNotBlank() ||
        mobile.isNotBlank() || fax.isNotBlank() || email.isNotBlank() || stateText.isNotBlank()

    fun save() {
        submitted = true
        if (saving || validateClientName(name) != null || validateClientEmail(email) != null) return
        val payload = clientPayload(
            ClientDraft(
                name,
                address,
                town,
                countryId,
                stateId,
                phone,
                mobile,
                fax,
                email,
                kind
            )
        )
        saving = true
        error = null
        scope.launch {
            try {
                val cached = withContext(Dispatchers.IO) {
                    val id = if (initial != null) {
                        api.send("PUT", "thirdparties/${initial.optString("id")}", payload)
                        initial.optString("id").toIntOrNull()
                    } else api.send("POST", "thirdparties", payload).trim('"').toIntOrNull()
                    id != null && runCatching {
                        (api.get("thirdparties/$id") as? JSONObject)?.also {
                            if (activeThirdParty(it)) cache.upsertRow("thirdparties", it)
                            else cache.deleteRow("thirdparties", id.toString())
                        } != null
                    }.getOrDefault(false)
                }
                onSaved(cached)
            } catch (e: Exception) {
                error = if (e is IOException) "Could not reach Dolibarr. Check your internet connection and try again."
                else e.message ?: "Could not save this customer."
            } finally {
                saving = false
            }
        }
    }

    fun close() { if (dirty && !saving) confirmDiscard = true else onClose() }
    BackHandler { close() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (initial == null) "New client" else "Edit client") },
                navigationIcon = { IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, contentDescription = "Close") } },
                actions = {
                    FilledButton(saving, ::save)
                    Spacer(Modifier.width(12.dp))
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 700.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                FormField(Modifier,name, { name = it }, "Name *", Icons.Outlined.Business,
                    error = if (submitted) validateClientName(name) else null)
                SuggestField(address, { address = it }, "Address", Icons.Outlined.Home,
                    suggestLocationValues(address, addresses.filter { it != address.trim() }),
                    helper = if (loading) "Loading saved values..." else "Suggestions from saved clients")
                SuggestField(town, { town = it }, "City", Icons.Outlined.LocationCity,
                    suggestLocationValues(town, cities.filter { it != town.trim() }),
                    helper = if (loading) "Loading saved values..." else "Suggestions from saved clients")
                SuggestField(countryText, {
                    countryText = it
                    if (it.isBlank()) stateText = ""
                }, "Country", Icons.Outlined.Public,
                    countries.map(::dictionaryLabel).filter { countryText.isBlank() || it.contains(countryText.trim(), true) },
                    hint = "Search country",
                    helper = when {
                        loading -> "Loading countries..."
                        countries.isEmpty() -> "No cached countries. Sync to load countries."
                        else -> null
                    }, onPick = { countryText = it; stateText = "" })
                SuggestField(stateText, { stateText = it }, "State / province", Icons.Outlined.Map,
                    countryStates.map(::dictionaryLabel).filter { stateText.isBlank() || it.contains(stateText.trim(), true) },
                    hint = if (countryId.isEmpty()) "Select country first" else "Search state / province",
                    helper = when {
                        loading -> "Loading states..."
                        states.isEmpty() -> "No cached states. Sync to load states."
                        else -> null
                    })
                FormField(Modifier,phone, { phone = it }, "Phone", Icons.Outlined.Phone, KeyboardType.Phone)
                FormField(Modifier,mobile, { mobile = it }, "Mobile", Icons.Outlined.PhoneAndroid, KeyboardType.Phone)
                FormField(Modifier,fax, { fax = it }, "Fax", Icons.Outlined.Print, KeyboardType.Phone)
                FormField(Modifier,email, { email = it }, "Email", Icons.Outlined.Email, KeyboardType.Email,
                    error = if (submitted) validateClientEmail(email) else null)
                ExposedDropdownMenuBox(kindExpanded, { kindExpanded = it }) {
                    OutlinedTextField(
                        kind.label, {}, Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                        readOnly = true, singleLine = true, label = { Text("Type *") },
                        leadingIcon = { Icon(Icons.Outlined.Category, contentDescription = null) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(kindExpanded) },
                    )
                    ExposedDropdownMenu(kindExpanded, { kindExpanded = false }) {
                        PartyKind.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { kind = option; kindExpanded = false })
                        }
                    }
                }
            }
        }
    }

    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("Discard changes?") },
        text = { Text("You have unsaved changes. Are you sure you want to cancel?") },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
    )
}

@Composable
private fun FilledButton(saving: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !saving) {
        if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
        else Text("Save")
    }
}
