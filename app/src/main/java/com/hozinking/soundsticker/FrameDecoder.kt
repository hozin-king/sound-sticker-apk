package com.hozinking.soundsticker

import android.graphics.Bitmap
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File

/**
 * Decodes a video file to 512x512 Bitmaps at a target frame rate.
 * Frames are decoded with MediaCodec into an ImageReader surface
 * (YUV_420_888), converted to RGB, then center-cropped to fill 512x512.
 *
 * Streaming: each sampled frame is handed to [onFrame] and recycled right
 * after, so a 15 s clip never holds more than one Bitmap in memory.
 *
 * Center-crop (not transparent padding) is deliberate: lossy VP8 has no
 * alpha channel, so padding would come out black. Cropping keeps the
 * sticker clean and the file small.
 */
object FrameDecoder {

    /**
     * Calls [onFrame] for frames nearest to each 1/[fps] step, at most
     * [maxFrames] times. The Bitmap is recycled after [onFrame] returns.
     */
    fun decodeStreaming(file: File, fps: Int, maxFrames: Int, onFrame: (Bitmap, Long) -> Unit) {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        var videoTrack = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                videoTrack = i
                format = f
                break
            }
        }
        if (videoTrack < 0 || format == null) {
            extractor.release()
            throw IllegalArgumentException("tidak ada track video")
        }
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        extractor.selectTrack(videoTrack)

        val reader = ImageReader.newInstance(width, height, android.graphics.ImageFormat.YUV_420_888, 4)
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, reader.surface, null, 0)
            codec.start()
            val bufferInfo = MediaCodec.BufferInfo()
            val stepUs = 1_000_000L / fps
            var nextTargetUs = -1L
            var emitted = 0
            var inputDone = false
            var outputDone = false
            while (!outputDone && emitted < maxFrames) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outIndex >= 0 -> {
                        val pts = bufferInfo.presentationTimeUs
                        val image = reader.acquireLatestImage()
                        if (image != null) {
                            try {
                                if (nextTargetUs < 0) nextTargetUs = pts
                                if (pts >= nextTargetUs && emitted < maxFrames) {
                                    val bitmap = imageToSquareBitmap(image, width, height)
                                    try {
                                        onFrame(bitmap, pts)
                                    } finally {
                                        bitmap.recycle()
                                    }
                                    emitted++
                                    nextTargetUs += stepUs
                                }
                            } finally {
                                image.close()
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone) outputDone = true
                    }
                    else -> {
                    }
                }
            }
        } finally {
            try {
                codec.stop()
            } catch (_: Exception) {
            }
            codec.release()
            reader.close()
            extractor.release()
        }
    }

    private fun imageToSquareBitmap(
        image: android.media.Image,
        width: Int,
        height: Int
    ): Bitmap {
        val planes = image.planes
        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer
        val y = ByteArray(yBuffer.remaining()).also { yBuffer.get(it) }
        val u = ByteArray(uBuffer.remaining()).also { uBuffer.get(it) }
        val v = ByteArray(vBuffer.remaining()).also { vBuffer.get(it) }
        val argb = YuvConverter.toArgb(
            y, u, v, width, height,
            planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride
        )
        val full = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        // Center-crop to fill 512x512.
        val scale = maxOf(512f / width, 512f / height)
        val scaledW = (width * scale).toInt().coerceAtLeast(512)
        val scaledH = (height * scale).toInt().coerceAtLeast(512)
        val scaled = Bitmap.createScaledBitmap(full, scaledW, scaledH, true)
        if (scaled !== full) full.recycle()
        val x = (scaledW - 512) / 2
        val yOff = (scaledH - 512) / 2
        val square = Bitmap.createBitmap(scaled, x, yOff, 512, 512)
        if (square !== scaled) scaled.recycle()
        return square
    }
}
