package io.github.baeseungwon1010.officecanvas.base

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/** Our inflate, deflate, CRC, digests and AES (shared with the web build) against the JDK's, on many inputs. */
class BaseVsJdkTest {

    /** Inputs of many kinds: empty, tiny, random, repetitive, text-like, long runs, past a deflate window and piece. */
    private val inputs: List<ByteArray> = run {
        val r = Random(42)
        val text = ("<w:p><w:r><w:t>The quick brown fox 다람쥐 헌 쳇바퀴에 타고파 0123456789</w:t></w:r></w:p>\n").encodeToByteArray()
        listOf(
            ByteArray(0), byteArrayOf(7), ByteArray(3) { 'a'.code.toByte() }, r.nextBytes(100), r.nextBytes(70_000),
            ByteArray(300_000) { 0 }, ByteArray(200_000) { (it % 251).toByte() },
            ByteArray(2_500_000) { text[it % text.size] },
            ByteArray(1_200_000) { if (r.nextInt(10) < 7) text[it % text.size] else r.nextInt().toByte() },
        ) + List(30) { k -> ByteArray(r.nextInt(1, 5000)) { if (k % 2 == 0) r.nextInt(4).toByte() else r.nextInt().toByte() } }
    }

    private fun jdkDeflate(b: ByteArray, nowrap: Boolean, level: Int = Deflater.DEFAULT_COMPRESSION): ByteArray {
        val d = Deflater(level, nowrap); d.setInput(b); d.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(1 shl 16)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end(); return out.toByteArray()
    }

    private fun jdkInflate(b: ByteArray, nowrap: Boolean): ByteArray {
        val i = Inflater(nowrap); i.setInput(b)
        val out = ByteArrayOutputStream(); val buf = ByteArray(1 shl 16)
        while (!i.finished()) { val n = i.inflate(buf); if (n == 0 && (i.needsInput() || i.needsDictionary())) break; out.write(buf, 0, n) }
        i.end(); return out.toByteArray()
    }

    @Test
    fun `inflate reads what the JDK deflates, at every level, raw or zlib`() {
        for (b in inputs) for (level in listOf(0, 1, 6, 9)) for (raw in listOf(true, false)) {
            assertArrayEquals("level $level raw $raw size ${b.size}", b, Inflate.inflate(jdkDeflate(b, raw, level), raw))
        }
    }

    @Test
    fun `the JDK inflates what deflate writes, and it is no bigger than the JDK's own by much`() {
        for (b in inputs) for (zlib in listOf(false, true)) {
            val ours = Deflate.deflate(b, zlib)
            assertArrayEquals("zlib $zlib size ${b.size}", b, jdkInflate(ours, !zlib))
            assertArrayEquals(b, Inflate.inflate(ours, !zlib))
            if (b.size > 10_000) assertTrue("size ${b.size}: ours ${ours.size}, JDK ${jdkDeflate(b, !zlib).size}", ours.size <= jdkDeflate(b, !zlib).size * 1.15 + 64)
        }
    }

    @Test
    fun `deflating in pieces gives what deflating at once does`() {
        for (b in inputs) {
            val out = ByteBuilder()
            val z = DeflateStream(out)
            var i = 0
            val r = Random(b.size)
            while (i < b.size) { val n = minOf(b.size - i, r.nextInt(1, 300_000)); z.write(b, i, n); i += n }
            z.finish()
            assertArrayEquals(b, jdkInflate(out.toByteArray(), true))
        }
    }

    @Test
    fun `cut short or bad data gives what was decoded, and bad data with nothing decoded is an error`() {
        val b = inputs[7]
        val z = jdkDeflate(b, false)
        val cut = Inflate.inflate(z.copyOf(z.size / 2), raw = false)
        assertTrue(cut.isNotEmpty() && cut.size < b.size)
        assertArrayEquals(b.copyOf(cut.size), cut)
        try { Inflate.inflate(byteArrayOf(0x78, 0x9C.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()), raw = false); throw AssertionError("no error") } catch (e: Inflate.DataException) { }
        // A limit stops it early.
        assertTrue(Inflate.inflate(z, raw = false, limit = 100_000).size in 100_001..b.size)
    }

    @Test
    fun `CRC-32 and the digests are the JDK's`() {
        for (b in inputs) {
            assertEquals(CRC32().apply { update(b) }.value, Crc32().update(b).value)
            for (alg in listOf("MD5", "SHA-256", "SHA-384", "SHA-512")) {
                assertArrayEquals("$alg size ${b.size}", MessageDigest.getInstance(alg).digest(b), Digest.of(alg).digest(b))
            }
        }
        // In parts, as PDF encryption feeds MD5.
        val d = Digest.of("MD5"); d.update(inputs[3]); d.update(inputs[4])
        assertArrayEquals(MessageDigest.getInstance("MD5").apply { update(inputs[3]); update(inputs[4]) }.digest(), d.digest())
    }

    @Test
    fun `AES-CBC is the JDK's, with 128-, 192- and 256-bit keys`() {
        val r = Random(7)
        for (keyLen in listOf(16, 24, 32)) repeat(20) {
            val key = r.nextBytes(keyLen); val iv = r.nextBytes(16); val data = r.nextBytes(16 * r.nextInt(1, 40))
            val enc = Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(data)
            assertArrayEquals(enc, Aes(key).cbcEncrypt(iv, data))
            assertArrayEquals(data, Aes(key).cbcDecrypt(iv, enc))
        }
    }

    @Test
    fun `UTF-16LE, bit sets and little-endian reads match Java's`() {
        val r = Random(7)
        repeat(2000) { n ->
            // Mostly surrogate halves, to exercise pairs, lone halves and odd lengths.
            val b = ByteArray(r.nextInt(0, 40)) { if (it % 2 == 1 && r.nextInt(3) > 0) (0xD8 + r.nextInt(8)).toByte() else r.nextInt(256).toByte() }
            assertEquals("case $n", String(b, Charsets.UTF_16LE), utf16le(b))
        }
        val ours = BitSet(); val jdk = java.util.BitSet()
        repeat(5000) { val i = r.nextInt(0, 100_000); ours.set(i); jdk.set(i) }
        for (i in -5 until 100_100) assertEquals(jdk[maxOf(i, 0)] && i >= 0, ours[i])
        val bytes = r.nextBytes(64)
        val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0..56) {
            assertEquals(bb.getShort(i).toInt() and 0xFFFF, bytes.le16(i))
            assertEquals(bb.getInt(i), bytes.le32(i))
            assertEquals(bb.getLong(i), bytes.le64(i))
        }
        for (d in listOf(0.0, 1.0, 45.0, -30.5, 359.999, 1e-9)) assertEquals(Math.toRadians(d), toRadians(d), 0.0)
    }
}
