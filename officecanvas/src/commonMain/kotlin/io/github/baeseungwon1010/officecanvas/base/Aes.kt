package io.github.baeseungwon1010.officecanvas.base

/** AES (FIPS 197) with a 128-, 192- or 256-bit key, in CBC mode without padding (as PDF encryption uses it). */
internal class Aes(key: ByteArray) {
    private val rounds = when (key.size) { 16 -> 10; 24 -> 12; 32 -> 14; else -> throw IllegalArgumentException("AES key of ${key.size} bytes") }
    private val w = expand(key)

    fun cbcDecrypt(iv: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size - data.size % 16)
        var prev = iv.copyOf(16)
        val s = IntArray(16)
        for (b in out.indices step 16) {
            for (i in 0 until 16) s[i] = data.u8(b + i)
            decryptBlock(s)
            for (i in 0 until 16) out[b + i] = (s[i] xor prev.u8(i)).toByte()
            prev = data.copyOfRange(b, b + 16)
        }
        return out
    }

    fun cbcEncrypt(iv: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size - data.size % 16)
        val s = IntArray(16) { iv.u8(it) }
        for (b in out.indices step 16) {
            for (i in 0 until 16) s[i] = s[i] xor data.u8(b + i)
            encryptBlock(s)
            for (i in 0 until 16) out[b + i] = s[i].toByte()
        }
        return out
    }

    private fun expand(key: ByteArray): IntArray {
        val nk = key.size / 4
        val w = IntArray(4 * (rounds + 1))
        for (i in 0 until nk) w[i] = key.be32(4 * i)
        var rcon = 1
        for (i in nk until w.size) {
            var t = w[i - 1]
            if (i % nk == 0) {
                t = sub(t.rotateLeft(8)) xor (rcon shl 24)
                rcon = xtime(rcon)
            } else if (nk > 6 && i % nk == 4) t = sub(t)
            w[i] = w[i - nk] xor t
        }
        return w
    }

    private fun sub(t: Int) = (SBOX[t ushr 24 and 0xFF] shl 24) or (SBOX[t ushr 16 and 0xFF] shl 16) or (SBOX[t ushr 8 and 0xFF] shl 8) or SBOX[t and 0xFF]

    private fun addRoundKey(s: IntArray, r: Int) {
        for (c in 0 until 4) { val k = w[4 * r + c]; for (j in 0 until 4) s[4 * c + j] = s[4 * c + j] xor (k ushr (24 - 8 * j) and 0xFF) }
    }

    private fun encryptBlock(s: IntArray) {
        addRoundKey(s, 0)
        for (r in 1..rounds) {
            for (i in 0 until 16) s[i] = SBOX[s[i]]
            shiftRows(s, false)
            if (r != rounds) for (c in 0 until 4) mix(s, c, false)
            addRoundKey(s, r)
        }
    }

    private fun decryptBlock(s: IntArray) {
        addRoundKey(s, rounds)
        for (r in rounds - 1 downTo 0) {
            shiftRows(s, true)
            for (i in 0 until 16) s[i] = INV_SBOX[s[i]]
            addRoundKey(s, r)
            if (r != 0) for (c in 0 until 4) mix(s, c, true)
        }
    }

    /** The state is column by column: s[4 * column + row]. Row r turns left by r (right when [inverse]). */
    private fun shiftRows(s: IntArray, inverse: Boolean) {
        for (r in 1..3) {
            val row = IntArray(4) { s[4 * it + r] }
            for (c in 0 until 4) s[4 * c + r] = row[if (inverse) (c - r + 4) % 4 else (c + r) % 4]
        }
    }

    private fun mix(s: IntArray, c: Int, inverse: Boolean) {
        val a0 = s[4 * c]; val a1 = s[4 * c + 1]; val a2 = s[4 * c + 2]; val a3 = s[4 * c + 3]
        if (!inverse) {
            s[4 * c] = mul(a0, 2) xor mul(a1, 3) xor a2 xor a3
            s[4 * c + 1] = a0 xor mul(a1, 2) xor mul(a2, 3) xor a3
            s[4 * c + 2] = a0 xor a1 xor mul(a2, 2) xor mul(a3, 3)
            s[4 * c + 3] = mul(a0, 3) xor a1 xor a2 xor mul(a3, 2)
        } else {
            s[4 * c] = mul(a0, 14) xor mul(a1, 11) xor mul(a2, 13) xor mul(a3, 9)
            s[4 * c + 1] = mul(a0, 9) xor mul(a1, 14) xor mul(a2, 11) xor mul(a3, 13)
            s[4 * c + 2] = mul(a0, 13) xor mul(a1, 9) xor mul(a2, 14) xor mul(a3, 11)
            s[4 * c + 3] = mul(a0, 11) xor mul(a1, 13) xor mul(a2, 9) xor mul(a3, 14)
        }
    }

    private companion object {
        fun xtime(a: Int) = ((a shl 1) xor (if (a and 0x80 != 0) 0x1B else 0)) and 0xFF
        fun mul(a: Int, b: Int): Int { var x = a; var y = b; var r = 0; while (y != 0) { if (y and 1 != 0) r = r xor x; x = xtime(x); y = y ushr 1 }; return r }

        /** The S-box from its definition: the inverse in GF(2^8), then the affine map. */
        val SBOX = IntArray(256).also { box ->
            for (i in 0 until 256) {
                var inv = 0
                if (i != 0) for (j in 1 until 256) if (mul(i, j) == 1) { inv = j; break }
                var x = inv; var r = inv
                repeat(4) { x = ((x shl 1) or (x ushr 7)) and 0xFF; r = r xor x }
                box[i] = r xor 0x63
            }
        }
        val INV_SBOX = IntArray(256).also { inv -> for (i in 0 until 256) inv[SBOX[i]] = i }
    }
}
