package com.hozinking.soundsticker

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Video -> sound sticker pair (animated WebP 512x512 + Ogg/Opus).
 *
 * Video is trimmed to [MAX_SECONDS] first. The WebP ladder mirrors the
 * bot's trade-off (frames per second vs per-frame quality), re-decoding
 * for each step and keeping the first encode under the size budget.
 * Lossy VP8 has no alpha, so frames are center-cropped to fill the canvas
 * (see [FrameDecoder]) instead of padded transparent.
 */
object StickerEncoder {

    const val MAX_SECONDS = 15.0
    const val MAX_BYTES = 500 * 1024
    private const val BUDGET_BYTES = 475 * 1024 // margin under the WA limit
    private const val MAX_FRAMES = 150

    /** fps/quality ladder, best first (same shape as the bot's). */
    private val LADDER = listOf(
        15 to 50, 12 to 45, 10 to 40, 8 to 35, 6 to 30, 5 to 20
    )

    data class Result(
        val webp: ByteArray,
        val ogg: ByteArray,
        val seconds: Int,
        val waveform: ByteArray,
        val fps: Int,
        val quality: Int,
        val webpBytes: Int
    )

    @Throws(Exception::class)
    fun encode(context: Context, videoUri: Uri, onProgress: (String) -> Unit = {}): Result {
        val duration = VideoTrim.durationSeconds(context, videoUri)
        if (duration <= 0) throw IllegalArgumentException("tidak bisa baca durasi video")
        val trimmed = File(context.cacheDir, "trimmed.mp4")
        onProgress("memotong video (maks ${MAX_SECONDS.toInt()} detik)…")
        VideoTrim.trim(context, videoUri, MAX_SECONDS, trimmed)
        try {
            val keepSeconds = minOf(duration, MAX_SECONDS)
            onProgress("encode gambar…")
            var webp: ByteArray? = null
            var usedFps = 0
            var usedQuality = 0
            var smallestBytes = Int.MAX_VALUE
            for ((fps, quality) in LADDER) {
                if (fps * keepSeconds > MAX_FRAMES && fps != LADDER.last().first) continue
                onProgress("encode gambar ${fps}fps q$quality…")
                val candidate = encodeWebpAt(trimmed, fps, quality) ?: continue
                smallestBytes = minOf(smallestBytes, candidate.size)
                if (candidate.size <= BUDGET_BYTES) {
                    webp = candidate
                    usedFps = fps
                    usedQuality = quality
                    break
                }
            }
            val finalWebp = webp
                ?: throw IllegalStateException(
                    "video terlalu ramai: stiker terkecil ${smallestBytes / 1024} kb, masih di atas 500 kb, coba video lain"
                )
            onProgress("encode suara…")
            val audio = OpusEncoder.encode(trimmed)
            return Result(
                webp = finalWebp,
                ogg = audio.ogg,
                seconds = audio.seconds,
                waveform = audio.waveform,
                fps = usedFps,
                quality = usedQuality,
                webpBytes = finalWebp.size
            )
        } finally {
            trimmed.delete()
        }
    }

    /** One full encode at (fps, quality); null when no frames came out. */
    private fun encodeWebpAt(file: File, fps: Int, quality: Int): ByteArray? {
        val frames = mutableListOf<AnimatedWebP.Frame>()
        val frameMs = 1000 / fps
        FrameDecoder.decodeStreaming(file, fps, MAX_FRAMES) { bitmap, _ ->
            val payload = bitmapToVp8(bitmap, quality) ?: return@decodeStreaming
            frames.add(AnimatedWebP.Frame(payload, frameMs))
        }
        if (frames.isEmpty()) return null
        return AnimatedWebP.assemble(frames, 512, 512)
    }

    private fun bitmapToVp8(bitmap: Bitmap, quality: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        if (!bitmap.compress(format, quality, out)) return null
        return AnimatedWebP.extractVp8Payload(out.toByteArray())
    }
}
