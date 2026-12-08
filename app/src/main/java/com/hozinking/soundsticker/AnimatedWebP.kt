package com.hozinking.soundsticker

/**
 * Animated WebP assembly, pure byte manipulation (no Android classes, so it
 * is unit-testable on the JVM).
 *
 * Mirrors what the bot's FFmpeg `libwebp` encoder does: every frame is a
 * complete picture. Each frame is first encoded on its own as a lossy
 * single-frame WebP (`Bitmap.compress` WEBP_LOSSY); the VP8 payload is then
 * lifted out and wrapped as an ANMF chunk. No `libwebp_anim` behaviour
 * (stale blocks) is involved.
 *
 * Layout: RIFF "WEBP" + VP8X (animation flag, canvas) + ANIM (loop forever)
 * + one ANMF per frame. Each ANMF frame is a full-canvas VP8 keyframe with
 * flags 0x08 (no alpha blending: the frame replaces the canvas).
 */
object AnimatedWebP {

    data class Frame(val vp8Payload: ByteArray, val durationMs: Int)

    private fun u16le(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun u24le(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(), ((v shr 16) and 0xFF).toByte()
    )

    private fun u32le(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
    )

    private fun chunk(tag: String, payload: ByteArray, out: MutableList<Byte>) {
        require(tag.length == 4) { "chunk tag must be 4 chars" }
        out.addAll(tag.toByteArray(Charsets.US_ASCII).toList())
        out.addAll(u32le(payload.size).toList())
        out.addAll(payload.toList())
        if (payload.size % 2 == 1) out.add(0)
    }

    /**
     * Extracts the VP8 payload from a single-frame lossy WebP file (the bytes
     * `Bitmap.compress(WEBP_LOSSY)` produces). Returns null for lossless
     * (VP8L) files or malformed input.
     */
    fun extractVp8Payload(webp: ByteArray): ByteArray? {
        if (webp.size < 12) return null
        if (String(webp, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(webp, 8, 4, Charsets.US_ASCII) != "WEBP") return null
        var pos = 12
        while (pos + 8 <= webp.size) {
            val tag = String(webp, pos, 4, Charsets.US_ASCII)
            val size = (webp[pos + 4].toInt() and 0xFF) or
                ((webp[pos + 5].toInt() and 0xFF) shl 8) or
                ((webp[pos + 6].toInt() and 0xFF) shl 16) or
                ((webp[pos + 7].toInt() and 0xFF) shl 24)
            if (pos + 8 + size > webp.size) return null
            if (tag == "VP8 ") return webp.copyOfRange(pos + 8, pos + 8 + size)
            if (tag == "VP8L") return null
            pos += 8 + size + (size % 2)
        }
        return null
    }

    /**
     * Assembles an animated, looping WebP from independent VP8 keyframes.
     * Every frame covers the full canvas.
     */
    fun assemble(frames: List<Frame>, canvasWidth: Int, canvasHeight: Int): ByteArray {
        require(frames.isNotEmpty()) { "no frames" }
        require(canvasWidth in 1..16383 && canvasHeight in 1..16383) { "canvas out of range" }
        val chunks = mutableListOf<Byte>()

        // VP8X: flags 0x02 = animation present; canvas size minus one.
        val vp8x = ByteArray(10)
        vp8x[0] = 0x02
        u24le(canvasWidth - 1).copyInto(vp8x, 4)
        u24le(canvasHeight - 1).copyInto(vp8x, 7)
        chunk("VP8X", vp8x, chunks)

        // ANIM: transparent background, loop forever (0).
        val anim = ByteArray(6)
        chunk("ANIM", anim, chunks)

        for (frame in frames) {
            // ANMF header is 16 bytes: X(2) Y(2) reserved(2) W-1(3) H-1(3)
            // duration(3) flags(1). The frame data is a complete "VP8 " chunk
            // (tag + size + payload), not the raw VP8 bitstream.
            val header = ByteArray(16)
            // frame X/Y offset: 0, 0 (bytes 0-3); bytes 4-5 reserved zero.
            u24le(canvasWidth - 1).copyInto(header, 6)
            u24le(canvasHeight - 1).copyInto(header, 9)
            u24le(frame.durationMs).copyInto(header, 12)
            header[15] = 0x08 // no alpha blending: frame replaces the canvas
            val frameChunk = mutableListOf<Byte>()
            chunk("VP8 ", frame.vp8Payload, frameChunk)
            val anmf = header + frameChunk.toByteArray()
            chunk("ANMF", anmf, chunks)
        }

        val body = chunks.toByteArray()
        val out = mutableListOf<Byte>()
        out.addAll("RIFF".toByteArray(Charsets.US_ASCII).toList())
        out.addAll(u32le(4 + body.size).toList())
        out.addAll("WEBP".toByteArray(Charsets.US_ASCII).toList())
        out.addAll(body.toList())
        return out.toByteArray()
    }

    data class Info(val frames: Int, val width: Int, val height: Int)

    /** Counts ANMF frames and reads the canvas size; null when not animated. */
    fun info(webp: ByteArray): Info? {
        if (webp.size < 12) return null
        if (String(webp, 8, 4, Charsets.US_ASCII) != "WEBP") return null
        var pos = 12
        var frames = 0
        var width = 0
        var height = 0
        while (pos + 8 <= webp.size) {
            val tag = String(webp, pos, 4, Charsets.US_ASCII)
            val size = (webp[pos + 4].toInt() and 0xFF) or
                ((webp[pos + 5].toInt() and 0xFF) shl 8) or
                ((webp[pos + 6].toInt() and 0xFF) shl 16) or
                ((webp[pos + 7].toInt() and 0xFF) shl 24)
            if (pos + 8 + size > webp.size) return null
            if (tag == "ANMF") frames++
            if (tag == "VP8X" && size >= 10) {
                width = ((webp[pos + 8 + 4].toInt() and 0xFF) or
                    ((webp[pos + 8 + 5].toInt() and 0xFF) shl 8) or
                    ((webp[pos + 8 + 6].toInt() and 0xFF) shl 16)) + 1
                height = ((webp[pos + 8 + 7].toInt() and 0xFF) or
                    ((webp[pos + 8 + 8].toInt() and 0xFF) shl 8) or
                    ((webp[pos + 8 + 9].toInt() and 0xFF) shl 16)) + 1
            }
            pos += 8 + size + (size % 2)
        }
        return if (frames > 0) Info(frames, width, height) else null
    }
}
