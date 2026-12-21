package com.example.chessreviewer

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

data class MaiaMove(val uci: String, val percent: Double)

class MaiaEngine(private val context: Context) {
    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var readerThread: Thread? = null
    private val lines = LinkedBlockingQueue<String>()
    private val recent = ArrayDeque<String>()
    private val logFile = File(context.cacheDir, "lc0.log")

    var lastError: String = ""
        private set

    private val lc0: File
        get() = File(context.applicationInfo.nativeLibraryDir, "liblc0.so")

    private val weights: File
        get() = File(context.filesDir, "maia3_79m.onnx")

    fun available(): Boolean = lc0.exists() && ensureWeights()

    private fun ensureWeights(): Boolean {
        val w = weights
        if (w.exists() && w.length() > 100_000L) return true
        val names = listOf("maia3_79m.onnx", "maia-1900.pb.gz")
        for (name in names) {
            try {
                context.assets.open(name).use { input ->
                    w.outputStream().use { output -> input.copyTo(output) }
                }
                if (w.exists() && w.length() > 100_000L) return true
            } catch (_: Exception) {}
        }
        lastError = "Bobot Maia tidak ditemukan di assets"
        return false
    }

    private fun log(s: String) {
        try { logFile.appendText(s + "\n") } catch (_: Exception) {}
    }

    private fun remember(s: String) {
        recent.addLast(s)
        while (recent.size > 20) recent.removeFirst()
    }

    private fun snippet(): String =
        recent.takeLast(3).joinToString(" | ").take(220)

    @Synchronized
    fun start(): Boolean {
        stop()
        if (!available()) return false
        lastError = ""
        recent.clear()
        try { if (logFile.exists()) logFile.writeText("") } catch (_: Exception) {}

        val backends = listOf("onnx", "openblas", "eigen", "blas", "cpu", "opencl")
        for (backend in backends) {
            try {
                recent.clear()
                log("=== start backend=$backend ===")
                val pb = ProcessBuilder(
                    lc0.absolutePath,
                    "--weights=${weights.absolutePath}",
                    "--backend=$backend",
                    "--threads=1",
                    "--minibatch-size=3",
                    "--max-prefetch=0"
                )
                pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                pb.environment()["HOME"] = context.filesDir.absolutePath
                pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
                pb.environment()["XDG_CACHE_HOME"] = context.cacheDir.absolutePath
                pb.redirectErrorStream(true)

                val p = pb.start()
                process = p
                reader = BufferedReader(InputStreamReader(p.inputStream))
                writer = BufferedWriter(OutputStreamWriter(p.outputStream))
                lines.clear()

                readerThread = Thread {
                    try {
                        var line = reader?.readLine()
                        while (line != null) {
                            lines.put(line)
                            remember(line)
                            log(line)
                            line = reader?.readLine()
                        }
                    } catch (_: Exception) {}
                }.apply { isDaemon = true; start() }

                send("uci")
                if (!waitFor("uciok", 8000L)) {
                    lastError = "Lc0 tidak menjawab uciok (backend=$backend): ${snippet()}"
                    log("FAIL uciok backend=$backend")
                    stop()
                    continue
                }

                send("setoption name MultiPV value 3")
                send("setoption name VerboseMoveStats value true")
                send("isready")
                if (!waitFor("readyok", 8000L)) {
                    lastError = "Lc0 tidak menjawab readyok (backend=$backend): ${snippet()}"
                    log("FAIL readyok backend=$backend")
                    stop()
                    continue
                }

                lastError = ""
                log("OK backend=$backend")
                return true
            } catch (e: Exception) {
                lastError = "Gagal start Lc0 ($backend): ${e.message}"
                log("EXCEPTION backend=$backend: ${e.message}")
                stop()
            }
        }
        return false
    }

    private fun send(cmd: String) {
        try {
            writer?.write(cmd + "\n")
            writer?.flush()
        } catch (_: Exception) {}
    }

    private fun waitFor(token: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val line = lines.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (line.startsWith(token)) return true
        }
        return false
    }

    @Synchronized
    fun analyze(fen: String, linesWanted: Int = 3): List<MaiaMove> {
        if (process?.isAlive != true && !start()) return emptyList()
        send("setoption name MultiPV value $linesWanted")
        send("position fen $fen")
        send("go movetime 800")

        val policy = LinkedHashMap<String, Double>()
        val nodesByMove = LinkedHashMap<String, Int>()
        val end = System.currentTimeMillis() + 6000L
        while (System.currentTimeMillis() < end) {
            val line = lines.poll(100, TimeUnit.MILLISECONDS) ?: continue

            if (line.startsWith("info string ")) {
                val body = line.removePrefix("info string ")
                val parts = body.trim().split(Regex("\\s+"))
                if (parts.isNotEmpty() && isUciMove(parts[0])) {
                    val move = parts[0]
                    val p = Regex("P:\\s*([0-9]+(?:\\.[0-9]+)?)%").find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                        ?: Regex("P\\s+([0-9]+(?:\\.[0-9]+)?)%").find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    if (p != null) policy[move] = p
                }
            }

            if (line.contains(" multipv ") && line.contains(" pv ")) {
                val move = line.substringAfter(" pv ").trim().split(" ").firstOrNull()
                val nodes = Regex(" nodes (\\d+)").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (move != null && isUciMove(move) && nodes != null) nodesByMove[move] = nodes
            }

            if (line.startsWith("bestmove")) break
        }

        if (policy.isNotEmpty()) {
            return policy.entries
                .sortedByDescending { it.value }
                .take(linesWanted)
                .map { MaiaMove(it.key, it.value) }
        }

        if (nodesByMove.isNotEmpty()) {
            val total = nodesByMove.values.sum().coerceAtLeast(1)
            return nodesByMove.entries
                .sortedByDescending { it.value }
                .take(linesWanted)
                .map { MaiaMove(it.key, it.value * 100.0 / total) }
        }

        lastError = "Tidak ada output probabilitas: ${snippet()}"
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
        readerThread?.interrupt()
        readerThread = null
        lines.clear()
    }
}
