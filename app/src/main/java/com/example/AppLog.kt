package com.example

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogEntry(
  val timestamp: String,
  val level: String,
  val tag: String,
  val message: String,
)

/**
 * Centralized sanitized logger for Jarvis.
 * Never prints API keys or sensitive query strings to Logcat or the in-app Logs viewer.
 */
object AppLog {
  private const val MAX_ENTRIES = 200
  private val keyQueryRegex = Regex("([?&]key=)[^&\\s]+", RegexOption.IGNORE_CASE)
  private val googleKeyRegex = Regex("AIza[0-9A-Za-z_\\-]{20,}")
  private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

  private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
  val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

  @Volatile private var knownSecret: String = ""

  fun setRedactedSecret(secret: String) {
    knownSecret = secret.trim()
  }

  fun sanitize(raw: String): String {
    var result = raw.replace(keyQueryRegex, "$1[REDACTED]")
    result = result.replace(googleKeyRegex, "[REDACTED_KEY]")
    val secret = knownSecret
    if (secret.length >= 6) {
      result = result.replace(secret, "[REDACTED_KEY]")
    }
    return result
  }

  fun d(tag: String, message: String) = append("D", tag, message)

  fun i(tag: String, message: String) = append("I", tag, message)

  fun w(tag: String, message: String) = append("W", tag, message)

  fun e(tag: String, message: String, throwable: Throwable? = null) {
    val detail = if (throwable?.message != null) "$message (${throwable.message})" else message
    append("E", tag, detail)
  }

  fun clear() {
    _entries.value = emptyList()
  }

  private fun append(level: String, tag: String, message: String) {
    val safe = sanitize(message)
    when (level) {
      "D" -> Log.d(tag, safe)
      "I" -> Log.i(tag, safe)
      "W" -> Log.w(tag, safe)
      "E" -> Log.e(tag, safe)
    }
    val ts = synchronized(timeFormat) { timeFormat.format(Date()) }
    val updated = (_entries.value + LogEntry(ts, level, tag, safe)).takeLast(MAX_ENTRIES)
    _entries.value = updated
  }
}
