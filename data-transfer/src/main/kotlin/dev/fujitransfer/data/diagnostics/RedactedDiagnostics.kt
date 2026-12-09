package dev.fujitransfer.data.diagnostics

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class RedactedDiagnostics(private val cacheDir: File) {
    private val dir = File(cacheDir, "diagnostics").apply { mkdirs() }
    private val logFile = File(dir, "session-diagnostics.jsonl")
    private val lock = Any()

    fun log(event: String, category: String = "transfer", detail: String = "") {
        val safeDetail = redact(detail)
        val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val line = """{"ts":"$ts","cat":"${escape(category)}","evt":"${escape(event)}","detail":"${escape(safeDetail)}"}"""
        synchronized(lock) {
            if (logFile.exists() && logFile.length() > MAX_LOG_BYTES) {
                val archived = File(dir, "session-diagnostics.prev.jsonl")
                archived.delete()
                logFile.renameTo(archived)
            }
            logFile.appendText(line + "\n")
        }
    }

    fun exportFile(): File = logFile

    fun clear() {
        synchronized(lock) {
            logFile.delete()
            File(dir, "session-diagnostics.prev.jsonl").delete()
        }
    }

    companion object {
        private const val MAX_LOG_BYTES = 512L * 1024L
        private val MAC_REGEX = Regex("(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}")
        private val PASS_REGEX = Regex("(passphrase|password|token|secret)=[^,\\s)]+", RegexOption.IGNORE_CASE)

        fun redact(input: String): String = input
            .replace(MAC_REGEX, "[REDACTED-MAC]")
            .replace(PASS_REGEX, "$1=[REDACTED]")

        private fun escape(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "")
    }
}
