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
        val iconPngs = iconSizes(req.optString("icon"))
        step(0)
        val unsigned = File(ctx.cacheDir, "unsigned.apk")
        rewriteTemplate(ctx, unsigned, html, config, iconPngs, name)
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

    private fun iconSizes(iconB64: String): Map<String, ByteArray> {
        if (iconB64.isBlank()) return emptyMap()
        val raw = Base64.decode(iconB64.substringAfter(","), Base64.DEFAULT)
        val src = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return emptyMap()
        val side = minOf(src.width, src.height)
        val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val sizes = mapOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192)
        return sizes.mapValues { (_, px) ->
            val scaled = Bitmap.createScaledBitmap(square, px, px, true)
            val bos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }
    }

    private fun rewriteTemplate(
        ctx: Context, out: File, html: String, config: String,
        icons: Map<String, ByteArray>, appName: String
    ) {
        val zin = ZipInputStream(ctx.assets.open("template.apk"))
        val zout = ZipOutputStream(out.outputStream().buffered())
        val seen = HashSet<String>()
        var entry = zin.nextEntry
        while (entry != null) {
            val n = entry.name
            if (!n.startsWith("META-INF/") && seen.add(n)) {
                var data = zin.readBytes()
                when {
                    n == "assets/index.html" -> data = html.toByteArray(Charsets.UTF_8)
                    n == "assets/config.json" -> data = config.toByteArray(Charsets.UTF_8)
                    n == "resources.arsc" -> data = patchAppName(data, appName)
                    n.endsWith("ic_launcher.png") && icons.isNotEmpty() -> {
                        val density = icons.keys.firstOrNull { n.contains(it) }
                        if (density != null) data = icons[density]!!
                    }
                }
                writeEntry(zout, n, data, entry.method)
            }
            zin.closeEntry()
            entry = zin.nextEntry
        }
        zin.close()
        if ("assets/index.html" !in seen) writeEntry(zout, "assets/index.html", html.toByteArray(Charsets.UTF_8), ZipEntry.DEFLATED)
        if ("assets/config.json" !in seen) writeEntry(zout, "assets/config.json", config.toByteArray(Charsets.UTF_8), ZipEntry.DEFLATED)
        zout.close()
    }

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
