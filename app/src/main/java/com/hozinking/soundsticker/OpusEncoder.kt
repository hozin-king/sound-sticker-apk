package com.hozinking.soundsticker

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer

/**
 * Video audio track -> Ogg/Opus (mono, 48 kHz, 32 kbps), plus the 64-bar
 * waveform WhatsApp shows. Pure Android APIs, no FFmpeg:
 *
 *   MediaExtractor + MediaCodec decoder -> PCM -> resample to 48 kHz mono
 *   -> MediaCodec "audio/opus" encoder -> raw Opus packets
 *   -> [OggOpus] container.
 *
 * If the phone has no Opus encoder, this throws a clear error: the feature
 * cannot work on that device without one.
 */
object OpusEncoder {

    data class Result(val ogg: ByteArray, val waveform: ByteArray, val seconds: Int, val preSkip: Int)

    private const val OUT_RATE = 48_000
    private const val FRAME_SAMPLES = 960 // 20 ms at 48 kHz
    private const val BITRATE = 32_000

    fun encode(file: File): Result {
        val pcm48 = decodeToPcm48(file)
        if (pcm48.isEmpty()) throw IllegalArgumentException("video tidak ada suara")
        val waveform = Waveform.fromPcm(pcm48)
        val seconds = maxOf(1, (pcm48.size + OUT_RATE / 2) / OUT_RATE)

        val encoder = try {
            MediaCodec.createEncoderByType("audio/opus")
        } catch (e: Exception) {
            throw IllegalStateException("encoder opus tidak ada di hp ini", e)
        }
        val format = MediaFormat().apply {
            setString(MediaFormat.KEY_MIME, "audio/opus")
            setInteger(MediaFormat.KEY_SAMPLE_RATE, OUT_RATE)
            setInteger(MediaFormat.KEY_CHANNEL_COUNT, 1)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
        }
        val packets = mutableListOf<ByteArray>()
        var preSkip = 0
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            // Read OpusHead (pre-skip) from the output format.
            val outFormat = encoder.outputFormat
            outFormat.getByteBuffer("csd-0")?.let { csd ->
                val bytes = ByteArray(csd.remaining())
                csd.get(bytes)
                if (bytes.size >= 12 && String(bytes, 0, 8, Charsets.US_ASCII) == "OpusHead") {
                    preSkip = (bytes[10].toInt() and 0xFF) or ((bytes[11].toInt() and 0xFF) shl 8)
                }
            }
            feedAndDrain(encoder, pcm48, packets)
        } finally {
            try {
                encoder.stop()
            } catch (_: Exception) {
            }
            encoder.release()
        }
        if (packets.isEmpty()) throw IllegalStateException("gagal encode audio ke opus")
        val ogg = OggOpus.write(packets, preSkip, 1)
        return Result(ogg, waveform, seconds, preSkip)
    }

    private fun feedAndDrain(encoder: MediaCodec, pcm: ShortArray, packets: MutableList<ByteArray>) {
        val bufferInfo = MediaCodec.BufferInfo()
        var offset = 0
        var inputDone = false
        var outputDone = false
        var ptsUs = 0L
        while (!outputDone) {
            if (!inputDone) {
                val inIndex = encoder.dequeueInputBuffer(10_000)
                if (inIndex >= 0) {
                    val buffer = encoder.getInputBuffer(inIndex)!!
                    buffer.clear()
                    val remaining = pcm.size - offset
                    if (remaining <= 0) {
                        encoder.queueInputBuffer(inIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val take = minOf(FRAME_SAMPLES, remaining)
                        val bytes = ByteBuffer.allocate(take * 2)
                        for (i in 0 until take) bytes.putShort(pcm[offset + i])
                        bytes.flip()
                        buffer.put(bytes)
                        encoder.queueInputBuffer(inIndex, 0, take * 2, ptsUs, 0)
                        offset += take
                        ptsUs += take * 1_000_000L / OUT_RATE
                    }
                }
            }
            val outIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000)
            when {
                outIndex >= 0 -> {
                    val buffer = encoder.getOutputBuffer(outIndex)!!
                    if (bufferInfo.size > 0 &&
                        bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    ) {
                        val bytes = ByteArray(bufferInfo.size)
                        buffer.position(bufferInfo.offset)
                        buffer.get(bytes)
                        packets.add(bytes)
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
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
    }

    /**
     * Decodes the audio track to 48 kHz mono PCM (16-bit). Resampling is
     * linear interpolation; stereo is downmixed by averaging.
     */
    private fun decodeToPcm48(file: File): ShortArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        var audioTrack = -1
        var mime: String? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("audio/")) {
                audioTrack = i
                mime = m
                break
            }
        }
        if (audioTrack < 0 || mime == null) {
            extractor.release()
            return ShortArray(0)
        }
        extractor.selectTrack(audioTrack)
        val decoder = MediaCodec.createDecoderByType(mime)
        val pcm = mutableListOf<Short>()
        var srcRate = 0
        var srcChannels = 0
        try {
            decoder.configure(extractor.getTrackFormat(audioTrack), null, null, 0)
            decoder.start()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outIndex >= 0 -> {
                        val buffer = decoder.getOutputBuffer(outIndex)!!
                        if (bufferInfo.size > 0) {
                            val bytes = ByteArray(bufferInfo.size)
                            buffer.position(bufferInfo.offset)
                            buffer.get(bytes)
                            val outFormat = decoder.outputFormat
                            srcRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            srcChannels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            for (i in bytes.indices step 2) {
                                val sample = ((bytes[i].toInt() and 0xFF) or (bytes[i + 1].toInt() shl 8)).toShort()
                                pcm.add(sample)
                            }
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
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
                decoder.stop()
            } catch (_: Exception) {
            }
            decoder.release()
            extractor.release()
        }
        if (pcm.isEmpty() || srcRate == 0 || srcChannels == 0) return ShortArray(0)
        return resampleTo48kMono(pcm.toShortArray(), srcRate, srcChannels)
    }

    private fun resampleTo48kMono(pcm: ShortArray, srcRate: Int, srcChannels: Int): ShortArray {
        if (srcRate == OUT_RATE && srcChannels == 1) return pcm
        val srcFrames = pcm.size / srcChannels
        val outFrames = (srcFrames.toLong() * OUT_RATE / srcRate).toInt()
        val out = ShortArray(outFrames)
        for (i in 0 until outFrames) {
            val srcPos = i.toDouble() * srcRate / OUT_RATE
            val index = srcPos.toInt().coerceAtMost(srcFrames - 1)
            val frac = srcPos - index
            val next = (index + 1).coerceAtMost(srcFrames - 1)
            var sum = 0.0
            for (ch in 0 until srcChannels) {
                val a = pcm[index * srcChannels + ch].toInt()
                val b = pcm[next * srcChannels + ch].toInt()
                sum += a + (b - a) * frac
            }
            out[i] = (sum / srcChannels).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
