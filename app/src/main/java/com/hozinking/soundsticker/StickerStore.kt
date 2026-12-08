package com.hozinking.soundsticker

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * The user's sound-sticker library: one folder per sticker under
 * filesDir/stickers/<id>/ with sticker.webp, audio.ogg and meta.json.
 */
class StickerStore(context: Context) {

    data class Sticker(
        val id: String,
        val name: String,
        val seconds: Int,
        val createdAt: Long,
        val webpFile: File,
        val oggFile: File
    )

    private val dir = File(context.filesDir, "stickers").apply { mkdirs() }

    fun list(): List<Sticker> {
        return (dir.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { read(it) }
            .sortedByDescending { it.createdAt }
    }

    fun save(name: String, webp: ByteArray, ogg: ByteArray, seconds: Int, waveform: ByteArray): Sticker {
        val id = System.currentTimeMillis().toString()
        val folder = File(dir, id).apply { mkdirs() }
        File(folder, "sticker.webp").writeBytes(webp)
        File(folder, "audio.ogg").writeBytes(ogg)
        // The 64-bar waveform is needed again at send time (the driver
        // takes it as a parameter), so it is stored with the pair.
        File(folder, "waveform.bin").writeBytes(waveform)
        val meta = JSONObject().apply {
            put("name", name)
            put("seconds", seconds)
            put("createdAt", System.currentTimeMillis())
        }
        File(folder, "meta.json").writeText(meta.toString())
        return read(folder)!!
    }

    fun delete(id: String) {
        File(dir, id).deleteRecursively()
    }

    private fun read(folder: File): Sticker? {
        val metaFile = File(folder, "meta.json")
        val webpFile = File(folder, "sticker.webp")
        val oggFile = File(folder, "audio.ogg")
        if (!metaFile.exists() || !webpFile.exists() || !oggFile.exists()) return null
        return try {
            val meta = JSONObject(metaFile.readText())
            Sticker(
                id = folder.name,
                name = meta.optString("name", folder.name),
                seconds = meta.optInt("seconds", 0),
                createdAt = meta.optLong("createdAt", 0),
                webpFile = webpFile,
                oggFile = oggFile
            )
        } catch (_: Exception) {
            null
        }
    }
}
