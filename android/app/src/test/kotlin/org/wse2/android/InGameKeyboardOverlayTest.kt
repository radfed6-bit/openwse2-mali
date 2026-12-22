package org.wse2.android

import android.app.Activity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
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
}
