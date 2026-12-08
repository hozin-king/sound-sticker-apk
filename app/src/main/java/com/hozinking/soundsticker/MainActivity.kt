package com.hozinking.soundsticker

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Sound Sticker: pick a video (max 15 s) -> animated WebP + Opus pair ->
 * grid of sound stickers (speaker badge per tile) -> tap to send with
 * sound to the picked chat, all inside this APK.
 *
 * The WhatsApp protocol client is the embedded Node.js runtime running the
 * vendored Baileys driver (see js/). The app encodes the media itself with
 * Android APIs; the driver only links the account and sends.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var waClient: WaClient
    private lateinit var store: StickerStore
    private lateinit var adapter: StickersAdapter

    private var pickedVideo: Uri? = null
    private var pickedVideoName: String? = null
    private var currentChat: Pair<String, String>? = null
    private var sending = false

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        pickedVideo = uri
        pickedVideoName = queryDisplayName(uri) ?: "stiker-${System.currentTimeMillis()}"
        val seconds = try {
            VideoTrim.durationSeconds(this, uri)
        } catch (_: Exception) {
            -1.0
        }
        findViewById<TextView>(R.id.video_info).text =
            if (seconds > 0) {
                "$pickedVideoName — ${"%.1f".format(seconds)} dtk" +
                    if (seconds > StickerEncoder.MAX_SECONDS) " (dipotong jadi 15 dtk)" else ""
            } else {
                pickedVideoName ?: ""
            }
        findViewById<Button>(R.id.btn_make).isEnabled = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        waClient = WaClient(this)
        store = StickerStore(this)

        findViewById<Button>(R.id.tab_create).setOnClickListener { showTab(Tab.CREATE) }
        findViewById<Button>(R.id.tab_library).setOnClickListener { showTab(Tab.LIBRARY) }
        findViewById<Button>(R.id.tab_link).setOnClickListener { showTab(Tab.LINK) }

        setupCreateTab()
        setupLibraryTab()
        setupLinkTab()
        refreshChatLabel()
        refreshGrid()
        showTab(Tab.CREATE)
    }

    private enum class Tab { CREATE, LIBRARY, LINK }

    private fun showTab(tab: Tab) {
        findViewById<View>(R.id.screen_create).visibility = if (tab == Tab.CREATE) View.VISIBLE else View.GONE
        findViewById<View>(R.id.screen_library).visibility = if (tab == Tab.LIBRARY) View.VISIBLE else View.GONE
        findViewById<View>(R.id.screen_link).visibility = if (tab == Tab.LINK) View.VISIBLE else View.GONE
        if (tab == Tab.LIBRARY) refreshGrid()
        if (tab == Tab.LINK) refreshLinkStatus()
    }

    // ---- Create tab ----

    private fun setupCreateTab() {
        findViewById<Button>(R.id.btn_pick_video).setOnClickListener {
            pickVideoLauncher.launch("video/*")
        }
        findViewById<Button>(R.id.btn_make).setOnClickListener {
            val uri = pickedVideo ?: return@setOnClickListener
            makeSticker(uri)
        }
    }

    private fun makeSticker(uri: Uri) {
        val progress = findViewById<ProgressBar>(R.id.make_progress)
        val status = findViewById<TextView>(R.id.make_status)
        val makeButton = findViewById<Button>(R.id.btn_make)
        makeButton.isEnabled = false
        progress.visibility = View.VISIBLE
        status.text = "mulai…"
        Thread {
            try {
                val result = StickerEncoder.encode(this, uri) { step ->
                    runOnUiThread { status.text = step }
                }
                val name = pickedVideoName ?: "stiker"
                val saved = store.save(name, result.webp, result.ogg, result.seconds, result.waveform)
                runOnUiThread {
                    progress.visibility = View.GONE
                    makeButton.isEnabled = true
                    status.text = "tersimpan: ${saved.name} (${result.webpBytes / 1024} kb, " +
                        "${result.fps}fps, ${result.seconds} dtk)"
                    Toast.makeText(this, "stiker tersimpan di Stiker Saya", Toast.LENGTH_SHORT).show()
                    refreshGrid()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    makeButton.isEnabled = true
                    status.text = "gagal: ${e.message}"
                    Toast.makeText(this, "gagal: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // ---- Library tab (sticker-picker grid) ----

    private fun setupLibraryTab() {
        val grid = findViewById<RecyclerView>(R.id.sticker_grid)
        grid.layoutManager = GridLayoutManager(this, 3)
        adapter = StickersAdapter(emptyList(),
            onTap = { sticker -> onStickerTap(sticker) },
            onLongPress = { sticker -> confirmDelete(sticker) }
        )
        grid.adapter = adapter
        findViewById<Button>(R.id.btn_pick_chat).setOnClickListener {
            ChatPicker.show(this, waClient) { _, _ -> refreshChatLabel() }
        }
    }

    private fun refreshGrid() {
        val items = try {
            store.list()
        } catch (_: Exception) {
            emptyList()
        }
        if (::adapter.isInitialized) {
            adapter.update(items)
            findViewById<TextView>(R.id.library_empty).visibility =
                if (items.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun refreshChatLabel() {
        currentChat = ChatPicker.currentChat(this)
        val label = currentChat?.second ?: getString(R.string.no_chat_picked)
        findViewById<TextView>(R.id.current_chat_label).text = label
        findViewById<TextView>(R.id.chat_target_label).text = label
    }

    private fun onStickerTap(sticker: StickerStore.Sticker) {
        if (sending) return
        if (!waClient.sessionExists()) {
            Toast.makeText(this, "tautkan akun dulu di tab Tautkan", Toast.LENGTH_LONG).show()
            showTab(Tab.LINK)
            return
        }
        val chat = currentChat
        if (chat == null) {
            ChatPicker.show(this, waClient) { _, _ ->
                refreshChatLabel()
                currentChat?.let { sendSticker(sticker, it.first) }
            }
            return
        }
        sendSticker(sticker, chat.first)
    }

    private fun sendSticker(sticker: StickerStore.Sticker, chatJid: String) {
        sending = true
        Toast.makeText(this, "mengirim stiker…", Toast.LENGTH_SHORT).show()
        // Waveform was saved with the pair at creation time (waveform.bin).
        val waveform = readWaveform(sticker)
        waClient.sendSticker(
            chatJid = chatJid,
            webpFile = sticker.webpFile,
            oggFile = sticker.oggFile,
            seconds = sticker.seconds,
            waveform = waveform,
            onSent = {
                runOnUiThread {
                    sending = false
                    Toast.makeText(this, "stiker terkirim", Toast.LENGTH_SHORT).show()
                }
            },
            onError = { error ->
                runOnUiThread {
                    sending = false
                    Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    private fun readWaveform(sticker: StickerStore.Sticker): ByteArray {
        val folder = sticker.webpFile.parentFile ?: return ByteArray(64)
        val file = java.io.File(folder, "waveform.bin")
        return try {
            if (file.exists() && file.length() == 64L) file.readBytes() else ByteArray(64)
        } catch (_: Exception) {
            ByteArray(64)
        }
    }

    private fun confirmDelete(sticker: StickerStore.Sticker) {
        AlertDialog.Builder(this)
            .setTitle("hapus stiker?")
            .setMessage(sticker.name)
            .setPositiveButton("hapus") { _, _ ->
                store.delete(sticker.id)
                refreshGrid()
            }
            .setNegativeButton("batal", null)
            .show()
    }

    // ---- Link tab ----

    private fun setupLinkTab() {
        findViewById<Button>(R.id.btn_link_qr).setOnClickListener {
            setLinkBusy("menunggu scan QR… (buka WhatsApp > Perangkat tertaut > Tautkan perangkat)")
            waClient.linkQr(
                onQr = { qr ->
                    runOnUiThread {
                        findViewById<ImageView>(R.id.qr_image).apply {
                            visibility = View.VISIBLE
                            setImageBitmap(QrCode.bitmap(qr, 512))
                        }
                        findViewById<TextView>(R.id.link_hint).text =
                            "scan kode di atas dengan WhatsApp (Pengaturan > Perangkat tertaut > Tautkan perangkat)"
                    }
                },
                onLinked = { jid ->
                    runOnUiThread {
                        findViewById<ImageView>(R.id.qr_image).visibility = View.GONE
                        findViewById<TextView>(R.id.link_hint).text = ""
                        findViewById<TextView>(R.id.link_status).text = "tertaut: $jid"
                        Toast.makeText(this, "akun tertaut", Toast.LENGTH_SHORT).show()
                    }
                },
                onError = { error ->
                    runOnUiThread {
                        findViewById<TextView>(R.id.link_hint).text = error
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    }
                }
            )
        }
        findViewById<Button>(R.id.btn_link_pairing).setOnClickListener {
            val phone = findViewById<EditText>(R.id.phone_input).text.toString()
            val digits = phone.filter { it.isDigit() }
            if (digits.length < 9) {
                Toast.makeText(this, "isi nomor hp dulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val normalized = when {
                digits.startsWith("0") -> "62" + digits.substring(1)
                else -> digits
            }
            setLinkBusy("meminta kode pairing…")
            waClient.linkPairing(
                phoneDigits = normalized,
                onCode = { code ->
                    runOnUiThread {
                        findViewById<TextView>(R.id.pairing_code).apply {
                            visibility = View.VISIBLE
                            text = code
                        }
                        findViewById<TextView>(R.id.link_hint).text =
                            "WhatsApp > Perangkat tertaut > Tautkan perangkat > Tautkan dengan nomor telepon, lalu ketik kode di atas"
                    }
                },
                onLinked = { jid ->
                    runOnUiThread {
                        findViewById<TextView>(R.id.pairing_code).visibility = View.GONE
                        findViewById<TextView>(R.id.link_hint).text = ""
                        findViewById<TextView>(R.id.link_status).text = "tertaut: $jid"
                        Toast.makeText(this, "akun tertaut", Toast.LENGTH_SHORT).show()
                    }
                },
                onError = { error ->
                    runOnUiThread {
                        findViewById<TextView>(R.id.link_hint).text = error
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    }
                }
            )
        }
        findViewById<Button>(R.id.btn_unlink).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("putuskan tautan?")
                .setMessage("Sesi WhatsApp di aplikasi ini dihapus. Akun harus ditautkan ulang untuk mengirim stiker.")
                .setPositiveButton("putuskan") { _, _ ->
                    waClient.unlink()
                    refreshLinkStatus()
                }
                .setNegativeButton("batal", null)
                .show()
        }
    }

    private fun setLinkBusy(hint: String) {
        findViewById<ImageView>(R.id.qr_image).visibility = View.GONE
        findViewById<TextView>(R.id.pairing_code).visibility = View.GONE
        findViewById<TextView>(R.id.link_hint).text = hint
    }

    private fun refreshLinkStatus() {
        val statusView = findViewById<TextView>(R.id.link_status)
        if (!waClient.sessionExists()) {
            statusView.text = getString(R.string.link_status_unlinked)
            return
        }
        statusView.text = "memeriksa sesi…"
        waClient.checkStatus(
            onStatus = { state, jid ->
                runOnUiThread {
                    statusView.text = when (state) {
                        "open" -> "tertaut: ${jid ?: ""}"
                        "offline" -> "sesi ada tapi tidak terhubung (coba kirim, koneksi dibuat ulang)"
                        else -> "sesi: $state"
                    }
                }
            },
            onError = { error ->
                runOnUiThread { statusView.text = error }
            }
        )
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
