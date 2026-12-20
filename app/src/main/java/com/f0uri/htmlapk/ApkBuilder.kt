package com.f0uri.htmlapk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.android.apksig.ApkSigner
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object ApkBuilder {
    private const val PLACEHOLDER = "ZZAPP_NAME_PLACEHOLDER_ZZZZZZZZ"

    fun build(ctx: Context, req: JSONObject, step: (Int) -> Unit): File {
        val name = req.optString("name").ifBlank { "التطبيق" }
        val html = req.optString("html")
        val config = JSONObject()
            .put("mode", req.optString("mode", "html"))
            .put("url", req.optString("url", ""))
            .put("orientation", req.optString("orientation", "unspecified"))
            .put("fullscreen", req.optBoolean("fullscreen"))
            .put("keepOn", req.optBoolean("keepOn"))
            .put("noZoom", req.optBoolean("noZoom", true))
            .toString()
        val icon = decodeIcon(req.optString("icon"))
        step(0)
        val unsigned = File(ctx.cacheDir, "unsigned.apk")
        rewriteTemplate(ctx, unsigned, html, config, icon, name)
        step(1)
        val (key, cert) = loadOrCreateKey(ctx)
        step(2)
        val outDir = File(ctx.getExternalFilesDir(null), "apks").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifBlank { "app" }
        val out = File(outDir, "$safe.apk")
        val signerConfig = ApkSigner.SignerConfig.Builder("htmlapk", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsigned)
            .setOutputApk(out)
            .setMinSdkVersion(26)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
        step(3)
        return out
    }

    private fun decodeIcon(iconB64: String): Bitmap? {
        if (iconB64.isBlank()) return null
        val raw = try {
            Base64.decode(iconB64.substringAfter(","), Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val src = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
        val side = minOf(src.width, src.height)
        if (side <= 0) return null
        return Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
    }

    private fun iconPng(icon: Bitmap, px: Int, cache: MutableMap<Int, ByteArray>): ByteArray =
        cache.getOrPut(px) {
            val scaled = Bitmap.createScaledBitmap(icon, px, px, true)
            val bos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }

    private fun rewriteTemplate(
        ctx: Context, out: File, html: String, config: String,
        icon: Bitmap?, appName: String
    ) {
        // Read the whole template first: the icon file names inside a release
        // APK are shortened by AAPT2 (res/9w.png, res/FS.png, ...), so the
        // real paths must be resolved from resources.arsc before rewriting.
        val entries = ArrayList<Triple<String, ByteArray, Int>>()
        val seen = HashSet<String>()
        ZipInputStream(ctx.assets.open("template.apk")).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                val n = entry.name
                if (!n.startsWith("META-INF/") && seen.add(n)) {
                    entries.add(Triple(n, zin.readBytes(), entry.method))
                }
                zin.closeEntry()
                entry = zin.nextEntry
            }
        }
        val arsc = entries.firstOrNull { it.first == "resources.arsc" }?.second
        val iconPaths: Map<String, Int> =
            if (icon != null && arsc != null) launcherIconPaths(arsc) else emptyMap()
        val pngCache = HashMap<Int, ByteArray>()
        ZipOutputStream(out.outputStream().buffered()).use { zout ->
            for ((n, original, method) in entries) {
                var data = original
                when {
                    n == "assets/index.html" -> data = html.toByteArray(Charsets.UTF_8)
                    n == "assets/config.json" -> data = config.toByteArray(Charsets.UTF_8)
                    n == "resources.arsc" -> data = patchAppName(data, appName)
                    icon != null && n in iconPaths ->
                        data = iconPng(icon, iconPaths.getValue(n), pngCache)
                    // Fallback only if resources.arsc could not be parsed:
                    // legacy unshortened names, sized by their density folder.
                    icon != null && iconPaths.isEmpty() && n.endsWith("ic_launcher.png") -> {
                        val px = when {
                            n.contains("xxxhdpi") -> 192
                            n.contains("xxhdpi") -> 144
                            n.contains("xhdpi") -> 96
                            n.contains("hdpi") -> 72
                            else -> 48
                        }
                        data = iconPng(icon, px, pngCache)
                    }
                }
                writeEntry(zout, n, data, method)
            }
            if ("assets/index.html" !in seen) writeEntry(zout, "assets/index.html", html.toByteArray(Charsets.UTF_8), ZipEntry.DEFLATED)
            if ("assets/config.json" !in seen) writeEntry(zout, "assets/config.json", config.toByteArray(Charsets.UTF_8), ZipEntry.DEFLATED)
        }
    }

    // Resolve mipmap/ic_launcher* entries in resources.arsc to their real
    // file paths inside the APK, with the pixel size for each density.
    // AAPT2 shortens release resource paths (res/mipmap-mdpi-v4/ic_launcher.png
    // becomes res/9w.png), so matching by file name never finds the icons.
    private fun launcherIconPaths(arsc: ByteArray): Map<String, Int> {
        val result = HashMap<String, Int>()
        try {
            if (u16(arsc, 0) != 0x0002) return result
            var globalPool: List<String>? = null
            var off = u16(arsc, 2)
            while (off + 8 <= arsc.size) {
                val type = u16(arsc, off)
                val headerSize = u16(arsc, off + 2)
                val size = u32(arsc, off + 4)
                if (size <= 0) break
                when (type) {
                    0x0001 -> if (globalPool == null) globalPool = stringPool(arsc, off)
                    0x0200 -> {
                        val pool = globalPool ?: return result
                        // Package header: chunk header(8) + id(4) + name(256),
                        // then typeStrings offset, lastPublicType, keyStrings.
                        val types = stringPool(arsc, off + u32(arsc, off + 268))
                        val keys = stringPool(arsc, off + u32(arsc, off + 276))
                        var poff = off + headerSize
                        while (poff + 8 <= off + size) {
                            val ptype = u16(arsc, poff)
                            val pHeader = u16(arsc, poff + 2)
                            val pSize = u32(arsc, poff + 4)
                            if (pSize <= 0) break
                            if (ptype == 0x0201) { // ResTable_type
                                val typeId = arsc[poff + 8].toInt() and 0xFF
                                val typeName = types.getOrNull(typeId - 1)
                                if (typeName == "mipmap") {
                                    val entryCount = u32(arsc, poff + 12)
                                    val entriesStart = u32(arsc, poff + 16)
                                    // ResTable_config density: u16 at config+14,
                                    // config starts right after the fixed fields.
                                    val density = u16(arsc, poff + 20 + 14)
                                    val px = if (density > 0) density * 48 / 160 else 192
                                    for (i in 0 until entryCount) {
                                        val eo = u32(arsc, poff + pHeader + i * 4)
                                        if (eo == -1) continue
                                        val e = poff + entriesStart + eo
                                        val eSize = u16(arsc, e)
                                        val eFlags = u16(arsc, e + 2)
                                        if (eFlags and 0x0001 != 0) continue // complex
                                        val key = keys.getOrNull(u32(arsc, e + 4)) ?: continue
                                        if (!key.startsWith("ic_launcher")) continue
                                        val v = e + eSize
                                        val dataType = arsc[v + 3].toInt() and 0xFF
                                        if (dataType != 0x03) continue // not a string
                                        val path = pool.getOrNull(u32(arsc, v + 4)) ?: continue
                                        if (path.endsWith(".png")) result[path] = px
                                    }
                                }
                            }
                            poff += pSize
                        }
                    }
                }
                off += size
            }
        } catch (e: Exception) {
            // Any parse failure falls back to legacy file-name matching.
            return emptyMap()
        }
        return result
    }

    private fun stringPool(arsc: ByteArray, off: Int): List<String> {
        val count = u32(arsc, off + 8)
        val flags = u32(arsc, off + 16)
        val stringsStart = u32(arsc, off + 20)
        val utf8 = flags and 0x100 != 0
        return (0 until count).map { i ->
            var p = off + stringsStart + u32(arsc, off + 28 + i * 4)
            if (utf8) {
                // Two length prefixes (char count, byte count), 1-2 bytes each.
                repeat(2) { p += if (arsc[p].toInt() and 0x80 != 0) 2 else 1 }
                var end = p
                while (arsc[end].toInt() != 0) end++
                String(arsc, p, end - p, Charsets.UTF_8)
            } else {
                var len = u16(arsc, p); p += 2
                if (len and 0x8000 != 0) {
                    len = ((len and 0x7FFF) shl 16) or u16(arsc, p); p += 2
                }
                String(arsc, p, len * 2, Charsets.UTF_16LE)
            }
        }
    }

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun writeEntry(zout: ZipOutputStream, name: String, data: ByteArray, method: Int) {
        val e = ZipEntry(name)
        if (method == ZipEntry.STORED) {
            e.method = ZipEntry.STORED
            e.size = data.size.toLong()
            e.compressedSize = data.size.toLong()
            val crc = CRC32(); crc.update(data); e.crc = crc.value
        } else {
            e.method = ZipEntry.DEFLATED
        }
        zout.putNextEntry(e)
        zout.write(data)
        zout.closeEntry()
    }

    // Replace the placeholder app name inside resources.arsc in place.
    // AAPT2 stores the string pool as UTF-8; we keep the exact byte length
    // by padding with spaces, so all offsets stay valid.
    private fun patchAppName(arsc: ByteArray, appName: String): ByteArray {
        val ph = PLACEHOLDER.toByteArray(Charsets.UTF_8)
        val idx = indexOf(arsc, ph)
        if (idx < 0) return arsc
        var nameBytes = appName.toByteArray(Charsets.UTF_8)
        if (nameBytes.size > ph.size) {
            var cut = ph.size
            while (cut > 0 && (nameBytes[cut - 1].toInt() and 0xC0) == 0x80) cut--
            // avoid splitting a multi-byte char at the boundary
            nameBytes = appName.toByteArray(Charsets.UTF_8).copyOf(cut)
            while (nameBytes.isNotEmpty() && String(nameBytes, Charsets.UTF_8).contains('\uFFFD')) {
                nameBytes = nameBytes.copyOf(nameBytes.size - 1)
            }
        }
        val out = arsc.copyOf()
        for (i in ph.indices) out[idx + i] = if (i < nameBytes.size) nameBytes[i] else ' '.code.toByte()
        return out
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun loadOrCreateKey(ctx: Context): Pair<PrivateKey, X509Certificate> {
        val keyFile = File(ctx.filesDir, "signing.key")
        val certFile = File(ctx.filesDir, "signing.crt")
        if (keyFile.exists() && certFile.exists()) {
            val key = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(certFile.inputStream()) as X509Certificate
            return key to cert
        }
        val kpg = KeyPairGenerator.getInstance("RSA"); kpg.initialize(2048)
        val pair = kpg.generateKeyPair()
        val certDer = selfSignedCert(pair.public.encoded, pair.private)
        keyFile.writeBytes(pair.private.encoded)
        certFile.writeBytes(certDer)
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(certDer.inputStream()) as X509Certificate
        return pair.private to cert
    }

    // Minimal DER-encoded self-signed X.509 certificate (SHA256withRSA).
    private fun selfSignedCert(spki: ByteArray, key: PrivateKey): ByteArray {
        val algId = seq(oid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)) + nul())
        val name = seq(setOf(seq(oid(byteArrayOf(0x55, 0x04, 0x03)) + utf8("HtmlApk"))))
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis()
        val validity = seq(utcTime(fmt.format(Date(now - 86400000L))) + utcTime(fmt.format(Date(now + 30L * 365 * 86400000))))
        val tbs = seq(
            explicit(0, integer(BigInteger.valueOf(2))) +
                integer(BigInteger.valueOf(now)) +
                algId + name + validity + name + spki
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(tbs) }.sign()
        return seq(tbs + algId + bitString(sig))
    }

    private fun len(n: Int): ByteArray = when {
        n < 128 -> byteArrayOf(n.toByte())
        n < 256 -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }
    private fun tlv(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte()) + len(body.size) + body
    private fun seq(body: ByteArray) = tlv(0x30, body)
    private fun setOf(body: ByteArray) = tlv(0x31, body)
    private fun oid(body: ByteArray) = tlv(0x06, body)
    private fun nul() = byteArrayOf(0x05, 0x00)
    private fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun utcTime(s: String) = tlv(0x17, s.toByteArray(Charsets.US_ASCII))
    private fun explicit(n: Int, body: ByteArray) = tlv(0xA0 + n, body)
    private fun integer(v: BigInteger): ByteArray {
        var b = v.toByteArray()
        if (b.isEmpty()) b = byteArrayOf(0)
        return tlv(0x02, b)
    }
    private fun bitString(data: ByteArray) = tlv(0x03, byteArrayOf(0) + data)
}
