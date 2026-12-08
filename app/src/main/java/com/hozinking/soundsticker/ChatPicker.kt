package com.hozinking.soundsticker

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Picks the destination chat for a send: a phone number (personal chat),
 * a group (fetched from the linked account), or a recent chat.
 * The choice is kept in SharedPreferences and shown on the library screen.
 */
object ChatPicker {

    private const val PREFS = "sound_sticker"
    private const val KEY_CHAT_JID = "chat_jid"
    private const val KEY_CHAT_LABEL = "chat_label"
    private const val KEY_RECENT = "recent_chats"

    fun currentChat(context: Context): Pair<String, String>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val jid = prefs.getString(KEY_CHAT_JID, null) ?: return null
        val label = prefs.getString(KEY_CHAT_LABEL, jid) ?: jid
        return jid to label
    }

    fun saveCurrentChat(context: Context, jid: String, label: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CHAT_JID, jid)
            .putString(KEY_CHAT_LABEL, label)
            .apply()
        saveRecent(context, jid, label)
    }

    private fun loadRecent(context: Context): List<Pair<String, String>> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_RECENT, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                o.optString("jid") to o.optString("label")
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveRecent(context: Context, jid: String, label: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = loadRecent(context).filter { it.first != jid }.toMutableList()
        list.add(0, jid to label)
        val arr = JSONArray()
        list.take(5).forEach { (j, l) ->
            arr.put(JSONObject().apply { put("jid", j); put("label", l) })
        }
        prefs.edit().putString(KEY_RECENT, arr.toString()).apply()
    }

    /** Indonesian mobile number -> WhatsApp JID. */
    fun phoneToJid(raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        if (digits.length < 9) return null
        val normalized = when {
            digits.startsWith("0") -> "62" + digits.substring(1)
            digits.startsWith("62") -> digits
            else -> "62$digits"
        }
        return "$normalized@s.whatsapp.net"
    }

    fun show(
        context: Context,
        waClient: WaClient,
        onPicked: (jid: String, label: String) -> Unit
    ) {
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }
        val phoneInput = EditText(context).apply {
            hint = "nomor hp, contoh 081234567890"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        val usePhoneButton = Button(context).apply { text = "pakai nomor ini" }
        val groupsButton = Button(context).apply { text = "pilih grup…" }
        layout.addView(phoneInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout.addView(usePhoneButton)
        layout.addView(groupsButton)
        val recent = loadRecent(context)
        if (recent.isNotEmpty()) {
            layout.addView(TextView(context).apply { text = "terakhir:" })
            recent.forEach { (jid, label) ->
                layout.addView(Button(context).apply {
                    text = label
                    setOnClickListener {
                        saveCurrentChat(context, jid, label)
                        onPicked(jid, label)
                    }
                })
            }
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("kirim ke siapa?")
            .setView(layout)
            .setNegativeButton("batal", null)
            .create()
        usePhoneButton.setOnClickListener {
            val jid = phoneToJid(phoneInput.text.toString())
            if (jid == null) {
                Toast.makeText(context, "nomor tidak valid", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val label = phoneInput.text.toString()
            saveCurrentChat(context, jid, label)
            dialog.dismiss()
            onPicked(jid, label)
        }
        groupsButton.setOnClickListener {
            dialog.dismiss()
            showGroups(context, waClient, onPicked)
        }
        dialog.show()
    }

    private fun showGroups(
        context: Context,
        waClient: WaClient,
        onPicked: (jid: String, label: String) -> Unit
    ) {
        Toast.makeText(context, "mengambil daftar grup…", Toast.LENGTH_SHORT).show()
        waClient.listGroups(
            onGroups = { groups ->
                (context as? android.app.Activity)?.runOnUiThread {
                    if (groups.isEmpty()) {
                        Toast.makeText(context, "tidak ada grup", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    val names = groups.map { it.subject.ifEmpty { it.id } }.toTypedArray()
                    AlertDialog.Builder(context)
                        .setTitle("pilih grup")
                        .setItems(names) { _, which ->
                            val g = groups[which]
                            saveCurrentChat(context, g.id, g.subject.ifEmpty { g.id })
                            onPicked(g.id, g.subject.ifEmpty { g.id })
                        }
                        .setNegativeButton("batal", null)
                        .show()
                }
            },
            onError = { error ->
                (context as? android.app.Activity)?.runOnUiThread {
                    Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                }
            }
        )
    }
}
