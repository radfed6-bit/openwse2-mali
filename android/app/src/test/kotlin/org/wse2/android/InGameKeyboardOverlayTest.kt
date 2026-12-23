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
}
