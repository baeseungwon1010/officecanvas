package io.github.baeseungwon1010.officecanvas.pdf

import io.github.baeseungwon1010.officecanvas.base.OutOfMemoryError

import io.github.baeseungwon1010.officecanvas.base.Deflate
import io.github.baeseungwon1010.officecanvas.base.Pixels

import io.github.baeseungwon1010.officecanvas.base.Crc32

import io.github.baeseungwon1010.officecanvas.base.encodeJpeg

import io.github.baeseungwon1010.officecanvas.base.decodeJpeg

import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.base.latin1Bytes


/**
 * Pictures (8.9) as files a word processor takes: JPEG data as it is, samples
 * (any bit depth, gray, RGB, CMYK, indexed, with a soft mask or as a stencil mask)
 * encoded as PNG, fax (CCITT) data decoded first. JPEG 2000 and JBIG2 data aren't decoded.
 */
internal object PdfImages {

    /** [data] is a PNG or JPEG file of [width] x [height] pixels. */
    /** A picture's file; [text] when it is text set as a picture (one color, the glyphs in a finer mask). */
    /**
     * A picture as a file's bytes, JPEG or PNG, made only when [data] or [png] is first asked for:
     * the passes that lay a converted document out only to measure it never need them, so a PNG
     * isn't compressed, a masked or CMYK JPEG isn't decoded and a drawing isn't drawn for them.
     * [width] and [height] are its size in pixels as the PDF gives it.
     */
    class Image(make: () -> Pair<ByteArray, Boolean>?, val width: Int, val height: Int, val text: Boolean = false) {
        constructor(data: ByteArray, png: Boolean, width: Int, height: Int, text: Boolean = false) : this({ data to png }, width, height, text)

        private val made: Pair<ByteArray, Boolean>? by lazy { try { make() } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null } }

        /** The bytes, or null when making them failed (out of memory, or nothing to draw with): the picture is then left out. */
        val data: ByteArray? get() = made?.first
        val png: Boolean get() = made?.second ?: true
    }

    const val MAX_PIXELS = 16_000_000L
    const val MAX_JPEG_PIXELS = 200_000_000L

    fun decode(doc: PdfDocument, s: PdfStream, fill: Int): Image? = try {
        val dec = doc.decode(s) ?: null
        dec?.let { build(doc, s.dict, it.bytes, it.imageCodec, it.codecParms, fill, doc.resolve(s.dict["SMask"]) as? PdfStream) }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    fun decodeInline(doc: PdfDocument, dict: PdfDict, raw: ByteArray, resources: PdfDict?, fill: Int): Image? = try {
        fun n(vararg k: String) = k.firstNotNullOfOrNull { dict[it] }
        val filters = when (val f = n("F", "Filter")) {
            is PdfName -> listOf(f.name); is PdfArray -> f.items.mapNotNull { (it as? PdfName)?.name }; else -> emptyList()
        }
        val parms = when (val p = n("DP", "DecodeParms")) { is PdfDict -> listOf(p); is PdfArray -> p.items.map { it as? PdfDict }; else -> emptyList() }
        val dec = PdfFilters.decode(raw, filters, parms)
        // Inline abbreviations, and named color spaces from the resources.
        val full: MutableMap<String, PdfObj> = HashMap()
        for ((k, v) in dict.map) full[when (k) { "W" -> "Width"; "H" -> "Height"; "BPC" -> "BitsPerComponent"; "CS" -> "ColorSpace"; "D" -> "Decode"; "IM" -> "ImageMask"; "I" -> "Interpolate"; else -> k }] = v
        (full["ColorSpace"] as? PdfName)?.name?.let { name ->
            full["ColorSpace"] = when (name) { "G" -> PdfName("DeviceGray"); "RGB" -> PdfName("DeviceRGB"); "CMYK" -> PdfName("DeviceCMYK"); "I" -> PdfName("Indexed")
                else -> doc.dict(resources?.get("ColorSpace"))?.get(name) ?: PdfName(name) }
        }
        build(doc, PdfDict(full), dec.bytes, dec.imageCodec, dec.codecParms, fill, null)
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    /** Pixels a CMYK JPEG is decoded to at most (halving it until it fits): six megapixels, 24 MB. */
    private const val MAX_RGB_PIXELS = 6_000_000L

    /** A CMYK JPEG decoded and encoded again as RGB (as PNG where it can't be encoded), with whether it
     *  is PNG; null where the platform can't decode it (a plain JVM) or it fails. */
    private fun rgbJpeg(data: ByteArray): Pair<ByteArray, Boolean>? = try {
        decodeJpeg(data, MAX_RGB_PIXELS)?.let { px ->
            encodeJpeg(px)?.let { it to false } ?: run {
                val rgb = ByteArray(px.width * px.height * 3)
                for (i in px.argb.indices) { val c = px.argb[i]; rgb[3 * i] = (c shr 16).toByte(); rgb[3 * i + 1] = (c shr 8).toByte(); rgb[3 * i + 2] = c.toByte() }
                png(rgb, px.width, px.height, false) to true
            }
        }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    /** A JPEG decoded, its soft mask applied as alpha, as PNG; null where the platform can't decode it or it fails. */
    private fun maskedJpeg(doc: PdfDocument, data: ByteArray, smask: PdfStream): Pair<ByteArray, Boolean>? = try {
        decodeJpeg(data, MAX_RGB_PIXELS)?.let { px ->
            val bw = px.width; val bh = px.height
            softMask(doc, smask, bw, bh)?.let { alpha ->
                val rgba = ByteArray(bw * bh * 4)
                for (i in 0 until bw * bh) {
                    val c = px.argb[i]
                    rgba[i * 4] = (c shr 16).toByte(); rgba[i * 4 + 1] = (c shr 8).toByte(); rgba[i * 4 + 2] = c.toByte(); rgba[i * 4 + 3] = alpha[i]
                }
                png(rgba, bw, bh, true) to true
            }
        }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    /** How many color components a color space has. */
    fun colorComponents(doc: PdfDocument, cs: PdfObj?): Int? = when (val c = doc.resolve(cs)) {
        is PdfName -> when (c.name) { "DeviceGray", "CalGray", "G" -> 1; "DeviceRGB", "CalRGB", "RGB", "Lab" -> 3; "DeviceCMYK", "CMYK" -> 4; else -> null }
        is PdfArray -> when ((doc.resolve(c[0]) as? PdfName)?.name) {
            "ICCBased" -> doc.dict(c[1])?.int("N") ?: 3
            "Indexed", "I" -> 1
            "Separation" -> 1
            "DeviceN" -> doc.array(c[1])?.size ?: 1
            "CalRGB", "Lab" -> 3
            "CalGray" -> 1
            "Pattern" -> 0
            else -> null
        }
        else -> null
    }

    /**
     * [b] as a JPEG file, or null when it isn't one: SOI, marker segments with lengths
     * that fit, a frame header, and scans up to EOI. Anything after EOI is cut off (a
     * file can carry another file there); data cut short ends where it ends, as
     * viewers show such a picture.
     */
    internal fun jpeg(b: ByteArray): ByteArray? {
        fun u8(i: Int) = b[i].toInt() and 0xFF
        if (b.size < 4 || u8(0) != 0xFF || u8(1) != 0xD8) return null
        var i = 2
        var frame = false
        while (i + 1 < b.size) {
            if (u8(i) != 0xFF) return null
            var m = u8(i + 1)
            if (m == 0xFF) { i++; continue } // fill byte
            when {
                m == 0xD9 -> return if (frame) b.copyOf(i + 2) else null
                m in 0xD0..0xD7 || m == 0x01 -> { i += 2; continue }
            }
            if (i + 3 >= b.size) return if (frame) b else null
            val len = (u8(i + 2) shl 8) or u8(i + 3)
            if (len < 2) return null
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) frame = true
            i += 2 + len
            if (m != 0xDA) continue
            if (!frame) return null
            // Entropy-coded data: a 0xFF in it is followed by 0 or a restart marker.
            while (i + 1 < b.size) {
                if (u8(i) == 0xFF) {
                    m = u8(i + 1)
                    if (m != 0 && m !in 0xD0..0xD7 && m != 0xFF) break
                }
                i++
            }
        }
        return if (frame) b else null
    }

    private fun build(doc: PdfDocument, d: PdfDict, raw: ByteArray, codec: String?, parms: PdfDict?, fill: Int, smask: PdfStream?): Image? {
        var data = raw
        val w = (doc.num(d["Width"]) ?: return null).toInt()
        val h = (doc.num(d["Height"]) ?: return null).toInt()
        if (w <= 0 || h <= 0) return null
        // JPEG data is handed on as it is, so a large one costs only its bytes. A CMYK JPEG in
        // Adobe's inverted coding (the PDF inverts it back with /Decode) is made RGB: LibreOffice
        // draws it dark. Android's decoder always takes CMYK as inverted, so one that isn't stays.
        if (codec == "DCTDecode") {
            if (w.toLong() * h > MAX_JPEG_PIXELS) return null
            // Copied into the output as it is, so it must be a JPEG, and no more than one.
            data = jpeg(raw) ?: return null
            val inverted = doc.array(d["Decode"])?.items?.map { doc.num(it) }?.let { it.size == 8 && (0 until 4).all { k -> it[2 * k] == 1.0 && it[2 * k + 1] == 0.0 } } == true
            val cmyk = colorComponents(doc, d["ColorSpace"]) == 4
            // With a soft mask, the mask is applied (where it's clear the picture is, not black).
            val jpeg = data
            if (smask != null && (!cmyk || inverted)) return Image({ maskedJpeg(doc, jpeg, smask) ?: (if (inverted && cmyk) rgbJpeg(jpeg) else null) ?: (jpeg to false) }, w, h)
            if (inverted && cmyk) return Image({ rgbJpeg(jpeg) ?: (jpeg to false) }, w, h)
            return Image(data, false, w, h)
        }
        if (w.toLong() * h > MAX_PIXELS) return null
        // Fax data (scans): decoded to the one bit a pixel it stands for.
        if (codec == "CCITTFaxDecode") {
            fun int(k: String, default: Int) = doc.num(parms?.get(k))?.toInt() ?: default
            fun bool(k: String) = (doc.resolve(parms?.get(k)) as? PdfBool)?.value == true
            // As many rows as the picture has, each its width: the fax data's own Rows and Columns
            // aren't trusted with how much is decoded (one bit can code a whole row).
            val columns = int("Columns", 1728)
            if (columns <= 0 || columns.toLong() * h > MAX_PIXELS) return null
            val rows = CcittFax.decode(raw, int("K", 0), columns, h, bool("BlackIs1"), bool("EncodedByteAlign")) ?: return null
            data = if (columns == w) rows else repack(rows, columns, w, h, white = if (bool("BlackIs1")) 0 else 1)
        } else if (codec != null) return null
        val mask = (doc.resolve(d["ImageMask"]) as? PdfBool)?.value == true
        val bpc = if (mask || codec == "CCITTFaxDecode") 1 else (doc.num(d["BitsPerComponent"])?.toInt() ?: 8).coerceIn(1, 16)
        val decode = doc.array(d["Decode"])?.items?.map { doc.num(it) ?: 0.0 }
        if (mask) {
            // A stencil: the fill color where the sample is 0 (or 1 with Decode [1 0]).
            val paintOn = if (decode != null && decode.size >= 2 && decode[0] > decode[1]) 1 else 0
            val rgba = ByteArray(w * h * 4)
            val rowBytes = (w + 7) / 8
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * rowBytes + x / 8
                val bit = if (i < data.size) (data[i].toInt() shr (7 - x % 8)) and 1 else 1
                val o = (y * w + x) * 4
                rgba[o] = (fill shr 16).toByte(); rgba[o + 1] = (fill shr 8).toByte(); rgba[o + 2] = fill.toByte()
                rgba[o + 3] = if (bit == paintOn) -1 else 0
            }
            return Image({ png(rgba, w, h, true) to true }, w, h)
        }
        val cs = doc.resolve(d["ColorSpace"])
        val model = ColorModel.of(doc, cs) ?: ColorModel.Device(1)
        val comps = model.components
        val rowBits = w.toLong() * comps * bpc
        val rowBytes = ((rowBits + 7) / 8).toInt()
        val maxV = (1 shl bpc) - 1
        // A soft mask finer than the picture sets the size: text exported as pictures
        // is a picture of one or two pixels of its color, with the glyphs in the mask.
        val mw = smask?.let { doc.num(it.dict["Width"])?.toInt() } ?: 0
        val mh = smask?.let { doc.num(it.dict["Height"])?.toInt() } ?: 0
        val finer = mw > w && mh > h && mw.toLong() * mh <= MAX_PIXELS
        val ow = if (finer) mw else w; val oh = if (finer) mh else h
        val alpha = smask?.let { softMask(doc, it, ow, oh) }
        val colors = IntArray(w * h)
        val samples = IntArray(comps)
        for (y in 0 until h) {
            val rowStart = y * rowBytes
            for (x in 0 until w) {
                for (k in 0 until comps) {
                    val bitPos = (x.toLong() * comps + k) * bpc
                    var v = sample(data, rowStart, bitPos, bpc)
                    if (decode != null && decode.size >= 2 * comps && model !is ColorModel.Indexed) {
                        val lo = decode[2 * k]; val hi = decode[2 * k + 1]
                        v = ((lo + v.toDouble() / maxV * (hi - lo)) * maxV).toInt().coerceIn(0, maxV)
                    }
                    samples[k] = v
                }
                colors[y * w + x] = model.rgb(samples, maxV)
            }
        }
        val out = ByteArray(ow * oh * if (alpha != null) 4 else 3)
        for (y in 0 until oh) for (x in 0 until ow) {
            val rgb = colors[(y.toLong() * h / oh).toInt() * w + (x.toLong() * w / ow).toInt()]
            val o = (y * ow + x) * if (alpha != null) 4 else 3
            out[o] = (rgb shr 16).toByte(); out[o + 1] = (rgb shr 8).toByte(); out[o + 2] = rgb.toByte()
            if (alpha != null) out[o + 3] = alpha[y * ow + x]
        }
        if (alpha != null && isShadow(out, alpha)) return null
        return Image({ png(out, ow, oh, alpha != null) to true }, ow, oh, text = finer && colors.all { it == colors[0] })
    }

    /**
     * One color, never close to opaque: a soft shadow or glow that a slide or
     * drawing program exported as a picture under a shape drawn on top. Without
     * that shape (vector drawings aren't converted) it would show as a gray blot.
     */
    private fun isShadow(rgba: ByteArray, alpha: ByteArray): Boolean {
        var maxA = 0
        for (a in alpha) maxA = maxOf(maxA, a.toInt() and 0xFF)
        if (maxA >= 200 || maxA == 0) return maxA == 0
        var i = 0
        while (i < rgba.size) {
            if (rgba[i] != rgba[0] || rgba[i + 1] != rgba[1] || rgba[i + 2] != rgba[2]) return false
            i += 4
        }
        return true
    }

    /** One-bit rows [from] pixels wide as rows [to] wide: cut, or filled out with [white]. */
    private fun repack(rows: ByteArray, from: Int, to: Int, h: Int, white: Int): ByteArray {
        val src = (from + 7) / 8; val dst = (to + 7) / 8
        val out = ByteArray(dst * h) { if (white == 1) -1 else 0 }
        for (y in 0 until h) for (x in 0 until minOf(from, to)) {
            val bit = (rows[y * src + x / 8].toInt() shr (7 - x % 8)) and 1
            val i = y * dst + x / 8
            out[i] = if (bit == 1) (out[i].toInt() or (0x80 ushr (x % 8))).toByte() else (out[i].toInt() and (0x80 ushr (x % 8)).inv()).toByte()
        }
        return out
    }

    private fun sample(data: ByteArray, rowStart: Int, bitPos: Long, bpc: Int): Int {
        if (bpc == 8) { val i = rowStart + bitPos.toInt() / 8; return if (i < data.size) data[i].toInt() and 0xFF else 0 }
        if (bpc == 16) { val i = rowStart + bitPos.toInt() / 8; return if (i + 1 < data.size) ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF) else 0 }
        val i = rowStart + (bitPos / 8).toInt()
        if (i >= data.size) return 0
        val shift = 8 - bpc - (bitPos % 8).toInt()
        return (data[i].toInt() shr shift) and ((1 shl bpc) - 1)
    }

    /** A soft mask's gray samples, scaled to [w] x [h]. */
    private fun softMask(doc: PdfDocument, s: PdfStream, w: Int, h: Int): ByteArray? {
        val mw = doc.num(s.dict["Width"])?.toInt() ?: return null
        val mh = doc.num(s.dict["Height"])?.toInt() ?: return null
        if (mw <= 0 || mh <= 0 || mw.toLong() * mh > MAX_PIXELS) return null
        val dec = doc.decode(s) ?: return null
        if (dec.imageCodec != null) return null
        val bpc = (doc.num(s.dict["BitsPerComponent"])?.toInt() ?: 8).coerceIn(1, 16)
        val rowBytes = ((mw.toLong() * bpc + 7) / 8).toInt()
        val maxV = (1 shl bpc) - 1
        // Its /Decode maps the samples ([1 0] inverts them: 0 opaque, the most transparent).
        val range = doc.array(s.dict["Decode"])?.items?.mapNotNull { doc.num(it) }?.takeIf { it.size >= 2 }
        val d0 = range?.get(0) ?: 0.0; val d1 = range?.get(1) ?: 1.0
        return ByteArray(w * h) { i ->
            val x = ((i % w).toLong() * mw / w).toInt(); val y = ((i / w).toLong() * mh / h).toInt()
            val v = d0 + sample(dec.bytes, y * rowBytes, x.toLong() * bpc, bpc).toDouble() / maxV * (d1 - d0)
            (v.coerceIn(0.0, 1.0) * 255 + 0.5).toInt().toByte()
        }
    }

    private sealed class ColorModel(val components: Int) {
        abstract fun rgb(s: IntArray, maxV: Int): Int

        class Device(n: Int) : ColorModel(n) {
            override fun rgb(s: IntArray, maxV: Int): Int {
                fun f(i: Int) = s[i].toDouble() / maxV
                return when (components) {
                    1 -> PdfPageReader.gray(f(0))
                    3 -> PdfPageReader.rgbOf(f(0), f(1), f(2))
                    4 -> PdfPageReader.cmyk(f(0), f(1), f(2), f(3))
                    else -> PdfPageReader.gray(1 - f(0))
                }
            }
        }

        class Indexed(private val base: ColorModel, private val lookup: ByteArray, private val hival: Int) : ColorModel(1) {
            override fun rgb(s: IntArray, maxV: Int): Int {
                val i = s[0].coerceIn(0, hival)
                val n = base.components
                val vals = IntArray(n) { k -> lookup.getOrNull(i * n + k)?.toInt()?.and(0xFF) ?: 0 }
                return base.rgb(vals, 255)
            }
        }

        /** A separation or DeviceN tint: dark where the tint is full. */
        class Tint(n: Int) : ColorModel(n) {
            override fun rgb(s: IntArray, maxV: Int): Int = PdfPageReader.gray(1 - s.maxOrNull()!!.toDouble() / maxV)
        }

        companion object {
            fun of(doc: PdfDocument, cs: PdfObj?, depth: Int = 0): ColorModel? {
                if (depth > 4) return null
                return when (val c = doc.resolve(cs)) {
                    is PdfName -> when (c.name) {
                        "DeviceGray", "CalGray", "G" -> Device(1); "DeviceRGB", "CalRGB", "RGB" -> Device(3); "DeviceCMYK", "CMYK" -> Device(4)
                        else -> null
                    }
                    is PdfArray -> when ((doc.resolve(c[0]) as? PdfName)?.name) {
                        "ICCBased" -> Device((doc.dict(c[1])?.int("N") ?: 3).let { if (it in setOf(1, 3, 4)) it else 3 })
                        "CalRGB", "Lab" -> Device(3)
                        "CalGray" -> Device(1)
                        "Indexed", "I" -> {
                            val base = of(doc, c[1], depth + 1) ?: Device(3)
                            val hival = doc.num(c[2])?.toInt()?.coerceIn(0, 255) ?: 255
                            val lookup = when (val l = doc.resolve(c[3])) { is PdfString -> l.bytes; is PdfStream -> doc.streamBytes(l) ?: ByteArray(0); else -> ByteArray(0) }
                            Indexed(base, lookup, hival)
                        }
                        "Separation" -> Tint(1)
                        "DeviceN" -> Tint(doc.array(c[1])?.size?.coerceIn(1, 32) ?: 1)
                        else -> null
                    }
                    else -> null
                }
            }
        }
    }

    /** An 8-bit RGB or RGBA PNG. */
    fun png(pixels: ByteArray, w: Int, h: Int, alpha: Boolean): ByteArray {
        val bpp = if (alpha) 4 else 3
        val raw = ByteArray((w * bpp + 1) * h)
        for (y in 0 until h) {
            raw[y * (w * bpp + 1)] = 0
            pixels.copyInto(raw, y * (w * bpp + 1) + 1, y * w * bpp, y * w * bpp + w * bpp)
        }
        return pngOf(raw, w, h, alpha)
    }

    /** [p] as an RGBA PNG. */
    fun png(p: Pixels): ByteArray {
        val w = p.width; val h = p.height
        val raw = ByteArray((w * 4 + 1) * h)
        var o = 0; var i = 0
        for (y in 0 until h) {
            raw[o++] = 0
            for (x in 0 until w) {
                val c = p.argb[i++]
                raw[o] = (c shr 16).toByte(); raw[o + 1] = (c shr 8).toByte(); raw[o + 2] = c.toByte(); raw[o + 3] = (c ushr 24).toByte()
                o += 4
            }
        }
        return pngOf(raw, w, h, alpha = true)
    }

    /** A PNG of [raw] rows, each a filter byte (none) and the pixels. */
    private fun pngOf(raw: ByteArray, w: Int, h: Int, alpha: Boolean): ByteArray {
        val z = Deflate.deflate(raw, zlib = true, fast = true)
        val out = ByteBuilder(z.size + 64)
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            fun int(v: Int) { out.write(v ushr 24); out.write(v ushr 16); out.write(v ushr 8); out.write(v) }
            int(data.size)
            val t = type.latin1Bytes()
            out.write(t); out.write(data)
            val crc = Crc32().update(t).update(data)
            int(crc.value.toInt())
        }
        val ihdr = ByteBuilder()
        fun int(v: Int) { ihdr.write(v ushr 24); ihdr.write(v ushr 16); ihdr.write(v ushr 8); ihdr.write(v) }
        int(w); int(h); ihdr.write(8); ihdr.write(if (alpha) 6 else 2); ihdr.write(0); ihdr.write(0); ihdr.write(0)
        chunk("IHDR", ihdr.toByteArray())
        chunk("IDAT", z)
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
