package tribixbite.cleverkeys

import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Measurement (not a gate) of Auto-Detect Language, the [LanguageDetector] that
 * `WordPredictor.tryAutoLanguageDetection` runs after every committed word once five are recent
 * (window: the last 20; a switch clears it). Opt-in: `-PgeoFull=true`; reads the static-LM
 * builder's held-out sentences (`~/.cache/cleverkeys-corpora/static-lm-eval/heldout_<lang>.txt`,
 * local only) and Assume-skips without them.
 *
 * Cells, per language pair (primary P, secondary S), typing the held-out text word by word:
 * - **false switches**: typing P only, starting in P, switches per 1,000 words (the rule since
 *   2026-11-25: only to S, only above the sensitivity);
 * - **old rule**: the same stream with the pre-2026-11-25 rule (any of the detector's languages);
 *   for P alone this is what a single-language user got, Multi-Language off;
 * - **reaction**: typing S, starting in P, the median words until the switch to S (and the share
 *   of 40-word runs that never switch).
 */
class LanguageDetectionEvalTest {

    private val evalDir = File(System.getProperty("user.home"), ".cache/cleverkeys-corpora/static-lm-eval")
    private val sensitivity = Defaults.LANGUAGE_DETECTION_SENSITIVITY

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    /** Lowercased word tokens of up to [maxWords] words, in file order. */
    private fun words(lang: String, maxWords: Int): List<String> {
        val f = File(evalDir, "heldout_$lang.txt")
        Assume.assumeTrue("no ${f.path}", f.isFile)
        val out = ArrayList<String>(maxWords)
        val token = Regex("[\\p{L}']+")
        f.useLines { lines ->
            for (line in lines) {
                for (m in token.findAll(line.lowercase())) {
                    out += m.value
                    if (out.size >= maxWords) return out
                }
            }
        }
        return out
    }

    /** Types [stream] starting in [start]; returns the language after each word. */
    private fun type(stream: List<String>, start: String, allowed: Set<String>?): List<String> {
        val detector = LanguageDetector()
        val window = ArrayList<String>()
        var current = start
        val after = ArrayList<String>(stream.size)
        for (w in stream) {
            window += w
            while (window.size > 20) window.removeAt(0)
            if (window.size >= 5) {
                val r = detector.detectLanguageFromWordsWithConfidence(window)
                if (r != null && r.language != current && r.confidence >= sensitivity &&
                    (allowed == null || r.language in allowed)
                ) {
                    current = r.language
                    window.clear()
                }
            }
            after += current
        }
        return after
    }

    private fun switchesPer1000(states: List<String>): Double {
        var n = 0
        for (i in 1 until states.size) if (states[i] != states[i - 1]) n++
        return 1000.0 * n / states.size
    }

    @Test
    fun measureAutoDetect() {
        Assume.assumeTrue("opt-in: -PgeoFull=true", System.getProperty("geoFull") == "true")
        val pairs = listOf("en" to "de", "en" to "fr", "en" to "es", "en" to "pt", "en" to "sv",
            "de" to "fr", "fr" to "es", "es" to "pt", "de" to "sv")
        val corpus = HashMap<String, List<String>>()
        fun text(l: String) = corpus.getOrPut(l) { words(l, 20_000) }
        println("AUTO-DETECT EVAL  sensitivity=$sensitivity  window=20  (held-out sentences)")
        println("single language (old rule, Multi-Language off):")
        for (l in listOf("en", "de", "fr", "es", "pt", "sv")) {
            val states = type(text(l), l, null)
            val away = states.count { it != l }
            println("  $l: %.2f switches / 1000 words, %.1f%% of words typed under another language"
                .format(switchesPer1000(states), 100.0 * away / states.size))
        }
        println("pairs (P+S): false switches typing P / 1000 words [new rule | old rule]; reaction typing S")
        var measured = 0
        for ((p, s) in pairs) {
            val pText = text(p)
            val newRule = switchesPer1000(type(pText, p, setOf(p, s)))
            val oldRule = switchesPer1000(type(pText, p, null))
            val sText = text(s)
            val reactions = ArrayList<Int>()
            var never = 0
            var runs = 0
            var i = 0
            while (i + 40 <= sText.size && runs < 300) {
                val states = type(sText.subList(i, i + 40), p, setOf(p, s))
                val at = states.indexOf(s)
                if (at < 0) never++ else reactions += at + 1
                runs++
                i += 40
            }
            reactions.sort()
            val median = if (reactions.isEmpty()) -1 else reactions[reactions.size / 2]
            println("  $p+$s: %.2f | %.2f; reaction median %d words, %.0f%% of %d runs never switch"
                .format(newRule, oldRule, median, 100.0 * never / runs, runs))
            measured++
        }
        assertWithMessage("measured something").that(measured).isGreaterThan(0)
    }

    // ---- Default-sensitivity sweep (pre-registered: docs/eval/2026-11-26-auto-detect-threshold.md) ----

    /**
     * Lowercased tokens of one half of `heldout_<lang>.txt`, in file order: a sentence is a line
     * and its id the 0-based line index; dev = even ids, confirm = odd ids.
     */
    private fun halfWords(lang: String, half: String, maxWords: Int): List<String> {
        val f = File(evalDir, "heldout_$lang.txt")
        Assume.assumeTrue("no ${f.path}", f.isFile)
        val parity = when (half) {
            "dev" -> 0
            "confirm" -> 1
            else -> throw IllegalArgumentException("AUTO_DETECT_EVAL_HALF must be dev or confirm, not $half")
        }
        val out = ArrayList<String>(maxWords)
        val token = Regex("[\\p{L}']+")
        f.useLines { lines ->
            for ((id, line) in lines.withIndex()) {
                if (id % 2 != parity) continue
                for (m in token.findAll(line.lowercase())) {
                    out += m.value
                    if (out.size >= maxWords) return out
                }
            }
        }
        return out
    }

    /**
     * Types [stream] with the rules the eval was pre-registered with: the real [LanguageDetector]
     * choosing between [pair] at [threshold], over a window of the last 20 words, detection from
     * 5, cleared on a switch. (It ran through `MultiLanguageManager.detectAndSwitch`, deleted
     * 2026-11-26 in audit B2 with the same rule; WordPredictor's production window has since
     * changed, see `WordPredictor.DETECTION_WINDOW`, so these figures describe the registered rule.)
     * @return the language after each word
     */
    private fun typeProduction(stream: List<String>, start: String, pair: Set<String>, threshold: Float): List<String> {
        val detector = LanguageDetector()
        val window = ArrayList<String>()
        var current = start
        val after = ArrayList<String>(stream.size)
        for (w in stream) {
            window += w
            while (window.size > 20) window.removeAt(0)
            if (window.size >= 5 && LanguageDetector.canChooseBetween(pair)) {
                val result = detector.detectLanguageFromWordsWithConfidence(window, pair)
                if (result != null && result.confidence >= threshold && result.language != current) {
                    current = result.language
                    window.clear()
                }
            }
            after += current
        }
        return after
    }

    /** One pair's cells at one threshold; see the pre-registration for definitions. */
    private data class SweepCells(val fs: Double, val never: Double, val median: Int, val back: Double)

    private fun sweepCells(p: String, s: String, pText: List<String>, sText: List<String>, threshold: Float): SweepCells {
        val pair = setOf(p, s)
        // FS: switches P -> S per 1,000 words of P typed from P.
        val states = typeProduction(pText, p, pair, threshold)
        var fsCount = 0
        for (i in states.indices) {
            val before = if (i == 0) p else states[i - 1]
            if (before == p && states[i] == s) fsCount++
        }
        val fs = 1000.0 * fsCount / pText.size
        // never / median: 40-word runs of S from P; a run that never switches counts as 41.
        val reactions = ArrayList<Int>()
        var i = 0
        while (i + 40 <= sText.size && reactions.size < 300) {
            val at = typeProduction(sText.subList(i, i + 40), p, pair, threshold).indexOf(s)
            reactions += if (at < 0) 41 else at + 1
            i += 40
        }
        val never = reactions.count { it > 40 }.toDouble() / reactions.size
        val median = reactions.sorted()[reactions.size / 2]
        // back: 40-word runs of P from S; the share back in P within 20 words.
        var backRuns = 0
        var backOk = 0
        i = 0
        while (i + 40 <= pText.size && backRuns < 300) {
            val at = typeProduction(pText.subList(i, i + 40), s, pair, threshold).indexOf(p)
            if (at in 0 until 20) backOk++
            backRuns++
            i += 40
        }
        return SweepCells(fs, never, median, backOk.toDouble() / backRuns)
    }

    @Test
    fun sweepDefaultSensitivity() {
        Assume.assumeTrue("opt-in: -PgeoFull=true", System.getProperty("geoFull") == "true")
        val half = System.getenv("AUTO_DETECT_EVAL_HALF")
        Assume.assumeTrue("set AUTO_DETECT_EVAL_HALF=dev|confirm", half == "dev" || half == "confirm")
        Assume.assumeTrue("the comparative run", System.getenv("AUTO_DETECT_EVAL_SKIP_SWEEP") != "1")
        val thresholds = (System.getenv("AUTO_DETECT_EVAL_THRESHOLDS") ?: "0.40,0.45,0.50,0.55,0.60")
            .split(',').map { it.trim().toFloat() }
        val pairs = listOf("en" to "de", "en" to "fr", "en" to "es", "en" to "pt", "en" to "sv",
            "de" to "fr", "fr" to "es", "es" to "pt", "de" to "sv")
        val fsText = HashMap<String, List<String>>()
        val runText = HashMap<String, List<String>>()
        fun fsWords(l: String) = fsText.getOrPut(l) { halfWords(l, half!!, 20_000) }
        fun runWords(l: String) = runText.getOrPut(l) { halfWords(l, half!!, 12_000) }
        println("AUTO-DETECT SWEEP  half=$half  window=20, detect from 5  (pre-registered 2026-11-26)")
        var measured = 0
        for (t in thresholds) {
            var selectable = true
            var gates = true
            for ((p, s) in pairs) {
                val cb = sweepCells(p, s, fsWords(p), runWords(s), t)
                val g1 = cb.fs <= 3.0
                val g2 = cb.never <= 0.15
                val g3 = cb.median <= 20
                val g4 = cb.back >= 0.85
                if (!(g1 && g4)) selectable = false
                if (!(g1 && g2 && g3 && g4)) gates = false
                println("  t=%.2f %s+%s: FS %.2f/1000  never %.1f%%  median %d  back %.1f%%  [G1 %s G2 %s G3 %s G4 %s]"
                    .format(t, p, s, cb.fs, 100 * cb.never, cb.median, 100 * cb.back,
                        ok(g1), ok(g2), ok(g3), ok(g4)))
                measured++
            }
            println("  t=%.2f: selection rule (G1 and G4, every pair) %s; all four gates %s"
                .format(t, ok(selectable), ok(gates)))
        }
        assertWithMessage("measured something").that(measured).isGreaterThan(0)
    }

    // ---- Comparative rule (pre-registered: docs/eval/2026-11-28-auto-detect-comparative.md) ----

    /** A candidate C(D0, R0, N); the baseline (production's absolute rule) is `null`. */
    private data class CmpRule(val d0: Float, val r0: Float, val minWords: Int) {
        override fun toString() = "C(%.2f, %.2f, %d)".format(d0, r0, minWords)
    }

    private fun confident(rule: CmpRule?, r: LanguageDetector.DetectionResult, n: Int, s: Float): Boolean {
        if (r.confidence >= s) return true
        if (rule == null) return false
        val other = r.otherConfidence ?: return false
        return LanguageDetector.leadsClearly(r.confidence, other, n, s, rule.d0, rule.r0, rule.minWords)
    }

    /** The real detector over windows `stream[lo..i]` of one stream, memoised across rules. */
    private class Scorer(val pair: Set<String>, val stream: List<String>) {
        private val detector = LanguageDetector()
        private val memo = HashMap<Long, Any>()
        fun detect(lo: Int, i: Int): LanguageDetector.DetectionResult? {
            val key = (lo.toLong() shl 32) or i.toLong()
            val hit = memo[key]
            if (hit != null) return hit as? LanguageDetector.DetectionResult
            val r = detector.detectLanguageFromWordsWithConfidence(stream.subList(lo, i + 1), pair)
            memo[key] = r ?: NONE
            return r
        }
        private companion object { val NONE = Any() }
    }

    /**
     * A copy of `WordPredictor.addWordToContext` / `tryAutoLanguageDetection` at `20760eb7d`: the
     * last 20 words, detection from 5, the weak return (2 runs, 5 new words apart), a switch
     * clears the window and the counters.
     */
    private inner class Machine(val primary: String, val rule: CmpRule?, val sens: Float) {
        var current = primary
        private var from = 0
        private var weakRuns = 0
        private var since = 0

        fun newField(start: String, at: Int) {
            current = start; from = at; weakRuns = 0; since = 0
        }

        fun type(scorer: Scorer, i: Int, onDetect: ((LanguageDetector.DetectionResult, Int) -> Unit)? = null) {
            since++
            val lo = maxOf(from, i - 19)
            val n = i - lo + 1
            if (n < 5) return
            val r = scorer.detect(lo, i) ?: return
            onDetect?.invoke(r, n)
            val conf = confident(rule, r, n, sens)
            if (!conf && current != primary && r.language == primary) {
                if (weakRuns == 0 || since >= 5) { weakRuns++; since = 0 }
            } else {
                weakRuns = 0; since = 0
            }
            if ((conf || weakRuns >= 2) && r.language != current) {
                current = r.language; weakRuns = 0; since = 0; from = i + 1
            }
        }
    }

    private data class CmpCells(
        val fs: Double, val away: Double, val median: Int, val never: Double,
        val back20: Double, val backMedian: Int, val sFlap: Double, val mixWrong: Double, val mixRight: Double,
        /** Sizes: P tokens (FS), S tokens (S-flap), reaction runs, return runs. */
        val nP: Int = 0, val nS: Int = 0, val runs: Int = 0, val backRuns: Int = 0,
    )

    /** The three streams of one pair on one half, with their memoised scorers. */
    private inner class PairData(val p: String, val s: String, half: String) {
        val pair = setOf(p, s)
        val pScorer = Scorer(pair, cmpWords(p, half, 20_000))
        val sScorer = Scorer(pair, cmpWords(s, half, 12_000))
        val mixLang = ArrayList<String>()
        val mixScorer: Scorer

        init {
            val mix = ArrayList<String>()
            val pw = pScorer.stream
            val sw = sScorer.stream
            for (seg in 0 until 200) {
                val src = if (seg % 2 == 0) pw else sw
                val at = (seg / 2) * 30
                check(at + 30 <= src.size) { "not enough text for the mixed stream of $p+$s" }
                mix += src.subList(at, at + 30)
                repeat(30) { mixLang += if (seg % 2 == 0) p else s }
            }
            mixScorer = Scorer(pair, mix)
        }

        fun cells(rule: CmpRule?, sens: Float, onDetect: ((LanguageDetector.DetectionResult, Int) -> Unit)? = null): CmpCells {
            val m = Machine(p, rule, sens)
            // FS / away
            m.newField(p, 0)
            var fs = 0
            var away = 0
            for (i in pScorer.stream.indices) {
                val before = m.current
                m.type(pScorer, i, onDetect)
                if (before == p && m.current == s) fs++
                if (m.current == s) away++
            }
            val nP = pScorer.stream.size
            // median / never
            val reactions = ArrayList<Int>()
            var at = 0
            while (at + 40 <= sScorer.stream.size && reactions.size < 300) {
                m.newField(p, at)
                var hit = 41
                for (i in at until at + 40) {
                    m.type(sScorer, i, onDetect)
                    if (m.current == s) { hit = i - at + 1; break }
                }
                reactions += hit
                at += 40
            }
            reactions.sort()
            // back
            val backs = ArrayList<Int>()
            at = 0
            while (at + 40 <= 12_000 && at + 40 <= nP && backs.size < 300) {
                m.newField(s, at)
                var hit = 41
                for (i in at until at + 40) {
                    m.type(pScorer, i)
                    if (m.current == p) { hit = i - at + 1; break }
                }
                backs += hit
                at += 40
            }
            backs.sort()
            // S-flap
            m.newField(s, 0)
            var flap = 0
            for (i in sScorer.stream.indices) {
                val before = m.current
                m.type(sScorer, i)
                if (before == s && m.current == p) flap++
            }
            // mix
            m.newField(p, 0)
            var wrong = 0
            var right = 0
            for (i in mixScorer.stream.indices) {
                val before = m.current
                m.type(mixScorer, i)
                if (m.current != before && m.current != mixLang[i]) wrong++
                if (m.current == mixLang[i]) right++
            }
            return CmpCells(
                fs = 1000.0 * fs / nP, away = away.toDouble() / nP,
                median = reactions[reactions.size / 2], never = reactions.count { it > 40 }.toDouble() / reactions.size,
                back20 = backs.count { it <= 20 }.toDouble() / backs.size, backMedian = backs[backs.size / 2],
                sFlap = 1000.0 * flap / sScorer.stream.size,
                mixWrong = 1000.0 * wrong / mixScorer.stream.size, mixRight = right.toDouble() / mixScorer.stream.size,
                nP = nP, nS = sScorer.stream.size, runs = reactions.size, backRuns = backs.size,
            )
        }
    }

    /**
     * Tokens of one half of the held-out file (DEV = even line ids, TEST = odd line ids), or
     * (`ood`, the third registration) of every line of `ood_test_<lang>.txt`.
     */
    private fun cmpWords(lang: String, half: String, maxWords: Int): List<String> {
        if (half != "ood") return halfWords(lang, if (half == "test") "confirm" else "dev", maxWords)
        val f = File(evalDir, "ood_test_$lang.txt")
        Assume.assumeTrue("no ${f.path}", f.isFile)
        val out = ArrayList<String>(maxWords)
        val token = Regex("[\\p{L}']+")
        f.useLines { lines ->
            for (line in lines) for (m in token.findAll(line.lowercase())) {
                out += m.value
                if (out.size >= maxWords) return out
            }
        }
        return out
    }

    /** Types [words] as a new field starting on [start]; the language after each word. */
    private fun typeNamed(p: String, s: String, rule: CmpRule?, start: String, words: List<String>): List<String> {
        val scorer = Scorer(setOf(p, s), words)
        val m = Machine(p, rule, 0.6f)
        m.newField(start, 0)
        return words.indices.map { m.type(scorer, it); m.current }
    }

    /** N1–N3 of the pre-registration; the failures, empty when all hold. */
    private fun namedFailures(rule: CmpRule?): List<String> {
        val fails = ArrayList<String>()
        val n1 = "el perro de la casa es muy".split(' ')
        val after = typeNamed("en", "es", rule, "en", n1)
        if (after.last() != "es") fails += "N1 (after: $after)"
        val english = listOf(
            "i am going to the store to get some milk", "see you at the party on saturday night",
            "thanks for the help with the report today", "what time do you want to meet for dinner",
            "the weather is really nice here this week",
        )
        for (s in listOf("es", "de", "fr")) for (line in english) {
            if (typeNamed("en", s, rule, "en", line.split(' ')).any { it != "en" }) fails += "N2 en+$s `$line`"
        }
        val n3 = n1 + "see you at the party on saturday night thanks for the help".split(' ')
        val states = typeNamed("en", "es", rule, "en", n3)
        if (states[6] != "es" || states.last() != "en") fails += "N3 (after: $states)"
        return fails
    }

    /** G1–G4 for one pair; the failed gates' names. */
    private fun gateFailures(p: String, c: CmpCells, b: CmpCells, enEs: Boolean): List<String> {
        val f = ArrayList<String>()
        if (p == "en") { if (c.fs > 2.0 || c.away > 0.02) f += "G1" } else if (c.fs > 3.0) f += "G1"
        val g2 = if (enEs) c.median <= 7 && c.never <= 0.05 else c.median <= 10 && c.never <= 0.10
        if (!g2 || c.median >= b.median) f += "G2"
        if (c.back20 < b.back20 - 0.02 || c.backMedian > b.backMedian) f += "G3"
        if (c.mixWrong > maxOf(b.mixWrong, 3.0) || c.sFlap > maxOf(b.sFlap, 3.0)) f += "G4"
        return f
    }

    private fun line(tag: String, c: CmpCells) =
        "%s FS %.2f away %.2f%% | median %d never %.1f%% | back20 %.1f%% backMedian %d | S-flap %.2f | mix-wrong %.2f right %.1f%% | nP %d nS %d runs %d backRuns %d"
            .format(tag, c.fs, 100 * c.away, c.median, 100 * c.never, 100 * c.back20, c.backMedian, c.sFlap, c.mixWrong, 100 * c.mixRight,
                c.nP, c.nS, c.runs, c.backRuns)

    @Test
    fun comparativeRule() {
        Assume.assumeTrue("opt-in: -PgeoFull=true", System.getProperty("geoFull") == "true")
        val half = System.getenv("AUTO_DETECT_EVAL_HALF")
        Assume.assumeTrue("set AUTO_DETECT_EVAL_HALF=dev|test|ood", half == "dev" || half == "test" || half == "ood")
        val out = StringBuilder()
        fun say(s: String) { println(s); out.appendLine(s) }
        val pairs = listOf("en" to "es", "en" to "de", "en" to "fr", "en" to "pt", "en" to "sv",
            "de" to "fr", "fr" to "es", "es" to "pt", "de" to "sv") +
            // The third registration's scope covers either primary (R1).
            (if (half == "ood") listOf("es" to "en", "de" to "en", "fr" to "en") else emptyList())
        val data = pairs.map { (p, s) -> PairData(p, s, half!!) }
        val s0 = 0.6f
        // The second registration (…-comparative-scoped.md): the excluded pairs run the baseline.
        val scoped = System.getenv("AUTO_DETECT_EVAL_SCOPED") == "1"
        fun ruleFor(d: PairData, rule: CmpRule): CmpRule? =
            if (!scoped || LanguageDetector.comparativeApplies(d.pair)) rule else null
        say("AUTO-DETECT COMPARATIVE  half=$half  scoped=$scoped  (pre-registered 2026-11-28)")
        val base = data.map { it.cells(null, s0) }
        for ((k, d) in data.withIndex()) say(line("  baseline ${d.p}+${d.s}:", base[k]))
        say("  baseline named failures: ${namedFailures(null)}")

        val candidates: List<CmpRule> = System.getenv("AUTO_DETECT_EVAL_CANDIDATE")?.let {
            val (d0, r0, n) = it.split(',').map(String::trim)
            listOf(CmpRule(d0.toFloat(), r0.toFloat(), n.toInt()))
        } ?: run {
            check(half == "dev") { "TEST runs one candidate: set AUTO_DETECT_EVAL_CANDIDATE=<D0>,<R0>,<N>" }
            val grid = ArrayList<CmpRule>()
            for (d0 in listOf(0.04f, 0.06f, 0.08f, 0.10f, 0.12f, 0.15f, 0.20f))
                for (r0 in listOf(1.0f, 1.25f, 1.5f, 2.0f))
                    for (n in listOf(5, 6, 7)) grid += CmpRule(d0, r0, n)
            grid
        }
        data class Scored(val rule: CmpRule, val cells: List<CmpCells>, val fails: List<String>)
        val scored = candidates.map { rule ->
            val cells = data.map { it.cells(ruleFor(it, rule), s0) }
            val fails = ArrayList<String>()
            for ((k, d) in data.withIndex()) {
                if (ruleFor(d, rule) == null) {
                    // E1: an excluded pair behaves as the baseline, cell for cell.
                    if (cells[k] != base[k]) fails += "E1 ${d.p}+${d.s}"
                    continue
                }
                if (half == "ood") {
                    val c = cells[k]
                    if (d.p != "en") {
                        // R1: the other primary; FS only, where there is enough text.
                        if (c.nP >= 4_000 && c.fs > 3.0) fails += "R1 ${d.p}+${d.s}"
                        continue
                    }
                    // Minimum sizes: a gated cell under its minimum fails its gate.
                    if (c.nP < 10_000) fails += "G1(min ${c.nP}) ${d.p}+${d.s}"
                    if (c.runs < 100) fails += "G2(min ${c.runs}) ${d.p}+${d.s}"
                    if (c.backRuns < 100) fails += "G3(min ${c.backRuns}) ${d.p}+${d.s}"
                    if (c.nS < 4_000) fails += "G4(min ${c.nS}) ${d.p}+${d.s}"
                }
                gateFailures(d.p, cells[k], base[k], d.p == "en" && d.s == "es").forEach { fails += "$it ${d.p}+${d.s}" }
            }
            fails += namedFailures(rule)
            say("  $rule: sumFS %.2f  en+es median %d  failures %d %s".format(
                cells.sumOf { it.fs }, cells[0].median, fails.size, fails.take(12)))
            Scored(rule, cells, fails)
        }
        val eligible = scored.filter { it.fails.isEmpty() }
        say("eligible: ${eligible.map { it.rule }}")
        val chosen = eligible.sortedWith(
            compareBy<Scored> { it.cells.sumOf { c -> c.fs } }.thenBy { it.cells[0].median }
                .thenByDescending { it.rule.minWords }.thenByDescending { it.rule.d0 }.thenByDescending { it.rule.r0 }
        ).firstOrNull()
        say("chosen: ${chosen?.rule ?: "none"}")
        // Full cells: the chosen one, or (none eligible) the candidates with the fewest failures.
        val shown = chosen?.let { listOf(it) } ?: scored.sortedBy { it.fails.size }.take(3)
        for (sc in shown) {
            say("cells of ${sc.rule} (failures: ${sc.fails}):")
            for ((k, d) in data.withIndex()) say(line("  ${d.p}+${d.s}:", sc.cells[k]))
            // G5: the slider's direction at every detection of the FS and reaction streams.
            val steps = (0..10).map { 0.40f + 0.05f * it }
            var violations = 0
            var detections = 0
            for (d in data.take(3)) {
                d.cells(ruleFor(d, sc.rule), s0) { r, n ->
                    detections++
                    var seenTrue = false
                    // From the highest step down: once confident, every lower step must be too.
                    for (st in steps.reversed()) {
                        val c = confident(sc.rule, r, n, st)
                        if (seenTrue && !c) violations++
                        if (c) seenTrue = true
                    }
                }
            }
            say("  G5: $violations violations in $detections detections (en+es, en+de, en+fr)")
            for (st in listOf(0.40f, 0.50f, 0.60f, 0.70f, 0.80f, 0.90f)) {
                val row = data.map { it.cells(ruleFor(it, sc.rule), st) }
                for ((k, d) in data.withIndex()) {
                    if (ruleFor(d, sc.rule) == null && row[k] != d.cells(null, st)) say("  E1 FAIL ${d.p}+${d.s} at s=$st")
                }
                say("  s=%.2f: ".format(st) + data.indices.joinToString("  ") {
                    "%s+%s FS %.2f med %d".format(data[it].p, data[it].s, row[it].fs, row[it].median)
                })
            }
        }
        System.getenv("AUTO_DETECT_EVAL_OUT")?.let { File(it).writeText(out.toString()) }
        assertWithMessage("measured something").that(scored).isNotEmpty()
    }

    private fun ok(b: Boolean) = if (b) "pass" else "FAIL"
}
