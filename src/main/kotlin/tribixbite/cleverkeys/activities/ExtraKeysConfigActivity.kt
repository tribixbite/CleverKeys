package tribixbite.cleverkeys

import androidx.compose.foundation.border
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tribixbite.cleverkeys.prefs.ExtraKeysPreference
import tribixbite.cleverkeys.ui.settings.ExtraKeySearch
import tribixbite.cleverkeys.prefs.ExtraKeysReset
import tribixbite.cleverkeys.theme.CleverKeysTheme

/**
 * Extra Keys Configuration Activity - Manage Extra Keyboard Keys
 *
 * Features:
 * - Configure 85+ extra keys (system, navigation, editing, accents, symbols)
 * - Categorized key selection with search
 * - Key descriptions and preview
 * - Persist to SharedPreferences
 * - Integration with existing ExtraKeysPreference system
 */
class ExtraKeysConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // A Settings search result for one extra key (ExtraKeySearch): open filtered to that row.
        val focusKey = intent?.getStringExtra(ExtraKeySearch.EXTRA_FOCUS_KEY)
            ?.takeIf { it in ExtraKeysPreference.extraKeys }

        setContent {
            // WP8: unified under CleverKeysTheme (branded scheme + keyboard type/shape scale),
            // matching its sibling settings activities. Follows the system day/night setting.
            CleverKeysTheme {
                ExtraKeysConfigScreen(
                    onBack = { finish() },
                    focusKey = focusKey,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
/**
 * @param focusKey an extra key id from a Settings search result: the search field starts with
 *   its row's displayed title (the list then shows that row, and the few whose ids, titles or
 *   descriptions contain it), and its row is highlighted while the field still holds that title.
 */
fun ExtraKeysConfigScreen(onBack: () -> Unit, focusKey: String? = null) {
    val context = LocalContext.current
    // CRITICAL: Use DirectBootAwarePreferences to get the SAME SharedPreferences as the keyboard service
    val prefs = remember { DirectBootAwarePreferences.get_shared_preferences(context) }

    // Load enabled keys from preferences
    val enabledKeys = remember {
        mutableStateMapOf<String, Boolean>().apply {
            ExtraKeysPreference.extraKeys.forEach { keyName ->
                val prefKey = ExtraKeysPreference.prefKeyOfKeyName(keyName)
                this[keyName] = prefs.getBoolean(prefKey, ExtraKeysPreference.defaultChecked(keyName))
            }
        }
    }

    // The row's displayed title, in the UI language (the search box and the highlight use it).
    val titleOf: (String) -> String = { ExtraKeysPreference.keyTitle(context.resources, it) }

    // Search query: a Settings result opens with its key's title, never its internal id
    // (ExtraKeySearch.initialQuery; Saga r33 2026-11-29).
    var searchQuery by rememberSaveable { mutableStateOf(ExtraKeySearch.initialQuery(focusKey, titleOf)) }

    // Filter keys by search
    val filteredKeys = remember(searchQuery) {
        ExtraKeySearch.filter(ExtraKeysPreference.extraKeys, searchQuery, titleOf) {
            ExtraKeysPreference.keyDescription(context.resources, it)
        }
    }

    // Categorize keys: group header string resource -> keys in that group (headers are
    // display-only, resolved at render time so they follow the app locale)
    val categorizedKeys = remember(filteredKeys) {
        ExtraKeysPreference.categorizedKeys(filteredKeys)
    }

    // Review 2026-11-14 M25: "Reset to defaults" wrote all ~131 keys with one apply() each (a
    // Config rebuild per key on a fresh install), asked nothing and could not be undone. Now:
    // the keys that would change, a confirmation naming how many, one write, Undo in a snackbar
    // (the pattern of Short Swipe Customization's Reset All).
    val resetPlan = ExtraKeysReset.plan(
        enabledKeys, ExtraKeysPreference.extraKeys, { ExtraKeysPreference.defaultChecked(it) },
    )
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun applyKeys(values: Map<String, Boolean>) {
        values.forEach { (keyName, enabled) -> enabledKeys[keyName] = enabled }
        ExtraKeysReset.write(prefs, values) { ExtraKeysPreference.prefKeyOfKeyName(it) }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(R.string.extra_keys_reset_title)) },
            text = { Text(stringResource(R.string.extra_keys_reset_message, resetPlan.reset.size)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetConfirm = false
                    val plan = resetPlan
                    applyKeys(plan.reset)
                    scope.launch {
                        val result = snackbarHostState.showSnackbar(
                            message = context.getString(R.string.extra_keys_reset_done),
                            actionLabel = context.getString(R.string.short_swipe_reset_all_undo),
                            withDismissAction = true,
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) applyKeys(plan.undo)
                    }
                }) {
                    Text(stringResource(R.string.extra_keys_reset), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.extra_keys_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { paddingValues ->
        // Headers share the rows’ viewport: fixed controls must not crowd out keys
        // in landscape, split-screen or large-font configurations.
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "header:search") {
                // Search bar
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.extra_keys_search_hint)) },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.common_search))
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.common_clear))
                            }
                        }
                    },
                    singleLine = true
                )
            }
            item(key = "header:info") {
                // Info card
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        val enabledCount = enabledKeys.values.count { it }
                        Text(
                            text = stringResource(R.string.extra_keys_enabled_count, enabledCount, ExtraKeysPreference.extraKeys.size),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(R.string.extra_keys_info),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
            item(key = "header:reset") {
                // Reset to defaults button: asks first (review 2026-11-14 M25); disabled when
                // every key already has its default.
                OutlinedButton(
                    onClick = { showResetConfirm = true },
                    enabled = resetPlan.reset.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.extra_keys_reset))
                }
            }

            categorizedKeys.forEach { (categoryRes, keys) ->
                item(key = "category:$categoryRes") {
                    Text(
                        text = stringResource(categoryRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }

                items(keys, key = { it }) { keyName ->
                    ExtraKeyItem(
                        keyName = keyName,
                        highlighted = ExtraKeySearch.isFocusRow(keyName, focusKey, searchQuery, titleOf),
                        isEnabled = enabledKeys[keyName] ?: false,
                        onToggle = { enabled ->
                            enabledKeys[keyName] = enabled
                            val prefKey = ExtraKeysPreference.prefKeyOfKeyName(keyName)
                            prefs.edit().putBoolean(prefKey, enabled).apply()
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun ExtraKeyItem(
    keyName: String,
    isEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    /** The row a Settings search result opened this screen for: outlined in the primary colour. */
    highlighted: Boolean = false,
) {
    val context = LocalContext.current
    val title = ExtraKeysPreference.keyTitle(context.resources, keyName)
    val description = ExtraKeysPreference.keyDescription(context.resources, keyName)

    Card(
        modifier = Modifier.fillMaxWidth().then(
            if (highlighted) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
            else Modifier
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (isEnabled)
                MaterialTheme.colorScheme.secondaryContainer
            else
                MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Checkbox
            Checkbox(
                checked = isEnabled,
                onCheckedChange = onToggle
            )

            Spacer(modifier = Modifier.width(8.dp))

            // Key info
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (description != null) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Show key name for debugging/clarity
                Text(
                    text = keyName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
        }
    }
}
