@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.baeseungwon1010.officecanvas.base

/** A message digest: MD5, SHA-256, SHA-384 or SHA-512 (what PDF encryption and picture keys use). */
internal abstract class Digest {
    private val pending = ByteBuilder(128)

    fun update(b: ByteArray): Digest { pending.write(b); return this }
    fun digest(b: ByteArray): ByteArray { update(b); return digest() }
    fun digest(): ByteArray { val r = hash(pending.toByteArray()); pending.reset(); return r }
    protected abstract fun hash(m: ByteArray): ByteArray

    companion object {
        fun of(name: String): Digest = when (name) {
            "MD5" -> Md5()
            "SHA-256" -> Sha256()
            "SHA-384" -> Sha512(384)
            "SHA-512" -> Sha512(512)
            else -> throw IllegalArgumentException(name)
        }
    }
}

/** [m] padded as MD5 and SHA-1/2 pad: 0x80, zeros, the bit length in [lenBytes] bytes, to a multiple of [block]. */
private fun pad(m: ByteArray, block: Int, lenBytes: Int, bigEndian: Boolean): ByteArray {
    val total = ((m.size + 1 + lenBytes + block - 1) / block) * block
    val p = m.copyOf(total)
    p[m.size] = 0x80.toByte()
    val bits = m.size.toLong() * 8
    for (i in 0 until 8) {
        val b = (bits ushr (8 * i)).toByte()
        if (bigEndian) p[total - 1 - i] = b else p[total - lenBytes + i] = b
    }
    return p
}

internal class Md5 : Digest() {
    override fun hash(m: ByteArray): ByteArray {
        val p = pad(m, 64, 8, bigEndian = false)
        var a0 = 0x67452301; var b0 = -0x10325477; var c0 = -0x67452302; var d0 = 0x10325476
        val x = IntArray(16)
        for (blk in p.indices step 64) {
            for (i in 0 until 16) x[i] = p.u8(blk + 4 * i) or (p.u8(blk + 4 * i + 1) shl 8) or (p.u8(blk + 4 * i + 2) shl 16) or (p.u8(blk + 4 * i + 3) shl 24)
            var a = a0; var b = b0; var c = c0; var d = d0
            for (i in 0 until 64) {
                val f: Int; val g: Int
                when (i / 16) {
                    0 -> { f = (b and c) or (b.inv() and d); g = i }
                    1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) % 16 }
                    2 -> { f = b xor c xor d; g = (3 * i + 5) % 16 }
                    else -> { f = c xor (b or d.inv()); g = (7 * i) % 16 }
                }
                val t = d; d = c; c = b
                b += (a + f + K[i] + x[g]).rotateLeft(S[i])
                a = t
            }
            a0 += a; b0 += b; c0 += c; d0 += d
        }
        val out = ByteArray(16)
        for ((k, v) in intArrayOf(a0, b0, c0, d0).withIndex()) for (j in 0 until 4) out[4 * k + j] = (v ushr (8 * j)).toByte()
        return out
    }

    private companion object {
        val S = intArrayOf(7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
            4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21)
        val K = IntArray(64) { (kotlin.math.abs(kotlin.math.sin((it + 1).toDouble())) * 4294967296.0).toLong().toInt() }
    }
}

internal class Sha256 : Digest() {
    override fun hash(m: ByteArray): ByteArray {
        val p = pad(m, 64, 8, bigEndian = true)
        val h = intArrayOf(0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19)
        val w = IntArray(64)
        for (blk in p.indices step 64) {
            for (t in 0 until 16) w[t] = p.be32(blk + 4 * t)
            for (t in 16 until 64) {
                val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
                val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
                w[t] = w[t - 16] + s0 + w[t - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (t in 0 until 64) {
                val t1 = hh + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) + ((e and f) xor (e.inv() and g)) + K[t] + w[t]
                val t2 = (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)) + ((a and b) xor (a and c) xor (b and c))
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        return ByteArray(32) { (h[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
    }

    private companion object {
        val K = uintArrayOf(
            0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u,
            0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
            0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u,
            0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
            0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu,
            0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
            0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u,
            0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
            0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u,
            0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
            0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u,
            0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
            0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u,
            0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
            0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u,
            0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u).asIntArray()
    }
}

/** SHA-512, or SHA-384 (its other start values, cut to 48 bytes). */
internal class Sha512(private val bits: Int) : Digest() {
    override fun hash(m: ByteArray): ByteArray {
        val p = pad(m, 128, 16, bigEndian = true)
        val h = (if (bits == 384) H384 else H512).copyOf()
        val w = LongArray(80)
        for (blk in p.indices step 128) {
            for (t in 0 until 16) w[t] = (p.be32(blk + 8 * t).toLong() shl 32) or (p.be32(blk + 8 * t + 4).toLong() and 0xFFFFFFFFL)
            for (t in 16 until 80) {
                val s0 = w[t - 15].rotateRight(1) xor w[t - 15].rotateRight(8) xor (w[t - 15] ushr 7)
                val s1 = w[t - 2].rotateRight(19) xor w[t - 2].rotateRight(61) xor (w[t - 2] ushr 6)
                w[t] = w[t - 16] + s0 + w[t - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (t in 0 until 80) {
                val t1 = hh + (e.rotateRight(14) xor e.rotateRight(18) xor e.rotateRight(41)) + ((e and f) xor (e.inv() and g)) + K[t] + w[t]
                val t2 = (a.rotateRight(28) xor a.rotateRight(34) xor a.rotateRight(39)) + ((a and b) xor (a and c) xor (b and c))
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        return ByteArray(bits / 8) { (h[it / 8] ushr (56 - 8 * (it % 8))).toByte() }
    }

    private companion object {
        val H512 = ulongArrayOf(
            0x6a09e667f3bcc908uL, 0xbb67ae8584caa73buL, 0x3c6ef372fe94f82buL, 0xa54ff53a5f1d36f1uL,
            0x510e527fade682d1uL, 0x9b05688c2b3e6c1fuL, 0x1f83d9abfb41bd6buL, 0x5be0cd19137e2179uL).asLongArray()
        val H384 = ulongArrayOf(
            0xcbbb9d5dc1059ed8uL, 0x629a292a367cd507uL, 0x9159015a3070dd17uL, 0x152fecd8f70e5939uL,
            0x67332667ffc00b31uL, 0x8eb44a8768581511uL, 0xdb0c2e0d64f98fa7uL, 0x47b5481dbefa4fa4uL).asLongArray()
        val K = ulongArrayOf(
            0x428a2f98d728ae22uL, 0x7137449123ef65cduL, 0xb5c0fbcfec4d3b2fuL, 0xe9b5dba58189dbbcuL,
            0x3956c25bf348b538uL, 0x59f111f1b605d019uL, 0x923f82a4af194f9buL, 0xab1c5ed5da6d8118uL,
            0xd807aa98a3030242uL, 0x12835b0145706fbeuL, 0x243185be4ee4b28cuL, 0x550c7dc3d5ffb4e2uL,
            0x72be5d74f27b896fuL, 0x80deb1fe3b1696b1uL, 0x9bdc06a725c71235uL, 0xc19bf174cf692694uL,
            0xe49b69c19ef14ad2uL, 0xefbe4786384f25e3uL, 0x0fc19dc68b8cd5b5uL, 0x240ca1cc77ac9c65uL,
            0x2de92c6f592b0275uL, 0x4a7484aa6ea6e483uL, 0x5cb0a9dcbd41fbd4uL, 0x76f988da831153b5uL,
            0x983e5152ee66dfabuL, 0xa831c66d2db43210uL, 0xb00327c898fb213fuL, 0xbf597fc7beef0ee4uL,
            0xc6e00bf33da88fc2uL, 0xd5a79147930aa725uL, 0x06ca6351e003826fuL, 0x142929670a0e6e70uL,
            0x27b70a8546d22ffcuL, 0x2e1b21385c26c926uL, 0x4d2c6dfc5ac42aeduL, 0x53380d139d95b3dfuL,
            0x650a73548baf63deuL, 0x766a0abb3c77b2a8uL, 0x81c2c92e47edaee6uL, 0x92722c851482353buL,
            0xa2bfe8a14cf10364uL, 0xa81a664bbc423001uL, 0xc24b8b70d0f89791uL, 0xc76c51a30654be30uL,
            0xd192e819d6ef5218uL, 0xd69906245565a910uL, 0xf40e35855771202auL, 0x106aa07032bbd1b8uL,
            0x19a4c116b8d2d0c8uL, 0x1e376c085141ab53uL, 0x2748774cdf8eeb99uL, 0x34b0bcb5e19b48a8uL,
            0x391c0cb3c5c95a63uL, 0x4ed8aa4ae3418acbuL, 0x5b9cca4f7763e373uL, 0x682e6ff3d6b2b8a3uL,
            0x748f82ee5defb2fcuL, 0x78a5636f43172f60uL, 0x84c87814a1f0ab72uL, 0x8cc702081a6439ecuL,
            0x90befffa23631e28uL, 0xa4506cebde82bde9uL, 0xbef9a3f7b2c67915uL, 0xc67178f2e372532buL,
            0xca273eceea26619cuL, 0xd186b8c721c0c207uL, 0xeada7dd6cde0eb1euL, 0xf57d4f7fee6ed178uL,
            0x06f067aa72176fbauL, 0x0a637dc5a2c898a6uL, 0x113f9804bef90daeuL, 0x1b710b35131c471buL,
            0x28db77f523047d84uL, 0x32caab7b40c72493uL, 0x3c9ebe0a15c9bebcuL, 0x431d67c49c100d4cuL,
            0x4cc5d4becb3e42b6uL, 0x597f299cfc657e2auL, 0x5fcb6fab3ad6faecuL, 0x6c44198c4a475817uL).asLongArray()
    }
}
