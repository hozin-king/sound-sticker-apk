package com.hozinking.soundsticker

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

/**
 * Trims a video to at most [maxSeconds] by remuxing (no re-encode):
 * sample data is copied from the source to a new MP4 until the time limit.
 * Video and audio tracks are both kept.
 */
object VideoTrim {

    data class Trimmed(val file: File, val durationSeconds: Double)

    fun durationSeconds(context: Context, uri: Uri): Double {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            return ms / 1000.0
        } finally {
            retriever.release()
        }
    }

    fun trim(context: Context, uri: Uri, maxSeconds: Double, outFile: File): Trimmed {
        val duration = durationSeconds(context, uri)
        val keepSeconds = minOf(duration, maxSeconds)
        val maxUs = (keepSeconds * 1_000_000).toLong()
        val extractor = MediaExtractor()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalArgumentException("tidak bisa buka video")
            pfd.use { extractor.setDataSource(it.fileDescriptor) }
            val trackMap = HashMap<Int, Int>()
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                extractor.selectTrack(i)
                trackMap[i] = muxer.addTrack(format)
            }
            if (trackMap.isEmpty()) throw IllegalArgumentException("video tidak punya track video/audio")
            muxer.start()
            val buffer = ByteBuffer.allocate(512 * 1024)
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                val trackIndex = extractor.sampleTrackIndex
                if (trackIndex < 0) break
                if (!trackMap.containsKey(trackIndex)) {
                    extractor.advance()
                    continue
                }
                if (extractor.sampleTime > maxUs) break
                info.offset = 0
                info.size = extractor.readSampleData(buffer, 0)
                if (info.size < 0) break
                info.presentationTimeUs = extractor.sampleTime
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(trackMap.getValue(trackIndex), buffer, info)
                extractor.advance()
            }
        } finally {
            try {
                muxer.stop()
            } catch (_: Exception) {
            }
            try {
                muxer.release()
            } catch (_: Exception) {
            }
            extractor.release()
        }
        return Trimmed(outFile, keepSeconds)
    }
}
