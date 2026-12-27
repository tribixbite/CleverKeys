package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * Pins the packaging-level promises CleverKeys has published in release notes — the ones
 * that live in build files rather than in Kotlin, and that therefore had no test at all
 * (they were `PRESENT-UNTESTED` rows in `docs/RELEASE_RECORD.md`):
 *
 *  - **v1.0.0 "Per-ABI APKs for smaller downloads"** — the `splits.abi` block, the
 *    `ext.abiCodes` mapping, the `versionCode * 10 + abiCode` packing, and the F-Droid
 *    recipe that has to reproduce all three bit-for-bit ([perAbiSplitsAreConfigured],
 *    [fdroidRecipeReproducesTheAbiSplitScheme]).
 *  - **v1.0.0 "Complete privacy (no network access)"** — no network permission in ANY
 *    merged manifest and no network API reachable from production Kotlin
 *    ([manifestRequestsNoNetworkPermission], [productionSourcesCallNoNetworkApi]).
 *  - **v1.0.3 / v1.0.5 ONNX keep rules** — the rules still exist AND the release build
 *    still consumes them ([onnxKeepRulesExistAndAreConsumedByTheReleaseBuild]).
 *  - **v1.0.7 / v1.1.70 F-Droid reproducibility** — the profileinstaller exclusion, proven
 *    against the resolved dependency graph rather than the declaration alone, plus the ART
 *    profile / dependency-info switches ([reproducibilityGuardsAreEffective]).
 *  - **v1.1.70 "Updated metadata with improved descriptions"** — the store copy exists,
 *    fits F-Droid's field limits, agrees with `AutoName`, and does not contradict the
 *    no-network manifest ([storeDescriptionsAreValidAndAgreeWithTheManifest]).
 *
 * Every assertion is on a value that the shipped artifact depends on, not on prose: an APK
 * built after any of these drifts would install with the wrong versionCode, request a
 * permission the notes say it never asks for, ship an R8-stripped ONNX runtime, or fail
 * F-Droid's reproducible-build verification.
 *
 * Project root as CWD, like the other repo-scanning pure tests ([SourceTextHygieneTest],
 * [ReleaseMetadataDriftTest], [CuratedInstrumentationListTest]).
 */
class ReleasePackagingDriftTest {

    private val buildGradle = readRequired("build.gradle")
    private val manifest = readRequired("AndroidManifest.xml")
    private val proguard = readRequired("proguard-rules.pro")
    private val fdroidRecipe = readRequired("metadata/fdroid/tribixbite.cleverkeys.yml")

    private fun readRequired(path: String): String {
        val file = File(path)
        check(file.isFile) {
            "${file.absolutePath} not found — this test must run with the project root as CWD."
        }
        return file.readText()
    }

    /** `ext.abiCodes = ['armeabi-v7a': 1, 'arm64-v8a': 2, 'x86_64': 3]`, parsed. */
    private val abiCodes: Map<String, Int> by lazy {
        val block = Regex("""ext\.abiCodes\s*=\s*\[([^\]]+)]""").find(buildGradle)
            ?: throw AssertionError("build.gradle no longer declares ext.abiCodes")
        Regex("""'([^']+)'\s*:\s*(\d+)""").findAll(block.groupValues[1])
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
    }

    // =========================================================================
    // v1.0.0 — "Per-ABI APKs for smaller downloads"
    // =========================================================================

    @Test
    fun perAbiSplitsAreConfigured() {
        // The exact mapping is load-bearing: it is duplicated in the F-Droid recipe's
        // VercodeOperation and in the fastlane changelog filenames, and a reordering would
        // silently publish armv7 bytes under the arm64 versionCode.
        assertWithMessage("ext.abiCodes is the single source of the per-ABI versionCode suffix")
            .that(abiCodes)
            .containsExactly("armeabi-v7a", 1, "arm64-v8a", 2, "x86_64", 3)

        val splits = Regex("""splits\s*\{\s*abi\s*\{([\s\S]*?)}\s*}""").find(buildGradle)
            ?: throw AssertionError("build.gradle no longer declares a splits { abi { … } } block")
        val body = splits.groupValues[1]
        assertWithMessage("ABI splitting must be ON — otherwise one fat APK ships to everyone")
            .that(Regex("""\benable\s+true\b""").containsMatchIn(body)).isTrue()
        assertWithMessage("a universal APK would defeat the 'smaller downloads' promise")
            .that(Regex("""\buniversalApk\s+false\b""").containsMatchIn(body)).isTrue()

        val included = Regex("""include\s+((?:'[^']+'\s*,?\s*)+)""").find(body)
            ?.let { Regex("""'([^']+)'""").findAll(it.groupValues[1]).map { m -> m.groupValues[1] }.toSet() }
        assertWithMessage("the split ABI list must be exactly the ABIs abiCodes can number")
            .that(included).isEqualTo(abiCodes.keys)
    }

    /**
     * v2.0.0 release-record anchor: the notes announce "Requires Android 7+", and the floor
     * is load-bearing twice over — ONNX Runtime 1.21.1 declares AAR minSdk 24 (ARC-113),
     * and GifSqlCompatDriftTest's upsert ban is calibrated to API 24's SQLite. Raising it
     * without editing the announcement (and vice versa) is exactly the drift this catches.
     */
    @Test
    fun minSdkIsTheAnnouncedAndroidSevenFloor() {
        assertWithMessage("build.gradle minSdk must be the announced Android 7.0 (API 24) floor")
            .that(Regex("""\bminSdk\s+24\b""").containsMatchIn(buildGradle)).isTrue()
    }

    @Test
    fun perAbiVersionCodePackingIsUnchanged() {
        assertWithMessage(
            "the published versionCode packing is base*10+abiCode; F-Droid monotonicity and " +
                "the fastlane changelog filenames both assume it"
        ).that(
            Regex("""versionCodeOverride\s*=\s*variant\.versionCode\s*\*\s*10\s*\+\s*abiCode""")
                .containsMatchIn(buildGradle)
        ).isTrue()
        assertWithMessage("per-ABI outputs must carry the ABI in the filename (release assets)")
            .that(buildGradle).contains("CleverKeys-v\${variant.versionName}-\${abi}.apk")
    }

    @Test
    fun fdroidRecipeReproducesTheAbiSplitScheme() {
        // 1. VercodeOperation must enumerate exactly the abiCodes suffixes, in value order.
        val vercodeOps = Regex("""(?m)^VercodeOperation:\n((?:\s+- .*\n)+)""").find(fdroidRecipe)
            ?.let { Regex("""(?m)^\s+- (.+)$""").findAll(it.groupValues[1]).map { m -> m.groupValues[1].trim() }.toList() }
        assertWithMessage("F-Droid derives each per-ABI versionCode from VercodeOperation")
            .that(vercodeOps)
            .isEqualTo(abiCodes.values.sorted().map { "10 * %c + $it" })

        // 2. Every historical Build entry must agree with the same packing, and must point at
        //    the binary / prebuild for the ABI its suffix names. A mismatch here republishes
        //    one ABI's bytes under another ABI's versionCode.
        val builds = fdroidRecipe.substringAfter("\nBuilds:\n").substringBefore("\nAllowedAPKSigningKeys")
        val entries = builds.split(Regex("""(?m)^  - (?=versionName:)""")).filter { it.isNotBlank() }
        assertWithMessage("the F-Droid recipe must still carry per-ABI build entries")
            .that(entries.size).isAtLeast(3)
        val suffixToAbi = abiCodes.entries.associate { (abi, code) -> code to abi }

        for (entry in entries) {
            val versionName = Regex("""versionName:\s*([\d.]+)""").find(entry)!!.groupValues[1]
            val versionCode = Regex("""versionCode:\s*(\d+)""").find(entry)!!.groupValues[1].toInt()
            val (major, minor, patch) = versionName.split(".").map { it.toInt() }
            val base = major * 10000 + minor * 100 + patch
            val suffix = versionCode - base * 10
            assertWithMessage("$versionName/$versionCode does not fit base*10+abiCode (base=$base)")
                .that(suffix).isIn(abiCodes.values)
            val abi = suffixToAbi.getValue(suffix)
            assertWithMessage("$versionCode is the $abi slot, so it must publish the $abi APK")
                .that(entry).contains("CleverKeys-v%v-$abi.apk")
            assertWithMessage("$versionCode is the $abi slot, so its prebuild must build $abi")
                .that(entry).contains("include '$abi'/")
        }
    }

    /**
     * The `prefix_boosts` scanignore may appear ONLY in the build entries whose own commit
     * actually contained the `src/main/assets/prefix_boosts` binaries. (Do not write the
     * glob form here: Kotlin block comments NEST, so a literal slash-star inside a KDoc
     * opens a comment that never closes and the file fails to parse at EOF.)
     *
     * This started as an "delete the 9 stale neural-era lines" cleanup and the evidence
     * refuted it — the recipe tracks the tree exactly, per entry:
     *
     *   v1.1.99 (2026-01-08)  0 prefix_boosts files  → entry has no scanignore  ✓
     *   v1.2.1  (2026-01-09)  0 files                → entry has no scanignore  ✓
     *   v1.2.2  (2026-01-11) 10 files                → entry HAS it             ✓
     *   v1.2.5  (2026-01-14) 10 files                → entry HAS it             ✓
     *   v1.2.8  (2026-01-22) 11 files                → entry HAS it             ✓
     *   v1.3.0 / v1.4.0 / v1.5.0  11 files each      → entries HAVE it          ✓
     *
     * The directory was created 2026-01-10 (between v1.2.1 and v1.2.2) and deleted AFTER 1.5.0
     * by the neural-engine removal (64f401d2, 2026-08-18). (Until 2026-10-31 this comment said
     * "deleted at 1.5.0": the local recipe copy then stopped at 1.2.8, so the claim was never
     * checked against a 1.5.0 entry. Re-measured when the copy was synced from upstream
     * fdroiddata: the trees of the commits upstream builds — 2d375d10, 98b66dc4, 6c2ad770 on
     * GitHub, byte-identical trees to the local tags v1.3.0/v1.4.0/v1.5.0 — each hold the 11
     * files.) So these lines are accurate historical build metadata, not drift: stripping them
     * would break an F-Droid rebuild or a reproducible-build re-verification of those published
     * versions, which is precisely what a scanignore exists to prevent.
     *
     * What IS a live hazard is the copy-paste: 1.5.0 is the newest entry in the file, and F-Droid's
     * checkupdates writes the next entry (2.0.0) by duplicating the previous block. The 2.0.0
     * entry must not inherit a scanignore for a path that no longer exists. That is the direction
     * this test guards — history stays frozen, the future stays clean.
     */
    @Test
    fun prefixBoostScanignoresStayFrozenToTheVersionsThatShippedThoseAssets() {
        val builds = fdroidRecipe.substringAfter("\nBuilds:\n").substringBefore("\nAllowedAPKSigningKeys")
        val entries = builds.split(Regex("""(?m)^  - (?=versionName:)""")).filter { it.isNotBlank() }
        val carrying = entries.mapNotNull { entry ->
            if ("prefix_boosts" in entry) {
                Regex("""versionName:\s*([\d.]+)""").find(entry)!!.groupValues[1]
            } else null
        }.distinct().sorted()
        val placeholderPresent = File("src/main/assets/prefix_boosts/$PREFIX_BOOST_PLACEHOLDER").isFile

        assertWithMessage(
            "src/main/assets/prefix_boosts/ existed only between 2026-01-10 and its deletion " +
                "after 1.5.0 (neural-engine removal). Entries for versions in that window must " +
                "KEEP the scanignore — removing it breaks a rebuild/reproducibility check of a " +
                "published version. Entries for any other version must not have it: a 2.0.0+ " +
                "recipe carrying this line is a copy-paste of the 1.5.0 block, ignoring a path " +
                "that no longer exists."
        ).that(carrying.filter { it in PREFIX_BOOST_ERA_VERSIONS || !placeholderPresent })
            .isEqualTo(PREFIX_BOOST_ERA_VERSIONS)
        // A post-1.5.0 entry that inherited the line is allowed only while the placeholder keeps
        // it matching (fdroidScanignorePlaceholdersStayScannerShapedAndOutOfTheApk).

        // The real assets are gone at HEAD. Since 2026-11-29 the directory holds ONE placeholder
        // byte, which only exists for F-Droid's scanner (see the placeholder test below).
        assertWithMessage(
            "src/main/assets/prefix_boosts was deleted after 1.5.0; only the F-Droid placeholder may live there"
        ).that(File("src/main/assets/prefix_boosts").list()?.sorted().orEmpty())
            .isIn(listOf(emptyList(), listOf(PREFIX_BOOST_PLACEHOLDER)))
    }

    /**
     * F-Droid's checkupdates writes the 2.0.0 recipe blocks by copying the 1.5.0 ones, whose
     * scanignore still lists `scripts/langpack-sv.zip` and the prefix_boosts `.bin` glob. fdroidserver
     * fails a build on a scanignore entry that matches no file ("Non-exist scanignore path") or that
     * suppresses nothing ("Unused scanignore path"; scanner.py, fdroidserver fa7b54e6). Until an
     * fdroiddata MR drops those two lines, the tree carries one placeholder per entry:
     *  - `scripts/langpack-sv.zip`, empty: any `.zip` is flagged by its name;
     *  - `src/main/assets/prefix_boosts/placeholder.bin`, the single byte 0x00: a `.bin` is flagged
     *    only when its first bytes are not text, and an empty file left the entry "unused". The glob
     *    skips dot-files, so the name must not start with a dot.
     * Verified 2026-11-29 by running the real `scanner.scan_source` on the cloned 1.5.0 list: count 0.
     * The `.bin` must not ship: build.gradle's ignoreAssetsPattern ends in `!prefix_boosts`.
     * When the recipe no longer needs them, delete both files, the pattern entry and this test.
     */
    @Test
    fun fdroidScanignorePlaceholdersStayScannerShapedAndOutOfTheApk() {
        val zip = File("scripts/langpack-sv.zip")
        assertWithMessage("scripts/langpack-sv.zip placeholder must exist and stay empty")
            .that(zip.isFile && zip.length() == 0L).isTrue()
        val bin = File("src/main/assets/prefix_boosts/$PREFIX_BOOST_PLACEHOLDER")
        assertWithMessage("prefix_boosts placeholder must be exactly one 0x00 byte (binary to the scanner)")
            .that(bin.isFile && bin.readBytes().contentEquals(byteArrayOf(0))).isTrue()
        assertWithMessage("build.gradle must keep the prefix_boosts placeholder out of the APK")
            .that(buildGradle).contains(":!prefix_boosts\"")
    }

    // =========================================================================
    // v1.0.0 — "Complete privacy (no network access)"
    // =========================================================================

    /** Declared `<uses-permission>` names, with XML comments stripped first. */
    private fun declaredPermissions(xml: String): Set<String> {
        val withoutComments = xml.replace(Regex("""<!--[\s\S]*?-->"""), "")
        return Regex("""<uses-permission[^>]*android:name="([^"]+)"""")
            .findAll(withoutComments)
            .map { it.groupValues[1] }
            .toSet()
    }

    @Test
    fun manifestRequestsNoNetworkPermission() {
        val main = declaredPermissions(manifest)
        // The exact set, so a new permission cannot slip in unnoticed under a claim of
        // "complete privacy". VIBRATE = haptics, READ_USER_DICTIONARY = the system
        // personal dictionary the suggestion pipeline reads.
        assertWithMessage("the release manifest's full permission set")
            .that(main)
            .containsExactly(
                "android.permission.VIBRATE",
                "android.permission.READ_USER_DICTIONARY",
                // Self-defined signature permission (I-8): gates the pre-26 debug
                // receivers against third-party broadcast injection. Grantable only
                // to same-signature apps; grants no capability to this app itself.
                // Scoped to the variant's applicationId so debug and release coexist
                // ([selfDefinedNamesAreScopedToTheApplicationId]).
                "\${applicationId}.permission.SET_DEBUG_MODE",
                // On-device voice input (maintainer decision 2026-10-29): runtime permission,
                // requested ONLY when the user turns voice input on or imports a voice pack
                // (stt.MicPermissionGate, MicPermissionGateTest).
                "android.permission.RECORD_AUDIO",
                // Opt-in Gemini Live Transcribe (stt/gemini/, gemini-transcribe-live-1): used
                // only when the user enables Gemini Live with their own API key.
                "android.permission.INTERNET",
            )
        // The debug overlay merges into the debug APK; assert it adds none either, so an
        // instrumented-test convenience cannot become a shipped permission.
        val debugManifest = File("src/debug/AndroidManifest.xml")
        if (debugManifest.isFile) {
            assertWithMessage("the debug manifest overlay must not add permissions")
                .that(declaredPermissions(debugManifest.readText())).isEmpty()
        }
        // The instrumented-coverage overlay (merged only in a -PandroidTestCoverage build, for
        // ew-cli's .ec files) may carry exactly the one storage permission and nothing else.
        val coverageManifest = File("src/debugCoverage/AndroidManifest.xml")
        if (coverageManifest.isFile) {
            assertWithMessage("the coverage-build overlay's permissions")
                .that(declaredPermissions(coverageManifest.readText()))
                .containsExactly("android.permission.WRITE_EXTERNAL_STORAGE")
        }
        for (forbidden in FORBIDDEN_PERMISSIONS) {
            assertWithMessage("'no network access' forbids $forbidden in any manifest")
                .that(main).doesNotContain(forbidden)
        }
    }

    /**
     * The debug (`tribixbite.cleverkeys.debug`, debug key) and release
     * (`tribixbite.cleverkeys`, release key) packages must install side by side. Android
     * refuses an install whose manifest defines a `<permission>` (or a provider authority)
     * that another, differently signed package already owns
     * (INSTALL_FAILED_DUPLICATE_PERMISSION / _CONFLICTING_PROVIDER). Until 2026-10-26 the
     * I-8 permission was the fixed literal `tribixbite.cleverkeys.permission.SET_DEBUG_MODE`
     * in both variants, so one blocked the other.
     *
     * Every self-defined permission and every authority is therefore written with the
     * `${applicationId}` placeholder, the Kotlin side derives the name from
     * `BuildConfig.APPLICATION_ID`, and the RELEASE name still resolves to the v1.5.0
     * literal so upgrades over 1.5.0 and the F-Droid build see no change.
     */
    @Test
    fun selfDefinedNamesAreScopedToTheApplicationId() {
        val xml = manifest.replace(Regex("""<!--[\s\S]*?-->"""), "")
        val placeholder = "\${applicationId}."

        val defined = Regex("""<permission\b[^>]*android:name="([^"]+)"""")
            .findAll(xml).map { it.groupValues[1] }.toList()
        assertWithMessage("self-defined permissions").that(defined).isNotEmpty()
        for (name in defined) {
            assertWithMessage("<permission> $name must be variant-scoped")
                .that(name).startsWith(placeholder)
        }
        // A self-defined permission the app requests or enforces must be the scoped one.
        val selfReferenced = Regex("""android:(?:name|permission)="(tribixbite\.[^"]+)"""")
            .findAll(xml).map { it.groupValues[1] }
            .filter { it.contains(".permission.") }.toList()
        assertWithMessage("hard-coded self permission names in the manifest")
            .that(selfReferenced).isEmpty()

        val authorities = Regex("""android:authorities="([^"]+)"""")
            .findAll(xml).flatMap { it.groupValues[1].split(';') }.toList()
        for (authority in authorities) {
            assertWithMessage("provider authority $authority must be variant-scoped")
                .that(authority).startsWith(placeholder)
        }
        assertWithMessage("sharedUserId would tie both variants to one signer")
            .that(xml).doesNotContain("sharedUserId")

        // Release resolution: defaultConfig applicationId with no release suffix.
        val appId = Regex("""applicationId\s+"([^"]+)"""").find(buildGradle)?.groupValues?.get(1)
        assertThat(appId).isEqualTo("tribixbite.cleverkeys")
        // Inside buildTypes: signingConfigs has release/debug blocks of its own.
        val buildTypes = buildGradle.substringAfter("  buildTypes {")
        assertThat(buildTypes).isNotEqualTo(buildGradle)
        val releaseBlock = buildTypes.substringAfter("    release {").substringBefore("    debug {")
        assertWithMessage("release must keep the bare applicationId (v1.5.0 permission name)")
            .that(releaseBlock).doesNotContain("applicationIdSuffix")
        assertThat("$appId.permission.SET_DEBUG_MODE")
            .isEqualTo("tribixbite.cleverkeys.permission.SET_DEBUG_MODE")
        val debugBlock = buildTypes.substringAfter("    debug {").substringBefore("\n    }")
        assertWithMessage("debug needs its own applicationId to coexist")
            .that(debugBlock).contains("applicationIdSuffix '.debug'")

        // Kotlin: the constant follows the variant, and no source hard-codes the literal.
        assertThat(DebugLoggingManager.PERMISSION_SET_DEBUG_MODE)
            .isEqualTo(BuildConfig.APPLICATION_ID + ".permission.SET_DEBUG_MODE")
        val literal = Regex(""""tribixbite\.cleverkeys(\.debug)?\.permission\.""")
        val offenders = File("src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && literal.containsMatchIn(it.readText()) }
            .map { it.path }.toList()
        assertWithMessage("hard-coded self permission names in src/main/kotlin")
            .that(offenders).isEmpty()
    }

    @Test
    fun productionSourcesCallNoNetworkApi() {
        // A missing INTERNET permission already makes a socket throw, but that is a runtime
        // crash rather than a design guarantee. This pins the stronger, published claim:
        // production code contains no client of a network stack at all.
        val offenders = mutableListOf<String>()
        val sourceRoot = File("src/main/kotlin")
        check(sourceRoot.isDirectory) { "src/main/kotlin not found (wrong CWD?)" }
        val geminiDir = File("src/main/kotlin/tribixbite/cleverkeys/stt/gemini").canonicalPath + File.separator
        val giphyDir = File("src/main/kotlin/tribixbite/cleverkeys/gif/giphy").canonicalPath + File.separator
        sourceRoot.walkTopDown().filter {
            it.isFile && it.extension == "kt" &&
                !it.canonicalPath.startsWith(geminiDir) &&
                !it.canonicalPath.startsWith(giphyDir)
        }.forEach { file ->
            file.readLines().forEachIndexed { index, line ->
                val code = line.substringBefore("//")
                for (api in NETWORK_API_PATTERNS) {
                    if (api.containsMatchIn(code)) offenders += "${file.path}:${index + 1}: ${api.pattern}"
                }
            }
        }
        assertWithMessage(
            "production Kotlin outside stt/gemini/ and gif/giphy/ must not reference a network API"
        ).that(offenders).isEmpty()
    }

    // =========================================================================
    // v1.0.3 / v1.0.5 — ONNX runtime + inner-class keep rules
    // =========================================================================

    @Test
    fun onnxKeepRulesExistAndAreConsumedByTheReleaseBuild() {
        // `**` (not `*`) is what covers nested types such as ai.onnxruntime.OrtSession$Result
        // — that widening IS the v1.0.5 "inner classes" fix, and `{ *; }` keeps their members
        // for the JNI FindClass/GetFieldID lookups libonnxruntime4j_jni.so performs.
        assertWithMessage("R8 would strip the ONNX runtime's JNI-reached types without this")
            .that(Regex("""(?m)^-keep\s+class\s+ai\.onnxruntime\.\*\*\s*\{\s*\*;\s*}""")
                .containsMatchIn(proguard)).isTrue()
        assertWithMessage("ONNX's optional back-ends produce reference warnings without this")
            .that(Regex("""(?m)^-dontwarn\s+ai\.onnxruntime\.\*\*""").containsMatchIn(proguard)).isTrue()
        assertWithMessage("the app's own ONNX session loader must survive shrinking too")
            .that(Regex("""(?m)^-keep\s+class\s+tribixbite\.cleverkeys\.onnx\.\*\*\s*\{\s*\*;\s*}""")
                .containsMatchIn(proguard)).isTrue()

        // A keep rule nobody consumes is not a guard: pin that the release variant both
        // minifies and points R8 at this file.
        val release = releaseBuildTypeBlock()
        assertWithMessage("release must minify — otherwise these rules never run")
            .that(Regex("""\bminifyEnabled\s+true\b""").containsMatchIn(release)).isTrue()
        assertWithMessage("release must feed proguard-rules.pro to R8")
            .that(release).contains("'proguard-rules.pro'")
    }

    /** The `release { … }` buildType body (up to the sibling `debug {`). */
    private fun releaseBuildTypeBlock(): String {
        val start = Regex("""(?m)^\s{4}release\s*\{""").find(buildGradle)
            ?: throw AssertionError("build.gradle no longer declares a release buildType")
        val rest = buildGradle.substring(start.range.last)
        val end = Regex("""(?m)^\s{4}debug\s*\{""").find(rest)
            ?: throw AssertionError("build.gradle no longer declares a debug buildType after release")
        return rest.substring(0, end.range.first)
    }

    // =========================================================================
    // v1.0.7 / v1.1.70 — F-Droid build & verification reproducibility
    // =========================================================================

    /**
     * 2026-09-09 APK-diet audit: the repo-root `assets/` directory is a PACKAGED asset
     * root (build.gradle assets.srcDirs), and it silently shipped 6.4 MB of README
     * marketing art (raccoon logos, banners) in every APK. Only the theme font belongs
     * there; artwork lives in `art/`, outside the packaged roots.
     */
    @Test
    fun packagedRepoRootAssetsCarryOnlyTheThemeFont() {
        val packaged = File("assets").walkTopDown().filter { it.isFile }.map { it.name }.toList()
        assertWithMessage(
            "repo-root assets/ is a packaged asset root — every file here ships in the APK. " +
                "Marketing art belongs in art/ (not packaged)."
        ).that(packaged).containsExactly("special_font.ttf")
    }

    /**
     * Same audit: the ONNX models are read into the heap (ModelLoader.readModelBytes →
     * stream.readBytes()) and never mmap'd, so STORED packaging buys nothing and costs
     * ~625 KB of download per APK. Nothing may re-add a noCompress for them.
     */
    @Test
    fun onnxModelsAreDeflatedInTheApk() {
        assertWithMessage(
            "build.gradle must not exempt onnx assets from compression — they are heap-read, " +
                "never mmap'd, and deflate is deterministic (no reproducibility cost)"
        ).that(Regex("""noCompress[^\n]*onnx""").containsMatchIn(buildGradle)).isFalse()
    }

    /**
     * 2026-09-10 APK-diet round 2: native libraries are DEFLATED in the APK
     * (`useLegacyPackaging = true`) rather than STORED page-aligned.
     *
     * AGP has defaulted to `useLegacyPackaging = false` since 4.2, which stores the `.so`
     * entries uncompressed so the loader can mmap them straight out of the APK. That trades
     * ~11.5 MB of *download* for ~6.4 MB of saved *installed* footprint — a bad trade for an
     * app whose native payload is one ONNX runtime loaded once at IME start. The maintainer
     * accepted the inverse trade on 2026-09-10: smaller download, larger install.
     *
     * The floor matters: extraction-at-install is only legal below API 23 without this flag,
     * and `useLegacyPackaging = true` makes AGP emit `android:extractNativeLibs="true"` into
     * the merged manifest. minSdk 24 is safely above the API 23 boundary either way, and
     * nothing in the app mmaps a `.so` itself.
     */
    @Test
    fun nativeLibrariesAreDeflatedForASmallerDownload() {
        val packaging = packagingBlock()
        assertWithMessage(
            "packaging { jniLibs { useLegacyPackaging = true } } is what deflates the native " +
                "libraries; without it AGP STOREs them and the download grows ~11.5 MB"
        ).that(
            Regex("""jniLibs\s*\{[^}]*useLegacyPackaging\s*=\s*true""")
                .containsMatchIn(packaging)
        ).isTrue()

        // AGP derives android:extractNativeLibs from the flag. A hand-written value in the
        // source manifest would win the merge and silently undo it.
        for (path in listOf("AndroidManifest.xml", "src/debug/AndroidManifest.xml")) {
            val file = File(path)
            if (!file.isFile) continue
            assertWithMessage(
                "$path must not hard-code android:extractNativeLibs — AGP writes it from " +
                    "packaging.jniLibs.useLegacyPackaging and a manual value overrides it"
            ).that(file.readText()).doesNotContain("extractNativeLibs")
        }
    }

    /** The `android { packaging { … } }` body. */
    private fun packagingBlock(): String {
        val start = Regex("""(?m)^\s{2}packaging\s*\{""").find(buildGradle)
            ?: throw AssertionError("build.gradle no longer declares a packaging { … } block")
        val rest = buildGradle.substring(start.range.first)
        // Balanced-brace scan: the block contains nested resources { } / jniLibs { } bodies.
        var depth = 0
        for ((offset, ch) in rest.withIndex()) {
            if (ch == '{') depth++
            if (ch == '}') {
                depth--
                if (depth == 0) return rest.substring(0, offset + 1)
            }
        }
        throw AssertionError("build.gradle's packaging { … } block is unbalanced")
    }

    // =========================================================================
    // 2026-09-10 APK diet — shipped-locale filtering
    // =========================================================================

    /**
     * `ext.shippedLocales = ['cs', 'de', …]`, parsed — the same shape as [abiCodes], so the
     * single declaration in build.gradle is the only place the list lives.
     */
    private val shippedLocales: List<String> by lazy {
        val block = Regex("""ext\.shippedLocales\s*=\s*\[([^\]]+)]""").find(buildGradle)
            ?: throw AssertionError("build.gradle no longer declares ext.shippedLocales")
        Regex("""'([^']+)'""").findAll(block.groupValues[1]).map { it.groupValues[1] }.toList()
    }

    /**
     * The locale qualifiers actually present as `res/values-<qualifier>` directories, and the
     * two shapes that are NOT locales.
     *
     * A qualifier is locale-shaped iff it is a 2–3 letter ISO-639 code with an optional
     * `-rXX` region, or a BCP-47 `b+…` form. Sweeping the full Android configuration-qualifier
     * vocabulary, `car` (UI mode) is the *only* 2–3-lowercase-letter token that is not a
     * language — every other non-locale qualifier is 4+ characters (`land`, `port`, `hdpi`,
     * `night`, `ldrtl`, `small`, `nokeys`, …) or carries a digit (`v29`, `sw600dp`, `12key`).
     * So the classifier below is exact rather than heuristic.
     */
    private fun localeQualifiersOnDisk(): Pair<List<String>, List<String>> {
        val res = File("res")
        check(res.isDirectory) { "res/ not found — this test must run with the project root as CWD." }
        val qualifiers = res.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") }
            .map { it.name.removePrefix("values-") }
        val locales = qualifiers.filter { LOCALE_QUALIFIER.matches(it) && it !in LOCALE_SHAPED_NON_LOCALES }
        return locales.sorted() to (qualifiers - locales.toSet()).sorted()
    }

    /**
     * 2026-09-10 APK-diet round 2: `resConfigs` strips the ~64 locale resource tables that
     * AndroidX / Material / Compose drag into `resources.arsc` for languages CleverKeys does
     * not translate (the pre-filter APK carried 85 locale configs against 21 shipped ones).
     *
     * The failure mode this pins is **silent**: a locale listed in neither the filter nor a
     * typo-free form simply loses its whole string table and the UI falls back to English,
     * with no build error. Two legacy ISO-639 codes make that easy to trigger, and both were
     * verified against the exact `aapt2` this build uses (2026-09-10):
     *
     *   `aapt2 link -c in`  → keeps `res/values-in`   (Indonesian survives)
     *   `aapt2 link -c id`  → DROPS `res/values-in`   (Indonesian silently vanishes)
     *
     * Same trap for Hebrew (`iw`, not `he`) and Yiddish (`ji`, not `yi`). The rule that falls
     * out is simple and is what this test enforces: **the filter token must be byte-identical
     * to the resource directory's qualifier**, because that is the string aapt2 parsed when it
     * assigned the config. A bogus token is a hard `error: invalid config '…' for -c option`,
     * so typos fail the build — only a *plausible* wrong alias is dangerous.
     *
     * Also verified on the same aapt2: a locale-only filter constrains only the locale axis —
     * `values-night`, `values-v29`, densities, `-land`, `-ldrtl` and `sw600dp` all survive,
     * and the unqualified `res/values` table is always kept.
     */
    @Test
    fun shippedLocaleFilterMatchesTheResourceDirectoriesExactly() {
        val (locales, nonLocales) = localeQualifiersOnDisk()

        assertWithMessage(
            "unrecognised res/values-* qualifiers: these are neither locale-shaped nor in the " +
                "audited non-locale set. Classify each one, then either add it to " +
                "ext.shippedLocales (if it is a language) or to LOCALE_SHAPED_NON_LOCALES / " +
                "the audited set below — do NOT loosen the classifier."
        ).that(nonLocales).isEqualTo(AUDITED_NON_LOCALE_QUALIFIERS)

        assertWithMessage(
            "ext.shippedLocales must be EXACTLY the res/values-* locale directories. A locale " +
                "present on disk but missing here loses its entire string table in the APK " +
                "(silent English fallback); an entry here with no directory is dead weight. " +
                "Use the directory qualifier verbatim — Indonesian is 'in' (NOT 'id'), Hebrew " +
                "would be 'iw' (NOT 'he'): aapt2 matches the token it parsed, and the modern " +
                "alias drops the table without a warning."
        ).that(shippedLocales.sorted()).isEqualTo(locales)

        assertWithMessage("the locale list must not carry duplicates")
            .that(shippedLocales).hasSize(shippedLocales.toSet().size)

        // A declaration nobody consumes filters nothing. AGP 8.8.2 exposes
        // BaseFlavor.resourceConfigurations as a read-only Set (getter only, no setter), so
        // resConfigs(...) — which is `resourceConfigurations.addAll(...)` inside AGP — is the
        // Groovy entry point. `androidResources.localeFilters` does not exist until AGP 8.10.
        assertWithMessage("defaultConfig must feed ext.shippedLocales to the resource filter")
            .that(
                Regex("""resConfigs\s+rootProject\.ext\.shippedLocales""").containsMatchIn(buildGradle)
            ).isTrue()
    }

    @Test
    fun reproducibilityGuardsAreEffective() {
        assertWithMessage("the baseline-profile installer varies per build environment")
            .that(
                Regex("""exclude\s+group:\s*'androidx\.profileinstaller',\s*module:\s*'profileinstaller'""")
                    .containsMatchIn(buildGradle)
            ).isTrue()

        // The declaration alone proves nothing — assert the RESOLVED graph is clean. The
        // lockfile is generated from real task classpaths, so profileinstaller appearing
        // here would mean the exclusion stopped taking effect.
        val lockfile = File("gradle.lockfile")
        check(lockfile.isFile) { "gradle.lockfile not found (wrong CWD?)" }
        assertWithMessage("profileinstaller resolved back into the app classpath")
            .that(lockfile.readText()).doesNotContain("androidx.profileinstaller")

        assertWithMessage("ART profile tasks embed environment-dependent bytes in the APK")
            .that(
                Regex("""task\.name\.contains\("ArtProfile"\)\s*\|\|\s*task\.name\.contains\("BaselineProfile"\)""")
                    .containsMatchIn(buildGradle)
            ).isTrue()
        val dependenciesInfo = Regex("""dependenciesInfo\s*\{([\s\S]*?)}""").find(buildGradle)
            ?.groupValues?.get(1)
            ?: throw AssertionError("build.gradle no longer declares a dependenciesInfo block")
        assertWithMessage("the signed dependency blob is not reproducible by a rebuilder")
            .that(Regex("""includeInApk\s*=\s*false""").containsMatchIn(dependenciesInfo)).isTrue()
        assertWithMessage("same for the bundle blob")
            .that(Regex("""includeInBundle\s*=\s*false""").containsMatchIn(dependenciesInfo)).isTrue()
    }

    // =========================================================================
    // v1.1.70 — "Updated metadata with improved descriptions"
    // =========================================================================

    @Test
    fun storeDescriptionsAreValidAndAgreeWithTheManifest() {
        val autoName = Regex("""(?m)^AutoName:\s*(.+)$""").find(fdroidRecipe)?.groupValues?.get(1)?.trim()
        assertWithMessage("F-Droid names the app from AutoName").that(autoName).isEqualTo("CleverKeys")
        val title = readRequired("fastlane/metadata/android/en-US/title.txt").trim()
        assertWithMessage("the fastlane title and the F-Droid AutoName must not diverge")
            .that(title).isEqualTo(autoName)

        val short = readRequired("fastlane/metadata/android/en-US/short_description.txt").trim()
        assertThat(short).isNotEmpty()
        // F-Droid truncates a Summary longer than 80 characters.
        assertWithMessage("short_description is F-Droid's Summary field, hard-limited to 80 chars")
            .that(short.length).isAtMost(80)
        assertWithMessage("the Summary is a single line")
            .that(short.lines().size).isEqualTo(1)

        val full = readRequired("fastlane/metadata/android/en-US/full_description.txt").trim()
        assertThat(full).isNotEmpty()
        assertWithMessage("full_description is F-Droid's Description field, limited to 4000 chars")
            .that(full.length).isAtMost(4000)
        // The store copy and the manifest are two halves of the same promise: the listing
        // claims offline operation while the manifest requests no network permission. Either
        // one drifting without the other is a published lie.
        assertWithMessage("the store listing must keep claiming offline/local operation")
            .that(full.lowercase()).contains("offline")
        // This fork adds opt-in INTERNET strictly for Gemini Live Transcribe (stt/gemini/).
        assertWithMessage("manifest declares INTERNET only for opt-in Gemini Live Transcribe")
            .that(declaredPermissions(manifest)).contains("android.permission.INTERNET")
    }

    // =========================================================================
    // 2026-12-24 audit: build script, CI triggers, native library bytes
    // =========================================================================

    /** What `build-on-termux.sh` handed to Gradle, and what it printed. */
    private class ScriptRun(val gradleCalls: List<String>, val output: String) {
        /** `LOCAL_BUILD` as the assemble task saw it. */
        val localBuild get() = gradleCalls.last().substringBefore(' ').removePrefix("LOCAL_BUILD=")
        val cleaned get() = gradleCalls.first().endsWith(" clean")
        val usesBuildCache get() = gradleCalls.last().split(' ').contains("--build-cache")
    }

    /**
     * Runs the real `build-on-termux.sh` in an empty folder with a stand-in for gradle-guard that
     * records each call and fails the assemble, so nothing is built, installed or signed.
     *
     * @param localBuild the caller's `LOCAL_BUILD`, null for unset
     * @param ownKeystore whether the caller's `RELEASE_KEYSTORE` names an existing file
     */
    private fun runLocalBuildScript(type: String, localBuild: String?, ownKeystore: Boolean): ScriptRun {
        val dir = java.nio.file.Files.createTempDirectory("build-on-termux").toFile()
        try {
            fun executable(path: String, body: String) = File(dir, path).apply {
                parentFile.mkdirs()
                // No shebang path is valid on both Termux and CI; bash runs such a file itself.
                writeText(body)
                setExecutable(true)
            }
            File(dir, "build-on-termux.sh").writeText(readRequired("build-on-termux.sh"))
            executable(
                "scripts/gradle-guard.sh",
                "echo \"LOCAL_BUILD=\$LOCAL_BUILD \$*\" >> \"$dir/calls\"\n[ \"\$1\" = clean ]\n",
            )
            executable("jdk/bin/java", "")
            executable("jdk/bin/aapt2", "")
            File(dir, "sdk/build-tools/34.0.0").mkdirs()
            File(dir, "build").mkdirs() // a previous build, which an incremental one would reuse
            File(dir, "release.keystore").writeText("throwaway") // so keytool is not needed
            val own = File(dir, "own.keystore").apply { writeText("own") }

            val process = ProcessBuilder("bash", "build-on-termux.sh", type, "--no-install")
                .directory(dir).redirectErrorStream(true).apply {
                    environment().keys.removeAll { it.startsWith("RELEASE_KEY") }
                    environment().remove("BUILD_TOOLS_VERSION")
                    environment().remove("LOCAL_BUILD")
                    environment()["JAVA_HOME"] = "$dir/jdk"
                    environment()["ANDROID_HOME"] = "$dir/sdk"
                    localBuild?.let { environment()["LOCAL_BUILD"] = it }
                    if (ownKeystore) environment()["RELEASE_KEYSTORE"] = own.path
                }.start()
            val output = process.inputStream.bufferedReader().readText().also { process.waitFor() }
            val calls = File(dir, "calls")
            assertWithMessage("the script never reached Gradle:\n$output").that(calls.isFile).isTrue()
            return ScriptRun(calls.readLines(), output)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * An explicit `LOCAL_BUILD` from the caller must win, whichever key signs: it was overwritten,
     * so the script could not make a build comparable with CI's. Without one, a build signed with
     * the throwaway key logs verbosely.
     */
    @Test
    fun theLocalBuildScriptHonoursAnExplicitLocalBuildValue() {
        for (ownKeystore in listOf(false, true)) {
            for (value in listOf("true", "false")) {
                assertWithMessage("LOCAL_BUILD=$value from the caller, own keystore: $ownKeystore")
                    .that(runLocalBuildScript("release", value, ownKeystore).localBuild).isEqualTo(value)
            }
        }
        val throwaway = runLocalBuildScript("release", null, ownKeystore = false)
        assertWithMessage("no value from the caller").that(throwaway.localBuild).isEqualTo("true")
        assertThat(throwaway.cleaned).isFalse()
        assertThat(throwaway.output).contains("do not hand this APK out")
        assertWithMessage("a debug build ignores the release key")
            .that(runLocalBuildScript("debug", null, ownKeystore = true).localBuild).isEqualTo("true")
    }

    /**
     * Audit M-58: an APK signed with the maintainer's own key can be taken for a release, so it
     * must not log typed text unless the caller asked for that. Clean and without the build cache,
     * because Kotlin inlines the flag into classes an incremental build would keep.
     */
    @Test
    fun aReleaseBuildSignedWithTheOwnKeyDoesNotLogTypedTextByDefault() {
        val run = runLocalBuildScript("release", null, ownKeystore = true)
        assertWithMessage("LOCAL_BUILD").that(run.localBuild).isEqualTo("false")
        assertWithMessage("clean before assembling").that(run.cleaned).isTrue()
        assertWithMessage("build cache").that(run.usesBuildCache).isFalse()
        assertWithMessage("how to get the logging build").that(run.output)
            .contains("LOCAL_BUILD=true build-on-termux.sh release --clean")
    }

    /**
     * The instrumented suite runs on a push only when a watched path changed. Everything
     * `sourceSets.main` packages must be watched, wherever it lives: `res/` and the manifest are
     * at the repository root, not under `src/main/`.
     */
    @Test
    fun instrumentedFullWorkflowWatchesAllPackagedAppRoots() {
        val workflow = readRequired(".github/workflows/instrumented-full.yml")
        val push = workflow.substringAfter("\n  push:\n").substringBefore("\n  schedule:")
        val watched = Regex("""(?m)^\s+- '([^']+)'""").findAll(push.substringAfter("paths:")).map { it.groupValues[1] }.toSet()

        val main = Regex("""(?s)sourceSets\s*\{\s*main\s*\{(.*?)\n    }""").find(buildGradle)?.groupValues?.get(1)
            ?: throw AssertionError("build.gradle no longer declares sourceSets { main { … } }")
        val roots = Regex("""'([^']+)'""").findAll(main).map { it.groupValues[1] }
            .filterNot { it.startsWith("build/") || it.startsWith("src/main/") }.toSet()
        assertWithMessage("roots parsed from sourceSets.main").that(roots).containsAtLeast("AndroidManifest.xml", "res", "assets")

        val generatorInputs = setOf(
            "srcs/compose/**", "scripts/generate_compose_bin.py", // compose_data.bin
            "scripts/generate_settings_search_index.py",          // SettingsSearchIndex.kt
            "NOTICE", "LICENSE", "LICENSES/**",                   // assets/licenses
            "gradle.properties", "settings.gradle", "proguard-rules.pro",
        )
        val required = roots.map { if (it.contains('.')) it else "$it/**" } + generatorInputs
        assertWithMessage("paths whose change alters the app under test").that(watched).containsAtLeastElementsIn(required)
        for (path in watched) {
            assertWithMessage("a watched path that does not exist never triggers: $path")
                .that(File(path.removeSuffix("/**")).exists()).isTrue()
        }
    }

    /**
     * AGP strips the native libraries only when the machine has its exact default NDK, so the same
     * commit gave different `.so` bytes on different builders (rc.3 comparison, 2026-12-20). The
     * AAR's libraries ship already stripped; package them as they are everywhere.
     */
    @Test
    fun nativeLibrariesSkipNonDeterministicNdkStripping() {
        assertWithMessage("packaging { jniLibs { keepDebugSymbols += \"**/*.so\" } }").that(
            Regex("""jniLibs\s*\{[^}]*\n\s*keepDebugSymbols\s*\+=\s*['"]\*\*/\*\.so['"]""").containsMatchIn(packagingBlock())
        ).isTrue()
    }

    // =========================================================================
    // Audit 2026-12-24: M-63, L-29, L-31
    // =========================================================================

    /** The app has no network permission: an HTTP client in the APK is dead weight and a wrong signal. */
    @Test
    fun shippedLockfileContainsNoHttpStack() {
        val offenders = File("gradle.lockfile").readLines().filter { line ->
            listOf("com.squareup.okhttp3:", "com.squareup.okio:", "io.coil-kt:").any { line.startsWith(it) }
        }
        assertWithMessage("HTTP stack in the dependency graph").that(offenders).isEmpty()
    }

    /**
     * The post-build hook copied each release APK byte for byte (it never found a path to rename),
     * and had it ever found one it would have rewritten and re-signed the APK F-Droid compares.
     */
    @Test
    fun releaseBuildDoesNotPostProcessOrResignApksWithNormalizeScript() {
        assertThat(buildGradle).doesNotContain("normalizeApkPaths")
        assertThat(buildGradle).doesNotContain("normalize_apk")
        assertThat(File("scripts/normalize_apk.py").exists()).isFalse()
        // AGP 8.8 ignores it and warns on every build.
        assertThat(readRequired("gradle.properties")).doesNotContain("android.enableResourcePathShortening")
    }

    @Test
    fun gradleWrapperPinsDistributionSha256Sum() {
        val wrapper = readRequired("gradle/wrapper/gradle-wrapper.properties")
        assertWithMessage("the wrapper downloads and runs this ZIP: pin Gradle's published checksum")
            .that(Regex("""(?m)^distributionSha256Sum=[0-9a-f]{64}$""").containsMatchIn(wrapper)).isTrue()
    }

    /** The body of `tasks.register('<name>'…) { … }`. */
    private fun taskBody(name: String): String = SourceScan.functionBody(buildGradle, "tasks.register('$name'")

    @Test
    fun legacyGradleTasksUseExecutionTimeDoLastAndAlignedCoroutinesTest() {
        for (name in listOf("genEmojis", "genLayoutsList", "checkKeyboardLayouts", "initDebugKeystore")) {
            val beforeAction = taskBody(name).substringBefore("doLast")
            assertWithMessage("$name runs a process while Gradle configures, on every invocation")
                .that(beforeAction).doesNotContain("exec {")
        }
        fun versions(artifact: String) =
            Regex("""org\.jetbrains\.kotlinx:$artifact:([\w.]+)""").findAll(buildGradle).map { it.groupValues[1] }.toSet()
        val shipped = versions("kotlinx-coroutines-android")
        assertThat(shipped).hasSize(1)
        assertThat(versions("kotlinx-coroutines-test")).isEqualTo(shipped)
    }

    /** Build metadata nothing in the app opens: kept in the source tree, left out of the APK. */
    @Test
    fun unconsumedBuildMetadataIsExcludedFromPackagedAssets() {
        val pattern = Regex("""ignoreAssetsPattern\s+"([^"]+)"""").find(buildGradle)?.groupValues?.get(1)
            ?: throw AssertionError("build.gradle no longer declares ignoreAssetsPattern")
        val excluded = pattern.split(':').filter { it.startsWith("!") }.map { it.drop(1) }.toSet()
        val models = listOf("lm", "lm_swipe") // the app opens their .cklm files only
        val sidecars = models.flatMap { dir ->
            File("src/main/assets/$dir").listFiles { f -> f.extension == "json" }.orEmpty().map { it.name }
        }.distinct() // both directories have en and de
        assertThat(sidecars).isNotEmpty()
        assertThat(excluded).containsAtLeastElementsIn(sidecars + "clearurls.version")
        // The pattern matches a NAME anywhere under assets/: it must hit only these files.
        val elsewhere = File("src/main/assets").walkTopDown()
            .filter { it.name in sidecars && it.parentFile.name !in models }.map { it.path }.toList()
        assertWithMessage("other assets the name-only pattern would drop").that(elsewhere).isEmpty()
    }

    private companion object {
        /** ISO-639 (2–3 letters) + optional `-rXX` region, or a BCP-47 `b+lang+Script` form. */
        val LOCALE_QUALIFIER = Regex("""^([a-z]{2,3}(-r[A-Z]{2})?|b\+[A-Za-z+]+)$""")

        /** The only locale-shaped Android qualifier that is not a language (UI mode: car dock). */
        val LOCALE_SHAPED_NON_LOCALES = setOf("car")

        /** Audited 2026-09-10: the non-locale `res/values-*` qualifiers this app actually has. */
        val AUDITED_NON_LOCALE_QUALIFIERS = listOf("night", "v29")

        /**
         * The published versions whose source tree contained `src/main/assets/prefix_boosts/`
         * (verified against the v-tags on 2026-09-10: 10, 10 and 11 `.bin` files respectively;
         * 1.3.0, 1.4.0 and 1.5.0 added 2026-10-31 with 11 each, when the local recipe copy was
         * synced from upstream fdroiddata).
         */
        /** The one file kept in `src/main/assets/prefix_boosts` for F-Droid's scanner (2026-11-29). */
        const val PREFIX_BOOST_PLACEHOLDER = "placeholder.bin"

        val PREFIX_BOOST_ERA_VERSIONS = listOf("1.2.2", "1.2.5", "1.2.8", "1.3.0", "1.4.0", "1.5.0")

        val FORBIDDEN_PERMISSIONS = listOf(
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
        )

        /**
         * Network client APIs. Deliberately narrow — `Uri.parse` + `ACTION_VIEW` (the GitHub
         * link in the launcher) hands the URL to the browser and is NOT network access by
         * this app, so it is not listed.
         */
        val NETWORK_APIS = listOf(
            "java.net.URL",
            "java.net.Socket",
            "java.net.HttpURLConnection",
            "HttpURLConnection",
            "openConnection(",
            "okhttp3",
            "retrofit2",
            "java.net.DatagramSocket",
            "javax.net.ssl",
        )

        /**
         * Word-boundary-anchored when the pattern ends in a word character, so
         * `java.net.URL` cannot substring-match `java.net.URLDecoder` — a pure
         * string transform with no network capability (bit the D-2 percent-decode).
         */
        val NETWORK_API_PATTERNS = NETWORK_APIS.map { api ->
            Regex(Regex.escape(api) + if (api.last().isLetterOrDigit()) """\b""" else "")
        }
    }
}
