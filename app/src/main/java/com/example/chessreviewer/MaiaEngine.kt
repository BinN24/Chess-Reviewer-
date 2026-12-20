package com.example.chessreviewer

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.math.roundToInt

data class MaiaMove(
    val uci: String,
    val percent: Double
)

/**
 * Menjalankan Lc0 + bobot Maia sebagai proses UCI lokal.
 * Binary Lc0 disimpan di nativeLibraryDir sebagai liblc0.so (dari APK Lc0 Android),
 * bobot maia-1900.pb.gz disalin dari assets ke filesDir.
 */
class MaiaEngine(private val context: Context) {
    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null

    private val lc0: File
        get() = File(context.applicationInfo.nativeLibraryDir, "liblc0.so")

    private val weights: File
        get() = File(context.filesDir, "maia-1900.pb.gz")

    fun available(): Boolean = lc0.exists() && ensureWeights()

    private fun ensureWeights(): Boolean {
        val w = weights
        if (w.exists() && w.length() > 100_000L) return true
        val names = listOf("maia-1900.pb.gz", "maia-1500.pb.gz", "maia-1100.pb.gz")
        for (name in names) {
            try {
                context.assets.open(name).use { input ->
                    w.outputStream().use { output -> input.copyTo(output) }
                }
                if (w.exists() && w.length() > 100_000L) return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    @Synchronized
    fun start(): Boolean {
        stop()
        if (!available()) return false
        val backends = listOf("blas", "eigen")
        for (backend in backends) {
            try {
                val pb = ProcessBuilder(
                    lc0.absolutePath,
                    "--weights=${weights.absolutePath}",
                    "--backend=$backend",
                    "--threads=2",
                    "--minibatch-size=1",
                    "--max-prefetch=0",
                    "--verbose-move-stats=true"
                )
                pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                pb.environment()["HOME"] = context.filesDir.absolutePath
                pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
                pb.redirectErrorStream(true)
                val p = pb.start()
                process = p
                reader = BufferedReader(InputStreamReader(p.inputStream))
                writer = BufferedWriter(OutputStreamWriter(p.outputStream))

                send("uci")
                if (!waitFor("uciok", 4000L)) {
                    stop()
                    continue
                }
                send("setoption name MultiPV value 3")
                send("setoption name VerboseMoveStats value true")
                send("isready")
                if (!waitFor("readyok", 4000L)) {
                    stop()
                    continue
                }
                return true
            } catch (_: Exception) {
                stop()
            }
        }
        return false
    }

    private fun send(cmd: String) {
        try {
            writer?.write(cmd + "\n")
            writer?.flush()
        } catch (_: Exception) {
        }
    }

    private fun waitFor(token: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val line = reader?.readLine() ?: return false
            if (line.startsWith(token)) return true
        }
        return false
    }

    @Synchronized
    fun analyze(fen: String, lines: Int = 3): List<MaiaMove> {
        if (process?.isAlive != true && !start()) return emptyList()
        send("setoption name MultiPV value $lines")
        send("position fen $fen")
        send("go nodes 10")

        val policy = LinkedHashMap<String, Double>()
        val nodesByMove = LinkedHashMap<String, Int>()
        var line = reader?.readLine()
        while (line != null) {
            // Format verbose move stats Lc0:
            // info string e2e4 N: 5 (P: 42.3%) ...
            if (line.startsWith("info string ")) {
                val body = line.removePrefix("info string ")
                val parts = body.trim().split(Regex("\\s+"))
                if (parts.isNotEmpty() && isUciMove(parts[0])) {
                    val move = parts[0]
                    val mP1 = Regex("P:\\s*([0-9]+(?:\\.[0-9]+)?)%").find(body)
                    val mP2 = Regex("P\\s+([0-9]+(?:\\.[0-9]+)?)%").find(body)
                    val p = (mP1 ?: mP2)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    if (p != null) policy[move] = p
                }
            }

            // Format multipv standar UCI:
            // info depth ... multipv 1 score cp 23 nodes 10 ... pv e2e4 ...
            if (line.contains(" multipv ") && line.contains(" pv ")) {
                val move = line.substringAfter(" pv ").trim().split(" ").firstOrNull()
                val nodes = Regex(" nodes (\\d+)").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (move != null && isUciMove(move) && nodes != null) {
                    nodesByMove[move] = nodes
                }
            }

            if (line.startsWith("bestmove")) break
            line = reader?.readLine()
        }

        if (policy.isNotEmpty()) {
            return policy.entries
                .sortedByDescending { it.value }
                .take(lines)
                .map { MaiaMove(it.key, it.value) }
        }

        if (nodesByMove.isNotEmpty()) {
            val total = nodesByMove.values.sum().coerceAtLeast(1)
            return nodesByMove.entries
                .sortedByDescending { it.value }
                .take(lines)
                .map { MaiaMove(it.key, (it.value * 100.0 / total)) }
        }

        return emptyList()
    }

    private fun isUciMove(s: String): Boolean =
        s.length >= 4 &&
            s[0] in 'a'..'h' && s[1] in '1'..'8' &&
            s[2] in 'a'..'h' && s[3] in '1'..'8'

    @Synchronized
    fun stop() {
        try { send("quit") } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        process = null
        reader = null
        writer = null
    }
}
