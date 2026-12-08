package com.hozinking.soundsticker

/**
 * 64-bar waveform for a sound sticker (the loudness bars WhatsApp shows).
 * Port of the bot's `waveformFromPcm`: signed 16-bit little-endian mono PCM
 * reduced to 64 values scaled 0-100, loudest bar always 100. Pure function.
 */
object Waveform {

    fun fromPcm(pcm: ShortArray, bars: Int = 64): ByteArray {
        val levels = DoubleArray(bars)
        if (pcm.isEmpty()) return ByteArray(bars)
        val perBar = maxOf(1, pcm.size / bars)
        for (bar in 0 until bars) {
            val from = bar * perBar
            val to = minOf(pcm.size, from + perBar)
            var sum = 0.0
            for (i in from until to) sum += kotlin.math.abs(pcm[i].toInt())
            levels[bar] = if (to > from) sum / (to - from) else 0.0
        }
        val peak = levels.maxOrNull() ?: 0.0
        val scale = if (peak > 0) peak else 1.0
        return ByteArray(bars) { ((levels[it] / scale) * 100).toInt().coerceIn(0, 100).toByte() }
    }

    /** Same as [fromPcm] but from interleaved little-endian PCM bytes. */
    fun fromPcmBytes(pcmBytes: ByteArray, bars: Int = 64): ByteArray {
        val samples = ShortArray(pcmBytes.size / 2) { i ->
            ((pcmBytes[i * 2].toInt() and 0xFF) or (pcmBytes[i * 2 + 1].toInt() shl 8)).toShort()
        }
        return fromPcm(samples, bars)
    }
}
