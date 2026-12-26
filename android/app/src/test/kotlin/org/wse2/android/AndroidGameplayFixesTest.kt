package org.wse2.android

import android.app.Service
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AndroidGameplayFixesTest {

    @Test
    fun overlayDismissKeyGuard_swallowsRepeatsAndUpUntilReleased() {
        val guard = OverlayDismissKeyGuard()
        assertFalse(guard.shouldSwallow(KeyEvent.KEYCODE_ESCAPE, down = true))

        guard.markDismissedByKey(KeyEvent.KEYCODE_ESCAPE)
        guard.markDismissedByKey(KeyEvent.KEYCODE_BUTTON_B)

        // Held repeat ACTION_DOWN events must be swallowed.
        assertTrue(guard.shouldSwallow(KeyEvent.KEYCODE_ESCAPE, down = true))
        assertTrue(guard.shouldSwallow(KeyEvent.KEYCODE_ESCAPE, down = true))
        // Unrelated keys pass through untouched.
        assertFalse(guard.shouldSwallow(KeyEvent.KEYCODE_SPACE, down = true))
        // ACTION_UP is swallowed once and clears the guard for that key.
        assertTrue(guard.shouldSwallow(KeyEvent.KEYCODE_ESCAPE, down = false))
        assertFalse(guard.shouldSwallow(KeyEvent.KEYCODE_ESCAPE, down = true))

        // clear() resets any remaining guarded keys.
        guard.clear()
        assertFalse(guard.shouldSwallow(KeyEvent.KEYCODE_BUTTON_B, down = true))
    }

    @Test
    fun renderSurfaceStartCoordinator_waitsForCappedFixedSizeBeforeStarting() {
        // 1080p phone starts immediately without setFixedSize.
        val phone1080 = RenderSurfaceStartCoordinator(maxRenderLines = 1080)
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.StartNow,
            phone1080.onSurfaceCreated(viewW = 2400, viewH = 1080)
        )

        // QHD device waits through pre-resize and portrait surfaceChanged until 1920x1080 arrives.
        val qhd = RenderSurfaceStartCoordinator(maxRenderLines = 1080)
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.SetFixedSizeAndWait(1920, 1080),
            qhd.onSurfaceCreated(viewW = 2560, viewH = 1440)
        )
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.WaitForFixedSize,
            qhd.onSurfaceChanged(viewW = 2560, viewH = 1440, surfaceW = 2560, surfaceH = 1440)
        )
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.WaitForFixedSize,
            qhd.onSurfaceChanged(viewW = 1440, viewH = 2560, surfaceW = 1440, surfaceH = 2560)
        )
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.StartNow,
            qhd.onSurfaceChanged(viewW = 2560, viewH = 1440, surfaceW = 1920, surfaceH = 1080)
        )

        // Zero view dimensions at surfaceCreated defer fixed-size choice to surfaceChanged.
        val delayed = RenderSurfaceStartCoordinator(maxRenderLines = 1080)
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.WaitForDimensions,
            delayed.onSurfaceCreated(viewW = 0, viewH = 0)
        )
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.SetFixedSizeAndWait(1920, 1080),
            delayed.onSurfaceChanged(viewW = 2560, viewH = 1440, surfaceW = 2560, surfaceH = 1440)
        )
        assertEquals(
            RenderSurfaceStartCoordinator.Decision.StartNow,
            delayed.onSurfaceChanged(viewW = 2560, viewH = 1440, surfaceW = 1920, surfaceH = 1080)
        )
    }

    @Test
    fun wseSafHelpers_confinesDirectPathsAndProtectsTreeRootFromDeletion() {
        val tmpRoot = File.createTempFile("wse_saf_root", "").apply {
            delete()
            mkdirs()
        }
        try {
            val treeDir = File(tmpRoot, "Games/Warband").apply { mkdirs() }
            val siblingDir = File(tmpRoot, "Games/Warband2").apply { mkdirs() }
            val dcimDir = File(tmpRoot, "DCIM").apply { mkdirs() }
            val insideFile = File(treeDir, "Modules/Native/module.ini").apply {
                parentFile?.mkdirs()
                writeText("ok")
            }

            // Tree root and descendant paths resolve cleanly.
            assertEquals(
                treeDir.canonicalPath,
                WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "primary:Games/Warband")?.canonicalPath
            )
            assertEquals(
                insideFile.canonicalPath,
                WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "primary:Games/Warband/Modules/Native/module.ini")?.canonicalPath
            )

            // Out-of-tree, root, sibling prefix, traversal, and backslash paths are rejected.
            assertNull(WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "primary:"))
            assertNull(WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "primary:DCIM"))
            assertNull(WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "primary:Games/Warband2/secret"))
            assertNull(WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "primary:Games/Warband/../DCIM"))
            assertNull(WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "primary:Games\\Warband\\module.ini"))
            assertNull(WseSafHelpers.resolveDirectFile(tmpRoot, treeDir, "secondary:Games/Warband"))

            // Deletion is permitted inside the tree, never on the tree root or storage root itself.
            assertTrue(WseSafHelpers.canDeleteDirectFile(tmpRoot, treeDir, insideFile))
            assertFalse(WseSafHelpers.canDeleteDirectFile(tmpRoot, treeDir, treeDir))
            assertFalse(WseSafHelpers.canDeleteDirectFile(tmpRoot, treeDir, tmpRoot))
            assertFalse(WseSafHelpers.canDeleteDirectFile(tmpRoot, treeDir, siblingDir))
            assertFalse(WseSafHelpers.canDeleteDirectFile(tmpRoot, treeDir, dcimDir))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun wseSafHelpers_writeAllBytesFallsBackFromWtExceptionAndTruncates() {
        val backingFile = File.createTempFile("wse_saf_write", ".sav")
        backingFile.writeBytes(ByteArray(128) { 0x5A.toByte() })

        val authority = "org.wse2.test.saf.provider"
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
            override fun getType(u: Uri): String? = null
            override fun insert(u: Uri, v: ContentValues?): Uri? = null
            override fun delete(u: Uri, s: String?, a: Array<out String>?): Int = 0
            override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                if (mode == "wt") {
                    throw IllegalArgumentException("Provider rejects wt mode")
                }
                // Non-truncating write mode ("w") matching strict SAF providers.
                return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_WRITE_ONLY)
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val info = android.content.pm.ProviderInfo().apply { this.authority = authority }
        provider.attachInfo(ctx, info)
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority, provider)

        try {
            val uri = Uri.parse("content://$authority/save.sav")
            val payload = "NEW_SAVE".toByteArray(Charsets.UTF_8)

            assertTrue(WseSafHelpers.writeAllBytesToSafUri(ctx.contentResolver, uri, payload))
            assertArrayEquals(
                "Fallback 'w' write must truncate trailing stale bytes",
                payload,
                backingFile.readBytes()
            )
        } finally {
            backingFile.delete()
        }
    }

    @Test
    fun appLanguage_atomicWriteAndNullApplicationContextSafety() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        AppLanguage.clearCacheForTest()

        AppLanguage.setTag(ctx, "ru")
        assertEquals("ru", AppLanguage.getTag(ctx))
        assertFalse("Temp mirror file must not remain after atomic rename", File(ctx.filesDir, "app_language.txt.tmp").exists())

        // Unsupported tag normalizes to system default ("").
        AppLanguage.setTag(ctx, "xx-INVALID")
        assertEquals("", AppLanguage.getTag(ctx))

        // Context with null applicationContext must not crash or pin a stale Activity/Service context.
        val noAppCtx = object : ContextWrapper(ctx) {
            override fun getApplicationContext(): Context? = null
        }
        AppLanguage.setTag(noAppCtx, "de")
        assertEquals("de", AppLanguage.getTag(noAppCtx))
        val wrapped = AppLanguage.wrap(noAppCtx)
        assertNotNull(wrapped)
        assertEquals("de", wrapped.resources.configuration.locales[0].language)

        // Restore default.
        AppLanguage.setTag(ctx, "")
    }

    @Test
    fun services_r4StopActionReturnsNotStickyAndKeepAliveHasContentIntent() {
        val r4Service = Robolectric.buildService(R4ForegroundService::class.java).create().get()
        val stopIntent = Intent(r4Service, R4ForegroundService::class.java).setAction(R4ForegroundService.ACTION_STOP)
        val result = r4Service.onStartCommand(stopIntent, 0, 1)
        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(Shadows.shadowOf(r4Service).isStoppedBySelf)

        val keepAlive = Robolectric.buildService(GameKeepAliveService::class.java).create().get()
        assertEquals(Service.START_NOT_STICKY, keepAlive.onStartCommand(Intent(), 0, 1))
        val fgNotification = Shadows.shadowOf(keepAlive).lastForegroundNotification
        assertNotNull("GameKeepAliveService must post a foreground notification", fgNotification)
        assertNotNull("GameKeepAliveService notification must have a contentIntent", fgNotification.contentIntent)

        val startup = Robolectric.buildService(R4StartupService::class.java).create().get()
        assertTrue(startup.runStarted.compareAndSet(false, true))
        assertFalse("Second MSG_RUN must be rejected by runStarted guard", startup.runStarted.compareAndSet(false, true))
    }
}
