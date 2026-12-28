package com.example

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MemoryEntry(
  val text: String,
  val time: Long,
) {
  fun formattedTime(): String {
    val fmt = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault())
    return fmt.format(Date(time))
  }
}

/**
 * First-layer persistent memory diary saved atomically to filesDir/memory.json.
 * Stores at most 50 entries; when a 51st is added the oldest entry is evicted.
 */
class Memory(context: Context) {
  private val memoryFile = File(context.applicationContext.filesDir, FILE_NAME)
  private val tempFile = File(context.applicationContext.filesDir, "$FILE_NAME.tmp")
  private val lock = Any()

  fun all(): List<MemoryEntry> = synchronized(lock) { readUnsafe() }

  fun add(text: String): MemoryEntry? = synchronized(lock) {
    val clean = text.trim()
    if (clean.isEmpty()) return null
    val list = readUnsafe().toMutableList()
    // Avoid exact duplicate spam
    list.removeAll { it.text.equals(clean, ignoreCase = true) }
    val entry = MemoryEntry(text = clean, time = System.currentTimeMillis())
    list.add(entry)
    while (list.size > MAX_ENTRIES) {
      list.removeAt(0)
    }
    writeAtomicUnsafe(list)
    entry
  }

  fun remove(about: String): List<MemoryEntry> = synchronized(lock) {
    val needle = about.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return emptyList()
    val tokens = needle.split(Regex("\\s+")).filter { it.length >= 2 }
    val current = readUnsafe()
    val removed = mutableListOf<MemoryEntry>()
    val kept = mutableListOf<MemoryEntry>()
    for (entry in current) {
      val hay = entry.text.lowercase(Locale.ROOT)
      val matches = hay.contains(needle) || (tokens.isNotEmpty() && tokens.all { hay.contains(it) })
      if (matches) {
        removed.add(entry)
      } else {
        kept.add(entry)
      }
    }
    if (removed.isNotEmpty()) {
      writeAtomicUnsafe(kept)
    }
    removed
  }

  fun removeEntry(entry: MemoryEntry): Boolean = synchronized(lock) {
    val current = readUnsafe().toMutableList()
    val changed = current.removeAll { it.time == entry.time && it.text == entry.text }
    if (changed) {
      writeAtomicUnsafe(current)
    }
    changed
  }

  fun formattedForPrompt(): String {
    val items = all()
    if (items.isEmpty()) return ""
    return buildString {
      appendLine("User ke baare me jo tumhe yaad hai:")
      items.forEachIndexed { index, item ->
        appendLine("${index + 1}. ${item.text}")
      }
    }.trim()
  }

  private fun readUnsafe(): List<MemoryEntry> {
    if (!memoryFile.exists()) return emptyList()
    return try {
      val raw = memoryFile.readText(Charsets.UTF_8)
      if (raw.isBlank()) return emptyList()
      val array = JSONArray(raw)
      buildList {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val text = obj.optString("text", "").trim()
          val time = obj.optLong("time", System.currentTimeMillis())
          if (text.isNotEmpty()) {
            add(MemoryEntry(text = text, time = time))
          }
        }
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed to read memory.json", e)
      emptyList()
    }
  }

  private fun writeAtomicUnsafe(entries: List<MemoryEntry>) {
    try {
      val array = JSONArray()
      for (entry in entries) {
        array.put(
          JSONObject()
            .put("text", entry.text)
            .put("time", entry.time)
        )
      }
      tempFile.parentFile?.mkdirs()
      tempFile.writeText(array.toString(2), Charsets.UTF_8)
      if (!tempFile.renameTo(memoryFile)) {
        // Fallback overwrite if rename across state fails
        memoryFile.writeText(array.toString(2), Charsets.UTF_8)
        tempFile.delete()
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed to write memory.json", e)
      if (tempFile.exists()) tempFile.delete()
    }
  }

  companion object {
    private const val TAG = "Memory"
    const val FILE_NAME = "memory.json"
    const val MAX_ENTRIES = 50
  }
}
