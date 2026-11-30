package io.github.baeseungwon1010.officecanvas.base

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * Our JPEG decoder against Android's (Skia, under Robolectric's native graphics), which the
 * converter uses on Android, on -Pofficecanvas.jpegCorpus: four-component (CMYK and YCCK)
 * pictures above all, which the JDK can't read, and pictures with ICC profiles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JpegAndroidTest {

    private fun components(jpeg: ByteArray): Int {
        var i = 2
        while (i + 10 < jpeg.size) {
            if (jpeg[i] != 0xFF.toByte()) { i++; continue }
            val m = jpeg[i + 1].toInt() and 0xFF
            if (m in 0xC0..0xC2) return jpeg[i + 9].toInt() and 0xFF
            if (m == 0xFF || m == 0x01 || m in 0xD0..0xD8) { i++; continue }
            i += 2 + (((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF))
        }
        return 0
    }

    @Test
    fun corpus() {
        val dir = System.getProperty("officecanvas.jpegCorpus")?.let { File(it) } ?: return
        var n = 0; var fails = 0; var worst = 0.0; var four = 0; var androidNs = 0L; var oursNs = 0L
        for (f in dir.listFiles().orEmpty().filter { it.name.endsWith(".jpg") }.sortedBy { it.name }) {
            val data = f.readBytes()
            if (hasIccProfile(data)) continue // Android converts those colors; we don't
            val t0 = System.nanoTime()
            val ref = decodeJpeg(data, 4_000_000) ?: continue
            val t1 = System.nanoTime()
            val ours = Jpeg.decode(data, 4_000_000)
            androidNs += t1 - t0; oursNs += System.nanoTime() - t1
            n++
            if (components(data) == 4) four++
            if (ours == null || ours.width != ref.width || ours.height != ref.height) {
                fails++; println("${f.name}: ours ${ours?.width}x${ours?.height}, Android ${ref.width}x${ref.height}"); continue
            }
            var sum = 0.0
            for (i in ref.argb.indices) for (sh in intArrayOf(0, 8, 16)) sum += abs(((ref.argb[i] shr sh) and 0xFF) - ((ours.argb[i] shr sh) and 0xFF))
            val d = sum / (3.0 * ref.argb.size)
            worst = maxOf(worst, d)
            if (d >= 3.0) { fails++; println("${f.name} (${components(data)} components): mean difference $d") }
        }
        println("jpeg vs Android: $n images ($four with four components), $fails over 3 levels, worst $worst; " +
            "decoding took ${oursNs / 1_000_000} ms, Android's ${androidNs / 1_000_000} ms")
        assertEquals(0, fails)
    }
}
