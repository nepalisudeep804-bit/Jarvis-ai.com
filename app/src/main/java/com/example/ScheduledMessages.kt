package com.example

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ScheduledMessage(
  val id: String,
  val name: String,
  val phoneNumber: String,
  val message: String,
  val triggerAtMs: Long,
  val createdAtMs: Long,
) {
  fun formattedTime(): String {
    val fmt = SimpleDateFormat("EEE, d MMM yyyy, h:mm a", Locale.ENGLISH)
    return fmt.format(Date(triggerAtMs))
  }
}

/**
 * Atomic JSON store for scheduled WhatsApp messages at filesDir/scheduled_messages.json.
 */
class ScheduledMessages(context: Context) {
  private val file = File(context.applicationContext.filesDir, FILE_NAME)
  private val tempFile = File(context.applicationContext.filesDir, "$FILE_NAME.tmp")
  private val lock = Any()

  fun all(): List<ScheduledMessage> = synchronized(lock) {
    readUnsafe().sortedBy { it.triggerAtMs }
  }

  fun pending(nowMs: Long = System.currentTimeMillis()): List<ScheduledMessage> =
    all().filter { it.triggerAtMs > nowMs }

  fun findById(id: String): ScheduledMessage? = synchronized(lock) {
    readUnsafe().firstOrNull { it.id == id }
  }

  fun add(
    name: String,
    phoneNumber: String,
    message: String,
    triggerAtMs: Long,
  ): ScheduledMessage = synchronized(lock) {
    val entry =
      ScheduledMessage(
        id = UUID.randomUUID().toString(),
        name = name.trim(),
        phoneNumber = phoneNumber.trim(),
        message = message.trim(),
        triggerAtMs = triggerAtMs,
        createdAtMs = System.currentTimeMillis(),
      )
    val list = readUnsafe().toMutableList()
    list.add(entry)
    writeAtomicUnsafe(list)
    entry
  }

  fun removeById(id: String): ScheduledMessage? = synchronized(lock) {
    val list = readUnsafe().toMutableList()
    val match = list.firstOrNull { it.id == id } ?: return null
    list.removeAll { it.id == id }
    writeAtomicUnsafe(list)
    match
  }

  fun removeMatching(query: String): List<ScheduledMessage> = synchronized(lock) {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return emptyList()
    val current = readUnsafe()
    val removed = mutableListOf<ScheduledMessage>()
    val kept = mutableListOf<ScheduledMessage>()
    for (item in current) {
      val hit =
        item.name.lowercase(Locale.ROOT).contains(needle) ||
          item.message.lowercase(Locale.ROOT).contains(needle)
      if (hit) removed.add(item) else kept.add(item)
    }
    if (removed.isNotEmpty()) {
      writeAtomicUnsafe(kept)
    }
    removed
  }

  private fun readUnsafe(): List<ScheduledMessage> {
    if (!file.exists()) return emptyList()
    return try {
      val raw = file.readText(Charsets.UTF_8)
      if (raw.isBlank()) return emptyList()
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val id = obj.optString("id", "").trim()
          val name = obj.optString("name", "").trim()
          val phone = obj.optString("phoneNumber", "").trim()
          val msg = obj.optString("message", "").trim()
          val triggerAt = obj.optLong("triggerAtMs", 0L)
          val createdAt = obj.optLong("createdAtMs", 0L)
          if (id.isNotEmpty() && phone.isNotEmpty() && msg.isNotEmpty() && triggerAt > 0L) {
            add(ScheduledMessage(id, name, phone, msg, triggerAt, createdAt))
          }
        }
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed to read scheduled_messages.json", e)
      emptyList()
    }
  }

  private fun writeAtomicUnsafe(items: List<ScheduledMessage>) {
    try {
      val arr = JSONArray()
      for (item in items) {
        arr.put(
          JSONObject()
            .put("id", item.id)
            .put("name", item.name)
            .put("phoneNumber", item.phoneNumber)
            .put("message", item.message)
            .put("triggerAtMs", item.triggerAtMs)
            .put("createdAtMs", item.createdAtMs),
        )
      }
      tempFile.parentFile?.mkdirs()
      tempFile.writeText(arr.toString(2), Charsets.UTF_8)
      if (!tempFile.renameTo(file)) {
        file.writeText(arr.toString(2), Charsets.UTF_8)
        tempFile.delete()
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed to write scheduled_messages.json", e)
      if (tempFile.exists()) tempFile.delete()
    }
  }

  companion object {
    private const val TAG = "ScheduledMessages"
    const val FILE_NAME = "scheduled_messages.json"
  }
}
