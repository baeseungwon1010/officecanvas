package io.github.baeseungwon1010.officecanvas.base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.abs
import kotlin.random.Random

/** Our JPEG encoder against the JDK's (libjpeg's tables and 4:2:0 too): readable, as close to the source, as small. */
class JpegEncoderTest {

    private fun pixels(w: Int, h: Int, seed: Int): Pixels {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val r = Random(seed)
        val g = img.createGraphics()
        g.color = java.awt.Color.WHITE; g.fillRect(0, 0, w, h)
        repeat(30) {
            g.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)), w.toFloat(), h.toFloat(), java.awt.Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)))
            g.fillOval(r.nextInt(w), r.nextInt(h), r.nextInt(1, w + 1), r.nextInt(1, h + 1))
        }
        g.font = g.font.deriveFont(20f); g.color = java.awt.Color.BLACK; g.drawString("JPEG 한글 test", 3, h / 2)
        g.dispose()
        return Pixels(w, h, img.getRGB(0, 0, w, h, null, 0, w))
    }

    private fun jdk(p: Pixels, quality: Float): ByteArray {
        val img = BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, p.width, p.height, p.argb, 0, p.width) }
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { ios ->
            writer.output = ios
            val prm = writer.defaultWriteParam
            prm.compressionMode = ImageWriteParam.MODE_EXPLICIT; prm.compressionQuality = quality
            writer.write(null, IIOImage(img, null, null), prm)
        }
        writer.dispose()
        return out.toByteArray()
    }

    private fun meanDiff(a: IntArray, b: IntArray): Double {
        var sum = 0.0
        for (i in a.indices) for (sh in intArrayOf(0, 8, 16)) sum += abs(((a[i] shr sh) and 0xFF) - ((b[i] shr sh) and 0xFF))
        return sum / (3.0 * a.size)
    }

    @Test
    fun `the JDK reads what it writes, as close to the source and about as small as the JDK's own`() {
        for ((i, size) in listOf(1 to 1, 17 to 9, 16 to 16, 64 to 48, 333 to 217, 800 to 600).withIndex()) {
            val src = pixels(size.first, size.second, i)
            val ours = JpegEncoder.encode(src, 90)!!
            val read = ImageIO.read(ours.inputStream())
            assertNotNull("$size: the JDK can't read it", read)
            assertEquals(size.first, read.width); assertEquals(size.second, read.height)
            val theirs = jdk(src, 0.9f)
            val dOurs = meanDiff(src.argb, read.getRGB(0, 0, read.width, read.height, null, 0, read.width))
            val ref = ImageIO.read(theirs.inputStream())
            val dTheirs = meanDiff(src.argb, ref.getRGB(0, 0, ref.width, ref.height, null, 0, ref.width))
            assertTrue("$size: ours off by $dOurs, the JDK's by $dTheirs", dOurs <= dTheirs + 0.5)
            if (size.first * size.second >= 64 * 48) assertTrue("$size: ours ${ours.size} bytes, the JDK's ${theirs.size}", ours.size <= theirs.size * 1.1)
            // Our decoder reads it as the JDK does.
            val back = Jpeg.decode(ours, Long.MAX_VALUE)!!
            assertTrue(meanDiff(back.argb, read.getRGB(0, 0, read.width, read.height, null, 0, read.width)) < 1.5)
        }
    }

    @Test
    fun `flat and noisy images, every byte value, and too big`() {
        val flat = Pixels(40, 40, IntArray(1600) { 0xFF336699.toInt() })
        val back = ImageIO.read(JpegEncoder.encode(flat)!!.inputStream())
        assertTrue(meanDiff(flat.argb, back.getRGB(0, 0, 40, 40, null, 0, 40)) < 1.0)
        // Noise makes the largest coefficients and 0xFF bytes in the data (stuffed).
        val r = Random(7)
        val noise = Pixels(97, 61, IntArray(97 * 61) { r.nextInt() or (0xFF shl 24) })
        assertNotNull(ImageIO.read(JpegEncoder.encode(noise, 100)!!.inputStream()))
        assertNotNull(ImageIO.read(JpegEncoder.encode(noise, 1)!!.inputStream()))
        assertNull(JpegEncoder.encode(Pixels(70_000, 1, IntArray(70_000))))
    }
}
