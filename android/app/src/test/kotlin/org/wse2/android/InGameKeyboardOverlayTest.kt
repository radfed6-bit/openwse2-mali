package org.wse2.android

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class InGameKeyboardOverlayTest {

    @Test
    fun showAndDismiss_constructsGameImeEditTextWithoutCrash() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        var dismissed = false
        val overlay = InGameKeyboardOverlay(
            activity = activity,
            parent = root,
            onText = {},
            onKeyPulse = { _, _, _, _ -> },
            onDismissed = { dismissed = true }
        )

        // Regression test: TextView.<init> invokes onSelectionChanged() before subclass constructor
        // properties are initialized. Previously this threw a NullPointerException as soon as
        // chat (T/Y/O) or any text field opened the keyboard overlay.
        overlay.show()
        assertTrue(overlay.isShowing)
        assertNotNull(overlay.inputViewForTest)
        assertEquals(1, root.childCount)

        overlay.dismiss()
        assertFalse(overlay.isShowing)
        assertTrue(dismissed)
        assertEquals(0, root.childCount)
    }

    @Test
    fun liveMode_typingAndAllBackspacePaths_emitExactSingleDeletes() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val emitted = mutableListOf<String>()
        val overlay = InGameKeyboardOverlay(
            activity = activity,
            parent = root,
            onText = { emitted.add(it) },
            onKeyPulse = { _, _, _, _ -> },
            onDismissed = {}
        )
        overlay.show()

        val input = overlay.inputViewForTest!!
        val ic = input.onCreateInputConnection(EditorInfo())
        assertNotNull(ic)
        ic!!

        ic.commitText("hi", 1)
        assertEquals("hi", emitted.joinToString(""))
        emitted.clear()

        // Delete buffered characters one by one.
        ic.deleteSurroundingText(1, 0)
        assertEquals(listOf("\b"), emitted)
        emitted.clear()

        ic.deleteSurroundingText(1, 0)
        assertEquals(listOf("\b"), emitted)
        emitted.clear()

        // Buffer now only has the invisible sentinel: repeated Backspace must still emit one \b
        // per tap/repeat (for deleting pre-existing text inside Warband text boxes).
        ic.deleteSurroundingText(1, 0)
        assertEquals(listOf("\b"), emitted)
        emitted.clear()

        ic.deleteSurroundingText(1, 0)
        assertEquals(listOf("\b"), emitted)
        emitted.clear()

        ic.deleteSurroundingTextInCodePoints(1, 0)
        assertEquals(listOf("\b"), emitted)
        emitted.clear()

        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        assertEquals(listOf("\b"), emitted)
        emitted.clear()

        input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        assertEquals(listOf("\b"), emitted)
        emitted.clear()

        // If an IME replaces the entire buffer (stripping the sentinel) and then deletes the single
        // remaining char, it must still emit exactly one Backspace (never two).
        input.setText("z")
        input.setSelection(1)
        assertEquals(listOf("z"), emitted)
        emitted.clear()

        ic.deleteSurroundingText(1, 0)
        assertEquals(listOf("\b"), emitted)
        assertEquals("\u200B", input.text?.toString())

        overlay.dismiss()
    }

    @Test
    fun liveMode_enterEmitsNewlineAndResetsBuffer() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val emitted = mutableListOf<String>()
        val overlay = InGameKeyboardOverlay(
            activity = activity,
            parent = root,
            onText = { emitted.add(it) },
            onKeyPulse = { _, _, _, _ -> },
            onDismissed = {}
        )
        overlay.show()

        val input = overlay.inputViewForTest!!
        val ic = input.onCreateInputConnection(EditorInfo())!!

        ic.commitText("gg", 1)
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        assertEquals(listOf("gg", "\n"), emitted)
        assertEquals("\u200B", input.text?.toString())

        emitted.clear()
        input.onEditorAction(EditorInfo.IME_ACTION_SEND)
        assertEquals(listOf("\n"), emitted)

        // Additional Samsung/Android IME Enter paths must commit exactly once (ACTION_UP ignored).
        emitted.clear()
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals(listOf("\n"), emitted)

        emitted.clear()
        input.onEditorAction(EditorInfo.IME_ACTION_GO)
        assertEquals(listOf("\n"), emitted)

        emitted.clear()
        input.onEditorAction(EditorInfo.IME_ACTION_UNSPECIFIED)
        assertEquals(listOf("\n"), emitted)

        emitted.clear()
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        assertEquals(emptyList<String>(), emitted)

        emitted.clear()
        ic.commitText("ok\n", 1)
        assertEquals(listOf("ok", "\n"), emitted)
        assertEquals("\u200B", input.text?.toString())

        overlay.dismiss()
    }

    @Test
    fun screenMenuOverlay_showsNativeOrderItemsAndBMenuItems() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val expandedStates = mutableListOf<Boolean>()
        val overlay = ScreenMenuOverlay(
            activity = activity,
            parent = root,
            onTriggerKey = {},
            onExpandedChanged = { expandedStates.add(it) }
        )

        // Native battle order items (`ord: true`) expand our ScreenMenuOverlay cleanly.
        overlay.applyStateJson(
            """{"v":2,"mode":1,"cursor":false,"items":[{"dik":59,"badge":"F1","label":"Movement Orders","ord":true}]}"""
        )
        assertEquals(true, expandedStates.lastOrNull())

        // Clearing items collapses the overlay cleanly.
        overlay.applyStateJson("""{"v":3,"mode":1,"cursor":false,"items":[]}""")
        assertEquals(false, expandedStates.lastOrNull())

        // Custom server B-menu / poll items (`ord: false`) expand normally as well.
        overlay.applyStateJson(
            """{"v":4,"mode":1,"cursor":false,"items":[{"dik":2,"badge":"1","label":"Accept","ord":false},{"dik":3,"badge":"2","label":"Decline","ord":false}]}"""
        )
        assertEquals(true, expandedStates.lastOrNull())

        overlay.destroy()
    }

    @Test
    fun screenMenuOverlay_holdF1RowEntersFlagAimModeAndReleasesOnUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val triggeredKeys = mutableListOf<Int>()
        val holdEvents = mutableListOf<Pair<Int, Boolean>>()
        val lookDeltas = mutableListOf<Pair<Float, Float>>()
        val overlay = ScreenMenuOverlay(
            activity = activity,
            parent = root,
            onTriggerKey = { triggeredKeys.add(it) },
            onExpandedChanged = {},
            onHoldKey = { dik, down -> holdEvents.add(dik to down) },
            onDragLook = { dx, dy -> lookDeltas.add(dx to dy) }
        )

        overlay.applyStateJson(
            """{"v":5,"mode":1,"cursor":false,"items":[{"dik":59,"badge":"F1","label":"Movement Orders","ord":true}]}"""
        )

        // Locate the first item row inside the Panel ScrollView.
        fun findFirstRow(v: ViewGroup): android.view.View? {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                if (c is ScrollView && c.childCount > 0) {
                    val list = c.getChildAt(0) as? LinearLayout
                    if (list != null && list.childCount > 0) return list.getChildAt(0)
                }
                if (c is ViewGroup) {
                    findFirstRow(c)?.let { return it }
                }
            }
            return null
        }

        val f1Row = findFirstRow(root)
        assertNotNull(f1Row)

        val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        assertTrue(f1Row!!.dispatchTouchEvent(down))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(260L))

        assertEquals(listOf(0x3B to true), holdEvents)

        // Simulate Warband closing its native order menu while F1 is held; overlay must stay alive.
        overlay.applyStateJson("""{"v":6,"mode":1,"cursor":false,"items":[]}""")

        val move = MotionEvent.obtain(100L, 370L, MotionEvent.ACTION_MOVE, 90f, 30f, 0)
        assertTrue(f1Row.dispatchTouchEvent(move))
        assertEquals(1, lookDeltas.size)
        assertEquals(40f, lookDeltas[0].first, 0.01f)
        assertEquals(-20f, lookDeltas[0].second, 0.01f)

        val up = MotionEvent.obtain(100L, 410L, MotionEvent.ACTION_UP, 90f, 30f, 0)
        assertTrue(f1Row.dispatchTouchEvent(up))
        assertEquals(listOf(0x3B to true, 0x3B to false), holdEvents)
        assertTrue("Hold-F1 must not emit an extra tap click on release", triggeredKeys.isEmpty())

        down.recycle()
        move.recycle()
        up.recycle()
        overlay.destroy()
    }

    private fun findFirstPanelRow(v: ViewGroup): android.view.View? {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c is ScrollView && c.childCount > 0) {
                val list = c.getChildAt(0) as? LinearLayout
                if (list != null && list.childCount > 0) return list.getChildAt(0)
            }
            if (c is ViewGroup) {
                findFirstPanelRow(c)?.let { return it }
            }
        }
        return null
    }

    private fun findTextViewByText(v: ViewGroup, expected: String): android.widget.TextView? {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c is android.widget.TextView && c.text?.toString() == expected) return c
            if (c is ViewGroup) {
                findTextViewByText(c, expected)?.let { return it }
            }
        }
        return null
    }

    @Test
    fun screenMenuOverlay_itemsUpdateDuringF1DelayDoesNotLeaveF1Stuck() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val holdEvents = mutableListOf<Pair<Int, Boolean>>()
        val overlay = ScreenMenuOverlay(
            activity = activity,
            parent = root,
            onTriggerKey = {},
            onExpandedChanged = {},
            onHoldKey = { dik, down -> holdEvents.add(dik to down) }
        )
        overlay.applyStateJson(
            """{"v":1,"mode":1,"cursor":false,"items":[{"dik":59,"badge":"F1","label":"Movement Orders","ord":true}]}"""
        )

        val f1Row = findFirstPanelRow(root)!!
        val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        assertTrue(f1Row.dispatchTouchEvent(down))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100L))

        // Menu items change before 230ms hold threshold expires; old row is detached and must not fire hold.
        overlay.applyStateJson(
            """{"v":2,"mode":1,"cursor":false,"items":[{"dik":2,"badge":"1","label":"Accept","ord":false}]}"""
        )
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300L))

        assertTrue("Detached F1 row must never start a stuck F1 hold", holdEvents.isEmpty())
        down.recycle()
        overlay.destroy()
    }

    @Test
    fun screenMenuOverlay_modalSuppressionAndModeSwitchCancelActiveF1Hold() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val triggeredKeys = mutableListOf<Int>()
        val holdEvents = mutableListOf<Pair<Int, Boolean>>()
        val lookDeltas = mutableListOf<Pair<Float, Float>>()
        val overlay = ScreenMenuOverlay(
            activity = activity,
            parent = root,
            onTriggerKey = { triggeredKeys.add(it) },
            onExpandedChanged = {},
            onHoldKey = { dik, down -> holdEvents.add(dik to down) },
            onDragLook = { dx, dy -> lookDeltas.add(dx to dy) }
        )
        overlay.applyStateJson(
            """{"v":1,"mode":1,"cursor":false,"items":[{"dik":59,"badge":"F1","label":"Movement Orders","ord":true}]}"""
        )

        val f1Row = findFirstPanelRow(root)!!
        val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        assertTrue(f1Row.dispatchTouchEvent(down))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(260L))
        assertEquals(listOf(0x3B to true), holdEvents)

        // Modal opens mid-hold: must release F1 immediately and ignore subsequent drag/release.
        overlay.setSuppressedByModal(true)
        assertEquals(listOf(0x3B to true, 0x3B to false), holdEvents)

        val move = MotionEvent.obtain(100L, 380L, MotionEvent.ACTION_MOVE, 120f, 90f, 0)
        f1Row.dispatchTouchEvent(move)
        assertTrue("Canceled hold must not emit look deltas while modal is open", lookDeltas.isEmpty())

        val up = MotionEvent.obtain(100L, 420L, MotionEvent.ACTION_UP, 120f, 90f, 0)
        f1Row.dispatchTouchEvent(up)
        assertEquals(listOf(0x3B to true, 0x3B to false), holdEvents)
        assertTrue("Canceled hold release must not trigger tap", triggeredKeys.isEmpty())

        // Re-enter F1 hold and verify setMode() + cancelActiveF1Hold() cleanly release F1.
        overlay.setSuppressedByModal(false)
        val f1Row2 = findFirstPanelRow(root)!!
        val down2 = MotionEvent.obtain(500L, 500L, MotionEvent.ACTION_DOWN, 40f, 40f, 0)
        assertTrue(f1Row2.dispatchTouchEvent(down2))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(260L))
        assertEquals(3, holdEvents.size)
        assertEquals(0x3B to true, holdEvents.last())

        overlay.setMode(org.wse2.android.launcher.MenuSelectionMode.RADIAL)
        assertEquals(4, holdEvents.size)
        assertEquals(0x3B to false, holdEvents.last())

        down.recycle()
        move.recycle()
        up.recycle()
        down2.recycle()
        overlay.destroy()
    }

    @Test
    fun inGameKeyboardOverlay_emptyClipboardDoesNotCrashAndStickyDigitsWork() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val emittedText = mutableListOf<String>()
        val pulsed = mutableListOf<List<Any>>()
        val overlay = InGameKeyboardOverlay(
            activity = activity,
            parent = root,
            onText = { emittedText.add(it) },
            onKeyPulse = { dik, vk, ctrl, alt -> pulsed.add(listOf(dik, vk, ctrl, alt)) },
            onDismissed = {}
        )
        overlay.show()

        // Digits 0..9 must map to DirectInput scan codes for Ctrl+1..0 troop/cheat combos.
        assertEquals(0x02, overlay.asciiToDik('1'))
        assertEquals(0x0A, overlay.asciiToDik('9'))
        assertEquals(0x0B, overlay.asciiToDik('0'))

        // Empty ClipData (0 items) must not crash when tapping Paste.
        val cm = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData("empty", arrayOf("text/plain"), android.content.ClipData.Item("")))
        val pasteBtn = findTextViewByText(root, activity.getString(R.string.kbd_paste))
        assertNotNull(pasteBtn)
        pasteBtn!!.performClick()

        // Sticky Ctrl + digit '1' emits Ctrl+DIK_1 pulse, and Sticky Ctrl + unmapped Cyrillic resets sticky Ctrl.
        val ctrlBtn = findTextViewByText(root, "Ctrl")!!
        val input = overlay.inputViewForTest!!
        val ic = input.onCreateInputConnection(EditorInfo())!!

        ctrlBtn.performClick()
        ic.commitText("1", 1)
        assertEquals(listOf(listOf(0x02, '1'.code, true, false)), pulsed)

        pulsed.clear()
        emittedText.clear()
        ctrlBtn.performClick()
        ic.commitText("я", 1)
        assertEquals(listOf("я"), emittedText)
        assertTrue(pulsed.isEmpty())

        // After unmapped char cleared sticky Ctrl, typing 'a' must emit plain text rather than Ctrl+A.
        emittedText.clear()
        ic.commitText("a", 1)
        assertEquals(listOf("a"), emittedText)
        assertTrue("Sticky Ctrl must be cleared after unmapped char", pulsed.isEmpty())

        overlay.dismiss()
    }

    @Test
    fun quickOptionsOverlay_escAndQuickSaveInvokeOnDismissed() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        var dismissedCount = 0
        var escCount = 0
        var saveCount = 0
        val cb = object : QuickOptionsOverlay.Callbacks {
            override var pictureTargetFps = 60
            override var pictureSharpen = true
            override var pictureFxaa = false
            override var showTouchControls = true
            override var forceCursorMode = false
            override var aimHold = true
            override var gyroEnabled = false
            override var touchOpacity = 0.55f
            override var buttonScale = 1.0f
            override var lookSensitivity = 1.0f
            override var showButtonLabels = false
            override var reduceMapButtonsToGestures = false
            override var tradeCtrlMode = 0
            override var menuSelectionMode = 1
            override var gamepadSensitivity = 1.0f
            override var soundVolume = 1.0f
            override var hapticsEnabled = true
            override var hapticWhenHit = true
            override var hapticWhenDealing = true
            override var hapticStrength = 60
            override var showFpsOverlay = true
            override var fpsPillCompact = false

            override fun onGraphicsChanged() {}
            override fun onControlsChanged() {}
            override fun onForceCursorModeChanged(enabled: Boolean) {}
            override fun onFpsOverlayChanged(show: Boolean) {}
            override fun onFpsCompactChanged(compact: Boolean) {}
            override fun onResetFpsPillPosition() {}
            override fun onOpenKeyboard() {}
            override fun onOpenControlsEditor() {}
            override fun onEnterLayoutEdit() {}
            override fun onSendEscape() { escCount++ }
            override fun onSendQuickSave() { saveCount++ }
            override fun onExitGame() {}
            override fun onDismissed() { dismissedCount++ }
        }

        val overlay = QuickOptionsOverlay(activity, root, "Native", "", cb)
        overlay.show()
        findTextViewByText(root, activity.getString(R.string.overlay_tab_session))!!.performClick()
        findTextViewByText(root, activity.getString(R.string.overlay_game_menu_esc))!!.performClick()
        assertEquals(1, escCount)
        assertEquals(1, dismissedCount)
        assertFalse(overlay.isShowing)

        overlay.show()
        findTextViewByText(root, activity.getString(R.string.overlay_tab_session))!!.performClick()
        findTextViewByText(root, activity.getString(R.string.overlay_quick_save_f12))!!.performClick()
        assertEquals(1, saveCount)
        assertEquals(2, dismissedCount)
        assertFalse(overlay.isShowing)
    }
}
