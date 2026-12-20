package org.wse2.android.launcher

import java.io.File
import java.util.Locale

/**
 * Multiplayer CD-Keys persisted in WSE2's virtual Windows registry hive (`wse2/user/NTUSER.DAT`),
 * matching `engine/include/wse/recomp/shim_advapi.h` (`HKEY_CURRENT_USER\Software\MountAndBladeWarbandKeys`).
 *
 * The app never ships or bundles any CD-keys (BYOA): players enter their own retail keys here
 * so Warband, Napoleonic Wars, and Viking Conquest can authenticate with multiplayer servers.
 */
data class WarbandSerialKeys(
    val warband: String = "",
    val napoleonicWars: String = "",
    val vikingConquest: String = ""
) {
    val configuredCount: Int
        get() = listOf(warband, napoleonicWars, vikingConquest).count { it.isNotBlank() }
}

internal object WarbandKeysStore {
    private const val HIVE_RELATIVE_PATH = "wse2/user/NTUSER.DAT"
    private const val KEYS_PATH = "HKEY_CURRENT_USER\\Software\\MountAndBladeWarbandKeys"
    private const val REG_SZ = 1
    private const val VAL_WARBAND = "serial_key"
    private const val VAL_NW = "serial_key_nw"
    private const val VAL_VC = "serial_key_vc"

    fun hiveFile(filesDir: File): File = File(filesDir, HIVE_RELATIVE_PATH)

    fun load(filesDir: File): WarbandSerialKeys {
        UserStorage.migrateLegacyUserDirIfNeeded(filesDir)
        val file = hiveFile(filesDir)
        if (!file.isFile) return WarbandSerialKeys()
        return try {
            parseKeys(file.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            WarbandSerialKeys()
        }
    }

    fun save(filesDir: File, keys: WarbandSerialKeys): Boolean {
        UserStorage.migrateLegacyUserDirIfNeeded(filesDir)
        val file = hiveFile(filesDir)
        return try {
            file.parentFile?.mkdirs()
            val existing = if (file.isFile) file.readText(Charsets.UTF_8) else ""
            val updated = updateHiveText(existing, keys)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(updated, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    internal fun parseKeys(hiveText: String): WarbandSerialKeys {
        val entries = parseHive(hiveText)
        val keyNode = entries[KEYS_PATH.lowercase(Locale.US)] ?: return WarbandSerialKeys()
        return WarbandSerialKeys(
            warband = decodeRegSz(keyNode.values[VAL_WARBAND]?.hex.orEmpty()),
            napoleonicWars = decodeRegSz(keyNode.values[VAL_NW]?.hex.orEmpty()),
            vikingConquest = decodeRegSz(keyNode.values[VAL_VC]?.hex.orEmpty())
        )
    }

    internal fun updateHiveText(hiveText: String, keys: WarbandSerialKeys): String {
        val entries = parseHive(hiveText)
        val mapKey = KEYS_PATH.lowercase(Locale.US)
        val node = entries.getOrPut(mapKey) { HiveKey(KEYS_PATH, linkedMapOf()) }

        fun applyValue(name: String, raw: String) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                node.values.remove(name)
            } else {
                node.values[name] = HiveValue(REG_SZ, encodeRegSz(trimmed), name)
            }
        }
        applyValue(VAL_WARBAND, keys.warband)
        applyValue(VAL_NW, keys.napoleonicWars)
        applyValue(VAL_VC, keys.vikingConquest)

        val sb = StringBuilder()
        sb.append("; WSE2 Android registry (shim_advapi.h): K <key>, V <type> <hex data> <name>\n")
        for ((_, k) in entries) {
            sb.append("K ").append(k.path).append('\n')
            for ((_, v) in k.values) {
                sb.append("V ").append(v.type).append(' ')
                    .append(v.hex.ifEmpty { "-" }).append(' ')
                    .append(v.name).append('\n')
            }
        }
        return sb.toString()
    }

    private data class HiveValue(val type: Int, val hex: String, val name: String)
    private data class HiveKey(val path: String, val values: LinkedHashMap<String, HiveValue>)

    private fun parseHive(text: String): LinkedHashMap<String, HiveKey> {
        val out = LinkedHashMap<String, HiveKey>()
        var currentKey: HiveKey? = null
        for (rawLine in text.split('\n')) {
            val line = rawLine.trimEnd('\r')
            if (line.startsWith("K ")) {
                val path = line.substring(2)
                currentKey = out.getOrPut(path.lowercase(Locale.US)) { HiveKey(path, linkedMapOf()) }
            } else if (line.startsWith("V ") && currentKey != null) {
                val a = line.indexOf(' ', 2)
                val b = if (a > 0) line.indexOf(' ', a + 1) else -1
                if (a > 0 && b > a) {
                    val type = line.substring(2, a).toIntOrNull() ?: continue
                    val hex = line.substring(a + 1, b)
                    val name = line.substring(b + 1)
                    currentKey.values[name.lowercase(Locale.US)] = HiveValue(type, hex, name)
                }
            }
        }
        return out
    }

    private fun encodeRegSz(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder((bytes.size + 1) * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        sb.append("00")
        return sb.toString()
    }

    private fun decodeRegSz(hex: String): String {
        if (hex.isEmpty() || hex == "-") return ""
        val n = hex.length / 2
        val bytes = ByteArray(n)
        var outLen = 0
        for (i in 0 until n) {
            val v = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: break
            if (v == 0) break
            bytes[outLen++] = v.toByte()
        }
        return String(bytes, 0, outLen, Charsets.UTF_8)
    }
}
