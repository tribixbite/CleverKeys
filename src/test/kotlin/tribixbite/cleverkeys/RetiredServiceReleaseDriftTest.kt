package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Source scan (a service lifecycle cannot be driven on the JVM) of the retired-service release in
 * `CleverKeysService` (2026-12-11, memory plan B9; behaviour in [RetiredServiceReleaseTest]):
 * `onDestroy` marks the service destroyed, empties its contraction maps and takes its views apart,
 * and every callback that touches views returns early on a destroyed service, so releasing them
 * cannot turn a late callback into a crash.
 */
class RetiredServiceReleaseDriftTest {

    private val service = SourceScan.read("src/main/kotlin/tribixbite/cleverkeys/CleverKeysService.kt")

    @Test
    fun onDestroyMarksTheServiceAndReleasesWhatARetiredServiceWouldHold() {
        val onDestroy = SourceScan.functionBody(service, "override fun onDestroy")
        assertWithMessage("onDestroy marks the service destroyed before anything else can run")
            .that(onDestroy.substringBefore("releasePreferenceListeners()")).contains("_destroyed = true")
        assertWithMessage("onDestroy empties the contraction maps (0.50 MiB of a retired service)")
            .that(onDestroy).contains("_contractionManager.release()")
        assertWithMessage("onDestroy takes the views apart, after the managers are shut down")
            .that(onDestroy.substringAfter("CleanupHandler.create(")).contains("releaseRetiredViews()")

        val release = SourceScan.functionBody(service, "private fun releaseRetiredViews")
        assertWithMessage("posted work of this service is dropped").that(release).contains("_handler.removeCallbacksAndMessages(null)")
        assertWithMessage("the views are detached through RetiredViews").that(release).contains("RetiredViews.detach(")
        for (field in listOf("_shownInputView", "_inputViewContainer", "_contentPaneContainer", "_topPane", "_scrollView",
            "_emojiPane", "_suggestionBar", "_receiver", "_emojiSearchManager", "_windowRefitDecor")) {
            assertWithMessage("releaseRetiredViews clears $field").that(release).contains("$field = null")
        }
    }

    @Test
    fun everyViewTouchingCallbackReturnsEarlyOnADestroyedService() {
        for (signature in listOf(
            "override fun onStartInputView", "override fun onWindowShown", "override fun onWindowHidden",
            "override fun onFinishInputView", "override fun onConfigurationChanged", "override fun onUpdateSelection",
            "override fun onThemeChanged", "override fun onConfigChanged",
        )) {
            val body = SourceScan.functionBody(service, signature)
            // The guard is among the first statements: within the first 6 lines of the body.
            val head = body.lines().take(8).joinToString("\n")
            assertWithMessage("$signature checks _destroyed first").that(head).contains("if (_destroyed)")
        }
    }
}
