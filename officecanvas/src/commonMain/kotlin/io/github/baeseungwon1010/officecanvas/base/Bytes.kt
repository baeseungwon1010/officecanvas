package io.github.baeseungwon1010.officecanvas.base

/** Where bytes are written: a file or stream on Android, memory on the web. */
internal fun interface ByteSink {
    fun write(b: ByteArray, off: Int, len: Int)
}

internal fun ByteSink.write(b: ByteArray) = write(b, 0, b.size)

/** A growing byte array (what java.io.ByteArrayOutputStream was used for). */
internal class ByteBuilder(initial: Int = 64) : ByteSink {
    private var buf = ByteArray(maxOf(initial, 16))
    var size = 0
        private set

    private fun room(n: Int) {
        if (size + n > buf.size) {
            val want = maxOf(buf.size.toLong() * 2, size.toLong() + n)
            if (want > Int.MAX_VALUE - 8) throw OutOfMemoryError("byte array too large")
            buf = buf.copyOf(want.toInt())
        }
    }

    fun write(b: Int) { room(1); buf[size++] = b.toByte() }
    override fun write(b: ByteArray, off: Int, len: Int) { room(len); b.copyInto(buf, size, off, off + len); size += len }
    fun write(b: ByteArray) = write(b, 0, b.size)
    fun reset() { size = 0 }
    fun toByteArray(): ByteArray = buf.copyOf(size)
    fun writeTo(out: ByteSink) = out.write(buf, 0, size)
    /** The bytes written, without copying (valid up to [size], until the next write). */
    fun array(): ByteArray = buf
    fun decodeUtf8(): String = buf.decodeToString(0, size)

    fun le16(v: Int) { write(v and 0xFF); write(v ushr 8 and 0xFF) }
    fun le32(v: Long) { for (i in 0 until 4) write((v ushr (8 * i)).toInt() and 0xFF) }
    fun be32(v: Long) { for (i in 3 downTo 0) write((v ushr (8 * i)).toInt() and 0xFF) }
}

/** Bytes read at any place: a mapped file on Android, an array anywhere. */
internal abstract class ByteSource {
    abstract val size: Int
    abstract operator fun get(i: Int): Byte
    /** [len] bytes from [start]. */
    open fun copy(start: Int, len: Int): ByteArray = ByteArray(len) { get(start + it) }
    open fun close() {}
}

internal class ArraySource(private val a: ByteArray) : ByteSource() {
    override val size get() = a.size
    override fun get(i: Int) = a[i]
    override fun copy(start: Int, len: Int) = a.copyOfRange(start, start + len)
}

/** Big-endian reads from an array (font tables). */
internal fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
internal fun ByteArray.le16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.le16s(i: Int): Short = le16(i).toShort()
internal fun ByteArray.le32(i: Int): Int = le16(i) or (le16(i + 2) shl 16)
internal fun ByteArray.le64(i: Int): Long = (le32(i).toLong() and 0xFFFFFFFFL) or (le32(i + 4).toLong() shl 32)
internal fun ByteArray.be16(i: Int): Int = (u8(i) shl 8) or u8(i + 1)
internal fun ByteArray.be16s(i: Int): Short = be16(i).toShort()
internal fun ByteArray.be32(i: Int): Int = (u8(i) shl 24) or (u8(i + 1) shl 16) or (u8(i + 2) shl 8) or u8(i + 3)

/** Big-endian reads at any place of an array, as ByteBuffer's absolute gets (an index past the end throws). */
internal class BigEndian(private val a: ByteArray) {
    fun get(i: Int): Byte = a[i]
    fun getShort(i: Int): Short = (((a[i].toInt() and 0xFF) shl 8) or (a[i + 1].toInt() and 0xFF)).toShort()
    fun getInt(i: Int): Int = (a[i].toInt() shl 24) or ((a[i + 1].toInt() and 0xFF) shl 16) or ((a[i + 2].toInt() and 0xFF) shl 8) or (a[i + 3].toInt() and 0xFF)
}

/** A fixed-size little-endian buffer written in order (what ByteBuffer.allocate(n).order(LITTLE_ENDIAN) was used for). */
internal class LeBuffer(size: Int) {
    private val a = ByteArray(size)
    private var pos = 0
    fun position(p: Int): LeBuffer { pos = p; return this }
    fun put(b: ByteArray): LeBuffer { b.copyInto(a, pos); pos += b.size; return this }
    fun put(b: Byte): LeBuffer { a[pos++] = b; return this }
    fun put(b: Int): LeBuffer = put(b.toByte())
    fun putShort(v: Short): LeBuffer = putShort(v.toInt())
    fun putShort(v: Int): LeBuffer { a[pos++] = v.toByte(); a[pos++] = (v shr 8).toByte(); return this }
    fun putChar(c: Char): LeBuffer = putShort(c.code)
    fun putInt(v: Int): LeBuffer { for (i in 0 until 4) a[pos++] = (v ushr (8 * i)).toByte(); return this }
    fun putLong(v: Long): LeBuffer { for (i in 0 until 8) a[pos++] = (v ushr (8 * i)).toByte(); return this }
    fun array(): ByteArray = a
}
