package io.github.baeseungwon1010.officecanvas.base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.abs
import kotlin.random.Random

/**
 * Our JPEG decoder against the JDK's (javax.imageio), on images the JDK writes (baseline and
 * progressive, color and gray) and, given -Pofficecanvas.jpegCorpus=<dir>, on every .jpg there
 * that the JDK reads as three components or one. The two upsample chroma differently (the JDK
 * smooths it), so pixels are compared on average, not exactly.
 */
class JpegTest {

    private fun image(w: Int, h: Int, gray: Boolean, seed: Int): BufferedImage {
        val r = Random(seed)
        val img = BufferedImage(w, h, if (gray) BufferedImage.TYPE_BYTE_GRAY else BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = java.awt.Color.WHITE; g.fillRect(0, 0, w, h)
        repeat(30) {
            g.color = java.awt.Color(r.nextInt(256), r.nextInt(256), r.nextInt(256))
            g.fillOval(r.nextInt(w), r.nextInt(h), r.nextInt(1, w), r.nextInt(1, h))
        }
        g.font = g.font.deriveFont(24f); g.color = java.awt.Color.BLACK; g.drawString("JPEG 한글 test", 5, h / 2)
        g.dispose()
        return img
    }

    private fun write(img: BufferedImage, progressive: Boolean, quality: Float): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { ios ->
            writer.output = ios
            val p = writer.defaultWriteParam
            p.compressionMode = ImageWriteParam.MODE_EXPLICIT; p.compressionQuality = quality
            if (progressive) p.progressiveMode = ImageWriteParam.MODE_DEFAULT
            writer.write(null, IIOImage(img, null, null), p)
        }
        writer.dispose()
        return out.toByteArray()
    }

    /** Mean absolute difference per channel between our decoding and the JDK's. */
    private fun meanDiff(jpeg: ByteArray): Double? {
        if (hasIccProfile(jpeg)) return null // the JDK converts those colors; we (and Android) don't
        val ref = ImageIO.read(jpeg.inputStream()) ?: return null
        if (ref.raster.numBands != 1 && ref.raster.numBands != 3) return null
        val ours = Jpeg.decode(jpeg, Long.MAX_VALUE) ?: return Double.MAX_VALUE
        assertEquals(ref.width, ours.width); assertEquals(ref.height, ours.height)
        var sum = 0.0
        val gray = ref.raster.numBands == 1
        for (y in 0 until ref.height) for (x in 0 until ref.width) {
            val b = ours.argb[y * ours.width + x]
            // (getRGB would take gray as linear light and brighten it: compare the samples.)
            if (gray) { sum += 3 * abs(ref.raster.getSample(x, y, 0) - (b and 0xFF)); continue }
            val a = ref.getRGB(x, y)
            for (sh in intArrayOf(0, 8, 16)) sum += abs(((a shr sh) and 0xFF) - ((b shr sh) and 0xFF))
        }
        return sum / (3.0 * ref.width * ref.height)
    }

    @Test
    fun `matches the JDK on baseline and progressive, color and gray`() {
        for ((i, size) in listOf(64 to 48, 333 to 217, 17 to 9, 800 to 600).withIndex()) for (gray in listOf(false, true)) for (prog in listOf(false, true)) {
            val jpeg = write(image(size.first, size.second, gray, i), prog, 0.85f)
            val d = meanDiff(jpeg)!!
            assertTrue("$size gray=$gray progressive=$prog: mean difference $d", d < 1.5)
        }
    }

    @Test
    fun `halves until it fits, and damaged data is null or partial, never an exception`() {
        val jpeg = write(image(400, 300, false, 9), false, 0.9f)
        val half = Jpeg.decode(jpeg, 400L * 300 / 3)!!
        assertEquals(200, half.width); assertEquals(150, half.height)
        val odd = Jpeg.decode(write(image(401, 301, false, 9), false, 0.9f), 401L * 301 / 3)!!
        assertEquals(201, odd.width); assertEquals(151, odd.height)
        assertNull(Jpeg.decode(ByteArray(10), Long.MAX_VALUE))
        val r = Random(3)
        repeat(300) {
            val bad = jpeg.copyOf()
            repeat(r.nextInt(1, 20)) { bad[r.nextInt(bad.size)] = r.nextInt(256).toByte() }
            Jpeg.decode(bad.copyOf(r.nextInt(2, bad.size + 1)), 1_000_000)
        }
    }

    @Test
    fun `corpus`() {
        val dir = System.getProperty("officecanvas.jpegCorpus")?.let { File(it) } ?: return
        var n = 0; var worst = 0.0; var fails = 0
        for (f in dir.listFiles().orEmpty().filter { it.name.endsWith(".jpg") }.sortedBy { it.name }) {
            val d = try { meanDiff(f.readBytes()) } catch (e: Exception) { null } ?: continue
            n++
            if (d >= 3.0) { fails++; println("${f.name}: mean difference $d") }
            worst = maxOf(worst, if (d == Double.MAX_VALUE) 999.0 else d)
        }
        println("jpeg corpus: $n images, $fails over 3 levels, worst $worst")
        assertEquals(0, fails)
    }
}

/** Whether [jpeg] carries an ICC profile (an APP2 marker named ICC_PROFILE) before its first scan. */
internal fun hasIccProfile(jpeg: ByteArray): Boolean {
    var i = 2
    while (i + 4 < jpeg.size) {
        if (jpeg[i] != 0xFF.toByte()) { i++; continue }
        val m = jpeg[i + 1].toInt() and 0xFF
        if (m == 0xDA) return false
        if (m == 0xFF || m == 0x01 || m in 0xD0..0xD8) { i++; continue }
        val len = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
        if (m == 0xE2 && i + 15 < jpeg.size && String(jpeg, i + 4, 11, Charsets.US_ASCII) == "ICC_PROFILE") return true
        i += 2 + len
    }
    return false
}
