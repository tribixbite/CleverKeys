package tribixbite.cleverkeys

import android.app.LocaleConfig
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Per-app language (Android 13+, 2026-12-04): build.gradle's `androidResources.generateLocaleConfig`
 * writes android:localeConfig from the res/ locale folders, so CleverKeys appears under
 * Settings > System > Languages > App languages. Read back through the platform's own parser,
 * the list must be exactly English plus the translations the APK ships (`ext.shippedLocales`):
 * a missing entry hides a translation from the picker, an extra one (e.g. a library's locale
 * folders leaking into the generated file) offers a language the app does not speak.
 *
 * Adding a translation: add its folder and its code to `ext.shippedLocales` and to [shipped].
 * Debug builds also list the en-XA / ar-XB pseudolocales (`pseudoLocalesEnabled`, translation QA);
 * a release build must not.
 */
@RunWith(AndroidJUnit4::class)
class LocaleConfigTest {

    /** `ext.shippedLocales` in build.gradle, as BCP-47 tags, plus the unqualified en-US. */
    private val shipped = listOf(
        "en-US", "cs", "de", "es", "fa", "fil", "fr", "hu", "in", "it", "ja", "ko",
        "lv", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "vi", "zh-CN",
    )

    /** Java maps the legacy `in` to `id` (and back) depending on the API: compare canonical tags. */
    private fun canonical(tag: String): String = Locale.forLanguageTag(tag).toLanguageTag()

    @Test
    fun theAppLanguagePickerListsExactlyTheShippedTranslations() {
        assumeTrue("LocaleConfig is API 33+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = LocaleConfig(context)
        assertEquals("android:localeConfig must parse", LocaleConfig.STATUS_SUCCESS, config.status)

        val declared = config.supportedLocales!!
        val declaredTags = (0 until declared.size()).map { declared[it].toLanguageTag() }.toSortedSet()
        val expected = if (BuildConfig.DEBUG) shipped + listOf("en-XA", "ar-XB") else shipped
        assertEquals(
            "App languages offered by Android vs the translations the APK ships",
            expected.map(::canonical).toSortedSet(),
            declaredTags.map(::canonical).toSortedSet(),
        )
    }
}
