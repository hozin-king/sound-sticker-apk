import com.hozinking.soundsticker.AnimatedWebP
import com.hozinking.soundsticker.OggOpus
import com.hozinking.soundsticker.Waveform
import com.hozinking.soundsticker.YuvConverter
import java.io.File

var failures = 0
fun check(name: String, cond: Boolean) {
    println("${if (cond) "PASS" else "FAIL"}: $name")
    if (!cond) failures++
}

/** Minimal Ogg reader: returns the payload packets (skipping the 2 header packets). */
fun readOggPackets(file: File): List<ByteArray> {
    val data = file.readBytes()
    var pos = 0
    val packets = mutableListOf<ByteArray>()
    var current = mutableListOf<Byte>()
    while (pos + 27 <= data.size) {
        if (String(data, pos, 4, Charsets.US_ASCII) != "OggS") break
        val segments = data[pos + 26].toInt() and 0xFF
        val table = data.copyOfRange(pos + 27, pos + 27 + segments)
        var p = pos + 27 + segments
        for (seg in table) {
            val len = seg.toInt() and 0xFF
            current.addAll(data.copyOfRange(p, p + len).toList())
            p += len
            if (len < 255) {
                packets.add(current.toByteArray())
                current = mutableListOf()
            }
        }
        pos = p
    }
    return packets
}

fun main() {
    val dir = File("/tmp/pure-test")

    // --- Animated WebP ---
    val frames = (0..2).map { i ->
        val bytes = File(dir, "frame$i.webp").readBytes()
        val payload = AnimatedWebP.extractVp8Payload(bytes)
        check("extract VP8 payload frame$i", payload != null && payload.isNotEmpty())
        AnimatedWebP.Frame(payload!!, 125)
    }
    val anim = AnimatedWebP.assemble(frames, 512, 512)
    File(dir, "assembled.webp").writeBytes(anim)
    val info = AnimatedWebP.info(anim)
    check("assembled info: 3 frames 512x512", info != null && info.frames == 3 && info.width == 512 && info.height == 512)
    check("assembled starts with RIFF/WEBP", String(anim, 0, 4, Charsets.US_ASCII) == "RIFF" && String(anim, 8, 4, Charsets.US_ASCII) == "WEBP")
    check("VP8X animation flag set", anim.size > 30 && anim[20] == 0x02.toByte())
    // Compare ANMF flags byte with what ffmpeg's own libwebp muxer writes.
    val ref = File(dir, "ref-anim.webp").readBytes()
    var pos = 12
    var refFlags: Int? = null
    while (pos + 8 <= ref.size && refFlags == null) {
        val tag = String(ref, pos, 4, Charsets.US_ASCII)
        val size = (ref[pos + 4].toInt() and 0xFF) or ((ref[pos + 5].toInt() and 0xFF) shl 8) or
            ((ref[pos + 6].toInt() and 0xFF) shl 16) or ((ref[pos + 7].toInt() and 0xFF) shl 24)
        if (tag == "ANMF") refFlags = ref[pos + 8 + 15].toInt() and 0xFF
        pos += 8 + size + (size % 2)
    }
    println("ffmpeg ANMF flags byte: ${refFlags?.let { "0x%02x".format(it) }} (ours: 0x08)")
    check("lossless input rejected", AnimatedWebP.extractVp8Payload(File(dir, "frame-lossless.webp").readBytes()) == null)

    // --- Ogg Opus ---
    val oggPackets = readOggPackets(File(dir, "tone.opus"))
    println("tone.opus packets: ${oggPackets.size} (first two are headers)")
    check("tone has audio packets", oggPackets.size > 2)
    val audio = oggPackets.drop(2)
    val samples0 = OggOpus.packetSamples(audio[0])
    println("first audio packet samples: $samples0 (expect 960 for 20ms)")
    check("packetSamples == 960", samples0 == 960)
    val ours = OggOpus.write(audio, preSkip = 312, channels = 1)
    File(dir, "ours.opus").writeBytes(ours)
    check("ours starts with OggS", String(ours, 0, 4, Charsets.US_ASCII) == "OggS")
    // CRC check on every page of our own file.
    var crcOk = true
    pos = 0
    while (pos + 27 <= ours.size) {
        if (String(ours, pos, 4, Charsets.US_ASCII) != "OggS") { crcOk = false; break }
        val segments = ours[pos + 26].toInt() and 0xFF
        val table = ours.copyOfRange(pos + 27, pos + 27 + segments)
        var payload = 0
        for (seg in table) payload += seg.toInt() and 0xFF
        val pageLen = 27 + segments + payload
        val stored = (ours[pos + 22].toInt() and 0xFF) or ((ours[pos + 23].toInt() and 0xFF) shl 8) or
            ((ours[pos + 24].toInt() and 0xFF) shl 16) or ((ours[pos + 25].toInt() and 0xFF) shl 24)
        val zeroed = ours.copyOfRange(pos, pos + pageLen)
        zeroed[22] = 0; zeroed[23] = 0; zeroed[24] = 0; zeroed[25] = 0
        if (OggOpus.crc32(zeroed, 0, zeroed.size) != stored) crcOk = false
        pos += pageLen
    }
    check("all our Ogg page CRCs valid", crcOk)
    val roundTrip = readOggPackets(File(dir, "ours.opus"))
    check("round-trip packet count matches", roundTrip.size == oggPackets.size)
    check("round-trip audio packets identical",
        roundTrip.drop(2).size == audio.size &&
            roundTrip.drop(2).zip(audio).all { (a, b) -> a.contentEquals(b) })

    // --- Waveform ---
    val pcm = ShortArray(48000) { i -> (20000 * Math.sin(i * 0.01)).toInt().toShort() }
    val wave = Waveform.fromPcm(pcm)
    check("waveform 64 bars, max 100", wave.size == 64 && wave.maxOrNull() == 100.toByte())
    check("silent waveform all zero", Waveform.fromPcm(ShortArray(1000)).all { it == 0.toByte() })

    // --- YUV conversion spot checks ---
    val w = 2; val h = 2
    val y = byteArrayOf(235.toByte(), 235.toByte(), 16.toByte(), 16.toByte())
    val u = byteArrayOf(128.toByte())
    val v = byteArrayOf(128.toByte())
    val argb = YuvConverter.toArgb(y, u, v, w, h, 2, 1, 1)
    val white = argb[0]
    val black = argb[2]
    check("white Y=235 -> near white", (white shr 16 and 0xFF) > 240 && (white shr 8 and 0xFF) > 240 && (white and 0xFF) > 240)
    check("black Y=16 -> near black", (black shr 16 and 0xFF) < 15 && (black shr 8 and 0xFF) < 15 && (black and 0xFF) < 15)

    println(if (failures == 0) "ALL TESTS PASSED" else "$failures TESTS FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
