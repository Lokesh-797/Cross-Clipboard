// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.graphics.Bitmap
import android.graphics.Color
import java.nio.charset.StandardCharsets

/**
 * Compact zero-dependency QR code generator (Byte mode, ECC Level L, Versions 1–6 up to 134 bytes).
 * Enough for crossclip://pair?ip=...&port=...&pin=...&n=... pairing links.
 */
object QrCode {
    private val EXP = IntArray(512)
    private val LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            EXP[i] = x
            LOG[x] = i
            x = x shl 1
            if (x >= 256) x = x xor 0x11d
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }

    // Version -> (size, dataCodewords, ecCodewordsPerBlock, numBlocks, alignCenter)
    private data class Spec(val ver: Int, val dataCw: Int, val ecCw: Int, val blocks: Int, val align: Int)
    private val SPECS = arrayOf(
        Spec(1, 19, 7, 1, -1),
        Spec(2, 34, 10, 1, 18),
        Spec(3, 55, 15, 1, 22),
        Spec(4, 80, 20, 1, 26),
        Spec(5, 108, 26, 1, 30),
        Spec(6, 136, 18, 2, 34)
    )

    private fun gfMul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

    private fun rsGenPoly(deg: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until deg) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], EXP[i])
            }
            poly = next
        }
        return poly
    }

    private fun rsEncode(data: IntArray, ecLen: Int): IntArray {
        val gen = rsGenPoly(ecLen)
        val res = IntArray(ecLen)
        for (b in data) {
            val factor = b xor res[0]
            System.arraycopy(res, 1, res, 0, ecLen - 1)
            res[ecLen - 1] = 0
            for (j in 0 until ecLen) res[j] = res[j] xor gfMul(gen[j + 1], factor)
        }
        return res
    }

    private fun encodeData(bytes: ByteArray, spec: Spec): IntArray {
        val bits = ArrayList<Int>()
        fun push(v: Int, len: Int) {
            for (i in len - 1 downTo 0) bits.add((v ushr i) and 1)
        }
        push(0b0100, 4) // Byte mode
        push(bytes.size, 8) // Versions 1–9 use 8-bit char count
        for (b in bytes) push(b.toInt() and 0xFF, 8)
        val totalDataBits = spec.dataCw * 8
        push(0, minOf(4, totalDataBits - bits.size))
        while (bits.size % 8 != 0) bits.add(0)
        val cw = IntArray(spec.dataCw)
        var i = 0
        while (i * 8 < bits.size && i < cw.size) {
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or bits[i * 8 + j]
            cw[i++] = v
        }
        val pads = intArrayOf(0xEC, 0x11)
        var pi = 0
        while (i < cw.size) {
            cw[i++] = pads[pi and 1]
            pi++
        }
        val blockSize = spec.dataCw / spec.blocks
        val dataBlocks = Array(spec.blocks) { bi -> cw.copyOfRange(bi * blockSize, (bi + 1) * blockSize) }
        val ecBlocks = Array(spec.blocks) { bi -> rsEncode(dataBlocks[bi], spec.ecCw) }
        val out = IntArray(spec.dataCw + spec.ecCw * spec.blocks)
        var pos = 0
        for (c in 0 until blockSize) for (bi in 0 until spec.blocks) out[pos++] = dataBlocks[bi][c]
        for (c in 0 until spec.ecCw) for (bi in 0 until spec.blocks) out[pos++] = ecBlocks[bi][c]
        return out
    }

    fun matrix(text: String): Array<BooleanArray>? {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val spec = SPECS.firstOrNull { bytes.size <= it.dataCw - 2 } ?: return null
        val size = 17 + 4 * spec.ver
        val grid = Array(size) { BooleanArray(size) }
        val used = Array(size) { BooleanArray(size) }

        fun setMod(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                grid[r][c] = dark
                used[r][c] = true
            }
        }

        fun finder(top: Int, left: Int) {
            for (r in -1..7) for (c in -1..7) {
                val dark = r in 0..6 && c in 0..6 && (r == 0 || r == 6 || c == 0 || c == 6 || (r in 2..4 && c in 2..4))
                setMod(top + r, left + c, dark)
            }
        }
        finder(0, 0)
        finder(0, size - 7)
        finder(size - 7, 0)

        if (spec.align > 0) {
            for (r in -2..2) for (c in -2..2) {
                val dark = r == -2 || r == 2 || c == -2 || c == 2 || (r == 0 && c == 0)
                setMod(spec.align + r, spec.align + c, dark)
            }
        }
        for (i in 8 until size - 8) {
            setMod(6, i, i % 2 == 0)
            setMod(i, 6, i % 2 == 0)
        }
        // Reserve format info & dark module
        setMod(4 * spec.ver + 9, 8, true)
        for (i in 0..8) {
            if (!used[8][i]) setMod(8, i, false)
            if (!used[i][8]) setMod(i, 8, false)
        }
        for (i in 0..7) {
            setMod(8, size - 1 - i, false)
            if (i < 7) setMod(size - 1 - i, 8, false)
        }

        // Write data bits using mask 0 ((r + c) % 2 == 0)
        val stream = encodeData(bytes, spec)
        var bitIdx = 0
        var col = size - 1
        var up = true
        while (col > 0) {
            if (col == 6) col--
            val rows = if (up) (size - 1 downTo 0) else (0 until size)
            for (r in rows) {
                for (dx in 0..1) {
                    val c = col - dx
                    if (used[r][c]) continue
                    val bit = if (bitIdx < stream.size * 8) {
                        val bi = bitIdx ushr 3
                        val off = 7 - (bitIdx and 7)
                        ((stream[bi] ushr off) and 1) == 1
                    } else false
                    bitIdx++
                    grid[r][c] = if ((r + c) % 2 == 0) !bit else bit
                }
            }
            col -= 2
            up = !up
        }

        // Format info for ECC Level L (01), Mask 0 (000) -> 0x77C4
        val fmt = 0x77C4
        for (i in 0..5) grid[8][i] = ((fmt ushr (14 - i)) and 1) == 1
        grid[8][7] = ((fmt ushr 8) and 1) == 1
        grid[8][8] = ((fmt ushr 7) and 1) == 1
        grid[7][8] = ((fmt ushr 6) and 1) == 1
        for (i in 0..5) grid[5 - i][8] = ((fmt ushr (5 - i)) and 1) == 1
        for (i in 0..6) grid[size - 1 - i][8] = ((fmt ushr (14 - i)) and 1) == 1
        for (i in 0..7) grid[8][size - 8 + i] = ((fmt ushr (7 - i)) and 1) == 1

        return grid
    }

    fun bitmap(text: String, pixelSize: Int = 420): Bitmap? {
        val m = matrix(text) ?: return null
        val n = m.size
        val quiet = 4
        val total = n + quiet * 2
        val scale = maxOf(1, pixelSize / total)
        val dim = total * scale
        val bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val pixels = IntArray(dim * dim) { Color.WHITE }
        for (r in 0 until n) {
            for (c in 0 until n) {
                if (!m[r][c]) continue
                val y0 = (r + quiet) * scale
                val x0 = (c + quiet) * scale
                for (dy in 0 until scale) {
                    val rowOff = (y0 + dy) * dim + x0
                    for (dx in 0 until scale) pixels[rowOff + dx] = Color.BLACK
                }
            }
        }
        bmp.setPixels(pixels, 0, dim, 0, 0, dim, dim)
        return bmp
    }
}
