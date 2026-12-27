package tribixbite.cleverkeys

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.prefs.LayoutsPreference
import tribixbite.cleverkeys.theme.KeyboardLooks
import tribixbite.cleverkeys.theme.ThemeProvider

/**
 * A keyboard look's suggestion bar on the REAL [SuggestionBar] (2026-10-27, theme/LookBar.kt):
 * three equal slots in visual order with the best candidate (= the highlighted entry, what space
 * commits) in the centre, the typed word left of it (quoted on iOS-style), and a tap on any slot
 * commits that slot's own entry. Non-look themes keep the scrolling chips in ranking order.
 *
 * On request (`-e lookBarShowcase 1`) also renders the showcase (bar above each look's own layout,
 * light and dark) into the app's external files dir `oct27-bar/` for visual review (pulled with
 * ew-cli `--directories-to-pull`).
 */
@RunWith(AndroidJUnit4::class)
class LookSuggestionBarInstrumentedTest {

    private lateinit var context: Context

    private class NoopHandler : Config.IKeyEventHandler {
        override fun key_down(key: KeyValue?, isSwipe: Boolean) {}
        override fun key_up(key: KeyValue?, mods: Pointers.Modifiers, isKeyRepeat: Boolean) {}
        override fun mods_changed(mods: Pointers.Modifiers) {}
    }

    /** Bar state of typing "tomorr": space corrects to "tomorrow" (moved first, highlighted). */
    private val words = listOf("tomorrow", "tomorrows", "tomorrowland", Suggestion.ExactAdd("tomorr").wire)
    private val scores = listOf(900, 500, 300, 0)

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("cleverkeys_look_bar_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putBoolean("swipe_typing_enabled", false)
            // The keys Config reads (audit 2026-12-03 §2): the haptics master switch is
            // `vibration_enabled`, and side margins are per-orientation percentages behind
            // `margin_prefs_version` (without it the one-time dp→percent migration rewrites them).
            .putBoolean("vibration_enabled", false)
            .putInt("margin_prefs_version", 1)
            .putInt("margin_left_portrait", 0)
            .putInt("margin_right_portrait", 0)
            .putInt("margin_left_landscape", 0)
            .putInt("margin_right_landscape", 0)
            .commit()
        Config.initGlobalConfig(prefs, context.resources, NoopHandler(), null)
        ComposeKeyData.initialize(context)
    }

    /** Tab S6 Lite, 2026-12-27: from font size 1.5 the bar's padding cut the letters' descenders. */
    @Test
    fun suggestionTextFitsTheStripUpToTheLargestFontSize() {
        for (scale in listOf(1f, 1.5f, 2f)) InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val config = android.content.res.Configuration(context.resources.configuration).apply { fontScale = scale }
            val scaled = android.view.ContextThemeWrapper(context, R.style.CleverKeysDark)
                .apply { applyOverrideConfiguration(config) }
            val bar = SuggestionBar(scaled)
            val strip = HorizontalScrollView(scaled).apply { isFillViewport = true; addView(bar) }
            bar.setSuggestionsWithScores(listOf("happy", "gypsy"), listOf(900, 500))
            val height = SuggestionBarPane.stripHeightPx(scaled)
            strip.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            strip.layout(0, 0, 1200, height)
            val word = bar.getChildAt(0) as TextView
            val baseline = word.top + word.baseline
            val descent = word.paint.fontMetrics.descent
            assertTrue(
                "font size $scale: descenders end at ${baseline + descent} of $height px",
                baseline + descent <= height && word.bottom >= baseline + descent,
            )
        }
    }

    /** Scores reach the bar with every update, but show only when asked for, and then fit the strip. */
    @Test
    fun scoresShowOnlyWhenAskedForAndFitTheStrip() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (show in listOf(false, true)) {
                val bar = SuggestionBar(android.view.ContextThemeWrapper(context, R.style.CleverKeysDark))
                if (show) bar.setShowScores(true)
                val strip = HorizontalScrollView(context).apply { isFillViewport = true; addView(bar) }
                bar.setSuggestionsWithScores(listOf("then", "than"), listOf(1000, 920))
                val height = SuggestionBarPane.stripHeightPx(context)
                strip.measure(
                    View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                strip.layout(0, 0, 1200, height)
                val word = bar.getChildAt(0) as TextView
                assertEquals(if (show) "then\n1000" else "then", word.text.toString())
                assertTrue(
                    "${word.layout.height} px of text in ${word.height} px",
                    word.layout.height <= word.height,
                )
            }
        }
    }

    private fun lookTheme(id: String, light: Boolean): Theme =
        ThemeProvider.getInstance(context).lookTheme(KeyboardLooks.byId(id)!!, light)

    /** A bar inside a fill-viewport HorizontalScrollView, as KeyboardComponentGraph builds it. */
    private fun barIn(theme: Theme, widthPx: Int): Pair<HorizontalScrollView, SuggestionBar> {
        val bar = SuggestionBar(context, theme)
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(bar, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        }
        layout(scroll, widthPx, dp(40))
        return scroll to bar
    }

    /**
     * The bar widths, in dp (audit 2026-12-03 §3.3): a fixed 1080/1008 px bar is 1080 dp wide on
     * an mdpi emulator, where a 16 sp word fits a third of it and nothing shrinks, while on a 3x
     * phone the same pixels are 360 dp. Every density now lays the bar out at a phone's width.
     */
    private val barWidth get() = dp(360)
    private val narrowBarWidth get() = dp(336)

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private fun layout(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        // A second pass: the bar sizes its slots to the scroll view's laid-out width.
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    /** The visible suggestion TextViews, left to right. */
    private fun slots(bar: SuggestionBar): List<TextView> =
        (0 until bar.childCount).map { bar.getChildAt(it) }.filterIsInstance<TextView>()

    @Test
    fun iosStyleCentresTheCommitQuotesTheTypedWordAndEverySlotCommitsItsOwnEntry() {
        val committed = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val (scroll, bar) = barIn(lookTheme(KeyboardLooks.IOS, light = true), barWidth)
            bar.setOnSuggestionSelectedListener { committed += it }
            bar.setSuggestionsWithScores(words, scores, null, 0, "tomorr")
            layout(scroll, barWidth, dp(40))
            val visible = slots(bar)
            assertEquals(listOf("“tomorr”", "tomorrow", "tomorrows"), visible.map { it.text.toString() })
            assertEquals("the data keeps ranking order", words, bar.getCurrentSuggestions())
            val widths = visible.map { it.width }
            assertTrue("three equal slots across the bar: $widths", widths.all { kotlin.math.abs(it - widths[0]) <= 2 } && widths.sum() > barWidth * 0.9)
            assertEquals(android.graphics.Typeface.BOLD, visible[1].typeface.style and android.graphics.Typeface.BOLD)
            visible.forEach { it.performClick() }
        }
        assertEquals("left = the tap-to-add entry, centre = what space commits, right = the next",
            listOf(Suggestion.ExactAdd("tomorr").wire, "tomorrow", "tomorrows"), committed)
    }

    @Test
    fun gboardStyleShowsTheTypedWordUnquotedAndANullHighlightStillCentresTheTop() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val (scroll, bar) = barIn(lookTheme(KeyboardLooks.GBOARD, light = false), barWidth)
            bar.setSuggestionsWithScores(listOf("hello", "help", "helmet"), listOf(3, 2, 1), null, null, "hel")
            layout(scroll, barWidth, dp(40))
            assertEquals(listOf("help", "hello", "helmet"), slots(bar).map { it.text.toString() })
            assertTrue("nothing highlighted: space keeps 'hel'", slots(bar).none { it.typeface?.isBold == true })
            bar.setSuggestionsWithScores(words, scores, null, 0, "tomorr")
            layout(scroll, barWidth, dp(40))
            // The real Gboard shows an unknown typed word plain (Pixel 2026-10-27): no "+", no italic.
            assertEquals(listOf("tomorr", "tomorrow", "tomorrows"), slots(bar).map { it.text.toString() })
            assertTrue("the typed slot is not italic", slots(bar)[0].typeface?.isItalic != true)
            assertEquals("the pending correction is bold", true, slots(bar)[1].typeface?.isBold)
            // Next-word predictions: space commits none of them, so nothing is bold (real Gboard).
            val nextWord = listOf("morning", "afternoon", "I")
            bar.setSuggestionsWithScores(nextWord, listOf(3, 2, 1), nextWord.map { SuggestionMeta(SuggestionOrigin.NEXT_WORD) })
            layout(scroll, barWidth, dp(40))
            assertEquals(listOf("afternoon", "morning", "I"), slots(bar).map { it.text.toString() })
            assertTrue("next-word: nothing bold", slots(bar).none { it.typeface?.isBold == true })
        }
    }

    /** Long words: shrink, then elide the middle so the endings still tell the slots apart. */
    @Test
    fun longWordsShrinkAndKeepTheirEndings() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val (scroll, bar) = barIn(lookTheme(KeyboardLooks.GBOARD, light = true), narrowBarWidth)
            val long = listOf("uncharacteristically", "uncharacteristic", "uncharacteristical")
            bar.setSuggestionsWithScores(long, listOf(3, 2, 1), null, 0, "uncharacteristical")
            layout(scroll, narrowBarWidth, dp(40))
            val visible = slots(bar)
            assertTrue(visible.all { it.ellipsize == android.text.TextUtils.TruncateAt.MIDDLE })
            val base = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, context.resources.displayMetrics)
            assertTrue("a long word is drawn smaller: ${visible.map { it.textSize }}", visible.any { it.textSize < base })
            // Back on a plain theme the pooled views return to the chip size.
            val plain = ThemeProvider.getInstance(context).getTheme("cleverkeysdark")
            val (scroll2, bar2) = barIn(plain, narrowBarWidth)
            bar2.setSuggestionsWithScores(long, listOf(3, 2, 1), null, 0, null)
            layout(scroll2, narrowBarWidth, dp(40))
            assertTrue(slots(bar2).all { kotlin.math.abs(it.textSize - base) < 0.5f && it.ellipsize == null })
        }
    }

    @Test
    fun swiftKeyStyleAlwaysInksTheCentreAndDimsTheSides() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val theme = lookTheme(KeyboardLooks.SWIFTKEY, light = false)
            val (scroll, bar) = barIn(theme, barWidth)
            bar.setSuggestionsWithScores(words, scores, null, 0, "tomorr")
            layout(scroll, barWidth, dp(40))
            val visible = slots(bar)
            assertEquals(listOf("tomorr", "tomorrow", "tomorrows"), visible.map { it.text.toString() })
            assertTrue("nothing bold", visible.none { it.typeface?.isBold == true })
            assertEquals(theme.suggestionTextColor, visible[1].currentTextColor)
            val side = tribixbite.cleverkeys.theme.LookBarArrangement.sideColor(theme.suggestionTextColor, theme.suggestionBackgroundColor)
            assertEquals(side, visible[0].currentTextColor)
            assertEquals(side, visible[2].currentTextColor)
        }
    }

    @Test
    fun promptsAndNonLookThemesKeepTheScrollingChips() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val (scroll, bar) = barIn(lookTheme(KeyboardLooks.SAMSUNG, light = true), barWidth)
            val offer = listOf(Suggestion.PreferSwipeWord("wet").wire, Suggestion.DeclineSwipePreference("wet").wire)
            bar.setSuggestionsWithScores(offer, null)
            layout(scroll, barWidth, dp(40))
            assertEquals(2, slots(bar).size)
            assertTrue(slots(bar)[0].text.toString().contains("wet"))

            val plain = ThemeProvider.getInstance(context).getTheme("cleverkeysdark")
            val (scroll2, bar2) = barIn(plain, barWidth)
            bar2.setSuggestionsWithScores(words, scores, null, 0, "tomorr")
            layout(scroll2, barWidth, dp(40))
            assertEquals("ranking order, all entries", listOf("tomorrow", "tomorrows", "tomorrowland", "+tomorr"),
                slots(bar2).map { it.text.toString() })
        }
    }

    /**
     * The plain (non-look) bar emphasises only what space commits. Space types none of the
     * next-word predictions, so none is drawn highlighted (todo 25; the look bar already did this).
     */
    @Test
    fun plainBarHighlightsNoNextWordPrediction() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val plain = ThemeProvider.getInstance(context).getTheme("cleverkeysdark")
            val (scroll, bar) = barIn(plain, barWidth)
            val nextWord = listOf("morning", "afternoon", "I")
            bar.setSuggestionsWithScores(nextWord, listOf(3, 2, 1), nextWord.map { SuggestionMeta(SuggestionOrigin.NEXT_WORD) })
            layout(scroll, barWidth, dp(40))
            assertEquals(listOf("morning", "afternoon", "I"), slots(bar).map { it.text.toString() })
            assertTrue("next-word: nothing bold", slots(bar).none { it.typeface?.isBold == true })
            // A typed word's correction is still the highlighted commit.
            bar.setSuggestionsWithScores(words, scores, null, 0, "tomorr")
            layout(scroll, barWidth, dp(40))
            assertEquals("the commit is bold", true, slots(bar)[0].typeface?.isBold)
        }
    }

    /**
     * Showcase PNGs: each look's bar over its own familiar-style layout, light and dark. An
     * artifact generator for visual review, not a check (the cases above assert the slots), so it
     * runs only on request: `-e lookBarShowcase 1` (audit 2026-12-03 §1).
     */
    @Test
    fun rendersTheShowcase() {
        val requested = InstrumentationRegistry.getArguments().getString("lookBarShowcase") == "1"
        if (!requested) android.util.Log.i("LookSuggestionBarTest", "SKIPPED: rendersTheShowcase runs only with -e lookBarShowcase 1")
        org.junit.Assume.assumeTrue("artifact generator: pass -e lookBarShowcase 1", requested)
        val out = File(context.getExternalFilesDir(null), "oct27-bar").apply { mkdirs() }
        val looks = listOf(
            Triple(KeyboardLooks.GBOARD, "latn_qwerty_us_gboard_style", "gboard"),
            Triple(KeyboardLooks.SWIFTKEY, "latn_qwerty_us_swiftkey_style", "swiftkey"),
            Triple(KeyboardLooks.IOS, "latn_qwerty_us_ios_style", "ios"),
            Triple(KeyboardLooks.SAMSUNG, "latn_qwerty_us_samsung_style", "samsung"),
        )
        val width = dp(360)
        for ((id, layoutName, name) in looks) for (light in listOf(true, false)) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val theme = lookTheme(id, light)
                val (scroll, bar) = barIn(theme, width)
                bar.setSuggestionsWithScores(words, scores, null, 0, "tomorr")
                val keyboard = Keyboard2View(context).apply { enterThemePreviewMode() }
                val layout = LayoutsPreference.layoutOfString(context.resources, layoutName)
                assertNotNull(layoutName, layout)
                keyboard.setKeyboard(layout!!)
                keyboard.applyPreviewTheme(theme, theme.swipeTrailColor)
                val stage = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(theme.colorKeyboardBackground.takeIf { it != 0 } ?: Color.BLACK)
                    (scroll.parent as? android.view.ViewGroup)?.removeView(scroll)
                    addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)))
                    addView(keyboard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                }
                for (pass in 0..1) {
                    stage.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
                    stage.layout(0, 0, stage.measuredWidth, stage.measuredHeight)
                }
                assertEquals("$name: three slots", 3, slots(bar).size)
                val bmp = Bitmap.createBitmap(stage.measuredWidth, stage.measuredHeight, Bitmap.Config.ARGB_8888)
                stage.draw(Canvas(bmp))
                FileOutputStream(File(out, "$name-${if (light) "light" else "dark"}.png")).use {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
