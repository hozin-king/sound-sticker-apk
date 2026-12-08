package com.hozinking.soundsticker

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * High-level calls to the WA driver (see js/driver.js). Every call spawns
 * the Node child process once and returns on a background thread via
 * callbacks; the caller posts results to the UI thread.
 */
class WaClient(context: Context) {

    companion object {
        private const val TAG = "WaClient"
    }

    private val runtime = NodeRuntime(context)

    data class Group(val id: String, val subject: String)

    fun sessionExists(): Boolean =
        File(runtime.sessionDir, "creds.json").exists()

    fun unlink() {
        runtime.sessionDir.deleteRecursively()
    }

    private fun runAsync(
        args: List<String>,
        timeoutMs: Long,
        onLine: (JSONObject) -> Unit,
        onDone: (Int) -> Unit,
        onError: (String) -> Unit
    ) {
        Thread {
            try {
                val code = runtime.runDriver(args, timeoutMs, onLine)
                onDone(code)
            } catch (e: Exception) {
                Log.w(TAG, "driver failed", e)
                onError(e.message ?: "driver gagal")
            }
        }.start()
    }

    /** QR login: emits the QR string, then the linked JID. */
    fun linkQr(
        onQr: (String) -> Unit,
        onLinked: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        var sawError: String? = null
        runAsync(
            listOf("link-qr", "--session", runtime.sessionDir.absolutePath),
            200_000,
            onLine = { json ->
                when (json.optString("type")) {
                    "qr" -> onQr(json.optString("qr"))
                    "linked" -> onLinked(json.optString("jid"))
                    "error" -> sawError = json.optString("error")
                }
            },
            onDone = { code ->
                if (code != 0 && sawError != null) onError(sawError!!)
                else if (code != 0) onError("tautkan gagal (kode $code)")
            },
            onError = onError
        )
    }

    /** Pairing-code login: emits the 8-char code, then the linked JID. */
    fun linkPairing(
        phoneDigits: String,
        onCode: (String) -> Unit,
        onLinked: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        var sawError: String? = null
        runAsync(
            listOf(
                "link-pairing", "--session", runtime.sessionDir.absolutePath,
                "--phone", phoneDigits
            ),
            200_000,
            onLine = { json ->
                when (json.optString("type")) {
                    "pairing" -> onCode(json.optString("code"))
                    "linked" -> onLinked(json.optString("jid"))
                    "error" -> sawError = json.optString("error")
                }
            },
            onDone = { code ->
                if (code != 0 && sawError != null) onError(sawError!!)
                else if (code != 0) onError("tautkan gagal (kode $code)")
            },
            onError = onError
        )
    }

    /** Sends one sound sticker (webp + ogg + waveform) to a chat JID. */
    fun sendSticker(
        chatJid: String,
        webpFile: File,
        oggFile: File,
        seconds: Int,
        waveform: ByteArray,
        onSent: () -> Unit,
        onError: (String) -> Unit
    ) {
        val job = JSONObject().apply {
            put("chatJid", chatJid)
            put("webp", webpFile.absolutePath)
            put("ogg", oggFile.absolutePath)
            put("seconds", seconds)
            put("waveformB64", Base64.encodeToString(waveform, Base64.NO_WRAP))
        }
        val jobFile = File(runtime.sessionDir.parentFile, "send-job.json")
        jobFile.writeText(job.toString())
        var sawError: String? = null
        var sent = false
        runAsync(
            listOf("send", "--session", runtime.sessionDir.absolutePath, "--job", jobFile.absolutePath),
            180_000,
            onLine = { json ->
                when (json.optString("type")) {
                    "sent" -> sent = true
                    "error" -> sawError = json.optString("error")
                }
            },
            onDone = { code ->
                when {
                    sent -> onSent()
                    sawError != null -> onError(sawError!!)
                    code != 0 -> onError("kirim gagal (kode $code)")
                    else -> onError("kirim gagal")
                }
            },
            onError = onError
        )
    }

    /** Lists groups the linked account participates in. */
    fun listGroups(onGroups: (List<Group>) -> Unit, onError: (String) -> Unit) {
        var sawError: String? = null
        var groups: List<Group>? = null
        runAsync(
            listOf("groups", "--session", runtime.sessionDir.absolutePath),
            120_000,
            onLine = { json ->
                when (json.optString("type")) {
                    "groups" -> {
                        val arr = json.optJSONArray("groups")
                        groups = (0 until (arr?.length() ?: 0)).map { i ->
                            val g = arr!!.getJSONObject(i)
                            Group(g.optString("id"), g.optString("subject"))
                        }
                    }
                    "error" -> sawError = json.optString("error")
                }
            },
            onDone = { code ->
                when {
                    groups != null -> onGroups(groups!!)
                    sawError != null -> onError(sawError!!)
                    code != 0 -> onError("gagal ambil grup (kode $code)")
                    else -> onError("gagal ambil grup")
                }
            },
            onError = onError
        )
    }

    /** Checks whether the account is linked and the connection opens. */
    fun checkStatus(onStatus: (String, String?) -> Unit, onError: (String) -> Unit) {
        var sawError: String? = null
        var state: String? = null
        var jid: String? = null
        runAsync(
            listOf("status", "--session", runtime.sessionDir.absolutePath),
            60_000,
            onLine = { json ->
                when (json.optString("type")) {
                    "status" -> {
                        state = json.optString("state")
                        jid = json.optString("jid").ifEmpty { null }
                    }
                    "error" -> sawError = json.optString("error")
                }
            },
            onDone = { code ->
                when {
                    state != null -> onStatus(state!!, jid)
                    sawError != null -> onError(sawError!!)
                    code != 0 -> onError("cek status gagal (kode $code)")
                    else -> onError("cek status gagal")
                }
            },
            onError = onError
        )
    }
}
