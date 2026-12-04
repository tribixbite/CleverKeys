package tribixbite.cleverkeys.swipe

import android.content.Context
import android.graphics.PointF
import android.net.Uri
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.ContractionCollisionScanner
import tribixbite.cleverkeys.ImeTestSupport
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.TestConfigHelper
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.langpack.ImportResult
import tribixbite.cleverkeys.langpack.LanguagePackManager
import tribixbite.cleverkeys.swipe.ctc.CtcImportedPackSupport
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport
import tribixbite.cleverkeys.swipe.ctc.CtcScoringParams
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The imported-language-pack path, end to end on a device: build a real language pack, import it
 * through the shipping [LanguagePackManager], and check that the CTC engine picks it up — then
 * remove it and check that it lets go.
 *
 * Everything about the POLICY is already pinned in `runPureTests`
 * (`CtcImportedPackSupportTest`). What only a device can answer is the plumbing between the pack
 * on disk and the engine:
 *
 *  1. the imported file lands where [CtcLanguageSupport.langpackRelativePath] says it does;
 *  2. [CtcInstalledPacks] can read and measure it out of the real `filesDir`, and its verdict
 *     reaches the STATIC gate `CtcEngineAdapter.supportsLanguage` that
 *     `InputCoordinator.performCtcSwipeTyping` consults before every swipe;
 *  3. the production merge path really builds a trie from it (an eligible pack that produces no
 *     trie would leave the suggestion bar empty — the failure mode every gate here exists to
 *     prevent);
 *  4. deleting the pack unserves the language again, in the same process.
 *
 * ## And the collision-warning path, which has never been reachable on an emulator
 *
 * `ContractionCollisionScanner`'s pack branch — the one that raises the warning dialog — needs an
 * imported pack contributing a contraction that rewrites a real word of another ACTIVE language.
 * No emulator has ever had a pack installed, so that branch has never executed anywhere but in
 * unit tests with hand-built inputs. `theCollisionScanSeesAnImportedPacksContractions` builds
 * exactly that situation from a fixture pack, which makes the dialog's precondition testable in
 * CI for the first time. (The DIALOG itself is Compose and still needs the maintainer's device;
 * what is closed here is everything up to `report.hasPackCollisions`.)
 *
 * The fixture language is `zz` — unassigned in ISO 639-1, so it can never collide with a real
 * pack the maintainer has installed, and `@After` removes it either way.
 */
@RunWith(AndroidJUnit4::class)
class CtcImportedPackInstrumentedTest {

    /** The IME must be allowed on screen despite the emulator's hardware keyboard (API 36+ images). */
    @get:org.junit.Rule
    val showImeWithHardKeyboard = tribixbite.cleverkeys.ShowImeWithHardKeyboardRule()


    private lateinit var context: Context

    /** Unassigned ISO 639-1 code: safe to create and destroy on a real device. */
    private val code = "zz"

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        removeFixturePack()
        // Production does this from CleverKeysService/SettingsActivity; an instrumented test
        // reaching the adapter directly is the third bind site.
        CtcInstalledPacks.bind(context)
        assertTrue(
            "Config must initialize before ARC-064 decode coverage",
            TestConfigHelper.ensureConfigInitialized(context)
        )
    }

    @After
    fun tearDown() {
        removeFixturePack()
    }

    private fun removeFixturePack() {
        LanguagePackManager.getInstance(context).deletePack(code)
        CtcInstalledPacks.invalidate(context, code)
        File(context.cacheDir, "langpack-$code.zip").delete()
    }

    // ── The fixture pack ──────────────────────────────────────────────────────────────

    /**
     * A CKDT v2 canonical section, written by hand so the test does not depend on the ML-side
     * packaging tools. Layout per [tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader]'s
     * KDoc: a 48-byte little-endian header, then `length uint16 · UTF-8 · rank uint8` per word.
     *
     * Ranks ascend with the word order, so [words] is also the frequency order the reader
     * returns — which is what [CtcImportedPackSupport]'s head check reads.
     */
    private fun ckdtBytes(
        language: String,
        words: List<String>,
        declaredWordCount: Int = words.size,
    ): ByteArray {
        val encoded = words.map { it.toByteArray(Charsets.UTF_8) }
        val size = 48 + encoded.sumOf { 2 + it.size + 1 }
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x54444B43)              // "CKDT"
        buf.putInt(2)                       // version
        val lang = ByteArray(4)
        language.toByteArray(Charsets.UTF_8).copyInto(lang, 0, 0, minOf(4, language.length))
        buf.put(lang)
        buf.putInt(declaredWordCount)
        buf.putInt(48)                      // canonicalOffset
        buf.putInt(0)                       // normalizedOffset — unread by both engines
        buf.putInt(0)                       // accentMapOffset — unread by both engines
        while (buf.position() < 48) buf.put(0)
        for ((i, w) in encoded.withIndex()) {
            buf.putShort(w.size.toShort())
            buf.put(w)
            buf.put((i * 254 / encoded.size).toByte())
        }
        return buf.array()
    }

    /** A distinct a–z word per index — digits have no a–z projection and would skew the check. */
    private fun azWord(i: Int): String {
        val sb = StringBuilder("z")
        var n = i
        repeat(4) {
            sb.append('a' + (n % 26))
            n /= 26
        }
        return sb.toString()
    }

    /**
     * Writes a valid language pack zip to the cache dir and imports it through the shipping
     * importer, returning the manifest on success.
     *
     * @param contractions optional `contractions.json` body — the pack's REPLACE mappings.
     */
    private fun importFixturePack(
        words: List<String> = List(1_200) { azWord(it) },
        contractions: String? = null,
        advertisedCount: Int = words.size,
        declaredWordCount: Int = words.size,
    ): ImportResult {
        val zip = File(context.cacheDir, "langpack-$code.zip")
        ZipOutputStream(FileOutputStream(zip)).use { out ->
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(
                """{"code":"$code","name":"Fixture","version":1,"wordCount":$advertisedCount}"""
                    .toByteArray(Charsets.UTF_8)
            )
            out.closeEntry()
            out.putNextEntry(ZipEntry("dictionary.bin"))
            out.write(ckdtBytes(code, words, declaredWordCount))
            out.closeEntry()
            if (contractions != null) {
                out.putNextEntry(ZipEntry("contractions.json"))
                out.write(contractions.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return LanguagePackManager.getInstance(context).importLanguagePack(Uri.fromFile(zip))
    }

    private fun importNamedPack(
        language: String,
        words: List<String>,
        modelBytes: ByteArray? = null,
    ): ImportResult {
        val zip = File(context.cacheDir, "langpack-" + language + ".zip")
        ZipOutputStream(FileOutputStream(zip)).use { out ->
            val manifest = JSONObject().apply {
                put("code", language)
                put("name", "ARC-058 fixture")
                put("version", 1)
                put("wordCount", words.size)
                if (modelBytes != null) {
                    val sha = MessageDigest.getInstance("SHA-256").digest(modelBytes)
                        .joinToString("") { "%02x".format(it) }
                    put("model", JSONObject().apply {
                        put("file", "model.onnx")
                        put("sha256", sha)
                    })
                }
            }
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(manifest.toString().toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry("dictionary.bin"))
            out.write(ckdtBytes(language, words))
            out.closeEntry()
            if (modelBytes != null) {
                out.putNextEntry(ZipEntry("model.onnx"))
                out.write(modelBytes)
                out.closeEntry()
            }
        }
        return LanguagePackManager.getInstance(context).importLanguagePack(Uri.fromFile(zip))
    }

    /**
     * The REAL encoder bytes for a script language, pulled out of the real pack the
     * copyScriptLatencyPacks task stages into the test APK's assets. Since 2026-09-10 the six
     * script encoders are pack-delivered and hash-pinned in CtcScriptSupport, so a synthetic
     * pack can only be CTC-served if it carries the exact published model — any other bytes
     * fail the app's pinned-sha gate by design.
     */
    private fun realScriptModel(language: String): ByteArray {
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        ZipInputStream(testAssets.open("langpacks/langpack-$language.zip")).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                if (entry.name == "model.onnx") return zin.readBytes()
                entry = zin.nextEntry
            }
        }
        throw AssertionError(
            "langpack-$language.zip in test assets carries no model.onnx — rebuild the pack " +
                "with build_langpack.py --model"
        )
    }

    private fun russianWord(index: Int): String {
        val alphabet = "абвгдежзийклмнопрстуфхцчшщыьэюя"
        var value = index
        val out = StringBuilder("п")
        repeat(4) {
            out.append(alphabet[value % alphabet.length])
            value /= alphabet.length
        }
        return out.toString()
    }

    private fun settledPssKb(): Long {
        repeat(2) {
            Runtime.getRuntime().gc()
            Thread.sleep(120L)
        }
        return Debug.getPss()
    }

    private fun loadLayout(name: String): KeyboardData {
        val id = context.resources.getIdentifier(name, "raw", context.packageName)
        assertTrue("layout resource missing: " + name, id != 0)
        return KeyboardData.load(context.resources, id)
            ?: throw AssertionError("layout failed to parse: " + name)
    }

    private fun paramsFor(kd: KeyboardData) = KeyboardGeometry.Params(
        keyWidth = 1080f / kd.keysWidth,
        rowHeight = 640f / kd.keysHeight,
        marginTop = 0f,
        marginLeft = 0f,
    )

    private fun traceFor(
        kd: KeyboardData,
        params: KeyboardGeometry.Params,
        word: String,
    ): Pair<List<PointF>, List<Long>> {
        val rects = KeyboardGeometry.computeKeyRects(kd, params)
        val centers = word.map { wanted ->
            val rect = rects.firstOrNull {
                it.kv.getKind() == KeyValue.Kind.Char &&
                    it.kv.getChar().lowercaseChar() == wanted
            } ?: throw AssertionError("layout has no centre key for " + wanted)
            PointF(
                (rect.bounds.left + rect.bounds.right) / 2f,
                (rect.bounds.top + rect.bounds.bottom) / 2f,
            )
        }
        val points = ArrayList<PointF>()
        val times = ArrayList<Long>()
        var time = 0L
        for (index in 0 until centers.lastIndex) {
            val start = centers[index]
            val end = centers[index + 1]
            repeat(12) { step ->
                val fraction = step / 12f
                points.add(PointF(
                    start.x + (end.x - start.x) * fraction,
                    start.y + (end.y - start.y) * fraction,
                ))
                times.add(time)
                time += 16L
            }
        }
        points.add(centers.last())
        times.add(time)
        return points to times
    }

    private fun decodeBlocking(
        adapter: CtcEngineAdapter,
        kd: KeyboardData,
        word: String,
        language: String,
        secondaryLanguage: String? = null,
    ): PredictionResult {
        val params = paramsFor(kd)
        val (path, times) = traceFor(kd, params, word)
        val latch = CountDownLatch(1)
        var result: PredictionResult? = null
        var failed = false
        Handler(Looper.getMainLooper()).post {
            adapter.decodeAsync(
                keyboard = kd,
                params = params,
                frameWidthPx = 1080f,
                frameHeightPx = 640f,
                swipePath = path,
                timestamps = times,
                language = language,
                secondaryLanguage = secondaryLanguage,
                onDecodeFailure = { failed = true; latch.countDown() },
                onResult = { result = it; latch.countDown() },
            )
        }
        assertTrue("decode timed out", latch.await(60, TimeUnit.SECONDS))
        assertFalse("CTC handed the fixture trace to geometric fallback", failed)
        return result ?: throw AssertionError("decode completed without a result")
    }

    // ── 1–4: the pack reaches the engine, and lets go ─────────────────────────────────

    @Test
    fun anImportedLatinPackIsServedByCtcAndUnservedAgainWhenRemoved() {
        assertFalse(
            "the fixture language must not be served before its pack exists",
            CtcEngineAdapter.supportsLanguage(code)
        )
        assertNull(
            "no pack, no measurement",
            CtcInstalledPacks.evaluateNow(context, code)
        )

        val result = importFixturePack()
        assertTrue("import failed: $result", result is ImportResult.Success)

        // The file landed exactly where the pure table says the trie build will look for it.
        val expected = File(
            context.filesDir,
            CtcLanguageSupport.candidateLangpackRelativePath(code)!!
        )
        assertTrue("pack dictionary not at ${expected.absolutePath}", expected.isFile)

        val report = CtcInstalledPacks.evaluateNow(context, code)
        assertNotNull("an installed pack must be measurable", report)
        assertEquals(
            "an all-a–z fixture must be eligible: $report",
            CtcImportedPackSupport.Verdict.ELIGIBLE,
            report!!.verdict
        )

        // THE gate: the static function InputCoordinator.performCtcSwipeTyping calls before it
        // ever constructs an adapter.
        assertTrue(
            "CtcEngineAdapter.supportsLanguage must see the measured pack",
            CtcEngineAdapter.supportsLanguage(code)
        )
        assertEquals(
            CtcLanguageSupport.LexiconSource.CKDT_LANGPACK,
            CtcLanguageSupport.sourceFor(code)
        )
        assertTrue(
            "an imported pack is provisional by construction",
            CtcLanguageSupport.isProvisional(code)
        )
        assertEquals(
            "an imported pack is CKDT v2 on the 255−rank scale, so it decodes at the CKDT λ",
            CtcScoringParams.presetFor("fr").lambda,
            CtcScoringParams.presetFor(code).lambda,
            0.0
        )

        val adapter = CtcEngineAdapter(context)
        try {
            assertTrue(
                "the langpack lexicon source must be present on disk",
                adapter.hasLexiconSource(code)
            )
            // The production merge path, not a re-implementation: an eligible pack that yields no
            // trie is exactly the empty-slate failure every gate here exists to prevent.
            val trie = adapter.trieFor(code)
            assertNotNull("the imported pack must build a CTC trie", trie)
            assertTrue(
                "expected the fixture's 1,200 words in the trie, got ${trie!!.wordCount}",
                trie.wordCount >= 1_200
            )

            // …and the uninstall direction, in the same process: a language served only by a pack
            // must stop being served the moment the pack goes, or the dispatcher routes a swipe to
            // an engine with no lexicon.
            assertTrue(LanguagePackManager.getInstance(context).deletePack(code))
            assertFalse(
                "removing the pack must unserve the language",
                CtcEngineAdapter.supportsLanguage(code)
            )
            assertFalse(adapter.hasLexiconSource(code))
        } finally {
            adapter.shutdown()
        }
    }

    /**
     * A pack whose words have no a–z spelling must be refused even though it imports cleanly —
     * the projectability check is the script gate, and it runs on the device's real file.
     */
    @Test
    fun aNonProjectablePackImportsButIsNotServed() {
        val cyrillic = List(1_200) { "слово${azWord(it)}" }
        assertTrue(importFixturePack(words = cyrillic) is ImportResult.Success)

        val report = CtcInstalledPacks.evaluateNow(context, code)
        assertNotNull(report)
        assertEquals(
            "a Cyrillic word list projects onto a–z at 0%: $report",
            CtcImportedPackSupport.Verdict.NOT_AZ_PROJECTABLE,
            report!!.verdict
        )
        assertEquals(0, report.projectable)
        assertFalse(
            "an unswipeable pack must leave the language on the geometric engine",
            CtcEngineAdapter.supportsLanguage(code)
        )
    }

    /**
     * A reimport must be re-measured, not answered from the stored verdict: both the eligibility
     * cache and the adapter's trie content-hash key on the pack file's length+mtime.
     */
    @Test
    fun aReimportedPackIsMeasuredAgain() {
        assertTrue(importFixturePack() is ImportResult.Success)
        assertTrue(CtcInstalledPacks.evaluateNow(context, code)!!.eligible)
        assertTrue(CtcEngineAdapter.supportsLanguage(code))

        // Same language, different (unswipeable) content — the verdict must follow the FILE.
        assertTrue(
            importFixturePack(words = List(1_200) { "слово${azWord(it)}" }) is ImportResult.Success
        )
        val after = CtcInstalledPacks.evaluateNow(context, code)!!
        assertEquals(
            "the stale ELIGIBLE verdict must not survive a reimport: $after",
            CtcImportedPackSupport.Verdict.NOT_AZ_PROJECTABLE,
            after.verdict
        )
        assertFalse(CtcEngineAdapter.supportsLanguage(code))
    }

    @Test
    fun oversizedUpdateWithMisleadingManifestPreservesInstalledDictionary() {
        assertTrue(importFixturePack() is ImportResult.Success)
        val dictionary = File(context.filesDir, "langpacks/$code/dictionary.bin")
        val original = dictionary.readBytes()
        // Pin the bound the importer actually enforces, not upstream's old 100,000: the fork's
        // Italian Plus pack raises MAX_WORD_COUNT to 300,000, which makes a literal
        // 100,001-word fixture a LEGAL pack. The body stays small on purpose — validateDictionary
        // rejects on the 16-byte header before reading a word, which is what this test asserts.
        val result = importFixturePack(
            advertisedCount = 1_200,
            declaredWordCount = CkdtDictionaryReader.MAX_WORD_COUNT + 1,
        )
        assertTrue("Oversized CKDT header must be rejected independently of manifest: $result", result is ImportResult.Error)
        org.junit.Assert.assertArrayEquals(original, dictionary.readBytes())
        assertTrue(CtcInstalledPacks.evaluateNow(context, code)!!.eligible)
        assertTrue(CtcEngineAdapter.supportsLanguage(code))
    }

    // ── ARC-064: imported-pack dispatch and trie edges ────────────────────────────────

    @Test
    fun importedPackParticipatesInSecondaryLanguageDualDecode() {
        val target = "tambien"
        val words = listOf(target) + List(1_199) { azWord(it) }
        assertTrue(importFixturePack(words = words) is ImportResult.Success)
        assertTrue(CtcInstalledPacks.evaluateNow(context, code)!!.eligible)

        val keyboard = loadLayout("latn_qwerty_us")
        val adapter = CtcEngineAdapter(context)
        try {
            assertFalse("control: target must be absent from English", adapter.trieFor("en")!!.contains(target))
            assertTrue("target must come from the imported pack", adapter.trieFor(code)!!.contains(target))

            val primaryOnly = decodeBlocking(adapter, keyboard, target, "en")
            assertTrue("English control decode must be non-empty", primaryOnly.words.isNotEmpty())
            assertFalse("English control unexpectedly contains imported target", primaryOnly.words.contains(target))

            val dual = decodeBlocking(adapter, keyboard, target, "en", secondaryLanguage = code)
            assertTrue(
                "dual decode must surface the imported-pack target; slate=" + dual.words,
                dual.words.contains(target)
            )
            assertEquals(
                "secondary pack must not replace primary rank one",
                primaryOnly.words.first(),
                dual.words.first()
            )
        } finally {
            adapter.shutdown()
        }
    }

    @Test
    fun importedLatinPackIsRejectedOnANonLatinBoard() {
        assertTrue(importFixturePack() is ImportResult.Success)
        assertTrue(CtcInstalledPacks.evaluateNow(context, code)!!.eligible)
        val keyboard = loadLayout("cyrl_jcuken_ru")
        val params = paramsFor(keyboard)
        val adapter = CtcEngineAdapter(context)
        try {
            assertEquals(
                "the metadata router recognizes the routed Cyrillic script",
                SwipeEngineRouter.Engine.CTC,
                SwipeEngineRouter.route(keyboard, SwipeEngineRouter.Mode.CTC)
            )
            assertTrue("the imported pack itself is a served CTC language", CtcEngineAdapter.supportsLanguage(code))
            assertFalse(
                "dispatch-time alphabet gate must reject an a-z pack on a Cyrillic board",
                adapter.supportsLayout(keyboard, params, 1080f, 640f, code)
            )
        } finally {
            adapter.shutdown()
        }
    }

    @Test
    fun importedPackContractionAliasIsInjectedIntoTheCtcTrie() {
        val alias = "wouldve"
        assertTrue(
            importFixturePack(contractions = """{"wouldve":"would-ve"}""")
                is ImportResult.Success
        )
        assertTrue(CtcInstalledPacks.evaluateNow(context, code)!!.eligible)

        val adapter = CtcEngineAdapter(context)
        try {
            val trie = adapter.trieFor(code)!!
            assertTrue("fixture dictionary must not already contain the alias", alias !in List(1_200) { azWord(it) })
            assertTrue("pack contraction key must be reachable by the beam", trie.contains(alias))
            assertTrue(
                "injected pseudo-word must rank below a real pack word",
                trie.logFrequencyOf(alias)!! < trie.logFrequencyOf(azWord(0))!!
            )
        } finally {
            adapter.shutdown()
        }
    }

    /** Exercises the actual IME, including rendering, in the disposable cloud emulator. */
    @Test
    fun keyboardLifecycleAndLongSwipeRetainedHeap() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun shell(command: String): String =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand(command)
            ).bufferedReader().use { it.readText().trim() }
        fun measure(stage: String): Long {
            val pss = settledPssKb()
            val runtime = Runtime.getRuntime()
            val used = runtime.totalMemory() - runtime.freeMemory()
            Log.i("CtcHeapLifecycle", "$stage javaBytes=$used pssKb=$pss")
            return used
        }
        /** Polls [condition] on the main thread every 100 ms; false at the deadline. */
        fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
            val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
            while (android.os.SystemClock.uptimeMillis() < deadline) {
                var matches = false
                instrumentation.runOnMainSync { matches = condition() }
                if (matches) return true
                Thread.sleep(100L)
            }
            return false
        }
        fun shownState(): String {
            var shown: Boolean? = null
            instrumentation.runOnMainSync { shown = tribixbite.cleverkeys.CleverKeysService.getInstance()?.isInputViewShown }
            return "shown=$shown"
        }
        fun waitForShown(shown: Boolean) {
            val reached = { tribixbite.cleverkeys.CleverKeysService.getInstance()?.isInputViewShown == shown }
            // Showing goes through the shared wait (one logged re-request while no service
            // exists, diagnostics on timeout); hiding is the keyboard's own and is not retried.
            if (shown) {
                ImeTestSupport.awaitKeyboard("IME shown=true", within = ::within, state = ::shownState, condition = reached)
            } else if (!within(15_000L, reached)) {
                throw AssertionError("IME did not reach shown=false (${shownState()})${ImeTestSupport.diagnostics()}")
            }
        }
        /** Whether `default_input_method` names [ime] (either flattened component form). */
        fun selectedImeIs(ime: String): Boolean {
            val selected = shell("settings get secure default_input_method")
            return selected == ime || android.content.ComponentName.unflattenFromString(selected)
                ?.equals(android.content.ComponentName.unflattenFromString(ime)) == true
        }
        /**
         * `ime set [ime]`, then wait until the switch has STUCK: the setting still names [ime]
         * and [arrived] still holds after a settling pause; a reverted setting is answered with
         * another `ime set`, at most 3 times. Returns whether it stuck.
         *
         * 2026-11-23, Galaxy Note10+ / One UI, the class run in one `am instrument` process: the
         * replacement loop's back-to-back `ime set` calls raced system_server's settings
         * observer, which ~20 ms after the switch back to CleverKeys wrote the previous IME
         * (HoneyBoard) back, so CleverKeys was never bound again and waitForShown(true) timed
         * out. The emulator.wtf images never showed it.
         */
        fun setImeAndSettle(ime: String, arrived: () -> Boolean): Boolean {
            repeat(3) { attempt ->
                shell("ime set $ime")
                val deadline = android.os.SystemClock.uptimeMillis() + 10_000L
                while (android.os.SystemClock.uptimeMillis() < deadline && selectedImeIs(ime)) {
                    if (arrived()) {
                        Thread.sleep(500L)
                        if (selectedImeIs(ime) && arrived()) return true
                    }
                    Thread.sleep(100L)
                }
                Log.i("CtcHeapLifecycle", "ime set $ime did not stick (attempt ${attempt + 1}): " +
                    "default_input_method=${shell("settings get secure default_input_method")}")
            }
            return false
        }
        val component = ImeTestSupport.component
        val wasEnabled = component in shell("ime list -s").lines()
        measure("beforeService")
        val originalIme = ImeTestSupport.selectCleverKeys()
        // The IME the replacement loop switches to: the original one, or any other enabled IME
        // when CleverKeys was already the default (CI images, audit 2026-12-03 §3.3: the old
        // "requires a distinct original IME" assertion failed there by construction).
        val otherIme = originalIme.ifBlank {
            shell("ime list -s").lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && it != component }.orEmpty()
        }
        try {
            androidx.test.core.app.ActivityScenario.launch(
                tribixbite.cleverkeys.ClipboardEditTestActivity::class.java
            ).use { scenario ->
                lateinit var editor: android.widget.EditText
                scenario.onActivity { activity ->
                    editor = android.widget.EditText(activity)
                    activity.setContentView(editor)
                    editor.requestFocus()
                    activity.window.setSoftInputMode(
                        android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    )
                }
                fun showKeyboard() {
                    scenario.onActivity { activity ->
                        editor.requestFocus()
                        activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                            .showSoftInput(editor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    }
                    waitForShown(true)
                }
                showKeyboard()
                Thread.sleep(3_000L)
                val baseline = measure("firstShow")
                repeat(20) {
                    scenario.onActivity { activity ->
                        activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                            .hideSoftInputFromWindow(editor.windowToken, 0)
                    }
                    waitForShown(false)
                    showKeyboard()
                }
                val cycled = measure("after20Shows")
                assertTrue("show/hide cycles retained more than 16 MiB", cycled - baseline < 16L * 1024 * 1024)
                // Switching IMEs destroys the service, unlike hiding its input view.
                // Keep only weak references so the diagnostic cannot itself retain old engines.
                if (otherIme.isEmpty()) Log.e("CtcHeapLifecycle", "SKIPPED: no second enabled IME to switch to")
                org.junit.Assume.assumeTrue("needs a second enabled IME to switch to", otherIme.isNotEmpty())
                val retired = mutableListOf<java.lang.ref.WeakReference<tribixbite.cleverkeys.CleverKeysService>>()
                repeat(5) { index ->
                    instrumentation.runOnMainSync {
                        retired.add(java.lang.ref.WeakReference(requireNotNull(
                            tribixbite.cleverkeys.CleverKeysService.getInstance())))
                    }
                    // Reading service objects directly in this long-lived instrumentation
                    // frame leaves ART Java-local roots alive across samples. Read on the
                    // main thread and return only a Boolean, so the probe cannot retain them.
                    fun serviceAbsent(): Boolean {
                        var absent = false
                        instrumentation.runOnMainSync {
                            absent = tribixbite.cleverkeys.CleverKeysService.getInstance() == null
                        }
                        return absent
                    }
                    // Settled on the other IME before switching back (setImeAndSettle's KDoc).
                    val away = setImeAndSettle(otherIme) { serviceAbsent() }
                    assertTrue("old service must be destroyed", serviceAbsent())
                    assertTrue("default_input_method settles on $otherIme (now " +
                        "${shell("settings get secure default_input_method")})", away)
                    val back = setImeAndSettle(component) { !serviceAbsent() }
                    assertTrue("CleverKeys stays the selected IME (default_input_method=" +
                        "${shell("settings get secure default_input_method")})", back)
                    showKeyboard()
                    Thread.sleep(3_000L)
                    val replacedHeap = measure("serviceReplacement${index + 1}")
                    assertTrue("retired services retained dictionaries: ${replacedHeap - baseline} bytes",
                        replacedHeap - baseline < 16L * 1024L * 1024L)
                    var retiredAlive = 0
                    instrumentation.runOnMainSync {
                        retiredAlive = retired.count { it.get() != null }
                    }
                    Log.i("CtcHeapLifecycle", "retiredAlive=$retiredAlive total=${retired.size}")
                    // A full heap dump only on request (`-e ctcHeapDump 1`): written on every run
                    // it left a ~100 MB file in the app's external files dir (audit 2026-12-03).
                    if (index == 1 && androidx.test.platform.app.InstrumentationRegistry.getArguments()
                            .getString("ctcHeapDump") == "1") {
                        val dump = File(requireNotNull(context.getExternalFilesDir(null)), "retired-services.hprof")
                        Debug.dumpHprofData(dump.absolutePath)
                        Log.i("CtcHeapLifecycle", "heapDump=${dump.absolutePath} bytes=${dump.length()}")
                    }
                }
                fun keyboardIn(view: android.view.View): tribixbite.cleverkeys.Keyboard2View? {
                    if (view is tribixbite.cleverkeys.Keyboard2View) return view
                    if (view is android.view.ViewGroup) {
                        for (index in 0 until view.childCount) {
                            keyboardIn(view.getChildAt(index))?.let { return it }
                        }
                    }
                    return null
                }
                lateinit var keyboard: tribixbite.cleverkeys.Keyboard2View
                instrumentation.runOnMainSync {
                    keyboard = requireNotNull(keyboardIn(requireNotNull(
                        tribixbite.cleverkeys.CleverKeysService.getInstance()?.window?.window?.decorView
                    )))
                }
                val downTime = android.os.SystemClock.uptimeMillis()
                fun touch(action: Int, fraction: Float) {
                    instrumentation.runOnMainSync {
                        val event = android.view.MotionEvent.obtain(downTime,
                            android.os.SystemClock.uptimeMillis(), action,
                            keyboard.width * fraction, keyboard.height * 0.35f, 0)
                        try { keyboard.dispatchTouchEvent(event) } finally { event.recycle() }
                    }
                }
                touch(android.view.MotionEvent.ACTION_DOWN, 0.15f)
                var step = 0
                while (android.os.SystemClock.uptimeMillis() - downTime < 15_000L) {
                    val phase = step++ % 100
                    val fraction = 0.15f + 0.7f * (if (phase < 50) phase else 100 - phase) / 50f
                    touch(android.view.MotionEvent.ACTION_MOVE, fraction)
                    Thread.sleep(16L)
                }
                val held = measure("held15Seconds")
                touch(android.view.MotionEvent.ACTION_UP, 0.5f)
                Thread.sleep(2_000L)
                val released = measure("releasedSwipe")
                // The half of the test its name promises (audit 2026-12-03 §1): a 15 s held swipe,
                // once released, leaves no more retained heap than the show/hide cycles allow.
                assertTrue("a released 15 s swipe retained ${released - baseline} bytes (held: ${held - baseline})",
                    released - baseline < 16L * 1024 * 1024)
            }
            measure("activityClosed")
        } finally {
            ImeTestSupport.restoreIme(originalIme)
            if (!wasEnabled) shell("ime disable $component")
        }
    }

    @Test
    fun contractionReaderPropagatesCancellationAndClosesStream() {
        var closed = false
        val stream = object : java.io.ByteArrayInputStream(
            """{"dont":"don't","cant":"can't"}""".toByteArray()
        ) {
            override fun close() {
                closed = true
                super.close()
            }
        }
        val cancelled = java.util.concurrent.CancellationException("retired owner")
        try {
            tribixbite.cleverkeys.ContractionJsonReader.forEachKey(stream) { throw cancelled }
            throw AssertionError("Reader swallowed lifecycle cancellation")
        } catch (actual: java.util.concurrent.CancellationException) {
            assertTrue("original cancellation must propagate", actual === cancelled)
        }
        assertTrue("cancelled parse must close its stream", closed)
    }

    /** Retired owners remain strongly reachable: disposal must work independently of GC. */
    @Test
    fun cancelledDictionaryOwnersDoNotPublish() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val retired = mutableListOf<tribixbite.cleverkeys.WordPredictor>()
        val callbacks = java.util.concurrent.atomic.AtomicInteger()
        val live = tribixbite.cleverkeys.WordPredictor()
        val ready = CountDownLatch(1)
        try {
            instrumentation.runOnMainSync {
                repeat(10) {
                    val predictor = tribixbite.cleverkeys.WordPredictor()
                    predictor.setContext(context)
                    predictor.setConfig(tribixbite.cleverkeys.Config.globalConfig())
                    retired.add(predictor)
                    predictor.loadDictionaryAsync(context, "en", Runnable { callbacks.incrementAndGet() })
                    predictor.loadSecondaryDictionaryAsync("it", Runnable { callbacks.incrementAndGet() })
                    predictor.shutdown()
                }
                live.setContext(context)
                live.setConfig(tribixbite.cleverkeys.Config.globalConfig())
                live.loadSecondaryDictionaryAsync("it", Runnable { callbacks.incrementAndGet() })
                live.unloadSecondaryDictionary()
                // Same shared worker: reaching this completion drains obsolete loads first.
                live.loadDictionaryAsync(context, "en", Runnable { ready.countDown() })
            }
            assertTrue("live dictionary load timed out", ready.await(60, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertTrue("replacement must load a real dictionary", live.getDictionarySize() > 90_000)
                assertFalse("disabled secondary was republished", live.hasSecondaryDictionary())
                assertEquals("obsolete callbacks fired", 0, callbacks.get())
                retired.forEach {
                    assertEquals("retired primary retained", 0, it.getDictionarySize())
                    assertFalse("retired secondary retained", it.hasSecondaryDictionary())
                    assertFalse("retired owner remains loading", it.isLoading())
                }
            }
            Log.i("CtcHeapLifecycle", "cancelledOwners=10 staleCallbacks=${callbacks.get()} liveWords=${live.getDictionarySize()}")
        } finally {
            instrumentation.runOnMainSync {
                retired.forEach { it.shutdown() }
                live.shutdown()
            }
        }
    }

    /** Measures retained Java memory separately from native/GPU PSS using shipped dictionaries.
     * One orchestrated method keeps every stage in the same process; decoding uses synthetic
     * traces and never imports personal data from the maintainer's phone.
     */
    @Test
    fun englishItalianRetainedHeapByStage() {
        val runtime = Runtime.getRuntime()
        fun measure(stage: String): Long {
            val pss = settledPssKb()
            val used = runtime.totalMemory() - runtime.freeMemory()
            Log.i("CtcHeapStages", "$stage javaBytes=$used pssKb=$pss maxBytes=${runtime.maxMemory()}")
            return used
        }
        measure("baseline")
        val predictor = tribixbite.cleverkeys.WordPredictor()
        predictor.setContext(context)
        predictor.setConfig(tribixbite.cleverkeys.Config.globalConfig())
        measure("predictorContext")
        predictor.loadDictionary(context, "en")
        measure("primaryEnglish")
        assertTrue("Italian dictionary must load", predictor.loadSecondaryDictionary("it"))
        measure("secondaryItalian")
        val adapter = CtcEngineAdapter(context)
        try {
            assertNotNull(adapter.trieFor("en"))
            measure("englishTrie")
            assertNotNull(adapter.trieFor("it"))
            measure("italianTrie")
            val layout = loadLayout("latn_qwerty_us")
            decodeBlocking(adapter, layout, "keyboard", "en", "it")
            val warm = measure("firstDecode")
            repeat(100) { index ->
                decodeBlocking(adapter, layout, "keyboard", "en", "it")
                if ((index + 1) % 25 == 0) measure("decode${index + 1}")
            }
            val final = measure("after100")
            assertTrue("100 warm decodes retained more than 16 MiB: ${final - warm}",
                final - warm < 16L * 1024L * 1024L)
            // Keep the predictor reachable through the entire measurement sequence.
            assertTrue(predictor.loadSecondaryDictionary("none"))
            measure("secondaryUnloaded")
        } finally {
            adapter.shutdown()
        }
        measure("adapterShutdown")
    }

    // ── ARC-058: multi-script model + trie rotation memory ───────────────────────────

    @Test
    fun russianPrimaryThreeLanguageRotationKeepsMemoryAndMemosBounded() {
        val ruWords = listOf("привет") + List(1_199) { russianWord(it) }
        val manager = LanguagePackManager.getInstance(context)
        manager.deletePack("ru")
        try {
            // The synthetic dictionary keeps this test's memory profile, but since the
            // script encoders moved into the packs (2026-09-10) ru is only CTC-served when
            // the pack carries the real, pinned-sha model — so graft it in.
            val imported = importNamedPack("ru", ruWords, realScriptModel("ru"))
            assertTrue("synthetic Russian pack failed: " + imported, imported is ImportResult.Success)
            CtcInstalledPacks.invalidate(context, "ru")

            val adapter = CtcEngineAdapter(context)
            try {
                val baselinePss = settledPssKb()
                val enTrie = adapter.trieFor("en")
                assertNotNull("English trie must build", enTrie)
                decodeBlocking(adapter, loadLayout("latn_qwerty_us"), "keyboard", "en")
                val latinPss = settledPssKb()
                assertEquals(
                    listOf(CtcEngineAdapter.modelAssetFor("en")),
                    adapter.liveModelAssetsForTest()
                )

                decodeBlocking(adapter, loadLayout("cyrl_jcuken_ru"), "привет", "ru")
                val russianPss = settledPssKb()
                assertEquals(
                    setOf(
                        CtcEngineAdapter.modelAssetFor("en"),
                        CtcEngineAdapter.modelAssetFor("ru")
                    ),
                    adapter.liveModelAssetsForTest().toSet()
                )
                assertEquals("two language tries must fill the memo", listOf("en", "ru"), adapter.trieLanguagesForTest())

                val ruTrie = adapter.trieFor("ru")
                assertNotNull("Russian trie must remain resident", ruTrie)
                assertNotNull("French trie must build for the third rotation leg", adapter.trieFor("fr"))
                assertEquals(
                    "third language must evict least-recent English, not grow the memo",
                    listOf("ru", "fr"),
                    adapter.trieLanguagesForTest()
                )
                assertNotSame(
                    "returning to English after a three-language rotation must rebuild the evicted trie",
                    enTrie,
                    adapter.trieFor("en")
                )
                val rotatedPss = settledPssKb()

                val secondSessionDelta = russianPss - latinPss
                val totalRotationDelta = rotatedPss - baselinePss
                Log.i(
                    "CtcRotationMemory",
                    "pssKb baseline=" + baselinePss + " latin=" + latinPss +
                        " russian=" + russianPss + " rotated=" + rotatedPss +
                        " secondSessionDelta=" + secondSessionDelta +
                        " totalDelta=" + totalRotationDelta
                )
                assertTrue(
                    "second ORT session retained more than 64 MiB: " + secondSessionDelta + " KiB",
                    secondSessionDelta < 64L * 1024L
                )
                assertTrue(
                    "bounded two-trie/two-session rotation retained more than 128 MiB: " +
                        totalRotationDelta + " KiB",
                    totalRotationDelta < 128L * 1024L
                )
            } finally {
                adapter.shutdown()
            }
        } finally {
            manager.deletePack("ru")
            CtcInstalledPacks.invalidate(context, "ru")
            File(context.cacheDir, "langpack-ru.zip").delete()
        }
    }

    // ── The collision-warning precondition ────────────────────────────────────────────

    /**
     * The pack branch of [ContractionCollisionScanner] — the dialog's precondition — reached on a
     * device for the first time.
     *
     * The fixture pack declares a REPLACE mapping `were → we're`. `were` is a real English word,
     * English is the other active language, and no shipped `contraction_collisions_zz.json` can
     * exist for an imported pack — which is precisely the case the scanner was written for and the
     * only one that raises the warning.
     */
    @Test
    fun theCollisionScanSeesAnImportedPacksContractions() {
        assertTrue(
            importFixturePack(contractions = """{"were":"we're"}""") is ImportResult.Success
        )

        val report = ContractionCollisionScanner.scan(context, setOf("en", code))
        assertTrue(
            "the imported pack's contraction rewrites a real English word, which is exactly " +
                "what the collision warning exists to announce — report=$report",
            report.hasPackCollisions
        )
        assertTrue(
            "expected 'were' among ${report.packCollisions.keys}",
            report.packCollisions.containsKey("were")
        )
        assertEquals(setOf("en"), report.packCollisions["were"])
        assertTrue(
            "the dialog renders examples; the scan must supply at least one",
            report.examples.isNotEmpty()
        )

        // Removing the pack removes the collision — the scan reads the live pack, not a cache.
        assertTrue(LanguagePackManager.getInstance(context).deletePack(code))
        assertFalse(ContractionCollisionScanner.scan(context, setOf("en", code)).hasPackCollisions)
    }
}
