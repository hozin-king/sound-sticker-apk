package com.hozinking.soundsticker

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Runs the embedded Node.js runtime (Termux arm64 build) with the bundled
 * WA driver. The runtime lives in assets/node/ (bin/node, lib files,
 * driver.cjs) and is copied to the app's files dir on first use, because
 * assets cannot be executed in place.
 *
 * Node runs as a child process per operation; stdout carries JSON lines
 * (see driver.js), stderr goes to logcat. LD_LIBRARY_PATH points at the
 * bundled libs (the binary's RUNPATH is the Termux prefix, which does not
 * exist on the phone — LD_LIBRARY_PATH is searched first).
 */
class NodeRuntime(private val context: Context) {

    companion object {
        private const val TAG = "NodeRuntime"
        private const val VERSION_FILE = "runtime/version.txt"
        private const val RUNTIME_VERSION = "node-26.14.0-1"
    }

    private val runtimeDir: File get() = File(context.filesDir, "runtime")
    val sessionDir: File get() = File(context.filesDir, "wa_session")

    /** Copies the runtime out of assets when missing or outdated. */
    @Throws(Exception::class)
    fun ensureRuntime(onProgress: (String) -> Unit = {}) {
        val versionFile = File(context.filesDir, VERSION_FILE)
        if (runtimeDir.exists() && versionFile.exists() &&
            versionFile.readText().trim() == RUNTIME_VERSION
        ) return
        onProgress("menyiapkan runtime…")
        runtimeDir.deleteRecursively()
        val binDir = File(runtimeDir, "bin").apply { mkdirs() }
        val libDir = File(runtimeDir, "lib").apply { mkdirs() }
        File(runtimeDir, "home").mkdirs()
        copyAsset("node/bin/node", File(binDir, "node"))
        context.assets.list("node/lib")?.forEach { name ->
            copyAsset("node/lib/$name", File(libDir, name))
        }
        copyAsset("node/driver.cjs", File(runtimeDir, "driver.cjs"))
        File(binDir, "node").setExecutable(true, false)
        versionFile.parentFile?.mkdirs()
        versionFile.writeText(RUNTIME_VERSION)
        Log.i(TAG, "runtime extracted to $runtimeDir")
    }

    private fun copyAsset(assetPath: String, dest: File) {
        context.assets.open(assetPath).use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
    }

    /**
     * Runs the driver once and streams its JSON lines to [onLine] (called on
     * a background thread; the caller must post to the UI thread itself).
     * Returns the process exit code. Throws on spawn failure or timeout.
     */
    @Throws(Exception::class)
    fun runDriver(args: List<String>, timeoutMs: Long, onLine: (JSONObject) -> Unit): Int {
        ensureRuntime()
        val node = File(runtimeDir, "bin/node")
        val driver = File(runtimeDir, "driver.cjs")
        if (!node.exists() || !driver.exists()) {
            throw IllegalStateException("runtime belum siap (node/driver hilang)")
        }
        val pb = ProcessBuilder(listOf(node.absolutePath, driver.absolutePath) + args)
        pb.environment()["LD_LIBRARY_PATH"] = File(runtimeDir, "lib").absolutePath
        pb.environment()["HOME"] = File(runtimeDir, "home").absolutePath
        pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
        pb.redirectErrorStream(false)
        val process = pb.start()

        val stderrThread = Thread {
            try {
                process.errorStream.bufferedReader().forEachLine { line ->
                    Log.d(TAG, line)
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        val stdoutThread = Thread {
            try {
                process.inputStream.bufferedReader().forEachLine { line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("{")) {
                        try {
                            onLine(JSONObject(trimmed))
                        } catch (e: Exception) {
                            Log.w(TAG, "bad driver line: $trimmed", e)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            throw IllegalStateException("driver timeout (${timeoutMs / 1000}s)")
        }
        stdoutThread.join(2000)
        stderrThread.join(1000)
        return process.exitValue()
    }
}
