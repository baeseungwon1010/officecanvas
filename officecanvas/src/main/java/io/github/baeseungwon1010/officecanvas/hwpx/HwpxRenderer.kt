package io.github.baeseungwon1010.officecanvas.hwpx

import io.github.baeseungwon1010.officecanvas.util.openZip
import android.graphics.Bitmap
import android.graphics.Canvas
import io.github.baeseungwon1010.officecanvas.util.AndroidText
import io.github.baeseungwon1010.officecanvas.util.CanvasGfx
import io.github.baeseungwon1010.officecanvas.util.PageSource
import io.github.baeseungwon1010.officecanvas.util.PictureCache
import io.github.baeseungwon1010.officecanvas.util.SafeBitmaps
import io.github.baeseungwon1010.officecanvas.util.readCapped
import java.io.File
import io.github.baeseungwon1010.officecanvas.base.ZipArchive

/**
 * Draws an [HwpxDoc] to one [Bitmap] per page, or any page onto a canvas: the shared
 * [PageDrawer] drawing through [CanvasGfx].
 */
internal object HwpxRenderer {

    var DEBUG_LOG_DRAW_ERRORS: Boolean
        get() = PageDrawer.DEBUG_LOG_DRAW_ERRORS
        set(v) { PageDrawer.DEBUG_LOG_DRAW_ERRORS = v }

    /** Renders every page at [targetLongSidePx] on its longer edge, one at a time,
     *  via [onPage] — same streaming shape as SlideRenderer.render, for the same
     *  reason: a many-page document should not need every page's bitmap alive at
     *  once. Pages without a size are left out. */
    fun render(doc: HwpxDoc, hwpxFile: File, targetLongSidePx: Int, onPage: (index: Int, bitmap: Bitmap) -> Unit) {
        Pages(doc, hwpxFile, PageSource.RENDER_CACHE_BYTES).use { pages ->
            for (i in 0 until pages.pageCount) onPage(i, pages.render(i, targetLongSidePx))
        }
    }

    /**
     * A document opened for drawing, in reference pixels (each page's long side
     * [PageSource.REF_LONG_SIDE_PX] px) under the canvas's matrix: text is measured,
     * justified and squeezed there, so it sets the same at every zoom. Holds the zip
     * the pictures come from and decoded pictures. One thread at a time.
     */
    class Pages(doc: HwpxDoc, file: File, cacheBytes: Long) : PageSource {
        private val sheets = doc.pages.filter { it.widthHu > 0 && it.heightHu > 0 }
        // A .hwp is an OLE2 file, not a zip; its pictures travel inside the model.
        internal val zip: ZipArchive? = try { openZip(file) } catch (e: Exception) { null }
        internal val pictures = PictureCache(cacheBytes)
        /** BinData entry for each picture name, found once. */
        internal val entries = HashMap<String, ZipArchive.Entry?>()

        private fun scale(page: HwpxPage) = PageSource.REF_LONG_SIDE_PX.toDouble() / maxOf(page.widthHu, page.heightHu)

        override val pageCount get() = sheets.size
        override fun widthPt(index: Int) = sheets[index].widthHu / HU_PER_PT
        override fun heightPt(index: Int) = sheets[index].heightHu / HU_PER_PT
        override fun refPxPerPt(index: Int) = scale(sheets[index]) * HU_PER_PT

        override fun renderSize(index: Int, longSidePx: Int): Pair<Int, Int> {
            val page = sheets[index]
            val s = longSidePx.toDouble() / maxOf(page.widthHu, page.heightHu)
            return (page.widthHu * s).toInt().coerceAtLeast(1) to (page.heightHu * s).toInt().coerceAtLeast(1)
        }

        override fun drawRef(canvas: Canvas, index: Int) {
            val page = sheets[index]
            PageDrawer.draw(CanvasGfx(canvas, pictures), page, scale(page), source)
        }

        /** A picture's bytes from the document's zip: BinData/<id>.<ext>, the reference in the XML omitting the extension. */
        private val source = PageDrawer.Pictures { image ->
            val name = image.zipEntry
            val zip = zip
            if (name == null || zip == null) null else {
                // (Exactly that name before the extension: "image1" must not find image10.png.)
                val entry = entries.getOrPut(name) {
                    zip.entries().asSequence().firstOrNull { it.name == "BinData/$name" || it.name.startsWith("BinData/$name.") }
                }
                entry?.let { zip.readCapped(it, SafeBitmaps.MAX_IMAGE_BYTES) }
            }
        }

        override fun clearPictures() = pictures.clear()

        override fun close() {
            pictures.clear()
            zip?.close()
        }
    }

    private const val HU_PER_PT = HWPUNIT_PER_INCH / 72.0

    /** [span]'s width in HWPUNIT as it is drawn: for laying out text no layout was saved for. */
    internal fun widthHu(span: Span): Float = PageDrawer.widthHu(AndroidText, span)
}
