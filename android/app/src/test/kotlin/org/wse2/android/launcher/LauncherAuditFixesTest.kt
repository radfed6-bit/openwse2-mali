package org.wse2.android.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LauncherAuditFixesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun makeZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun makeValidSaveBytes(saveName: String, playerName: String, level: Int, day: Int, extraPad: Int = 0): ByteArray {
        val sn = saveName.toByteArray(Charsets.UTF_8)
        val pn = playerName.toByteArray(Charsets.UTF_8)
        val bb = ByteBuffer.allocate(12 + 4 + sn.size + 4 + pn.size + 8 + extraPad).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0x52445257) // "WRDR"
        bb.putInt(1174)
        bb.putInt(1174)
        bb.putInt(sn.size)
        bb.put(sn)
        bb.putInt(pn.size)
        bb.put(pn)
        bb.putInt(level)
        bb.putFloat(((day - 1).coerceAtLeast(0) * 24).toFloat())
        return bb.array()
    }

    @Test
    fun resolveCopyDirForModule_requiresRequestedModuleToExistInCopy() {
        val copyDir = tmp.newFolder("install_copy")
        File(copyDir, "mb_warband_wse2_x64.exe").writeBytes(byteArrayOf(0x4D, 0x5A))
        File(copyDir, "Modules/Native").mkdirs()

        // Native exists in copy -> uses copyDir (case-insensitive).
        assertEquals(copyDir.absolutePath, R4StartupRunner.resolveCopyDirForModule(true, copyDir, "Native"))
        assertEquals(copyDir.absolutePath, R4StartupRunner.resolveCopyDirForModule(true, copyDir, "native"))

        // Non-Native module absent from copy -> falls back to SAF ("").
        assertEquals("", R4StartupRunner.resolveCopyDirForModule(true, copyDir, "Napoleonic Wars"))

        // Once copied, non-Native module is eligible.
        File(copyDir, "Modules/Napoleonic Wars").mkdirs()
        assertEquals(copyDir.absolutePath, R4StartupRunner.resolveCopyDirForModule(true, copyDir, "Napoleonic Wars"))

        // Disabled useCopy or missing exe -> always "".
        assertEquals("", R4StartupRunner.resolveCopyDirForModule(false, copyDir, "Native"))
        File(copyDir, "mb_warband_wse2_x64.exe").delete()
        assertEquals("", R4StartupRunner.resolveCopyDirForModule(true, copyDir, "Native"))
    }

    @Test
    fun saveManager_inspectSaveFileReadsBoundedHeaderAndHandlesUnreadableFiles() {
        val dir = tmp.newFolder("sav_bounded")
        val largeSav = File(dir, "sg00.sav")
        largeSav.writeBytes(makeValidSaveBytes("BigSave", "Ragnar", 25, 42, extraPad = 128 * 1024))

        val headerBytes = SaveManager.readHeaderBytes(largeSav)
        assertNotNull(headerBytes)
        assertTrue("Expected bounded read <= 8220 bytes, got ${headerBytes!!.size}", headerBytes.size <= 8220)

        val info = SaveManager.inspectSaveFile(largeSav)
        assertTrue(info.valid)
        assertEquals("Ragnar", info.playerName)
        assertEquals(25, info.playerLevel)
        assertEquals(42, info.day)

        // A directory in place of a save file must return valid=false cleanly instead of throwing.
        val unreadable = File(dir, "sg01.sav").apply { mkdirs() }
        assertNull(SaveManager.readHeaderBytes(unreadable))
        assertFalse(SaveManager.inspectSaveFile(unreadable).valid)
    }

    @Test
    fun updateModuleMenuSelectionModeIfPresent_preservesMissingProfileFallbackAndUpdatesExisting() {
        val filesDir = tmp.newFolder("menu_mode_guard")

        // When a module has no controls_prefs.json yet, updating menuSelectionMode must NOT create one
        // filled with defaults (otherwise it would shadow wse2_r6_prefs).
        assertFalse(
            LauncherViewModel.updateModuleMenuSelectionModeIfPresent(
                filesDir,
                "Napoleonic Wars",
                MenuSelectionMode.RADIAL
            )
        )
        assertFalse(ModuleProfileStore.hasControlsPrefs(filesDir, "Napoleonic Wars"))

        // When controls_prefs.json already exists, only menuSelectionMode changes and other prefs survive.
        val custom = ModuleControlsPrefs(
            touchOpacity = 0.85f,
            buttonScale = 1.25f,
            gyroEnabled = true,
            menuSelectionMode = MenuSelectionMode.PANEL
        )
        assertTrue(ModuleProfileStore.saveControlsPrefs(filesDir, "Napoleonic Wars", custom))
        assertTrue(
            LauncherViewModel.updateModuleMenuSelectionModeIfPresent(
                filesDir,
                "Napoleonic Wars",
                MenuSelectionMode.PREVIEW
            )
        )
        val reloaded = ModuleProfileStore.loadControlsPrefs(filesDir, "Napoleonic Wars")
        assertEquals(MenuSelectionMode.PREVIEW, reloaded.menuSelectionMode)
        assertEquals(0.85f, reloaded.touchOpacity, 0.001f)
        assertEquals(1.25f, reloaded.buttonScale, 0.001f)
        assertTrue(reloaded.gyroEnabled)
    }

    @Test
    fun controlsEditorCodec_resetClearsExistingJsonSoStaleButtonsDoNotResurrect() {
        val preReset = """
            {
              "version": 3,
              "buttons": { "stale_mod_btn": [0.5, 0.5, 0.1, 1] },
              "meta": { "stale_mod_btn": { "label": "Old" } }
            }
        """.trimIndent()
        val defaults = ControlsEditorCodec.defaultButtons()
        // Passing existingJson = null (after reset) drops stale unknown buttons/meta.
        val serializedAfterReset = ControlsEditorCodec.serializeLayout(defaults, TouchThemeSpec(), existingJson = null)
        val root = JSONObject(serializedAfterReset)
        assertFalse(root.getJSONObject("buttons").has("stale_mod_btn"))
        assertFalse(root.getJSONObject("meta").has("stale_mod_btn"))
        // Contrast: passing preReset keeps it (verifying why clearing existingLayoutJson on reset matters).
        val serializedWithOld = ControlsEditorCodec.serializeLayout(defaults, TouchThemeSpec(), existingJson = preReset)
        assertTrue(JSONObject(serializedWithOld).getJSONObject("buttons").has("stale_mod_btn"))
    }

    @Test
    fun moduleProfileStore_sanitizedButtonIconKeyMatchesIconFileStem() {
        val filesDir = tmp.newFolder("icon_keys")
        val rawId = "mod.shield bash/1"
        val key = ModuleProfileStore.sanitizedButtonIconKey(rawId)
        assertEquals("mod_shield_bash_1", key)
        val file = ModuleProfileStore.buttonIconFile(filesDir, "Native", rawId)
        assertEquals("$key.png", file.name)
    }

    @Test
    fun characterFileCodec_stripsUtf8BomAndSkipsInvalidNumericEdits() {
        val rawWithBom = "\uFEFFcharfile_version = 1\r\nname = Hero\r\nstrength = 14\r\n"
        val doc = CharacterFileCodec.parse(rawWithBom)
        val byKey = doc.fields.associateBy { it.key }
        assertTrue("charfile_version should be parsed without BOM", byKey.containsKey("charfile_version"))
        assertFalse("charfile_version must not be numeric/editable stat", byKey.getValue("charfile_version").isNumeric)
        assertTrue(byKey.getValue("strength").isNumeric)

        // Blank or "-" numeric drafts must not corrupt the serialized character file.
        val strengthLine = byKey.getValue("strength").lineIndex
        val afterBlank = CharacterFileCodec.serialize(doc, mapOf(strengthLine to ""))
        assertTrue(afterBlank.contains("strength = 14\r\n"))
        val afterDash = CharacterFileCodec.serialize(doc, mapOf(strengthLine to "-"))
        assertTrue(afterDash.contains("strength = 14\r\n"))
        val afterValid = CharacterFileCodec.serialize(doc, mapOf(strengthLine to "20"))
        assertTrue(afterValid.contains("strength = 20\r\n"))
    }

    @Test
    fun preparedZipVerifier_rejectsOrphanPartsAndReplacesCorruptTextures() {
        val soDir = tmp.newFolder("so_orphan")
        val texDir = tmp.newFolder("tex_orphan")
        val soBytes = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 1, 2, 3)
        val keyBytes = "lifter-key".toByteArray()
        val texBytes = "VALID_ETC2_TEXTURE_PAYLOAD".toByteArray()

        // 1. Orphan .so without matching .key must be refused cleanly.
        val orphanManifest = JSONObject()
            .put("format", 1)
            .put("files", JSONObject().put("exe_w0.so", PreparedZipVerifier.sha256Hex(soBytes)))
            .toString()
        val orphanZip = makeZip(
            mapOf(
                "manifest.json" to orphanManifest.toByteArray(),
                "exe_w0.so" to soBytes
            )
        )
        val orphanRes = PreparedZipVerifier.verifyAndExtract(ByteArrayInputStream(orphanZip), soDir, texDir)
        assertFalse(orphanRes.ok)
        assertFalse(File(soDir, "exe_w0.so").exists())

        // 2. Corrupt 0-byte existing texture must be replaced by verified texture from zip.
        val texName = "0123456789abcdef.etc2"
        val existingTex = File(texDir, texName).apply { writeBytes(ByteArray(0)) }
        assertEquals(0L, existingTex.length())
        val validManifest = JSONObject()
            .put("format", 1)
            .put(
                "files",
                JSONObject()
                    .put("exe_w0.so", PreparedZipVerifier.sha256Hex(soBytes))
                    .put("exe_w0.key", PreparedZipVerifier.sha256Hex(keyBytes))
                    .put(texName, PreparedZipVerifier.sha256Hex(texBytes))
            )
            .toString()
        val validZip = makeZip(
            mapOf(
                "manifest.json" to validManifest.toByteArray(),
                "exe_w0.so" to soBytes,
                "exe_w0.key" to keyBytes,
                texName to texBytes
            )
        )
        val firstRes = PreparedZipVerifier.verifyAndExtract(ByteArrayInputStream(validZip), soDir, texDir)
        assertTrue(firstRes.error, firstRes.ok)
        assertEquals(1, firstRes.partsImported)
        assertEquals(1, firstRes.texturesImported)
        assertEquals(texBytes.size.toLong(), existingTex.length())

        // 3. Re-importing identical valid zip skips both part and texture (streaming hash match).
        val secondRes = PreparedZipVerifier.verifyAndExtract(ByteArrayInputStream(validZip), soDir, texDir)
        assertTrue(secondRes.error, secondRes.ok)
        assertEquals(0, secondRes.partsImported)
        assertEquals(0, secondRes.texturesImported)
    }

    private class StubHttpResponse(
        val statusLine: String,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0)
    )

    private class LoopbackHttpServer(
        private val handler: (path: String, headers: Map<String, String>) -> StubHttpResponse
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port: Int get() = serverSocket.localPort
        val host: String
            get() {
                val addr = serverSocket.inetAddress
                return if (addr is Inet6Address) "[${addr.hostAddress}]" else addr.hostAddress
            }

        private val thread = Thread({
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    socket.soTimeout = 5000
                    val reqBytes = ByteArrayOutputStream()
                    val input = socket.getInputStream()
                    var matched = 0
                    while (reqBytes.size() < 65536) {
                        val b = input.read()
                        if (b < 0) break
                        reqBytes.write(b)
                        matched = when {
                            (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                            (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                            b == '\r'.code -> 1
                            else -> 0
                        }
                        if (matched == 4) break
                    }
                    val rawHead = reqBytes.toString(Charsets.ISO_8859_1.name())
                    val lines = rawHead.split("\r\n")
                    val path = lines.firstOrNull()?.split(" ")?.getOrNull(1) ?: "/"
                    val headers = LinkedHashMap<String, String>()
                    for (i in 1 until lines.size) {
                        val line = lines[i]
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val k = line.substring(0, colon).trim().lowercase(Locale.US)
                            val v = line.substring(colon + 1).trim()
                            headers[k] = v
                        }
                    }

                    val resp = handler(path, headers)
                    val head = buildString {
                        append("HTTP/1.1 ").append(resp.statusLine).append("\r\n")
                        for ((k, v) in resp.headers) {
                            append(k).append(": ").append(v).append("\r\n")
                        }
                        append("Content-Length: ").append(resp.body.size).append("\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    val out = socket.getOutputStream()
                    out.write(head.toByteArray(Charsets.ISO_8859_1))
                    if (resp.body.isNotEmpty()) {
                        out.write(resp.body)
                    }
                    out.flush()
                } catch (_: IOException) {
                    // Ignore transient client disconnect during shutdown.
                } finally {
                    runCatching { socket.close() }
                }
            }
        }, "test-loopback-http").apply {
            isDaemon = true
            start()
        }

        override fun close() {
            runCatching { serverSocket.close() }
            runCatching { thread.join(1000) }
        }
    }

    @Test
    fun r4NativeHttpRequest_handles3xxWithoutLocationAndStripsAuthOnCrossOriginRedirect() {
        val targetReceivedAuth = AtomicReference<String?>("UNSET")
        val targetReceivedCustom = AtomicReference<String?>(null)
        LoopbackHttpServer { path, headers ->
            if (path == "/final") {
                targetReceivedAuth.set(headers["authorization"])
                targetReceivedCustom.set(headers["x-test"])
                StubHttpResponse("200 OK", body = "ok-final".toByteArray(Charsets.UTF_8))
            } else {
                StubHttpResponse("404 Not Found")
            }
        }.use { targetServer ->
            val targetPort = targetServer.port
            val targetHost = targetServer.host
            LoopbackHttpServer { path, _ ->
                when (path) {
                    "/noloc" -> StubHttpResponse("302 Found", body = "no-location".toByteArray(Charsets.UTF_8))
                    "/redir" -> StubHttpResponse(
                        "302 Found",
                        headers = mapOf("Location" to "http://$targetHost:$targetPort/final")
                    )
                    else -> StubHttpResponse("404 Not Found")
                }
            }.use { originServer ->
                val originPort = originServer.port
                val originHost = originServer.host

                // 1. 302 without Location must return status 302 + body (not null from disconnect-before-read).
                val noLoc = R4Native.httpRequest(
                    method = "GET",
                    url = "http://$originHost:$originPort/noloc",
                    extraHeaders = "",
                    body = null,
                    connectTimeoutMs = 3000,
                    readTimeoutMs = 3000
                )
                assertNotNull("302 without Location must not fail with null", noLoc)
                val status1 = ByteBuffer.wrap(noLoc!!, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                assertEquals(302, status1)
                assertEquals("no-location", String(noLoc, 4, noLoc.size - 4, Charsets.UTF_8))

                // 2. Cross-origin (different port) redirect must succeed and strip Authorization while keeping X-Test.
                val redir = R4Native.httpRequest(
                    method = "GET",
                    url = "http://$originHost:$originPort/redir",
                    extraHeaders = "Authorization: Bearer secret\r\nX-Test: hello",
                    body = null,
                    connectTimeoutMs = 3000,
                    readTimeoutMs = 3000
                )
                assertNotNull(redir)
                val status2 = ByteBuffer.wrap(redir!!, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                assertEquals(200, status2)
                assertEquals("ok-final", String(redir, 4, redir.size - 4, Charsets.UTF_8))
                assertNull("Authorization header must be stripped on cross-origin redirect", targetReceivedAuth.get())
                assertEquals("hello", targetReceivedCustom.get())
            }
        }
    }

    @Test
    fun stringResources_validXmlFormatSpecifiersAndCoreLocaleCoverage() {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("android/app/src/main/res")
        )
        val resDir = candidates.firstOrNull { it.isDirectory }
        assertNotNull("Could not locate android/app/src/main/res from ${File(".").absolutePath}", resDir)

        val fmtRegex = Regex("""%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(?:\.(\d+))?([a-zA-Z%])""")
        fun formatSignature(text: String, formatted: Boolean): List<Pair<Int, String>> {
            if (!formatted) return emptyList()
            var pos = 0
            val out = ArrayList<Pair<Int, String>>()
            for (m in fmtRegex.findAll(text)) {
                val conv = m.groupValues[5]
                if (conv == "%") continue
                val idx = m.groupValues[1].toIntOrNull() ?: ++pos
                out.add(idx to conv)
            }
            return out.sortedBy { it.first }
        }

        val dbf = DocumentBuilderFactory.newInstance()
        fun loadDir(dir: File): Map<String, Pair<String, Boolean>> {
            val out = LinkedHashMap<String, Pair<String, Boolean>>()
            dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }?.sortedBy { it.name }?.forEach { xmlFile ->
                val doc = dbf.newDocumentBuilder().parse(xmlFile)
                if (doc.documentElement.tagName != "resources") return@forEach
                val nodes = doc.documentElement.getElementsByTagName("string")
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as org.w3c.dom.Element
                    val name = el.getAttribute("name")
                    val formatted = el.getAttribute("formatted") != "false"
                    val value = el.textContent ?: ""
                    assertTrue("Empty string '$name' in ${xmlFile.path}", value.isNotBlank())
                    out[name] = value to formatted
                }
            }
            return out
        }

        val base = loadDir(File(resDir!!, "values"))
        assertTrue("Expected >500 base strings", base.size > 500)

        val fullLocales = listOf("values-ru", "values-de", "values-es", "values-ja", "values-pt", "values-pt-rBR", "values-zh-rCN")
        val allLocaleDirs = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("values-") }?.sortedBy { it.name } ?: emptyList()
        for (locDir in allLocaleDirs) {
            val locStrings = loadDir(locDir)
            for ((k, pair) in locStrings) {
                val basePair = base[k] ?: continue
                assertEquals(
                    "Format specifier mismatch for '$k' in ${locDir.name}",
                    formatSignature(basePair.first, basePair.second),
                    formatSignature(pair.first, pair.second)
                )
            }
            if (locDir.name in fullLocales) {
                val missing = base.keys.filter { it != "app_name" && it !in locStrings }
                assertTrue("Missing keys in ${locDir.name}: $missing", missing.isEmpty())
            }
        }
    }
}
