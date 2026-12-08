package com.hozinking.soundsticker

/**
 * YUV_420_888 (limited range, BT.601) to ARGB8888, pure integer math.
 * Planes come from `ImageReader` as byte arrays with their row/pixel strides.
 * No Android classes: unit-testable on the JVM.
 */
object YuvConverter {

    /**
     * @param y luma plane bytes, row stride [yRowStride]
     * @param u chroma plane bytes, row stride [uvRowStride], pixel stride [uvPixelStride]
     * @param v chroma plane bytes, same strides as U
     * @return ARGB8888 pixels, row-major, size width*height
     */
    fun toArgb(
        y: ByteArray, u: ByteArray, v: ByteArray,
        width: Int, height: Int,
        yRowStride: Int, uvRowStride: Int, uvPixelStride: Int
    ): IntArray {
        val out = IntArray(width * height)
        for (row in 0 until height) {
            val yRow = row * yRowStride
            val uvRow = (row / 2) * uvRowStride
            for (col in 0 until width) {
                val yy = (y[yRow + col].toInt() and 0xFF) - 16
                val uvCol = (col / 2) * uvPixelStride
                val uu = (u[uvRow + uvCol].toInt() and 0xFF) - 128
                val vv = (v[uvRow + uvCol].toInt() and 0xFF) - 128
                // BT.601 limited-range, scaled by 256 and rounded.
                var r = (298 * yy + 409 * vv + 128) shr 8
                var g = (298 * yy - 100 * uu - 208 * vv + 128) shr 8
                var b = (298 * yy + 516 * uu + 128) shr 8
                r = r.coerceIn(0, 255)
                g = g.coerceIn(0, 255)
                b = b.coerceIn(0, 255)
                out[row * width + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }
}
