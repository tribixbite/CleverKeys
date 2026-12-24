package tribixbite.cleverkeys.ui.settings.io

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.Test
import tribixbite.cleverkeys.testsupport.UncaughtErrorRecorder

/**
 * Review 2026-11-14 (low): a voice-pack import ran in the Settings activity's lifecycleScope with
 * its status in activity fields, so a rotation during an import lost "Importing…", the result
 * and the microphone request that follows a successful import. [VoicePackImportTracker] holds
 * the import for the process; an activity created after the rotation reads the same state.
 */
class VoicePackImportTrackerTest {

    private fun tracker() = VoicePackImportTracker(Dispatchers.Default)

    /** The Settings activity a test leaves (an owner of the tracker, see [ImportTracker.attach]). */
    private val settings = Any()

    @Test
    fun anImportStartedByOneActivityIsSeenByTheNextOne() = runBlocking {
        val tracker = tracker()
        val gate = CompletableDeferred<Unit>()
        tracker.start("Importing…") {
            gate.await()
            VoiceImportStatus.Ok("Imported Moonshine") to true
        }
        // The first activity is destroyed here (rotation); the new one reads the tracker.
        assertThat(tracker.state.value.inProgress).isTrue()
        assertThat(tracker.state.value.status).isEqualTo(VoiceImportStatus.Ok("Importing…"))

        gate.complete(Unit)
        val done = withTimeout(5_000) { tracker.state.first { !it.inProgress } }
        assertThat(done.status).isEqualTo(VoiceImportStatus.Ok("Imported Moonshine"))
        assertThat(done.micRequestPending).isTrue()
    }

    @Test
    fun theMicrophoneRequestIsHandedOutOnce() = runBlocking {
        val tracker = tracker()
        tracker.start("Importing…") { VoiceImportStatus.Ok("ok") to true }
        withTimeout(5_000) { tracker.state.first { !it.inProgress } }

        assertThat(tracker.consumeMicRequest()).isTrue()
        assertThat(tracker.consumeMicRequest()).isFalse()
    }

    @Test
    fun aFailedImportAsksForNothing() = runBlocking {
        val tracker = tracker()
        tracker.start("Importing…") { VoiceImportStatus.Failed("Import failed: bad pack") to false }
        val done = withTimeout(5_000) { tracker.state.first { !it.inProgress } }

        assertThat(done.status).isEqualTo(VoiceImportStatus.Failed("Import failed: bad pack"))
        assertThat(tracker.consumeMicRequest()).isFalse()
    }

    @Test
    fun aSecondStartWhileImportingIsIgnored() = runBlocking {
        val tracker = tracker()
        val gate = CompletableDeferred<Unit>()
        assertThat(tracker.start("Importing…") { gate.await(); VoiceImportStatus.Ok("first") to true }).isTrue()
        assertThat(tracker.start("Importing…") { VoiceImportStatus.Ok("second") to true }).isFalse()

        gate.complete(Unit)
        val done = withTimeout(5_000) { tracker.state.first { !it.inProgress } }
        assertThat(done.status).isEqualTo(VoiceImportStatus.Ok("first"))
    }

    @Test
    fun anErrorEscapingTheImportStillReleasesTheButton() = UncaughtErrorRecorder().use { recorder ->
        runBlocking {
            val tracker = tracker()
            val error = StackOverflowError("simulated")
            tracker.start("Importing…") { throw error }
            val done = withTimeout(5_000) { tracker.state.first { !it.inProgress } }
            assertThat(done.status).isNull()
            // The tracker releases the button but does not swallow the Error.
            assertWithMessage("the Error reaches the uncaught-exception handler").that(recorder.awaitEscaped(error)).isTrue()
        }
    }

    @Test
    fun clearingTheStatusKeepsARunningImport() = runBlocking {
        val tracker = tracker()
        val gate = CompletableDeferred<Unit>()
        tracker.start("Importing…") { gate.await(); VoiceImportStatus.Ok("ok") to true }
        tracker.clearStatus()
        assertThat(tracker.state.value.status).isEqualTo(VoiceImportStatus.Ok("Importing…"))
        gate.complete(Unit)
        withTimeout(5_000) { tracker.state.first { !it.inProgress } }
        tracker.clearStatus()
        assertThat(tracker.state.value.status).isNull()
    }

    /**
     * Follow-up review 2026-11-15: leaving Settings for good kept an unmade microphone request
     * (and a running import's result) for the next visit, maybe days later.
     */
    @Test
    fun leavingSettingsDropsAFinishedImportsMessageAndRequest() = runBlocking {
        val tracker = tracker()
        tracker.start("Importing…") { VoiceImportStatus.Ok("ok") to true }
        withTimeout(5_000) { tracker.state.first { !it.inProgress } }

        tracker.detach(settings, finishing = true)

        assertThat(tracker.state.value.status).isNull()
        assertThat(tracker.consumeMicRequest()).isFalse()
    }

    @Test
    fun anImportRunningWhenSettingsIsLeftEndsSilently() = runBlocking {
        val tracker = tracker()
        val gate = CompletableDeferred<Unit>()
        tracker.start("Importing…") { gate.await(); VoiceImportStatus.Ok("ok") to true }
        tracker.detach(settings, finishing = true)
        gate.complete(Unit)
        val done = withTimeout(5_000) { tracker.state.first { !it.inProgress } }

        assertThat(done.status).isNull()
        assertThat(tracker.consumeMicRequest()).isFalse()
    }

    @Test
    fun comingBackDuringTheImportWantsItsResultAgain() = runBlocking {
        val tracker = tracker()
        val gate = CompletableDeferred<Unit>()
        tracker.start("Importing…") { gate.await(); VoiceImportStatus.Ok("ok") to true }
        tracker.detach(settings, finishing = true)
        tracker.attach(Any())  // Settings opened again before the import ended
        gate.complete(Unit)
        val done = withTimeout(5_000) { tracker.state.first { !it.inProgress } }

        assertThat(done.status).isEqualTo(VoiceImportStatus.Ok("ok"))
        assertThat(tracker.consumeMicRequest()).isTrue()
    }

    /**
     * Pre-tag review 2026-11-25 §4: a Settings opened again while the old one is still being
     * destroyed (a finishing activity's onDestroy can run after the next one's onCreate) marked
     * the import abandoned AFTER the new activity attached, so the new one never saw the result.
     */
    @Test
    fun aSettingsOpenedBeforeTheOldOneIsDestroyedKeepsTheResult() = runBlocking {
        val tracker = tracker()
        val gate = CompletableDeferred<Unit>()
        val old = Any()
        tracker.attach(old)
        tracker.start("Importing…") { gate.await(); VoiceImportStatus.Ok("ok") to true }
        tracker.attach(Any())  // the new Settings is created…
        tracker.detach(old, finishing = true)  // …then the old, finished one is destroyed
        gate.complete(Unit)
        val done = withTimeout(5_000) { tracker.state.first { !it.inProgress } }

        assertThat(done.status).isEqualTo(VoiceImportStatus.Ok("ok"))
        assertThat(tracker.consumeMicRequest()).isTrue()
    }

    /**
     * L-24: a pack removal is an operation like an import (neither runs beside the other), shows
     * no message, and is counted when it ends, a failed one included, so Settings reads the list again.
     */
    @Test
    fun aRemovalIsRefusedBesideAnImportAndCountedWhenItEnds() = runBlocking {
        val tracker = tracker()
        val gate = CompletableDeferred<Unit>()
        tracker.start("Importing…") { gate.await(); VoiceImportStatus.Ok("ok") to false }
        assertThat(tracker.startRemoval { throw AssertionError("ran beside an import") }).isFalse()
        gate.complete(Unit)
        withTimeout(5_000) { tracker.state.first { !it.inProgress } }
        assertThat(tracker.removals.value).isEqualTo(0)

        val removing = CompletableDeferred<Unit>()
        assertThat(tracker.startRemoval { removing.await() }).isTrue()
        assertThat(tracker.state.value.inProgress).isTrue()
        assertThat(tracker.state.value.status).isNull()
        assertThat(tracker.start("Importing…") { VoiceImportStatus.Ok("no") to true }).isFalse()
        removing.complete(Unit)
        withTimeout(5_000) { tracker.removals.first { it == 1 } }
        withTimeout(5_000) { tracker.state.first { !it.inProgress } }
        assertThat(tracker.consumeMicRequest()).isFalse()
    }
}
