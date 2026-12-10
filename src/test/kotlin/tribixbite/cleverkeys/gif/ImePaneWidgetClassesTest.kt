package tribixbite.cleverkeys.gif

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * No view the keyboard builds for its GIF or emoji pane is an `androidx.appcompat` widget.
 *
 * The IME's theme is never a Theme.AppCompat, so an AppCompat widget logs "… is an AppCompat
 * widget that can only be used with a Theme.AppCompat theme" from its constructor, once per
 * instance. The emoji cells and tabs did (~149 lines a session, fixed 2026-11-18); the GIF
 * category tabs (`GifGroupButtonsBar.GifGroupButton`, an `AppCompatButton`) still did on every
 * GIF panel open (Pixel 8 Pro pass 2026-12-09).
 *
 * Checked on the compiled classes' superclass chains, loaded without initialising (mock tier:
 * android.jar resolves the platform supertypes). Every View subclass compiled from `gif/` and
 * `emoji/` is examined, so a future AppCompat cell or tab in either pane fails here too; the
 * instrumented `EmojiPaneRuntimeThemeTest` counts the actual log lines on a device.
 */
class ImePaneWidgetClassesTest {

    private val viewClass = Class.forName("android.view.View")

    private fun superChain(cls: Class<*>): List<String> =
        generateSequence(cls) { it.superclass }.map { it.name }.toList()

    /**
     * The classes compiled into the directory holding [anchor]'s class file whose simple binary
     * name starts with [prefix].
     */
    private fun classesBeside(anchor: Class<*>, prefix: String = ""): List<Class<*>> {
        val root = File(anchor.protectionDomain.codeSource.location.toURI())
        val relDir = anchor.name.substringBeforeLast('.').replace('.', File.separatorChar)
        val dir = File(root, relDir)
        val loader = anchor.classLoader
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".class") && f.name.startsWith(prefix) }.orEmpty()
        return files.map { f ->
            Class.forName(anchor.name.substringBeforeLast('.') + "." + f.name.removeSuffix(".class"), false, loader)
        }
    }

    @Test
    fun theGifCategoryTabIsAPlatformButton() {
        val chain = superChain(GifGroupButtonsBar.GifGroupButton::class.java)
        assertWithMessage("GifGroupButton's supertypes").that(chain).contains("android.widget.Button")
        assertWithMessage("GifGroupButton's supertypes").that(chain.filter { it.startsWith("androidx.appcompat.") })
            .isEmpty()
    }

    @Test
    fun noViewInTheGifOrEmojiPaneIsAnAppCompatWidget() {
        // `emoji/` files declare package tribixbite.cleverkeys (directory-only grouping), so the
        // emoji views are the root package's `Emoji*` classes. The rest of the root package
        // holds Settings activities and dialogs, whose themes are AppCompat; they are not swept.
        val candidates = classesBeside(GifGroupButtonsBar::class.java) +
            classesBeside(Class.forName("tribixbite.cleverkeys.EmojiGridView"), prefix = "Emoji")
        val views = candidates.filter { viewClass.isAssignableFrom(it) }
        // The sweep must actually see the panes' views, or an empty list would pass.
        assertThat(views.map { it.name }).containsAtLeast(
            "tribixbite.cleverkeys.gif.GifGroupButtonsBar",
            "tribixbite.cleverkeys.gif.GifGroupButtonsBar\$GifGroupButton",
            "tribixbite.cleverkeys.EmojiGridView",
        )
        val appCompat = views.filter { v -> superChain(v).any { it.startsWith("androidx.appcompat.") } }
        assertWithMessage("views built in the IME's (non-AppCompat) theme").that(appCompat.map { it.name }).isEmpty()
    }
}
