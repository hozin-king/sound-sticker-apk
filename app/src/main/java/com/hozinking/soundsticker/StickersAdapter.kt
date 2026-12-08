package com.hozinking.soundsticker

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Sticker-picker grid, like WhatsApp's own sticker picker: a grid of tiles,
 * each tile carrying a speaker badge in the corner marking it as a sound
 * sticker. Tap a tile to send it (with its audio) to the picked chat.
 */
class StickersAdapter(
    private var items: List<StickerStore.Sticker>,
    private val onTap: (StickerStore.Sticker) -> Unit,
    private val onLongPress: (StickerStore.Sticker) -> Unit
) : RecyclerView.Adapter<StickersAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val preview: ImageView = view.findViewById(R.id.sticker_preview)
        val badge: ImageView = view.findViewById(R.id.sticker_badge)
        val duration: TextView = view.findViewById(R.id.sticker_duration)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_sticker, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val sticker = items[position]
        holder.badge.setImageResource(R.drawable.ic_speaker)
        holder.duration.text = "${sticker.seconds} dtk"
        loadPreview(holder, sticker)
        holder.itemView.setOnClickListener { onTap(sticker) }
        holder.itemView.setOnLongClickListener {
            onLongPress(sticker)
            true
        }
    }

    private fun loadPreview(holder: Holder, sticker: StickerStore.Sticker) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                val source = ImageDecoder.createSource(sticker.webpFile)
                val drawable = ImageDecoder.decodeDrawable(source)
                holder.preview.setImageDrawable(drawable)
                if (drawable is AnimatedImageDrawable) drawable.start()
            } else {
                val bitmap = BitmapFactory.decodeFile(sticker.webpFile.absolutePath)
                holder.preview.setImageBitmap(bitmap)
            }
        } catch (_: Exception) {
            holder.preview.setImageDrawable(null)
        }
    }

    fun update(newItems: List<StickerStore.Sticker>) {
        items = newItems
        notifyDataSetChanged()
    }
}
