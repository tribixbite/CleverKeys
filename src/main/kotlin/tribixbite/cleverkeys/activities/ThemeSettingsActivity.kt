package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.annotation.StringRes
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.preference.PreferenceManager
import tribixbite.cleverkeys.theme.*
import kotlin.math.*

/**
 * Theme Settings Activity for creating and managing keyboard themes.
 *
 * Features:
 * - Browse built-in XML themes (the actual working themes from themes.xml)
 * - Preview themes with mini keyboard display
 * - Create custom themes with colorwheel color picker (future: connect to keyboard)
 */
class ThemeSettingsActivity : ComponentActivity() {

    companion object {
        /**
         * Built-in themes that actually work (defined in res/values/themes.xml)
         * These are the theme IDs that Config.kt's getThemeId() recognizes
         */
        val BUILTIN_THEMES = listOf(
            BuiltinTheme("cleverkeysdark", R.string.theme_builtin_cleverkeysdark_name, R.string.theme_builtin_cleverkeysdark_desc, 0xFF1E1030, 0xFF2A1845, 0xFFC0C0C0),
            BuiltinTheme("cleverkeyslight", R.string.theme_builtin_cleverkeyslight_name, R.string.theme_builtin_cleverkeyslight_desc, 0xFFC0C0C0, 0xFFD8D8D8, 0xFF2C3E50),
            BuiltinTheme("dark", R.string.theme_builtin_dark_name, R.string.theme_builtin_dark_desc, 0xFF1B1B1B, 0xFF333333, 0xFFFFFFFF),
            BuiltinTheme("light", R.string.theme_builtin_light_name, R.string.theme_builtin_light_desc, 0xFFE3E3E3, 0xFFCCCCCC, 0xFF000000),
            BuiltinTheme("black", R.string.theme_builtin_black_name, R.string.theme_builtin_black_desc, 0xFF000000, 0xFF000000, 0xFFEEEEEE),
            BuiltinTheme("altblack", R.string.theme_builtin_altblack_name, R.string.theme_builtin_altblack_desc, 0xFF000000, 0xFF000000, 0xFFEEEEEE),
            BuiltinTheme("white", R.string.theme_builtin_white_name, R.string.theme_builtin_white_desc, 0xFFFFFFFF, 0xFFFFFFFF, 0xFF000000),
            BuiltinTheme("rosepine", R.string.theme_builtin_rosepine_name, R.string.theme_builtin_rosepine_desc, 0xFF191724, 0xFF26233A, 0xFFE0DEF4),
            BuiltinTheme("cobalt", R.string.theme_builtin_cobalt_name, R.string.theme_builtin_cobalt_desc, 0xFF000000, 0xFF000000, 0xFF95C9FF),
            BuiltinTheme("pine", R.string.theme_builtin_pine_name, R.string.theme_builtin_pine_desc, 0xFF000000, 0xFF000000, 0xFF91D7A6),
            BuiltinTheme("desert", R.string.theme_builtin_desert_name, R.string.theme_builtin_desert_desc, 0xFFFFE0B2, 0xFFFFF3E0, 0xFF000000),
            BuiltinTheme("jungle", R.string.theme_builtin_jungle_name, R.string.theme_builtin_jungle_desc, 0xFF4DB6AC, 0xFFE0F2F1, 0xFF000000),
            BuiltinTheme("epaper", R.string.theme_builtin_epaper_name, R.string.theme_builtin_epaper_desc, 0xFFFFFFFF, 0xFFFFFFFF, 0xFF000000),
            BuiltinTheme("epaperblack", R.string.theme_builtin_epaperblack_name, R.string.theme_builtin_epaperblack_desc, 0xFF000000, 0xFF000000, 0xFFFFFFFF),
            BuiltinTheme("everforestlight", R.string.theme_builtin_everforestlight_name, R.string.theme_builtin_everforestlight_desc, 0xFFF8F5E4, 0xFFE5E2D1, 0xFF5C6A72),
            BuiltinTheme("monet", R.string.theme_builtin_monet_name, R.string.theme_builtin_monet_desc, 0xFF1B1B1B, 0xFF333333, 0xFFFFFFFF),
            BuiltinTheme("monetlight", R.string.theme_builtin_monetlight_name, R.string.theme_builtin_monetlight_desc, 0xFFE3E3E3, 0xFFCCCCCC, 0xFF000000),
            BuiltinTheme("monetdark", R.string.theme_builtin_monetdark_name, R.string.theme_builtin_monetdark_desc, 0xFF1B1B1B, 0xFF333333, 0xFFFFFFFF),
        )

        /**
         * The CleverKeys default look ([KeyboardLooks.cleverkeysLook], `Defaults.THEME`): the
         * first card of "Built-in Themes", ahead of the XML themes.
         */
        val DEFAULT_LOOK_THEME = LookTheme(
            KeyboardLooks.CLEVERKEYS, R.string.theme_look_cleverkeys_name, R.string.theme_look_cleverkeys_desc,
        )

        /**
         * The familiar looks Theme Manager offers ("Familiar looks", the TOP section since
         * 2026-11-06), with their display names. Drift-pinned against [KeyboardLooks.FAMILIAR_IDS]
         * by LayoutThemeBindingConfigTest.
         */
        val LOOK_THEMES = listOf(
            LookTheme(KeyboardLooks.IOS, R.string.theme_look_ios_name),
            LookTheme(KeyboardLooks.GBOARD, R.string.theme_look_gboard_name),
            LookTheme(KeyboardLooks.SWIFTKEY, R.string.theme_look_swiftkey_name),
            LookTheme(KeyboardLooks.SAMSUNG, R.string.theme_look_samsung_name),
            LookTheme(KeyboardLooks.IOS18, R.string.theme_look_ios18_name),
        )

        /**
         * The scene looks ("Scenes", after the familiar looks; maintainer 2026-11-10): CleverKeys'
         * keys over a painted backdrop that moves with Appearance → Animated scenes. Drift-pinned
         * against [KeyboardLooks.SCENE_IDS] by LayoutThemeBindingConfigTest.
         */
        val SCENE_THEMES = listOf(
            LookTheme(KeyboardLooks.AURORA, R.string.theme_look_aurora_name, R.string.theme_look_aurora_desc),
            LookTheme(KeyboardLooks.MEADOW, R.string.theme_look_meadow_name, R.string.theme_look_meadow_desc),
            LookTheme(KeyboardLooks.STREAM, R.string.theme_look_stream_name, R.string.theme_look_stream_desc),
            LookTheme(KeyboardLooks.RIVER_ROCKS, R.string.theme_look_river_rocks_name, R.string.theme_look_river_rocks_desc),
            LookTheme(KeyboardLooks.FOREST, R.string.theme_look_forest_name, R.string.theme_look_forest_desc),
            LookTheme(KeyboardLooks.SNOW, R.string.theme_look_snow_name, R.string.theme_look_snow_desc),
            LookTheme(KeyboardLooks.BEACH, R.string.theme_look_beach_name, R.string.theme_look_beach_desc),
        )

        /** The built-in XML themes this device can use: Material You (Monet) needs Android 12. */
        fun availableBuiltinThemes(): List<BuiltinTheme> = BUILTIN_THEMES.filter { theme ->
            !theme.id.startsWith("monet") || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        }

        /**
         * Every theme in Theme Manager's display order — familiar looks, Scenes, the CleverKeys
         * look and the built-in themes, the user's custom themes, then the decorative themes by
         * category — as (stored id, display name). The `theme_next` / `theme_previous` commands
         * step through exactly this ([ThemeOrder]); keep it in step with the screen's sections.
         */
        fun themesInOrder(context: Context): List<Pair<String, String>> {
            val res = context.resources
            val out = ArrayList<Pair<String, String>>()
            for (look in LOOK_THEMES + SCENE_THEMES + DEFAULT_LOOK_THEME) out += look.id to res.getString(look.nameRes)
            for (builtin in availableBuiltinThemes()) out += builtin.id to res.getString(builtin.nameRes)
            for (custom in ThemeProvider.getInstance(context).customThemeManager.customThemes.value) {
                out += "custom_${custom.id}" to custom.name
            }
            val decorative = getAllPredefinedThemes()
            for (category in ThemeCategory.entries) {
                if (category == ThemeCategory.CUSTOM) continue
                for (info in decorative[category].orEmpty()) out += "decorative_${info.id}" to info.displayName(res)
            }
            return out
        }

        /**
         * Applies [themeId] the way a Theme Manager card does: the swipe-trail colour that goes
         * with it, the `theme` and trail prefs in both stores (the keyboard's device-protected
         * one first), and the broadcast that makes a live keyboard rebuild its colours.
         */
        @SuppressLint("ApplySharedPref")
        fun applyTheme(context: Context, themeId: String) {
            val themeProvider = ThemeProvider.getInstance(context)
            var swipeTrailColor = 0xFF9B59B6.toInt() // Default purple
            // Built-in, custom and decorative themes carry their own trail colour.
            if (BUILTIN_THEMES.any { it.id == themeId } || themeProvider.isRuntimeTheme(themeId)) {
                themeProvider.getColorScheme(themeId)?.let { swipeTrailColor = it.swipeTrail.toArgb() }
            }
            // Every theme choice sets the trail. The CleverKeys look draws its own light/dark
            // trail unless the stored one differs from the default (LookUserYield), so choosing it
            // stores the default: the previous theme's trail must not stay behind looking like
            // the user's own.
            if (KeyboardLooks.byId(themeId)?.yieldsToUserSettings == true) {
                swipeTrailColor = Defaults.SWIPE_TRAIL_COLOR
            }
            // commit(), not apply(): the write must be on disk before the broadcast that makes
            // the keyboard re-read it. The device-protected store is the one the keyboard listens to.
            DirectBootAwarePreferences.get_shared_preferences(context).edit()
                .putString("theme", themeId)
                .putInt("swipe_trail_color", swipeTrailColor)
                .commit()
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString("theme", themeId)
                .putInt("swipe_trail_color", swipeTrailColor)
                .commit()
            context.sendBroadcast(Intent(CleverKeysService.ACTION_THEME_CHANGED).setPackage(context.packageName))
        }
    }

    /** A keyboard look in Theme Manager: its stored id, display name and optional description. */
    data class LookTheme(val id: String, @StringRes val nameRes: Int, @StringRes val descriptionRes: Int? = null)

    /**
     * Represents a built-in XML theme with preview colors.
     *
     * [id] is the stored `theme` pref value and must never change; the display name and
     * description are string resources so the list follows the app locale.
     */
    data class BuiltinTheme(
        val id: String,
        @StringRes val nameRes: Int,
        @StringRes val descriptionRes: Int,
        val backgroundColor: Long,  // For preview
        val keyColor: Long,         // For preview
        val labelColor: Long        // For preview
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Allow activity to show over lock screen for testing/accessibility
        // NOTE: These flags were causing touch events to not reach Compose clickables
        // Commented out - the theme settings don't need to show over lock screen anyway
        /*
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        */


        setContent {
            // #35: Follow the system day/night setting. Dark keeps the original
            // custom scheme verbatim; light derives from it (same purple/blue
            // accent hues darkened for contrast on light surfaces, neutrals
            // matching MaterialThemeManager's branded light scheme).
            //
            // WP8: this screen has a DELIBERATE purple identity that must NOT follow
            // the app's branded-blue / dynamic scheme, so we pass its bespoke palette
            // through CleverKeysTheme's colorSchemeOverride (colors preserved verbatim)
            // rather than flattening it into the shared scheme. Typography/shapes and the
            // keyboard color tokens are still shared for consistency.
            val colorScheme = if (isSystemInDarkTheme()) {
                // Custom dark color scheme with visible surfaces (unchanged)
                darkColorScheme(
                    primary = Color(0xFF9B59B6),       // Purple accent
                    onPrimary = Color.White,
                    primaryContainer = Color(0xFF4A235A),
                    onPrimaryContainer = Color(0xFFE8DAEF),
                    secondary = Color(0xFF64B5F6),     // Blue accent
                    onSecondary = Color.Black,
                    surface = Color(0xFF1E1E1E),       // Dark but visible surface
                    onSurface = Color(0xFFE0E0E0),     // Light text
                    background = Color(0xFF121212),    // Material dark background
                    onBackground = Color(0xFFE0E0E0),
                    surfaceVariant = Color(0xFF2C2C2C),
                    onSurfaceVariant = Color(0xFFB0B0B0),
                    outline = Color(0xFF555555)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF7D3C98),       // Purple accent (darkened for light-surface contrast)
                    onPrimary = Color.White,
                    primaryContainer = Color(0xFFE8DAEF),
                    onPrimaryContainer = Color(0xFF4A235A),
                    secondary = Color(0xFF1976D2),     // Blue accent (Blue 700)
                    onSecondary = Color.White,
                    surface = Color.White,
                    onSurface = Color(0xFF1A1C1E),
                    background = Color(0xFFFAFAFA),    // Grey 50
                    onBackground = Color(0xFF1A1C1E),
                    surfaceVariant = Color(0xFFF5F5F5),
                    onSurfaceVariant = Color(0xFF44474E),
                    outline = Color(0xFFBDBDBD)
                )
            }
            CleverKeysTheme(colorSchemeOverride = colorScheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ThemeSettingsScreen(
                        onBack = { finish() },
                        onThemeSelected = { themeId, themeDisplayName ->
                            // One implementation with the keyboard's theme commands.
                            applyTheme(this, themeId)

                            Toast.makeText(this, getString(R.string.theme_toast_applying, themeDisplayName), Toast.LENGTH_SHORT).show()

                            // No process kill (2026-11-06). Selecting a theme used to kill the
                            // process 500 ms later (Dec 2025, before the live path existed). The
                            // keyboard service lives in this process, so the kill also dropped
                            // the IME's binding: the next text field got no keyboard until the
                            // user switched fields or apps twice (maintainer report). The keyboard
                            // now applies a theme live — the `theme` pref listener refreshes
                            // Config and re-inflates on a style change, the broadcast above
                            // rebuilds stale colours, and a hidden keyboard is rebuilt by
                            // onStartInputView (KeyboardViewThemeTracker).
                        }
                    )
                }
            }
        }
    }
}

/**
 * Audit H-4: after an ACTIVE custom theme is edited, tell the live IME to rebuild its
 * keyboard view (same broadcast the theme-select path uses) so every edited colour —
 * key backgrounds, borders, suggestion bar, ripple, surface — applies immediately
 * without a process restart.
 */
private fun notifyKeyboardThemeChanged(context: android.content.Context, rebuild: Boolean = false) {
    val intent = Intent(CleverKeysService.ACTION_THEME_CHANGED)
    intent.setPackage(context.packageName) // Restrict to our own package
    if (rebuild) intent.putExtra(CleverKeysService.EXTRA_REBUILD_KEYBOARD, true)
    context.sendBroadcast(intent)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeSettingsScreen(
    onBack: () -> Unit,
    /** Called with the theme's stored id and its (localized) display name for feedback. */
    onThemeSelected: (themeId: String, displayName: String) -> Unit
) {
    val context = LocalContext.current
    // Light/dark cue for the cards' colours (custom themes with variants, looks): a mode switch
    // re-reads them.
    val systemDark = isSystemInDarkTheme()
    // Use DirectBootAwarePreferences to ensure we read the same prefs as the service
    val prefs = remember { DirectBootAwarePreferences.get_shared_preferences(context) }
    // Use mutableStringStateOf instead of mutableStateOf to avoid type inference issues
    var currentThemeId by remember { mutableStateOf(prefs.getString("theme", Defaults.THEME) ?: Defaults.THEME) }
    // True Black Scenes (Appearance, also switched here and by the toggle_true_black key): the
    // scene cards show their backdrop as the keyboard will.
    var sceneTrueBlack by remember { mutableStateOf(prefs.getBoolean("look_scene_true_black", Defaults.LOOK_SCENE_TRUE_BLACK)) }
    // Review 2026-11-14 M24: the keyboard's theme_next / toggle_true_black keys write these prefs
    // while this screen sits behind it; read once, the cards and switch showed the old state.
    // Listen for as long as the screen is composed (create → destroy, like Layout Manager).
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            when (key) {
                CustomThemePrefPolicy.THEME_PREF_KEY ->
                    currentThemeId = p.getString(CustomThemePrefPolicy.THEME_PREF_KEY, Defaults.THEME) ?: Defaults.THEME
                "look_scene_true_black" ->
                    sceneTrueBlack = p.getBoolean("look_scene_true_black", Defaults.LOOK_SCENE_TRUE_BLACK)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // Audit H-4: mutate the SAME store instance ThemeProvider renders from — a private
    // CustomThemeManager here wrote the same prefs file but left the provider's
    // in-memory theme list stale, so active-theme edits didn't reach the keyboard
    // until the process died.
    val themeManager = remember { ThemeProvider.getInstance(context).customThemeManager }
    val customThemes by themeManager.customThemes.collectAsState()

    // Review 2026-11-14 M22: no configChanges here, so a rotation recreates the activity; the open
    // dialogs, the theme being edited and a pending export survive it in the saved state.
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var editingTheme by rememberSaveable(stateSaver = ThemeEditorSavers.EditedTheme) { mutableStateOf<CustomTheme?>(null) }

    // "Export as layout XML": a custom theme or look as a <theme> element (LayoutThemeTransfer),
    // ready to paste into a layout, written through the Storage Access Framework. Saveable: the
    // picker can return after a rotation, and without the content it left a 0-byte file (M22).
    var pendingThemeXml by rememberSaveable { mutableStateOf<String?>(null) }
    val exportThemeLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/xml")
    ) { uri ->
        val content = pendingThemeXml
        pendingThemeXml = null
        if (uri != null && content != null) {
            try {
                LayoutXmlTransfer.write({ SafOutput.open("the theme XML file") { mode -> context.contentResolver.openOutputStream(uri, mode) } }, content)
            } catch (e: Exception) {
                android.util.Log.w(LayoutXmlTransfer.TAG, "Theme XML export failed", e)
                android.widget.Toast.makeText(
                    context,
                    LayoutXmlTransfer.failureMessage(R.string.theme_export_xml_failed, e, ResourcesResultText(context.resources)),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    fun exportThemeXml(themeId: String, name: String) {
        val xml = tribixbite.cleverkeys.theme.LayoutThemeTransfer.themeXml(ThemeProvider.getInstance(context), themeId, name)
            ?: return
        pendingThemeXml = xml + "\n"
        val fileName = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "theme" }
        exportThemeLauncher.launch("$fileName-theme.xml")
    }
    var showDeleteConfirm by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.theme_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    IconButton(onClick = {
                        // Rebuild the keyboard view in place (2026-11-06). This used to kill the
                        // process, which also cut the keyboard off from the focused field: the
                        // next text field showed nothing until two field switches.
                        notifyKeyboardThemeChanged(context, rebuild = true)
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.theme_restart_keyboard))
                    }
                    // Review 2026-11-14 M21: the store keeps at most MAX_CUSTOM_THEMES; at the
                    // limit a new theme cannot be saved, so it cannot be started either.
                    IconButton(
                        onClick = { showCreateDialog = true },
                        enabled = CustomThemePrefPolicy.canCreate(customThemes.size),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.theme_create))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        // One card per look (familiar, scene or the CleverKeys default): its scheme for the current
        // system mode, so the card follows light/dark like the keyboard.
        @Composable
        fun LookCard(lookTheme: ThemeSettingsActivity.LookTheme) {
            val lookName = stringResource(lookTheme.nameRes)
            val lookDescription = lookTheme.descriptionRes?.let { stringResource(it) }
            val lookScheme = remember(lookTheme.id, systemDark) {
                ThemeProvider.getInstance(context).getColorScheme(lookTheme.id)
            }
            // A scene look shows its backdrop behind the sample keys, in true black when that is on.
            val lookBackdrop = remember(lookTheme.id, systemDark) {
                KeyboardLooks.byId(lookTheme.id)?.palette(!systemDark)?.backdrop
            }
            if (lookScheme != null) {
                ThemeCard(
                    name = lookName,
                    colorScheme = lookScheme,
                    description = lookDescription,
                    isCustom = false,
                    isSelected = currentThemeId == lookTheme.id,
                    onSelect = {
                        currentThemeId = lookTheme.id
                        onThemeSelected(lookTheme.id, lookName)
                    },
                    onExport = { exportThemeXml(lookTheme.id, lookName) },
                    backdrop = lookBackdrop,
                    trueBlack = sceneTrueBlack,
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Familiar looks FIRST (maintainer, 2026-11-06): colours AND key shapes of familiar
            // keyboards, light/dark follow the system. The familiar-style layouts bind to them
            // (layout XML theme="look_…").
            item {
                Text(
                    stringResource(R.string.theme_section_looks),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )
                Text(
                    stringResource(R.string.theme_looks_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            items(ThemeSettingsActivity.LOOK_THEMES) { lookTheme -> LookCard(lookTheme) }

            // Scenes: CleverKeys keys over a painted backdrop (aurora, nature scenes).
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    stringResource(R.string.theme_section_scenes),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )
                Text(
                    stringResource(R.string.theme_scenes_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                // True Black Scenes, next to the scenes it changes (maintainer 2026-11-12): the
                // same preference as Appearance; the keyboard repaints, the cards below follow.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            sceneTrueBlack = !sceneTrueBlack
                            prefs.edit().putBoolean("look_scene_true_black", sceneTrueBlack).apply()
                        }
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.appearance_look_scene_true_black_title),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            stringResource(R.string.theme_scenes_true_black_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = sceneTrueBlack,
                        onCheckedChange = {
                            sceneTrueBlack = it
                            prefs.edit().putBoolean("look_scene_true_black", it).apply()
                        }
                    )
                }
            }
            items(ThemeSettingsActivity.SCENE_THEMES) { lookTheme -> LookCard(lookTheme) }

            // Built-in XML Themes Section (these ACTUALLY work with the keyboard)
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    stringResource(R.string.theme_section_builtin),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )
                Text(
                    stringResource(R.string.theme_builtin_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            // The CleverKeys default look leads the built-in themes.
            item { LookCard(ThemeSettingsActivity.DEFAULT_LOOK_THEME) }
            // Filter Monet themes on Android < 12 (API 31) - Material You requires Android 12+
            val availableThemes = ThemeSettingsActivity.availableBuiltinThemes()
            items(availableThemes) { builtinTheme ->
                val builtinName = stringResource(builtinTheme.nameRes)
                BuiltinThemeCard(
                    theme = builtinTheme,
                    isSelected = currentThemeId == builtinTheme.id,
                    onSelect = {
                        currentThemeId = builtinTheme.id
                        onThemeSelected(builtinTheme.id, builtinName)
                    }
                )
            }

            // Custom Themes Section (user-created)
            if (customThemes.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.theme_section_custom),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
                items(customThemes) { theme ->
                    val customId = "custom_${theme.id}"
                    // The current system mode's colours: a version-2 theme's light/dark variants
                    // flattened exactly as the keyboard draws them (theme.colors is only its base).
                    val cardScheme = remember(theme, systemDark) {
                        ThemeProvider.getInstance(context).getColorScheme(customId) ?: theme.colors
                    }
                    ThemeCard(
                        name = theme.name,
                        colorScheme = cardScheme,
                        isCustom = true,
                        isSelected = currentThemeId == customId,
                        onSelect = {
                            currentThemeId = customId
                            onThemeSelected(customId, theme.name)
                        },
                        onEdit = { editingTheme = theme },
                        onDelete = { showDeleteConfirm = theme.id },
                        onExport = { exportThemeXml(customId, theme.name) }
                    )
                }
            }

            // Decorative Themes Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    stringResource(R.string.theme_section_decorative),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )
                Text(
                    stringResource(R.string.theme_decorative_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            // Predefined Decorative Themes by Category (from PredefinedThemes.kt)
            val predefinedThemes = getAllPredefinedThemes()
            ThemeCategory.entries.filter { it != ThemeCategory.CUSTOM }.forEach { category ->
                val themesInCategory = predefinedThemes[category] ?: emptyList()
                if (themesInCategory.isNotEmpty()) {
                    item {
                        Text(
                            stringResource(category.labelRes),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                    items(themesInCategory) { themeInfo ->
                        val decorativeId = "decorative_${themeInfo.id}"
                        val decorativeName = themeInfo.displayName(context.resources)
                        ThemeCard(
                            name = decorativeName,
                            colorScheme = themeInfo.colorScheme,
                            description = themeInfo.displayDescription(context.resources),
                            isCustom = false,
                            isSelected = currentThemeId == decorativeId,
                            onSelect = {
                                currentThemeId = decorativeId
                                // Low (review 2026-11-14): the toast named the English id.
                                onThemeSelected(decorativeId, decorativeName)
                            }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    // Create Theme Dialog - use current theme's colors as defaults
    if (showCreateDialog) {
        // Get the current theme's color scheme to use as defaults
        val currentColors = remember(currentThemeId) {
            val themeProvider = ThemeProvider.getInstance(context)
            themeProvider.getColorScheme(currentThemeId)
        }

        ThemeCreatorDialog(
            initialTheme = null,
            defaultColors = currentColors,
            onDismiss = { showCreateDialog = false },
            onSave = { theme ->
                // Audit H-4: route through the policy so saving the ACTIVE theme re-syncs
                // swipe_trail_color (a fresh creation is never active — the sync no-ops).
                val result = CustomThemePrefPolicy.saveCustomTheme(
                    prefs,
                    PreferenceManager.getDefaultSharedPreferences(context),
                    themeManager,
                    theme
                )
                if (result.saved) {
                    val savedActive = result.activeTrailSynced
                    if (savedActive) notifyKeyboardThemeChanged(context)
                    showCreateDialog = false
                } else {
                    // Review 2026-11-14 M21: the store refused it (the theme limit, or a failed
                    // write). Closing here lost the user's work: say why and keep the draft open.
                    Toast.makeText(
                        context,
                        CustomThemePrefPolicy.saveFailureMessage(isNew = true, customThemeCount = customThemes.size),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        )
    }

    // Edit Theme Dialog
    editingTheme?.let { theme ->
        ThemeCreatorDialog(
            initialTheme = theme,
            onDismiss = { editingTheme = null },
            onSave = { updatedTheme ->
                // Audit H-4: editing the ACTIVE theme's swipe trail previously went stale
                // until re-selection (the pref sync ran only in onThemeSelected). The
                // policy reports an active-theme save; the broadcast then makes the live
                // keyboard rebuild its view so ALL edited colours apply immediately —
                // no process restart needed. Notify on EVERY save, not only an active one:
                // the theme may be bound to the current layout (e237fa95), which the policy's
                // global-pref check cannot see. The keyboard compares the displayed colours
                // and rebuilds only when they changed (KeyboardViewThemeTracker).
                val result = CustomThemePrefPolicy.saveCustomTheme(
                    prefs,
                    PreferenceManager.getDefaultSharedPreferences(context),
                    themeManager,
                    updatedTheme
                )
                if (result.saved) {
                    notifyKeyboardThemeChanged(context)
                    editingTheme = null
                } else {
                    // Review 2026-11-14 M21: the result was ignored and the edit closed as if saved.
                    Toast.makeText(
                        context,
                        CustomThemePrefPolicy.saveFailureMessage(isNew = false, customThemeCount = customThemes.size),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        )
    }

    // Delete Confirmation
    showDeleteConfirm?.let { themeId ->
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = null },
            title = { Text(stringResource(R.string.theme_delete_title)) },
            text = { Text(stringResource(R.string.theme_delete_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        // Audit H-2: deleting the ACTIVE custom theme used to leave
                        // `theme=custom_<uuid>` dangling → IME crash loop on the next
                        // keyboard inflation. The policy resets the pref to the fallback
                        // BEFORE deleting; deletion itself always proceeds (kinder than
                        // blocking — the keyboard just falls back to the default theme).
                        val wasActive = CustomThemePrefPolicy.deleteCustomTheme(
                            prefs,
                            PreferenceManager.getDefaultSharedPreferences(context),
                            themeManager,
                            themeId
                        )
                        if (wasActive) {
                            currentThemeId = ThemeProvider.FALLBACK_THEME_ID
                        }
                        // A LAYOUT may be bound to the deleted theme. The theme store is another
                        // prefs file, so no config listener fires: ask the keyboard to re-resolve
                        // its layout theme bindings (the layout then falls back to the global theme).
                        notifyKeyboardThemeChanged(context)
                        showDeleteConfirm = null
                    }
                ) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeCard(
    name: String,
    colorScheme: KeyboardColorScheme,
    description: String? = null,
    isCustom: Boolean,
    isSelected: Boolean = false,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    /** "Export as layout XML" (custom themes and looks); null hides the button. */
    onExport: (() -> Unit)? = null,
    /** A scene look's backdrop, shown behind the sample keys ([ScenePreview]); null = none. */
    backdrop: LookBackdrop? = null,
    /** Show [backdrop] in true black (`look_scene_true_black`). */
    trueBlack: Boolean = false,
) {
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "border"
    )

    Card(
        onClick = { onSelect() },
        modifier = Modifier
            .fillMaxWidth()
            .semantics { selected = isSelected }
            .then(
                if (isSelected) {
                    Modifier.border(2.dp, borderColor, RoundedCornerShape(12.dp))
                } else {
                    Modifier
                }
            ),
        colors = CardDefaults.cardColors(
            containerColor = Color(colorScheme.keyboardBackground.toArgb())
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color(colorScheme.keyLabel.toArgb())
                    )
                    description?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(colorScheme.keySubLabel.toArgb())
                        )
                    }
                }

                if (isCustom || onExport != null) {
                    Row {
                        onExport?.let {
                            IconButton(onClick = it) {
                                Icon(
                                    Icons.Default.Share,
                                    contentDescription = stringResource(R.string.theme_export_xml),
                                    tint = Color(colorScheme.keyLabel.toArgb()),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        onEdit?.let {
                            IconButton(onClick = it) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = stringResource(R.string.theme_edit_desc),
                                    tint = Color(colorScheme.keyLabel.toArgb()),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        onDelete?.let {
                            IconButton(onClick = it) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.common_delete),
                                    tint = Color(colorScheme.keyLabel.toArgb()),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Theme preview - mini keyboard (over the scene, for a scene look)
            ThemePreview(colorScheme, backdrop, trueBlack)
        }
    }
}

@Composable
fun ThemePreview(colorScheme: KeyboardColorScheme, backdrop: LookBackdrop? = null, trueBlack: Boolean = false) {
    val scene = backdrop?.let { rememberScenePreview(it, colorScheme.keyboardBackground.toArgb(), trueBlack) }
    // A picture of the theme: its letters are not read out as part of the card.
    Box(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clearAndSetSemantics {}) {
        // A scene look: its painting (or the aurora) behind the keys, as the keyboard shows it.
        scene?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(if (backdrop != null) 8.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Sample keys
            listOf("Q", "W", "E", "R").forEach { letter ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(32.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(colorScheme.keyDefault.toArgb()))
                        .border(
                            1.dp,
                            Color(colorScheme.keyBorder.toArgb()),
                            RoundedCornerShape(4.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        letter,
                        color = Color(colorScheme.keyLabel.toArgb()),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Swipe trail indicator
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color(colorScheme.swipeTrail.toArgb()).copy(alpha = 0.3f),
                                Color(colorScheme.swipeTrail.toArgb())
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(R.string.theme_trail_label),
                    color = trailLabelColor(colorScheme),
                    fontSize = 10.sp
                )
            }
        }
    }
}

/** Black or white, whichever reads better on the middle of [ThemePreview]'s trail gradient. */
private fun trailLabelColor(colorScheme: KeyboardColorScheme): Color {
    val fill = colorScheme.swipeTrail.copy(alpha = 0.65f).compositeOver(colorScheme.keyboardBackground.copy(alpha = 1f))
    return if (fill.luminance() > 0.179f) Color.Black else Color.White // equal contrast at 0.179
}

/**
 * Theme Manager's scene thumbnails, by backdrop, base colour and true black: each is rendered once
 * per process off the main thread, not again every time its card scrolls back into view.
 */
private val scenePreviewCache: MutableMap<Triple<LookBackdrop, Int, Boolean>, ImageBitmap> =
    Collections.synchronizedMap(HashMap())

/** [backdrop] as a small still picture ([ScenePreview]), rendered on a background thread; null until ready. */
@Composable
private fun rememberScenePreview(backdrop: LookBackdrop, baseColor: Int, trueBlack: Boolean): ImageBitmap? {
    val key = Triple(backdrop, baseColor, trueBlack)
    // The cached picture at once, or null until a render fills it in (a remembered state with a
    // LaunchedEffect: the produceState form tripped lint's ProduceStateDoesNotAssignValue).
    val image = remember(key) { mutableStateOf(scenePreviewCache[key]) }
    LaunchedEffect(key) {
        if (image.value != null) return@LaunchedEffect
        image.value = withContext(Dispatchers.Default) {
            // A keyboard's proportions (411 × 260 dp) at a little over half a raster px per dp:
            // enough for the card's strip, cropped to its middle.
            val w = 240
            val h = 152
            ScenePreview.pixels(backdrop, baseColor, w, h, w / 411f, trueBlack)
                ?.let { Bitmap.createBitmap(it, w, h, Bitmap.Config.ARGB_8888).asImageBitmap() }
        }?.also { scenePreviewCache[key] = it }
    }
    return image.value
}

/**
 * Card for displaying a built-in XML theme with preview colors.
 * These themes directly integrate with Config.kt and the keyboard renderer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BuiltinThemeCard(
    theme: ThemeSettingsActivity.BuiltinTheme,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "border"
    )

    Card(
        onClick = { onSelect() },
        modifier = Modifier
            .fillMaxWidth()
            .semantics { selected = isSelected }
            .then(
                if (isSelected) {
                    Modifier.border(2.dp, borderColor, RoundedCornerShape(12.dp))
                } else {
                    Modifier
                }
            ),
        colors = CardDefaults.cardColors(
            containerColor = Color(theme.backgroundColor)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(theme.nameRes),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(theme.labelColor)
                        )
                        if (isSelected) {
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null, // the card says it is selected
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Text(
                        stringResource(theme.descriptionRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(theme.labelColor).copy(alpha = 0.7f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Preview mini keyboard with theme colors
            BuiltinThemePreview(theme)
        }
    }
}

/**
 * Mini keyboard preview for built-in XML themes.
 */
@Composable
fun BuiltinThemePreview(theme: ThemeSettingsActivity.BuiltinTheme) {
    Row(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Sample keys
        listOf("Q", "W", "E", "R", "T").forEach { letter ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(theme.keyColor))
                    .border(
                        1.dp,
                        Color(theme.labelColor).copy(alpha = 0.3f),
                        RoundedCornerShape(4.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    letter,
                    color = Color(theme.labelColor),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeCreatorDialog(
    initialTheme: CustomTheme?,
    defaultColors: KeyboardColorScheme? = null,
    onDismiss: () -> Unit,
    onSave: (CustomTheme) -> Unit
) {
    // Default name for a NEW theme only; it is the user's to edit and is stored as typed.
    val defaultThemeName = stringResource(R.string.theme_default_custom_name)
    // Review 2026-11-14 M22: the draft lives in the saved state (over the theme store's own JSON
    // codecs, ThemeEditorSavers): a rotation recreated the activity and the edit was gone.
    var themeName by rememberSaveable { mutableStateOf(initialTheme?.name ?: defaultThemeName) }
    // Use priority: initialTheme colors > defaultColors > darkKeyboardColorScheme
    var colors by rememberSaveable(stateSaver = ThemeEditorSavers.ColorScheme) {
        mutableStateOf(initialTheme?.colors ?: defaultColors ?: darkKeyboardColorScheme())
    }
    // The version-2 "Keyboard look" part (geometry, hints, variants…); empty = a version-1 theme.
    var extension by rememberSaveable(stateSaver = ThemeEditorSavers.Spec) {
        mutableStateOf(initialTheme?.extension ?: tribixbite.cleverkeys.theme.ThemeSpec())
    }
    var selectedColorAttribute by rememberSaveable { mutableStateOf<ColorAttribute?>(null) }
    // Low (review 2026-11-14): a blank name was saved as a card with no title.
    val savedName = CustomThemePrefPolicy.normalizedName(themeName)

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                TopAppBar(
                    title = { Text(stringResource(if (initialTheme == null) R.string.theme_create else R.string.theme_edit)) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_close))
                        }
                    },
                    actions = {
                        TextButton(
                            enabled = savedName != null,
                            onClick = {
                                val name = savedName ?: return@TextButton
                                val theme = CustomTheme(
                                    id = initialTheme?.id ?: java.util.UUID.randomUUID().toString(),
                                    name = name,
                                    colors = colors,
                                    createdAt = initialTheme?.createdAt ?: System.currentTimeMillis(),
                                    // Saving keeps the look part (a theme saved from a layout keeps
                                    // its geometry when only a colour is edited).
                                    extension = tribixbite.cleverkeys.theme.ThemeSpecEdits.stored(extension),
                                )
                                onSave(theme)
                            }
                        ) {
                            Text(stringResource(R.string.common_save))
                        }
                    }
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    // Theme Name Input
                    OutlinedTextField(
                        value = themeName,
                        onValueChange = { themeName = it },
                        label = { Text(stringResource(R.string.theme_name_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Live Preview
                    Text(
                        stringResource(R.string.theme_section_preview),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    // Roadmap §4.1: the REAL keyboard renderer (Keyboard2View + SuggestionBar),
                    // scaled, with Shift latched, a locked modifier and a sample trail. The
                    // compact ThemePreview stays on the theme-list cards only.
                    ThemeKeyboardPreview(
                        colors = colors,
                        extension = tribixbite.cleverkeys.theme.ThemeSpecEdits.stored(extension),
                        modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Color Attributes
                    Text(
                        stringResource(R.string.theme_section_key_colors),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    ColorAttributeRow(stringResource(R.string.theme_color_key_default), colors.keyDefault, ColorAttribute.KEY_DEFAULT) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_key_activated), colors.keyActivated, ColorAttribute.KEY_ACTIVATED) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_key_locked), colors.keyLocked, ColorAttribute.KEY_LOCKED) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_key_modifier), colors.keyModifier, ColorAttribute.KEY_MODIFIER) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_key_special), colors.keySpecial, ColorAttribute.KEY_SPECIAL) { selectedColorAttribute = it }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        stringResource(R.string.theme_section_label_colors),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    ColorAttributeRow(stringResource(R.string.theme_color_key_label), colors.keyLabel, ColorAttribute.KEY_LABEL) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_sub_label), colors.keySubLabel, ColorAttribute.KEY_SUB_LABEL) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_secondary_label), colors.keySecondaryLabel, ColorAttribute.KEY_SECONDARY_LABEL) { selectedColorAttribute = it }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        stringResource(R.string.theme_section_border_colors),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    ColorAttributeRow(stringResource(R.string.theme_color_key_border), colors.keyBorder, ColorAttribute.KEY_BORDER) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_border_activated), colors.keyBorderActivated, ColorAttribute.KEY_BORDER_ACTIVATED) { selectedColorAttribute = it }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Swipe Trail - prominent section
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer
                        )
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                stringResource(R.string.theme_swipe_trail_card),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                stringResource(R.string.theme_swipe_trail_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            ColorAttributeRow(stringResource(R.string.theme_color_swipe_trail), colors.swipeTrail, ColorAttribute.SWIPE_TRAIL) { selectedColorAttribute = it }
                            ColorAttributeRow(stringResource(R.string.theme_color_ripple), colors.ripple, ColorAttribute.RIPPLE) { selectedColorAttribute = it }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        stringResource(R.string.theme_section_suggestion_bar),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    ColorAttributeRow(stringResource(R.string.theme_color_suggestion_text), colors.suggestionText, ColorAttribute.SUGGESTION_TEXT) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_suggestion_background), colors.suggestionBackground, ColorAttribute.SUGGESTION_BACKGROUND) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_high_confidence), colors.suggestionHighConfidence, ColorAttribute.SUGGESTION_HIGH_CONFIDENCE) { selectedColorAttribute = it }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        stringResource(R.string.theme_section_background_colors),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    ColorAttributeRow(stringResource(R.string.theme_color_keyboard_background), colors.keyboardBackground, ColorAttribute.KEYBOARD_BACKGROUND) { selectedColorAttribute = it }
                    ColorAttributeRow(stringResource(R.string.theme_color_keyboard_surface), colors.keyboardSurface, ColorAttribute.KEYBOARD_SURFACE) { selectedColorAttribute = it }

                    Spacer(modifier = Modifier.height(12.dp))
                    // Everything a layout <theme> can carry beyond the 17 colours (version 2).
                    ThemeLookEditor(
                        extension = extension,
                        baseColors = tribixbite.cleverkeys.theme.ThemeSpecs.schemeColors(colors),
                        onChange = { extension = it },
                    )
                }
            }
        }
    }

    // Color Picker Dialog
    selectedColorAttribute?.let { attr ->
        ColorPickerDialog(
            initialColor = getColorForAttribute(colors, attr),
            attributeName = stringResource(attr.labelRes),
            onDismiss = { selectedColorAttribute = null },
            onColorSelected = { newColor ->
                colors = setColorForAttribute(colors, attr, newColor)
                selectedColorAttribute = null
            }
        )
    }
}

@Composable
fun ColorAttributeRow(
    name: String,
    color: Color,
    attribute: ColorAttribute,
    onEdit: (ColorAttribute) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onEdit(attribute) }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                HexColorText.display(color.toArgb(), withAlpha = false),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
            )
        }
    }
}

/** The colour picker's quick colours, with the names a screen reader says. */
private val QUICK_COLORS: List<Pair<Color, Int>> = listOf(
    Color.Red to R.string.theme_color_name_red,
    Color.Green to R.string.theme_color_name_green,
    Color.Blue to R.string.theme_color_name_blue,
    Color.Yellow to R.string.theme_color_name_yellow,
    Color.Cyan to R.string.theme_color_name_cyan,
    Color.Magenta to R.string.theme_color_name_magenta,
    Color.White to R.string.theme_builtin_white_name,
    Color.Black to R.string.theme_builtin_black_name,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPickerDialog(
    initialColor: Color,
    attributeName: String,
    onDismiss: () -> Unit,
    onColorSelected: (Color) -> Unit
) {
    // Saved: a rotation recreates the activity, and the colour being mixed was gone (M-48).
    var hue by rememberSaveable { mutableFloatStateOf(initialColor.toHsl()[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(initialColor.toHsl()[1]) }
    var lightness by rememberSaveable { mutableFloatStateOf(initialColor.toHsl()[2]) }
    var alpha by rememberSaveable { mutableFloatStateOf(initialColor.alpha) }
    // The exact ARGB set by the hex field or a preset (and the initial colour); null once a
    // slider moves. The 8-bit → HSL → 8-bit round trip is lossy, so without it a typed value
    // came back one step off, re-formatted the field mid-entry, and Apply saved a different colour.
    var exactArgb by rememberSaveable { mutableStateOf<Int?>(initialColor.toArgb()) }

    val currentColor by remember(hue, saturation, lightness, alpha, exactArgb) {
        derivedStateOf {
            exactArgb?.let { Color(it) } ?: Color.hsl(hue, saturation, lightness, alpha)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            // Scrolls: in landscape the hue/saturation/lightness/opacity sliders alone fill the
            // screen, and the hex field and the buttons below were unreachable (Saga 2026-10-25).
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    stringResource(R.string.theme_select_attribute, attributeName),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 16.dp)
                )

                // Color Preview
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(CircleShape)
                        .background(currentColor)
                        .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Hue Slider (Rainbow)
                Text(stringResource(R.string.theme_color_hue), style = MaterialTheme.typography.labelSmall)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = (0..360 step 30).map { Color.hsl(it.toFloat(), 1f, 0.5f) }
                            )
                        )
                )
                Slider(
                    value = hue,
                    onValueChange = { hue = it; exactArgb = null },
                    valueRange = 0f..360f,
                    modifier = Modifier.fillMaxWidth()
                )

                // Saturation Slider
                Text(stringResource(R.string.theme_color_saturation), style = MaterialTheme.typography.labelSmall)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    Color.hsl(hue, 0f, lightness),
                                    Color.hsl(hue, 1f, lightness)
                                )
                            )
                        )
                )
                Slider(
                    value = saturation,
                    onValueChange = { saturation = it; exactArgb = null },
                    valueRange = 0f..1f,
                    modifier = Modifier.fillMaxWidth()
                )

                // Lightness Slider
                Text(stringResource(R.string.theme_color_lightness), style = MaterialTheme.typography.labelSmall)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    Color.hsl(hue, saturation, 0f),
                                    Color.hsl(hue, saturation, 0.5f),
                                    Color.hsl(hue, saturation, 1f)
                                )
                            )
                        )
                )
                Slider(
                    value = lightness,
                    onValueChange = { lightness = it; exactArgb = null },
                    valueRange = 0f..1f,
                    modifier = Modifier.fillMaxWidth()
                )

                // Alpha Slider
                Text(stringResource(R.string.theme_color_opacity), style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = alpha,
                    onValueChange = { alpha = it; exactArgb = null },
                    valueRange = 0f..1f,
                    modifier = Modifier.fillMaxWidth()
                )

                // #93: Editable hex input — accepts #RRGGBB or #AARRGGBB and updates HSL sliders.
                // The field keeps the user's own text and cursor (HexColorText): a colour applies
                // only once the text is a complete valid value, and the text is replaced only when
                // a slider or preset moved the colour to one the text does not denote.
                val currentArgb = currentColor.toArgb()
                var hexField by rememberSaveable(stateSaver = TextFieldValue.Saver) {
                    val initial = HexColorText.format(currentArgb)
                    mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
                }
                LaunchedEffect(currentArgb) {
                    HexColorText.resyncedText(hexField.text, currentArgb)?.let { text ->
                        hexField = TextFieldValue(text, TextRange(text.length))
                    }
                }
                // Hoisted out of the semantics {} lambda (not a composable scope).
                val hexInputDesc = stringResource(R.string.theme_color_hex_desc)
                OutlinedTextField(
                    value = hexField,
                    onValueChange = { newValue ->
                        hexField = newValue
                        val argb = HexColorText.parse(newValue.text)
                        if (argb != null) {
                            exactArgb = argb
                            val parsed = Color(argb)
                            val hsl = parsed.toHsl()
                            hue = hsl[0]
                            saturation = hsl[1]
                            lightness = hsl[2]
                            alpha = parsed.alpha
                        }
                    },
                    label = { Text(stringResource(R.string.theme_color_hex)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = hexInputDesc }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Quick color presets
                Text(stringResource(R.string.theme_quick_colors), style = MaterialTheme.typography.labelSmall)
                // 48 dp targets, wrapped: eight of them are wider than the dialog on a phone.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    QUICK_COLORS.forEach { (preset, nameRes) ->
                        val presetName = stringResource(nameRes)
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    val hsl = preset.toHsl()
                                    exactArgb = preset.toArgb()
                                    hue = hsl[0]
                                    saturation = hsl[1]
                                    lightness = hsl[2]
                                    alpha = preset.alpha
                                }
                                .semantics { contentDescription = presetName },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(preset)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_cancel))
                    }
                    TextButton(onClick = { onColorSelected(currentColor) }) {
                        Text(stringResource(R.string.common_apply))
                    }
                }
            }
        }
    }
}

// Color attribute enumeration. [labelRes] is the same string the editor row shows, so the
// color-picker dialog title matches the row the user tapped.
enum class ColorAttribute(@StringRes val labelRes: Int) {
    KEY_DEFAULT(R.string.theme_color_key_default),
    KEY_ACTIVATED(R.string.theme_color_key_activated),
    KEY_LOCKED(R.string.theme_color_key_locked),
    KEY_MODIFIER(R.string.theme_color_key_modifier),
    KEY_SPECIAL(R.string.theme_color_key_special),
    KEY_LABEL(R.string.theme_color_key_label),
    KEY_SUB_LABEL(R.string.theme_color_sub_label),
    KEY_SECONDARY_LABEL(R.string.theme_color_secondary_label),
    KEY_BORDER(R.string.theme_color_key_border),
    KEY_BORDER_ACTIVATED(R.string.theme_color_border_activated),
    SWIPE_TRAIL(R.string.theme_color_swipe_trail),
    RIPPLE(R.string.theme_color_ripple),
    SUGGESTION_TEXT(R.string.theme_color_suggestion_text),
    SUGGESTION_BACKGROUND(R.string.theme_color_suggestion_background),
    SUGGESTION_HIGH_CONFIDENCE(R.string.theme_color_high_confidence),
    KEYBOARD_BACKGROUND(R.string.theme_color_keyboard_background),
    KEYBOARD_SURFACE(R.string.theme_color_keyboard_surface)
}

// Helper functions
fun getColorForAttribute(scheme: KeyboardColorScheme, attr: ColorAttribute): Color {
    return when (attr) {
        ColorAttribute.KEY_DEFAULT -> scheme.keyDefault
        ColorAttribute.KEY_ACTIVATED -> scheme.keyActivated
        ColorAttribute.KEY_LOCKED -> scheme.keyLocked
        ColorAttribute.KEY_MODIFIER -> scheme.keyModifier
        ColorAttribute.KEY_SPECIAL -> scheme.keySpecial
        ColorAttribute.KEY_LABEL -> scheme.keyLabel
        ColorAttribute.KEY_SUB_LABEL -> scheme.keySubLabel
        ColorAttribute.KEY_SECONDARY_LABEL -> scheme.keySecondaryLabel
        ColorAttribute.KEY_BORDER -> scheme.keyBorder
        ColorAttribute.KEY_BORDER_ACTIVATED -> scheme.keyBorderActivated
        ColorAttribute.SWIPE_TRAIL -> scheme.swipeTrail
        ColorAttribute.RIPPLE -> scheme.ripple
        ColorAttribute.SUGGESTION_TEXT -> scheme.suggestionText
        ColorAttribute.SUGGESTION_BACKGROUND -> scheme.suggestionBackground
        ColorAttribute.SUGGESTION_HIGH_CONFIDENCE -> scheme.suggestionHighConfidence
        ColorAttribute.KEYBOARD_BACKGROUND -> scheme.keyboardBackground
        ColorAttribute.KEYBOARD_SURFACE -> scheme.keyboardSurface
    }
}

fun setColorForAttribute(scheme: KeyboardColorScheme, attr: ColorAttribute, color: Color): KeyboardColorScheme {
    return when (attr) {
        ColorAttribute.KEY_DEFAULT -> scheme.copy(keyDefault = color)
        ColorAttribute.KEY_ACTIVATED -> scheme.copy(keyActivated = color)
        ColorAttribute.KEY_LOCKED -> scheme.copy(keyLocked = color)
        ColorAttribute.KEY_MODIFIER -> scheme.copy(keyModifier = color)
        ColorAttribute.KEY_SPECIAL -> scheme.copy(keySpecial = color)
        ColorAttribute.KEY_LABEL -> scheme.copy(keyLabel = color)
        ColorAttribute.KEY_SUB_LABEL -> scheme.copy(keySubLabel = color)
        ColorAttribute.KEY_SECONDARY_LABEL -> scheme.copy(keySecondaryLabel = color)
        ColorAttribute.KEY_BORDER -> scheme.copy(keyBorder = color)
        ColorAttribute.KEY_BORDER_ACTIVATED -> scheme.copy(keyBorderActivated = color)
        ColorAttribute.SWIPE_TRAIL -> scheme.copy(swipeTrail = color)
        ColorAttribute.RIPPLE -> scheme.copy(ripple = color)
        ColorAttribute.SUGGESTION_TEXT -> scheme.copy(suggestionText = color)
        ColorAttribute.SUGGESTION_BACKGROUND -> scheme.copy(suggestionBackground = color)
        ColorAttribute.SUGGESTION_HIGH_CONFIDENCE -> scheme.copy(suggestionHighConfidence = color)
        ColorAttribute.KEYBOARD_BACKGROUND -> scheme.copy(keyboardBackground = color)
        ColorAttribute.KEYBOARD_SURFACE -> scheme.copy(keyboardSurface = color)
    }
}

// Convert Color to HSL
fun Color.toHsl(): FloatArray {
    val r = red
    val g = green
    val b = blue

    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2f

    val h: Float
    val s: Float

    if (max == min) {
        h = 0f
        s = 0f
    } else {
        val d = max - min
        s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
        h = when (max) {
            r -> ((g - b) / d + (if (g < b) 6f else 0f)) * 60f
            g -> ((b - r) / d + 2f) * 60f
            else -> ((r - g) / d + 4f) * 60f
        }
    }

    return floatArrayOf(h, s, l)
}
