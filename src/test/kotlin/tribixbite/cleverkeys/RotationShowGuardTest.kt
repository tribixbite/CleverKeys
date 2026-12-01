package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.RotationShowGuard.Check

/**
 * [RotationShowGuard]: the keyboard that was on screen before a rotation is asked back when the
 * app's relaunch hides it (Pixel 8 Pro, Google app: hidden 8 of 8 rotations, 2026-11-19), and
 * never otherwise: not after the user's own hide, not in another app, not over a window without
 * an editor, not after the window closes. Pure tier.
 */
class RotationShowGuardTest {

    private val search = EditorRef("com.google.android.googlequicksearchbox", fieldId = 2131435733, typeNull = false)
    private val fallback = EditorRef("com.google.android.googlequicksearchbox", fieldId = -1, typeNull = true)
    private val terminal = EditorRef("com.termux", fieldId = 7, typeNull = true)
    private val other = EditorRef("com.example.other", fieldId = 3, typeNull = false)

    private fun armed(editor: EditorRef = search) =
        RotationShowGuard().apply { onOrientationChanged(windowVisible = true, editor = editor, nowMs = 0) }

    @Test
    fun aHideRightAfterTheRotationIsUndoneOnceTheAppsEditorIsBound() {
        val guard = armed()
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 150)).isTrue()
        assertWithMessage("the relaunched window has not started input yet")
            .that(guard.check(200, windowVisible = false, current = null)).isEqualTo(Check.WAIT)
        guard.onStartInput(search.packageName, restarting = false)
        assertThat(guard.check(300, windowVisible = false, current = search)).isEqualTo(Check.REQUEST_SHOW)
        assertWithMessage("shown: the loop ends")
            .that(guard.check(600, windowVisible = true, current = search)).isEqualTo(Check.DONE)
    }

    @Test
    fun aRotationWithTheKeyboardHiddenNeverBringsItUp() {
        val guard = RotationShowGuard()
        guard.onOrientationChanged(windowVisible = false, editor = search, nowMs = 0)
        assertThat(guard.isArmed).isFalse()
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 100)).isFalse()
        assertThat(guard.check(200, windowVisible = false, current = search)).isEqualTo(Check.DONE)
    }

    @Test
    fun aRotationWithNoEditorBoundArmsNothing() {
        val guard = RotationShowGuard()
        guard.onOrientationChanged(windowVisible = true, editor = null, nowMs = 0)
        assertThat(guard.isArmed).isFalse()
    }

    @Test
    fun theUsersOwnHideStandsAndDisarms() {
        val guard = armed()
        assertThat(guard.onWindowHidden(byUser = true, nowMs = 300)).isFalse()
        assertThat(guard.isArmed).isFalse()
        assertThat(guard.check(400, windowVisible = false, current = search)).isEqualTo(Check.DONE)
    }

    @Test
    fun aHideAfterTheWindowIsNotTheRotations() {
        val guard = armed()
        assertThat(guard.onWindowHidden(byUser = false, nowMs = RotationShowGuard.WINDOW_MS + 1)).isFalse()
        assertThat(guard.isArmed).isFalse()
    }

    @Test
    fun theLoopGivesUpAtTheDeadlineWhileNoEditorComes() {
        val guard = armed()
        guard.onWindowHidden(byUser = false, nowMs = 100)
        assertThat(guard.check(500, windowVisible = false, current = null)).isEqualTo(Check.WAIT)
        assertThat(guard.check(RotationShowGuard.WINDOW_MS + 1, windowVisible = false, current = null))
            .isEqualTo(Check.DONE)
        assertThat(guard.isArmed).isFalse()
    }

    @Test
    fun inputInAnotherAppCancels() {
        val guard = armed()
        guard.onWindowHidden(byUser = false, nowMs = 100)
        assertThat(guard.check(200, windowVisible = false, current = other)).isEqualTo(Check.DONE)
        assertThat(guard.isArmed).isFalse()
    }

    @Test
    fun theFallbackConnectionOfAWindowWithoutAnEditorIsNotShownOver() {
        // Discord on the Pixel returns to its channel list in portrait: no editor, only the
        // platform's TYPE_NULL fallback of the same package.
        val guard = armed()
        guard.onWindowHidden(byUser = false, nowMs = 100)
        assertThat(guard.check(200, windowVisible = false, current = fallback)).isEqualTo(Check.WAIT)
        assertThat(guard.check(RotationShowGuard.WINDOW_MS + 1, windowVisible = false, current = fallback))
            .isEqualTo(Check.DONE)
    }

    @Test
    fun aTerminalIsATypeNullEditorAndIsRestored() {
        val guard = armed(terminal)
        guard.onWindowHidden(byUser = false, nowMs = 100)
        guard.onStartInput(terminal.packageName, restarting = false)
        assertThat(guard.check(200, windowVisible = false, current = terminal)).isEqualTo(Check.REQUEST_SHOW)
    }

    @Test
    fun atMostTwoRequestsPerRotationSoTheAppsThirdHideStands() {
        val guard = armed()
        guard.onStartInput(search.packageName, restarting = false)
        var requests = 0
        var t = 100L
        repeat(3) {
            if (guard.onWindowHidden(byUser = false, nowMs = t)) {
                while (true) {
                    t += 50
                    when (guard.check(t, windowVisible = false, current = search)) {
                        Check.REQUEST_SHOW -> { requests++; break }
                        Check.WAIT -> continue
                        Check.DONE -> break
                    }
                }
                // The request landed; the app hides it again.
                guard.check(t + 10, windowVisible = true, current = search)
            }
            t += 100
        }
        assertThat(requests).isEqualTo(RotationShowGuard.MAX_RESTORES)
    }

    @Test
    fun anAppThatKeepsItsWindowKeepsItsOwnHide() {
        // Discord on the Pixel 8 Pro: no new input on rotation, its own hide(ime()); in portrait
        // its channel list covers the still-focused chat box. Only the IME's own reset
        // (restarting) and a restartInput arrive.
        val guard = armed(EditorRef("com.discord", fieldId = 2131362051, typeNull = false))
        guard.onStartInput("com.discord", restarting = true)
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 400)).isTrue()
        val chat = EditorRef("com.discord", fieldId = 2131362051, typeNull = false)
        var t = 500L
        while (t <= RotationShowGuard.WINDOW_MS) {
            assertWithMessage("at $t ms").that(guard.check(t, windowVisible = false, current = chat))
                .isEqualTo(Check.WAIT)
            t += RotationShowGuard.RETRY_INTERVAL_MS
        }
        assertThat(guard.check(t, windowVisible = false, current = chat)).isEqualTo(Check.DONE)
    }

    @Test
    fun aFreshStartInAnotherAppCancels() {
        val guard = armed()
        guard.onStartInput("com.example.other", restarting = false)
        assertThat(guard.isArmed).isFalse()
    }

    @Test
    fun aHardwareKeyDisarms() {
        val guard = armed()
        guard.onUserInput(RotationShowGuard.UserInput.HARDWARE_KEY)
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 100)).isFalse()
    }

    /**
     * Typing on the keys while the phone rotates (the common accidental rotation) is NOT a
     * reason to let the relaunched app keep the keyboard hidden: that is the Google app's 0/8
     * this guard exists for. Pre-tag follow-up 2026-11-25: S3 made every key touch disarm it.
     */
    @Test
    fun typingWhileRotatingStillGetsTheKeyboardBack() {
        val guard = armed()
        repeat(5) { guard.onUserInput(RotationShowGuard.UserInput.KEY_TOUCH) }
        assertWithMessage("key touches leave the guard armed").that(guard.isArmed).isTrue()
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 150)).isTrue()
        guard.onStartInput(search.packageName, restarting = false)
        guard.onUserInput(RotationShowGuard.UserInput.KEY_TOUCH)
        assertThat(guard.check(300, windowVisible = false, current = search)).isEqualTo(Check.REQUEST_SHOW)
    }

    /**
     * Typing and SUBMITTING (Enter, the action key) inside the window: an app that hides the
     * keyboard then (a search showing its results) keeps its hide (S3's original case).
     */
    @Test
    fun typingAndSubmittingDisarms() {
        val guard = armed()
        guard.onUserInput(RotationShowGuard.UserInput.KEY_TOUCH)
        guard.onUserInput(RotationShowGuard.UserInput.SUBMIT)
        assertThat(guard.isArmed).isFalse()
        guard.onStartInput(search.packageName, restarting = false)
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 400)).isFalse()
        assertThat(guard.check(500, windowVisible = false, current = search)).isEqualTo(Check.DONE)
    }

    @Test
    fun aSubmitAfterTheLoopStartedStopsIt() {
        val guard = armed()
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 150)).isTrue()
        guard.onUserInput(RotationShowGuard.UserInput.SUBMIT)
        guard.onStartInput(search.packageName, restarting = false)
        assertThat(guard.check(300, windowVisible = false, current = search)).isEqualTo(Check.DONE)
    }

    @Test
    fun anAppThatKeepsItsWindowHasItsHideUndoneWhenAPaneWasOpen() {
        // Discord at the S25U's 1080x2340 / 420 dpi (Pixel, 2026-11-20): with a pane open the
        // keyboard was taller than the landscape screen at the rotation, and Discord hid it over
        // its chat (9/10 rotations to landscape; 0/20 without a pane, 0/5 with the pane closed
        // just before). Its window is kept, the chat box stays bound.
        val chat = EditorRef("com.discord", fieldId = 2131362052, typeNull = false)
        val guard = RotationShowGuard()
        guard.onOrientationChanged(windowVisible = true, editor = chat, nowMs = 0, paneOpen = true)
        guard.onStartInput("com.discord", restarting = true)
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 480)).isTrue()
        assertThat(guard.check(580, windowVisible = false, current = chat)).isEqualTo(Check.REQUEST_SHOW)
        // Discord's wide layout (the Pixel at 360 dpi) leaves the chat box on rotation and hides
        // the keyboard again at once (three hides in 600 ms): one request only, its next hide
        // stands, so the keyboard comes up at most once there.
        assertWithMessage("a second hide in a kept window stands")
            .that(guard.onWindowHidden(byUser = false, nowMs = 640)).isFalse()
        assertWithMessage("never over the fallback connection of a screen without the chat box")
            .that(RotationShowGuard().apply {
                onOrientationChanged(windowVisible = true, editor = chat, nowMs = 0, paneOpen = true)
                onWindowHidden(byUser = false, nowMs = 480)
            }.check(580, windowVisible = false, current = EditorRef("com.discord", fieldId = 0, typeNull = true)))
            .isEqualTo(Check.WAIT)
    }

    /**
     * Note10+ r35 (6/6): in a Chrome textarea without a pane the log said `restore=true` and the
     * keyboard never came back. By design: Chrome keeps its window (no fresh input start) and hides
     * the keyboard itself, and that hide stands; the guard now says so when it gives up. With a pane
     * open, or after a window recreation, it is not the app's own hide.
     */
    @Test
    fun aKeptWindowsOwnHideStandsAndIsReportedAsSuch() {
        val chrome = EditorRef("com.android.chrome", fieldId = -1, typeNull = false)
        val guard = armed(chrome)
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 150)).isTrue()
        assertThat(guard.check(250, windowVisible = false, current = chrome)).isEqualTo(Check.WAIT)
        assertThat(guard.lastHideWasTheAppsOwn).isFalse()
        assertWithMessage("no show at the deadline").that(guard.check(RotationShowGuard.WINDOW_MS + 1, false, chrome))
            .isEqualTo(Check.DONE)
        assertThat(guard.lastHideWasTheAppsOwn).isTrue()

        // The next rotation starts clean; with a pane open the one kept-window request is made.
        val withPane = RotationShowGuard().apply {
            onOrientationChanged(windowVisible = true, editor = chrome, nowMs = 0, paneOpen = true)
        }
        withPane.onWindowHidden(byUser = false, nowMs = 150)
        assertThat(withPane.check(250, windowVisible = false, current = chrome)).isEqualTo(Check.REQUEST_SHOW)
        assertThat(withPane.check(RotationShowGuard.WINDOW_MS + 1, true, chrome)).isEqualTo(Check.DONE)
        assertThat(withPane.lastHideWasTheAppsOwn).isFalse()
    }

    // N1 residual (r42 2026-12-01): Chrome blurred its page at the rotation and deactivated its
    // connection; the guard's show brought the keyboard back over a page that drops every edit.
    // A read that finds the editor's connection gone marks it; the app's hide then stands unless
    // a recreated window starts input afresh (a relaunch's new connection).

    private val chrome = EditorRef("com.android.chrome", fieldId = -1, typeNull = false)

    private fun armedWithPane(editor: EditorRef = chrome) = RotationShowGuard().apply {
        onOrientationChanged(windowVisible = true, editor = editor, nowMs = 0, paneOpen = true)
    }

    @Test
    fun aConnectionLostAtTheRotationLetsTheAppsHideStand() {
        val guard = armedWithPane()
        guard.onConnectionLost(nowMs = 40)
        assertThat(guard.onWindowHidden(byUser = false, nowMs = 90)).isTrue()
        assertWithMessage("no show over the dead connection; a relaunch may still start input")
            .that(guard.check(190, windowVisible = false, current = chrome)).isEqualTo(Check.WAIT)
        assertThat(guard.check(RotationShowGuard.WINDOW_MS + 1, windowVisible = false, current = chrome))
            .isEqualTo(Check.DONE)
        assertWithMessage("reported as the lost connection's, for the log and the dropped word")
            .that(guard.lastHideWasForALostConnection).isTrue()
        assertThat(guard.lastHideWasTheAppsOwn).isFalse()
    }

    @Test
    fun aRecreatedWindowAfterALostConnectionIsShownAgain() {
        // Settings' search (Saga r42 R7): the old window's connection is inactive at the restart,
        // then the relaunched window starts input with a new one.
        val guard = armed()
        guard.onConnectionLost(nowMs = 40)
        guard.onWindowHidden(byUser = false, nowMs = 120)
        guard.onStartInput(search.packageName, restarting = false)
        assertThat(guard.check(220, windowVisible = false, current = search)).isEqualTo(Check.REQUEST_SHOW)
        assertThat(guard.lastHideWasForALostConnection).isFalse()
    }

    @Test
    fun aLostConnectionOnlyCountsForTheRotationItWasSeenIn() {
        val guard = RotationShowGuard()
        guard.onConnectionLost(nowMs = -100)
        guard.onOrientationChanged(windowVisible = true, editor = chrome, nowMs = 0, paneOpen = true)
        guard.onWindowHidden(byUser = false, nowMs = 90)
        assertWithMessage("a mark from before this rotation is not carried into it")
            .that(guard.check(190, windowVisible = false, current = chrome)).isEqualTo(Check.REQUEST_SHOW)
    }

    @Test
    fun aReadLongAfterTheRotationIsNotTheRotations() {
        // Saga .83 / Note10+ r43 (build/dec01-r43-*): a hide the test made 28 s and 16 s after a
        // rotation still ran the probe (`rotation: hidden 16391 ms after it`), because the guard
        // stays set until a hide or a loop step ends it. Only the guard's own window counts.
        val guard = armed()
        assertWithMessage("inside the window the rotation is guarded")
            .that(guard.isGuarding(RotationShowGuard.WINDOW_MS)).isTrue()
        assertWithMessage("16 s later it is not, although no hide ended the guard yet")
            .that(guard.isGuarding(16_391)).isFalse()
        guard.onConnectionLost(nowMs = 16_391)
        guard.onOrientationChanged(windowVisible = true, editor = search, nowMs = 20_000)
        guard.onWindowHidden(byUser = false, nowMs = 20_120)
        guard.onStartInput(search.packageName, restarting = false)
        assertThat(guard.check(20_220, windowVisible = false, current = search)).isEqualTo(Check.REQUEST_SHOW)
    }

    @Test
    fun aLostConnectionReportedAfterTheWindowMarksNothing() {
        val guard = armedWithPane()
        guard.onConnectionLost(nowMs = RotationShowGuard.WINDOW_MS + 1)
        assertWithMessage("a late read never decides the rotation's show")
            .that(guard.onWindowHidden(byUser = false, nowMs = RotationShowGuard.WINDOW_MS + 1)).isFalse()
        assertThat(guard.check(RotationShowGuard.WINDOW_MS + 2, windowVisible = false, current = chrome))
            .isEqualTo(Check.DONE)
        assertThat(guard.lastHideWasForALostConnection).isFalse()
    }

    @Test
    fun onlyANullReadFromAnOrdinaryEditorSaysTheConnectionIsGone() {
        assertWithMessage("an inactive connection answers null (RemoteInputConnectionImpl)")
            .that(RotationShowGuard.readSaysConnectionLost(blindOrTerminal = false, textBeforeCursor = null)).isTrue()
        assertWithMessage("an empty field answers an empty string")
            .that(RotationShowGuard.readSaysConnectionLost(blindOrTerminal = false, textBeforeCursor = "")).isFalse()
        assertThat(RotationShowGuard.readSaysConnectionLost(blindOrTerminal = false, textBeforeCursor = "Xy")).isFalse()
        assertWithMessage("a terminal or a blind remote field never has text to read")
            .that(RotationShowGuard.readSaysConnectionLost(blindOrTerminal = true, textBeforeCursor = null)).isFalse()
    }
}
