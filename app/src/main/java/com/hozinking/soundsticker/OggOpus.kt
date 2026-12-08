package com.hozinking.soundsticker

/**
 * Ogg container writer for Opus, pure byte manipulation (no Android classes,
 * so it is unit-testable on the JVM). Follows RFC 7845: OpusHead + OpusTags
 * as the two header pages, then audio pages with Ogg lacing.
 *
 * Granule positions count decoded samples at 48 kHz, starting from 0
 * (same convention as ffmpeg/libopus output: the pre-skip is NOT added).
 */
object OggOpus {

    const val SAMPLE_RATE = 48_000

    /** Ogg CRC32: polynomial 0x04C11DB7, init 0, no reflection, no final xor. */
    private val crcTable: IntArray by lazy {
        IntArray(256) { i ->
            var r = i shl 24
            repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
            r
        }
    }

    fun crc32(data: ByteArray, offset: Int, length: Int): Int {
        var crc = 0
        for (i in offset until offset + length) {
            crc = (crc shl 8) xor crcTable[((crc ushr 24) xor (data[i].toInt() and 0xFF)) and 0xFF]
        }
        return crc
    }

    /**
     * Samples in one Opus packet, from its TOC byte (RFC 6716 §3.1).
     * Frame duration depends on the config; frame count on the code.
     * Note configs 12-15 (hybrid) only have 10/20 ms frames, unlike the
     * SILK/CELT ranges where duration follows config % 4.
     */
    fun packetSamples(packet: ByteArray): Int {
        if (packet.isEmpty()) return 0
        val toc = packet[0].toInt() and 0xFF
        val config = (toc shr 3) and 0x1F
        val code = toc and 0x03
        val frameMs = when (config) {
            12, 14 -> 10.0
            13, 15 -> 20.0
            in 0..11 -> when (config % 4) { 0 -> 10.0; 1 -> 20.0; 2 -> 40.0; else -> 60.0 }
            else -> when (config % 4) { 0 -> 2.5; 1 -> 5.0; 2 -> 10.0; else -> 20.0 }
        }
        val frames = when (code) {
            0 -> 1
            1, 2 -> 2
            else -> if (packet.size > 1) packet[1].toInt() and 0x3F else 1
        }
        return (frames * frameMs * SAMPLE_RATE / 1000.0).toInt()
    }

    private fun opusHead(channels: Int, preSkip: Int): ByteArray {
        val out = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[8] = 1 // version
        out[9] = channels.toByte()
        out[10] = (preSkip and 0xFF).toByte()
        out[11] = ((preSkip shr 8) and 0xFF).toByte()
        val rate = SAMPLE_RATE
        out[12] = (rate and 0xFF).toByte()
        out[13] = ((rate shr 8) and 0xFF).toByte()
        out[14] = ((rate shr 16) and 0xFF).toByte()
        out[15] = ((rate shr 24) and 0xFF).toByte()
        out[16] = 0 // output gain
        out[17] = 0
        out[18] = 0 // channel mapping family 0 (mono/stereo)
        return out
    }

    private fun opusTags(vendor: String): ByteArray {
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        val out = ByteArray(8 + 4 + vendorBytes.size + 4)
        "OpusTags".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        val len = vendorBytes.size
        out[8] = (len and 0xFF).toByte()
        out[9] = ((len shr 8) and 0xFF).toByte()
        out[10] = ((len shr 16) and 0xFF).toByte()
        out[11] = ((len shr 24) and 0xFF).toByte()
        vendorBytes.copyInto(out, 12)
        // user comment count = 0 (last 4 bytes stay zero)
        return out
    }

    /**
     * Writes one Ogg page. `packets` are complete packets that start on this
     * page (a packet is never split across pages here — Opus packets are far
     * smaller than the 64 KB page limit). `continued` marks a page that
     * continues a packet from the previous page (unused by this writer).
     */
    private fun writePage(
        out: MutableList<Byte>,
        headerType: Int,
        granule: Long,
        serial: Int,
        sequence: Int,
        packets: List<ByteArray>
    ) {
        // Build the lacing table: each packet contributes ceil(len/255)
        // segments, with a trailing zero segment when len % 255 == 0.
        val segments = mutableListOf<Int>()
        var payloadSize = 0
        for (packet in packets) {
            var remaining = packet.size
            while (remaining >= 255) {
                segments.add(255)
                remaining -= 255
            }
            segments.add(remaining)
            payloadSize += packet.size
        }
        require(segments.size <= 255) { "page would need ${segments.size} segments" }
        val page = mutableListOf<Byte>()
        page.addAll("OggS".toByteArray(Charsets.US_ASCII).toList())
        page.add(0) // version
        page.add(headerType.toByte())
        for (i in 0 until 8) page.add(((granule shr (8 * i)) and 0xFF).toByte())
        for (i in 0 until 4) page.add(((serial shr (8 * i)) and 0xFF).toByte())
        for (i in 0 until 4) page.add(((sequence shr (8 * i)) and 0xFF).toByte())
        page.addAll(byteArrayOf(0, 0, 0, 0).toList()) // CRC placeholder
        page.add(segments.size.toByte())
        segments.forEach { page.add(it.toByte()) }
        for (packet in packets) page.addAll(packet.toList())
        val bytes = page.toByteArray()
        val crc = crc32(bytes, 0, bytes.size)
        for (i in 0 until 4) bytes[22 + i] = ((crc shr (8 * i)) and 0xFF).toByte()
        out.addAll(bytes.toList())
    }

    /**
     * Wraps raw Opus packets (no Ogg framing) into a complete Ogg/Opus file.
     *
     * @param packets raw Opus packets in order, each one full frame(s)
     * @param preSkip samples the decoder must skip at the start (from the
     *        encoder's OpusHead, 0 when unknown)
     * @param channels 1 for mono (the app always encodes mono)
     */
    fun write(packets: List<ByteArray>, preSkip: Int, channels: Int = 1): ByteArray {
        require(channels == 1 || channels == 2) { "channels must be 1 or 2" }
        val serial = (System.currentTimeMillis() and 0xFFFFFFFFL).toInt()
        val out = mutableListOf<Byte>()
        var sequence = 0
        writePage(out, 0x02, 0, serial, sequence++, listOf(opusHead(channels, preSkip)))
        writePage(out, 0x00, 0, serial, sequence++, listOf(opusTags("SoundSticker")))

        var granule = 0L
        var pagePackets = mutableListOf<ByteArray>()
        var pageSegments = 0
        fun packetSegments(packet: ByteArray): Int {
            val full = packet.size / 255
            return full + 1 // final segment (possibly zero-length)
        }
        fun flush(last: Boolean) {
            if (pagePackets.isEmpty()) return
            writePage(out, if (last) 0x04 else 0x00, granule, serial, sequence++, pagePackets)
            pagePackets = mutableListOf()
            pageSegments = 0
        }
        for (packet in packets) {
            val segs = packetSegments(packet)
            if (pageSegments + segs > 255) flush(false)
            pagePackets.add(packet)
            pageSegments += segs
            granule += packetSamples(packet)
        }
        flush(true)
        return out.toByteArray()
    }
}
