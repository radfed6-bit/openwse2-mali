package org.wse2.android.launcher

import android.view.Surface
import org.wse2.android.WseSafBridge

// Phase 5 R4 startup run and R5a live Vulkan run (docs/RECOMP_PLAN.md "R4 design", "R5 — Graphics"):
// `libwse_r0.so` (`platform/android/r4_jni.cpp`). Called only in the isolated `:recomp` process
// (`R4StartupService` or `RecompGameActivity`): the run maps the game at fixed addresses and ends
// the process when it is done.
object R4Native {
    // Stack of the thread that calls nativeRun / nativeRunVulkan: translated game code nests on the
    // host stack, and the default ~1 MiB ran out at startup (wse/recomp/host_stack.h,
    // kHostStackBytes). Address space only; pages are used as the stack grows.
    const val GAME_STACK_BYTES = 64L shl 20

    interface HudListener {
        fun onHudUpdate(text: String)
        fun onHapticPulse(durationMs: Int, amplitude: Int) {}
        fun onUiAction(action: String) {}
    }

    val loadError: String? by lazy {
        try {
            System.loadLibrary("wse_r0")
            null
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
    }

    // Reads the install through `bridge` (the SAF folder) or, when `copyDir` is not empty, from
    // that directory; works in `workDir/r4`. Returns only when nothing could be started (the
    // report says why); otherwise the process ends when the run does.
    @JvmStatic
    external fun nativeRun(
        bridge: WseSafBridge?,
        copyDir: String,
        workDir: String,
        module: String,
        jobs: Int,
        frames: Long
    ): Int

    // Phase 5 R5a live Vulkan run on an Android `Surface` using the user's selected GPU driver
    // (`system` / `panvk` / `turnip`). Returns only on setup/Vulkan failure.
    @JvmStatic
    external fun nativeRunVulkan(
        bridge: WseSafBridge?,
        copyDir: String,
        workDir: String,
        module: String,
        jobs: Int,
        frames: Long,
        surface: Surface?,
        driverMode: String,
        customIcdPath: String,
        nativeLibDir: String,
        shaderCacheDir: String,
        maxTextureSize: Int,
        sharpness: Float,
        fxaa: Boolean,
        targetFps: Float,
        customDriverSharedBuffers: Boolean,
        strictTso: Boolean,
        profileInPath: String,
        profileOutPath: String,
        crashReportPath: String,
        hudListener: HudListener?
    ): Int

    // Updates or detaches (`surface == null`) the active Android presentation surface.
    @JvmStatic
    external fun nativeSetSurface(surface: Surface?)

    // Pauses or resumes the translated game loop at the next frame boundary (when backgrounded).
    @JvmStatic
    external fun nativeSetPaused(paused: Boolean)

    // Releases all held touches, virtual stick/buttons, keys, and mouse buttons (e.g. on focus/window transitions).
    @JvmStatic
    external fun nativeReleaseInput()

    // Saves the pipeline cache, detaches the surface, and flushes the final driver + FPS report.
    @JvmStatic
    external fun nativeFinishReport()

    // Size in bytes of the copied game files under `<workDir>/r4/install-cache`.
    @JvmStatic
    external fun installCacheBytes(workDir: String): Long

    // Deletes the copied game files under `<workDir>/r4/install-cache`.
    @JvmStatic
    external fun clearInstallCache(workDir: String): Boolean

    // Size in bytes of the converted ETC2 textures under `<workDir>/r4/texcache`.
    @JvmStatic
    external fun textureCacheBytes(workDir: String): Long

    // Deletes the converted ETC2 textures under `<workDir>/r4/texcache`.
    @JvmStatic
    external fun clearTextureCache(workDir: String): Boolean

    // ---- Phase 5 R6: Sound, Input, Touch Controls, Gamepad & Desktop Mode ----

    @JvmStatic
    external fun nativeTouchEvent(pointerId: Int, action: Int, x: Float, y: Float)

    @JvmStatic
    external fun nativeKeyEvent(dikCode: Int, vkCode: Int, down: Boolean)

    @JvmStatic
    external fun nativeVirtualKeyEvent(dikCode: Int, vkCode: Int, down: Boolean)

    @JvmStatic
    external fun nativeTextInput(utf8: String)

    @JvmStatic
    external fun nativeCharInput(codepoint: Int, dikCode: Int)

    @JvmStatic
    external fun nativeMouseMove(x: Int, y: Int, relative: Boolean)

    @JvmStatic
    external fun nativeMouseButton(button: Int, down: Boolean)

    @JvmStatic
    external fun nativeMouseWheel(delta: Int)

    @JvmStatic
    external fun nativeGamepadState(
        userIndex: Int,
        connected: Boolean,
        buttons: Int,
        leftTrigger: Int,
        rightTrigger: Int,
        thumbLx: Int,
        thumbLy: Int,
        thumbRx: Int,
        thumbRy: Int
    )

    @JvmStatic
    external fun nativeGyroSample(radPerSecX: Float, radPerSecY: Float, dtSec: Float, rotated270: Boolean)

    @JvmStatic
    external fun nativeSetSurfaceSize(width: Int, height: Int)

    @JvmStatic
    external fun nativeSetSafeArea(left: Float, top: Float, right: Float, bottom: Float)

    @JvmStatic
    external fun nativeSetTouchConfig(
        opacity: Float,
        buttonScale: Float,
        lookSensitivity: Float,
        aimHold: Boolean,
        gyroEnabled: Boolean,
        showTouch: Boolean
    )

    @JvmStatic
    external fun nativeSetTouchConfigEx(
        opacity: Float,
        buttonScale: Float,
        lookSensitivity: Float,
        aimHold: Boolean,
        gyroEnabled: Boolean,
        showTouch: Boolean,
        showButtonLabels: Boolean,
        reduceMapButtonsToGestures: Boolean,
        tradeCtrlMode: Int,
        gamepadEnabled: Boolean,
        gamepadDeadzone: Float,
        gamepadSensitivity: Float
    )

    @JvmStatic
    external fun nativeGetCustomIconButtons(viewportW: Int, viewportH: Int): String

    @JvmStatic
    external fun nativeSetAudioConfig(
        masterVolume: Float,
        hapticsEnabled: Boolean,
        whenHit: Boolean,
        whenDealing: Boolean,
        hapticStrength: Int
    )

    @JvmStatic
    external fun nativeIsCursorVisible(): Boolean

    // ---- Phase 5 P14.2 / P14.4: Live Graphics Drawer, Touch Layout Editor & Telemetry ----

    @JvmStatic
    external fun nativeSetGraphicsConfig(
        sharpness: Float,
        fxaa: Boolean,
        targetFps: Float
    )

    @JvmStatic
    external fun nativeSetLayoutEditMode(enabled: Boolean)

    @JvmStatic
    external fun nativeSetForceCursorMode(enabled: Boolean)

    @JvmStatic
    external fun nativeResetTouchLayout()

    @JvmStatic
    external fun nativeExportTouchLayoutJson(): String

    @JvmStatic
    external fun nativeImportTouchLayoutJson(json: String): Boolean

    @JvmStatic
    external fun nativeAppendReportLine(line: String)

    /** Controller editor bindings ("attack=RT;jump=A;...;swap_sticks=0"), see [GamepadBindings]. */
    @JvmStatic
    external fun nativeSetGamepadBindings(spec: String)

    /** JSON summary of auto-detected mod keybinds for the running module. */
    @JvmStatic
    external fun nativeGetDetectedModControlsJson(): String

    /** Releases idle allocator pages and Vulkan ring slack back to Android under memory pressure. */
    @JvmStatic
    external fun nativeTrimMemory()

    /** Sets the requested Vulkan swapchain present mode ("fifo", "mailbox", "immediate", "fifo_relaxed"). */
    @JvmStatic
    external fun nativeSetPresentMode(mode: String)

    /** Sets the on-screen B-menu / orders selection format: 0=direct, 1=panel, 2=preview, 3=radial. */
    @JvmStatic
    external fun nativeSetMenuSelectionMode(mode: Int)

    /** Reports whether Android's native Panel or Radial menu overlay is currently expanded. */
    @JvmStatic
    external fun nativeSetNativeMenuOverlayExpanded(expanded: Boolean)

    /** Monotonic version counter bumped whenever live screen menu items or preview state changes. */
    @JvmStatic
    external fun nativeGetScreenMenuVersion(): Long

    /** Compact JSON snapshot of live screen menu items and hold-preview state. */
    @JvmStatic
    external fun nativeGetScreenMenuStateJson(): String

    /** Triggers a screen menu item's DirectInput key from Android's Panel or Radial overlay. */
    @JvmStatic
    external fun nativeTriggerScreenMenuKey(dikCode: Int)

    /** Holds or releases a DirectInput key continuously from ScreenMenuOverlay (e.g. Hold-F1 flag). */
    @JvmStatic
    external fun nativeHoldScreenMenuKey(dikCode: Int, down: Boolean)

    /** Applies relative camera look deltas while aiming Warband's Hold-F1 flag from an overlay. */
    @JvmStatic
    external fun nativeAddTouchLookDelta(dx: Float, dy: Float)

    /**
     * Performs an HTTP/HTTPS request on behalf of native `WINHTTP.dll` / `URLDownloadToFileA`
     * shims using Android's system TLS stack (`HttpURLConnection`).
     *
     * Returns `[4-byte little-endian HTTP status][response body bytes]`, or `null` on transport error.
     */
    private const val MAX_HTTP_RESPONSE_BYTES = 64 * 1024 * 1024

    @JvmStatic
    fun httpRequest(
        method: String,
        url: String,
        extraHeaders: String,
        body: ByteArray?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): ByteArray? {
        return try {
            val initialUrl = java.net.URL(url)
            var currentUrl = url
            var currentMethod = method.ifBlank { "GET" }.uppercase(java.util.Locale.US)
            var currentBody = body
            var crossedOrigin = false
            var hops = 0
            while (hops < 6) {
                val parsedUrl = java.net.URL(currentUrl)
                val conn = (parsedUrl.openConnection() as? java.net.HttpURLConnection)
                    ?: return null
                try {
                    conn.instanceFollowRedirects = false
                    conn.requestMethod = currentMethod
                    conn.connectTimeout = if (connectTimeoutMs > 0) connectTimeoutMs else 15_000
                    conn.readTimeout = if (readTimeoutMs > 0) readTimeoutMs else 20_000
                    conn.setRequestProperty("Accept-Encoding", "identity")
                    if (extraHeaders.isNotBlank()) {
                        for (line in extraHeaders.split("\r\n", "\n")) {
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                val k = line.substring(0, colon).trim()
                                val v = line.substring(colon + 1).trim()
                                if (k.isNotEmpty() &&
                                    !k.equals("Host", ignoreCase = true) &&
                                    !k.equals("Content-Length", ignoreCase = true) &&
                                    (!crossedOrigin || (
                                        !k.equals("Authorization", ignoreCase = true) &&
                                            !k.equals("Cookie", ignoreCase = true) &&
                                            !k.equals("Proxy-Authorization", ignoreCase = true)
                                        ))
                                ) {
                                    conn.setRequestProperty(k, v)
                                }
                            }
                        }
                    }
                    if (currentBody != null && currentBody.isNotEmpty()) {
                        conn.doOutput = true
                        conn.setFixedLengthStreamingMode(currentBody.size)
                        conn.outputStream.use { it.write(currentBody) }
                    } else if (currentMethod == "POST" || currentMethod == "PUT") {
                        conn.doOutput = true
                        conn.setFixedLengthStreamingMode(0)
                        conn.outputStream.use { }
                    }
                    val status = conn.responseCode
                    if (status in listOf(301, 302, 303, 307, 308)) {
                        val loc = conn.getHeaderField("Location")?.trim()
                        if (!loc.isNullOrEmpty()) {
                            val nextUrl = java.net.URL(parsedUrl, loc)
                            if (!nextUrl.protocol.equals(initialUrl.protocol, ignoreCase = true) ||
                                !nextUrl.host.equals(initialUrl.host, ignoreCase = true) ||
                                (if (nextUrl.port != -1) nextUrl.port else nextUrl.defaultPort) !=
                                (if (initialUrl.port != -1) initialUrl.port else initialUrl.defaultPort)
                            ) {
                                crossedOrigin = true
                            }
                            currentUrl = nextUrl.toString()
                            if (status == 303 || ((status == 301 || status == 302) && currentMethod == "POST")) {
                                currentMethod = "GET"
                                currentBody = null
                            }
                            hops += 1
                            continue
                        }
                    }
                    val stream = if (status in 200..399) conn.inputStream else conn.errorStream
                    val out = java.io.ByteArrayOutputStream()
                    out.write(status and 0xFF)
                    out.write((status ushr 8) and 0xFF)
                    out.write((status ushr 16) and 0xFF)
                    out.write((status ushr 24) and 0xFF)
                    if (stream != null) {
                        stream.use { input ->
                            val buf = ByteArray(1 shl 14)
                            var total = 0
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > MAX_HTTP_RESPONSE_BYTES) {
                                    android.util.Log.w("WSE2-Net", "httpRequest($method, $url): response exceeded $MAX_HTTP_RESPONSE_BYTES bytes")
                                    return null
                                }
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    return out.toByteArray()
                } finally {
                    conn.disconnect()
                }
            }
            android.util.Log.w("WSE2-Net", "httpRequest($method, $url): too many redirects")
            null
        } catch (t: Throwable) {
            android.util.Log.w("WSE2-Net", "httpRequest($method, $url) failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }
}
