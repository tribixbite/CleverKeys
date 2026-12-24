# CleverKeys ProGuard Rules — LIVE as of 2026-08-29 (ARC-008), narrowed 2026-12-04 (ARC-063).
#
# These rules are consumed by the RELEASE build only (`minifyEnabled true` +
# `shrinkResources true`, build.gradle release block). Debug stays unminified so
# the ew-cli instrumented suite keeps testing un-obfuscated code.
#
# R8 in AGP 8.x is deterministic by default; determinism was re-verified on
# 2026-08-29 by hashing classes*.dex across two clean `assembleRelease` runs.
# R8 runs in COMPAT mode (gradle.properties `android.enableR8.fullMode=false`): a
# class constant (`X::class.java`) keeps X's no-arg constructor and `-keepattributes
# Signature` applies to every class. Several rules below lean on that; re-audit them
# before ever switching to full mode.
#
# HOW TO ADD A RULE (ARC-063): a keep needs a named runtime consumer that R8 cannot
# see — reflection by name (Class.forName, getDeclaredField, Gson field binding),
# JNI (FindClass / GetMethodID / native method registration), a class name read from
# a file (META-INF/services, a manifest or a layout XML — aapt2 already generates
# keeps for the last two). Write the consumer in the comment. "Critical for swipe" or
# "keep the class just in case" is not a consumer: every `{ *; }` keep on app code
# also blocks R8 from deleting that class's dead members (ARC-099 and the
# SwipeMLTrainer deletion were both dead code only a blanket keep had hidden).
#
# CORRECTION (supersedes the 2026-07-20 note that blocked shrinkResources):
# the claim that R.raw.numeric / R.raw.pin / R.raw.version_info are reached via
# `resources.getIdentifier()` is FALSE. The only `getIdentifier` calls in
# production are Keyboard2View.kt:244/:263 and they resolve *framework*
# (`"android"` package) identifiers — `config_showNavigationBar`,
# `navigation_bar_height` — which the app resource shrinker never touches.
# Every app raw resource is reached by a real `R.raw.*` constant
# (LayoutManager.kt:206/:209, KeyboardReceiver.kt:198, Emoji.kt:27,
# SettingsInfoCards.kt:231, LayoutsPreference.kt:143) or by an `@raw/…` entry in
# the generated `res/values/layouts.xml` `layout_ids` integer-array, except the
# symbol panes: LayoutManager looks those up by name, so res/raw/keep_symbol_panes.xml
# (`tools:keep="@raw/symbols_*"`, read by the shrinker, not packaged) keeps them. Retention is asserted empirically after each release
# build — see the ARC-008 entry in memory/HANDOFF.md.

# =============================================================================
# Android entry points
# =============================================================================

# The IME service's NAME is load-bearing: CleverKeysService passes `javaClass.name`
# into IMEStatusHelper.checkAndPromptDefaultIME (and ClipboardHistoryService into
# IMEStatusHelper.namesOurIme), which compare it against the InputMethodManager's
# enabled-IME list. That list carries the manifest name, so an obfuscated class name
# would silently break the "set CleverKeys as your default keyboard" prompt. aapt2's
# manifest keeps already pin the name; this states the dependency.
# ARC-063: was `-keep class ... { *; }` plus a `public *; protected *;` keep on every
# InputMethodService subclass. Neither is needed for the members: the framework calls
# only overrides of InputMethodService methods, which R8 keeps as library overrides.
-keepnames class tribixbite.cleverkeys.CleverKeysService

# Custom Views inflated by name from res/layout/*.xml. aapt2 generates the
# constructor keeps for these; pin the inflation constructors here as well so a
# future aapt2/AGP change cannot quietly drop them. ARC-063: was `{ *; }`, which kept
# every member too — the layout inflater needs only the constructors.
-keep class tribixbite.cleverkeys.ClipboardHistoryView { <init>(...); }
-keep class tribixbite.cleverkeys.EmojiGridView { <init>(...); }
-keep class tribixbite.cleverkeys.EmojiGroupButtonsBar { <init>(...); }
-keep class tribixbite.cleverkeys.gif.GifGroupButtonsBar { <init>(...); }
# Keyboard2View is the IME's inflated root (res/layout/keyboard.xml). The reflection
# consumer that once read its private `_keyboard` field was deleted with the
# transformer engine on 2026-08-18; ARC-063 dropped the `{ *; }`, field and keepnames
# rules that served it.
-keep class tribixbite.cleverkeys.Keyboard2View { <init>(...); }

# Keep the ONNX session loader (onnx/ModelLoader) — the CTC encoder builds its
# OrtSession through it. The rest of the onnx package was deleted with the transformer
# engine on 2026-08-18. One small class; pinned by ReleasePackagingDriftTest.
-keep class tribixbite.cleverkeys.onnx.** { *; }
-dontwarn tribixbite.cleverkeys.onnx.**

# =============================================================================
# Gson reflective binding (ARC-063)
#
# Gson's ReflectiveTypeAdapterFactory reads and writes FIELDS BY NAME, so every class
# Gson binds reflectively must keep its field names, and every enum it binds must
# keep its constant FIELD names (Gson 2.10's EnumTypeAdapter maps constants through
# `Class.getDeclaredFields()`, not `name()`). The no-arg constructor is kept too:
# without it Gson falls back to Unsafe allocation and the Kotlin default values of
# fields absent from the JSON become null/0.
#
# The full set of reflective Gson targets in production (2026-12-04,
# `rg -n "fromJson\(|toJson\(|toJsonTree\(|TypeToken<" src/main/kotlin`):
#   - personalization.UserWordUsage   (UserVocabulary: List<UserWordUsage> load/export)
#   - customization.ShortSwipeCustomizations + DirectionMapping
#                                      (ShortSwipeCustomizationManager, ShortSwipeResetUndo)
#   - customization.IntentDefinition + IntentTargetType
#                                      (IntentDefinition.parse, CommandPaletteDialog)
# Every other Gson call binds Map<String, Int>, JsonObject/JsonArray trees or
# SharedPreferences values (String/Int/Long/Float/Boolean/Set<String>), which need no
# app keep. A NEW Gson-bound class must be added here — R8 renames its fields silently
# and the JSON written by an older build stops loading.
# Replaces: `customization.** { *; }`, `personalization.** { *; }` (+ `$**`),
# `com.google.gson.** { *; }`.
# =============================================================================
-keep class tribixbite.cleverkeys.personalization.UserWordUsage { <fields>; <init>(...); }
-keep class tribixbite.cleverkeys.customization.ShortSwipeCustomizations { <fields>; <init>(...); }
-keep class tribixbite.cleverkeys.customization.DirectionMapping { <fields>; <init>(...); }
-keep class tribixbite.cleverkeys.customization.IntentDefinition { <fields>; <init>(...); }
-keep enum tribixbite.cleverkeys.customization.IntentTargetType { <fields>; }

# Gson itself does not reflect on its own classes by name (it reflects on the TARGET
# classes above and on JDK classes); it needs only the generic signature of each
# `object : TypeToken<...>() {}` subclass, which TypeToken's constructor reads through
# getGenericSuperclass(). `-keepattributes Signature` (bottom of this file) keeps the
# attribute; these keep the classes that carry it. These are the rules Gson 2.11+
# ships as its own consumer rules (Gson 2.10.1 ships none).
-keep class com.google.gson.reflect.TypeToken { *; }
-keep,allowobfuscation class * extends com.google.gson.reflect.TypeToken
-dontwarn com.google.gson.**

# =============================================================================
# Libraries
#
# ARC-063 removed the blanket `-keep class androidx.compose.** { *; }`,
# `androidx.lifecycle.** { *; }` / `interface androidx.lifecycle.**`,
# `androidx.savedstate.** { *; }` / `interface androidx.savedstate.**` and
# `kotlinx.coroutines.** { *; }` keeps. They were "conservative" rules for the first
# minified release (ARC-008), not requirements: every one of these libraries ships
# its own consumer rules inside its AAR/JAR (merged into
# build/outputs/mapping/release/full-r8-config.txt), and the app reaches none of
# their classes by name.
# =============================================================================

# Coroutines: what the blanket keep protected that the library's own rules do not.
#
# ARC-062: `Dispatchers.Main` in a RELEASE build resolves through
# `java.util.ServiceLoader` reading
# META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory out of the APK —
# the -assumenosideeffects rule below (also in kotlinx-coroutines-android's own
# consumer rules) folds FAST_SERVICE_LOADER_ENABLED to false, so the FastServiceLoader
# (Class.forName) path is gone from the shipped DEX. ServiceLoader instantiates the
# class NAMED IN THAT FILE through its public no-arg constructor, invisibly to R8, so
# the two service implementations kotlinx-coroutines-android lists must keep their
# names, constructors and the interface methods called on them:
#   META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory
#       -> kotlinx.coroutines.android.AndroidDispatcherFactory
#   META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler
#       -> kotlinx.coroutines.android.AndroidExceptionPreHandler
# build.gradle must not exclude META-INF/services/kotlinx.coroutines.** from packaging
# (see the comment at that spot).
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidExceptionPreHandler { *; }
-dontwarn kotlinx.coroutines.**

# =============================================================================
# REPRODUCIBILITY: Disable R8 ServiceLoader optimization for deterministic builds
# R8's ServiceLoader optimization creates non-deterministic class ordering
# which breaks F-Droid reproducible builds. These rules disable the optimization.
# See: https://f-droid.org/docs/Reproducible_Builds/
# =============================================================================
-keep class kotlinx.coroutines.CoroutineExceptionHandler { *; }
-keep class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
# Force deterministic ServiceLoader behavior (see ARC-062 above). Deleting THIS rule is
# the safe direction: it restores the Class.forName path.
-assumenosideeffects class kotlinx.coroutines.internal.MainDispatcherLoader {
    boolean FAST_SERVICE_LOADER_ENABLED return false;
}

# ONNX Runtime. The onnxruntime-android AAR ships NO consumer proguard.txt (verified
# 2026-08-29 on 1.20.0 and 2026-12-04 on 1.21.1: only jni/*/lib*.so, headers, R.txt).
# libonnxruntime4j_jni.so FindClass()es ten ai.onnxruntime classes by name and calls
# their constructors (`<init>` is the only method name in its string table), and
# registers ~150 `Java_ai_onnxruntime_*` natives by mangled class+method name.
# ARC-063 left this keep whole: the package is 63 classes / 226 KB of class files,
# so narrowing it to those constructors buys little against a JNI failure that only
# shows at runtime. Pinned by ReleasePackagingDriftTest.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep all native methods (JNI)
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep InputMethod metadata
-keepclassmembers class * {
    @android.view.inputmethod.** *;
}

# Preserve line numbers for debugging
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# =============================================================================
# ARC-063: app-class keeps REMOVED 2026-12-04, with the reason. None of these classes
# is reached by reflection, JNI, a service file, Gson or a class name read at runtime
# (production scan: `rg -n "Class\.forName|getDeclaredField|getDeclaredMethod|
# \.getMethod\(|\.getField\(|javaClass\.(simple)?[nN]ame|::class\.java\.(simple)?[nN]ame|
# newInstance\(|kotlin\.reflect|ServiceLoader" src/main/kotlin` — the only hits are
# framework reflection (SystemProperties, View.setRequestedFrameRate), log/diagnostic
# strings, and the CleverKeysService name kept above). They are ordinary code R8 may
# now shrink, inline and rename like the rest of the app.
#   - SwipeResult, PredictionResult, DictionaryWord, WordSource, BigramModel(+$**),
#     BinaryDictionaryLoader, BinaryContractionLoader, MainDictionarySource,
#     UserDictionarySource, DictionaryManager(+$**), PredictionCoordinator,
#     WordPredictor(+$**), ContractionManager, ProbabilisticKeyDetector,
#     EnhancedSwipeGestureRecognizer, ImprovedSwipeGestureRecognizer, Pointers(+$**),
#     Gesture(+$**), KeyboardData(+$Key), ComposeKey, ComposeKeyData — "critical"
#     labels from the 2025-12 neural-era sweeps; plain Kotlin calls only.
#   - KeyValue and its nested enums: the 2025-12-13 rule (94df730e1) blamed "enum
#     ordinals obfuscated" for an empty neural SwipeInput key sequence. R8 never
#     renumbers ordinals, and an enum's name() is the string literal passed to its
#     constructor, which renaming does not touch. KeyValue reads `Kind.entries[...]`,
#     which the default proguard-android-optimize.txt enum rule covers.
#   - Config(+$**), Defaults, DirectBootAwarePreferences: SharedPreferences keys are
#     string literals; no reflective binding.
#   - ml.** (+$**): SQLite + hand-written NDJSON/JSON export, no Gson binding.
#   - theme.** (+$**): themes serialise through org.json by hand (ThemeSpecCodec,
#     CustomTheme.toJson/fromJson), not Gson — field names are irrelevant.
#   - customization.** / personalization.** wholesale: narrowed to the Gson targets above.
#   - BackupRestoreManager(+$**): writes JsonObject trees by hand; its result classes
#     are never bound by Gson.
#   - Logs, Utils, KeyModifier, KeyValueParser, LayoutModifier, EditorInfoHelper,
#     IMEStatusHelper, WindowLayoutUtils, LauncherActivity$**, enums PredictionSource
#     and NumberLayout: no runtime name consumer.
# =============================================================================

# =============================================================================
# Audit artifacts — regenerated on every release build, all under build/ so
# nothing lands in the repo. `full-r8-config.txt` is the MERGED configuration
# (our rules + the AGP default file + every AAR's consumer rules + aapt2's
# generated manifest/layout keeps); AGP additionally writes usage.txt (what was
# stripped), seeds.txt (what matched a keep) and mapping.txt beside it.
# =============================================================================
-printconfiguration build/outputs/mapping/release/full-r8-config.txt

# Ensure Kotlin metadata is preserved for proper reflection
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
-keepattributes EnclosingMethod
