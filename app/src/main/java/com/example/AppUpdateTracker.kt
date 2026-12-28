package com.example

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Tracks Jarvis app version upgrades locally (previous -> current version + changelog),
 * posts a top Android notification when an update is installed, and supplies accurate
 * version facts to both Jarvis and Sonic.
 */
object AppUpdateTracker {
  private const val PREFS_NAME = "jarvis_update_prefs"
  private const val KEY_LAST_VERSION_CODE = "last_version_code"
  private const val KEY_LAST_VERSION_NAME = "last_version_name"
  private const val KEY_PREV_VERSION_NAME = "prev_version_name"
  private const val KEY_HAS_UNREAD_UPDATE = "has_unread_update"
  private const val CHANNEL_ID = "jarvis_updates"
  private const val NOTIFICATION_ID = 2201

  private val CHANGELOG: Map<String, String> =
    linkedMapOf(
      "3.1" to "Facebook Messenger, Telegram aur Instagram par bhi voice se auto-message (WhatsApp ke saath total 4 apps).",
      "3.0" to "GitHub In-App Update repo (vickynepali6-crypto/jarvis-updates) connected aur debug key verification ready.",
      "2.9" to "GitHub Releases In-App Auto Update system (SHA-256 + APK signature verification ke saath, Bell popup me).",
      "2.8" to "Naya cheeky best-friend character (Rocky), single-name character pill, aur Settings me unified AI Assistant naam.",
      "2.7" to "Notification bell left side me, JARVIS title beech center me, aur popup me sirf naya latest update dikhega.",
      "2.6" to "Settings ke bagal me Notification bell button, naye update ka dot badge aur update details popup.",
      "2.5" to "Smart Silence Gate debounce (halke click/tap par quota bachat) aur silence-only streaming.",
      "2.4" to "Silence Gate (sirf bolne par audio bhejna) aur 30s idle auto-stop.",
      "2.3" to "Voice reply fix (realtimeInput.audio + WakeWord mic release + MIC fallback).",
      "2.2" to "Quota limit par auto-model fallback, app version jankari aur update notification.",
      "2.1" to "Navigation gestures (Home, Back, Recents, Notifications, Scroll).",
      "2.0" to "Screen Reader (Jarvis & Sonic dono ke liye).",
      "1.9" to "Sonic female character, custom names aur user name setting.",
      "1.8" to "Open-Meteo live mausam, live GPS location aur Google Maps.",
      "1.7" to "Google News RSS live taaza khabrein.",
      "1.6" to "Wake Up Mode background voice trigger.",
      "1.5" to "Scheduled WhatsApp messages.",
      "1.4" to "WhatsApp voice aur video calling.",
      "1.3" to "Gemini Live connection & audio reply fix.",
      "1.2" to "Creator identity (VICKY).",
      "1.1" to "Typed text message bar.",
      "1.0" to "Initial Jarvis voice assistant.",
    )

  data class UpdateEvent(
    val isNewUpdate: Boolean,
    val previousVersionName: String,
    val currentVersionName: String,
    val currentVersionCode: Int,
    val summary: String,
  )

  data class UpdateInfo(
    val currentVersionName: String,
    val currentVersionCode: Int,
    val previousVersionName: String,
    val latestSummary: String,
    val changelogEntries: List<Pair<String, String>>,
  )

  fun checkAndNotifyOnLaunch(context: Context): UpdateEvent {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val currentCode = BuildConfig.VERSION_CODE
    val currentName = BuildConfig.VERSION_NAME
    val lastCode = prefs.getInt(KEY_LAST_VERSION_CODE, 0)
    val lastName = prefs.getString(KEY_LAST_VERSION_NAME, "").orEmpty()
    val savedPrevName = prefs.getString(KEY_PREV_VERSION_NAME, "").orEmpty()
    val summary = CHANGELOG[currentName] ?: "Naye improvements aur bug fixes."

    if (lastCode == 0) {
      // First time tracker runs on this install: record baseline without false upgrade alert.
      prefs.edit()
        .putInt(KEY_LAST_VERSION_CODE, currentCode)
        .putString(KEY_LAST_VERSION_NAME, currentName)
        .putString(KEY_PREV_VERSION_NAME, "")
        .apply()
      AppLog.i("AppUpdate", "Baseline recorded: v$currentName ($currentCode)")
      return UpdateEvent(
        isNewUpdate = false,
        previousVersionName = "",
        currentVersionName = currentName,
        currentVersionCode = currentCode,
        summary = summary,
      )
    }

    if (currentCode > lastCode) {
      prefs.edit()
        .putInt(KEY_LAST_VERSION_CODE, currentCode)
        .putString(KEY_LAST_VERSION_NAME, currentName)
        .putString(KEY_PREV_VERSION_NAME, lastName)
        .putBoolean(KEY_HAS_UNREAD_UPDATE, true)
        .apply()
      AppLog.i("AppUpdate", "App updated: v$lastName -> v$currentName")
      postUpdateNotification(context, lastName, currentName, summary)
      return UpdateEvent(
        isNewUpdate = true,
        previousVersionName = lastName,
        currentVersionName = currentName,
        currentVersionCode = currentCode,
        summary = summary,
      )
    }

    return UpdateEvent(
      isNewUpdate = false,
      previousVersionName = savedPrevName,
      currentVersionName = currentName,
      currentVersionCode = currentCode,
      summary = summary,
    )
  }

  fun hasUnreadUpdate(context: Context): Boolean {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getBoolean(KEY_HAS_UNREAD_UPDATE, false)
  }

  fun markUpdateRead(context: Context) {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putBoolean(KEY_HAS_UNREAD_UPDATE, false).apply()
  }

  fun getUpdateInfo(context: Context): UpdateInfo {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val currentName = BuildConfig.VERSION_NAME
    val currentCode = BuildConfig.VERSION_CODE
    val prevName = prefs.getString(KEY_PREV_VERSION_NAME, "").orEmpty()
    val summary = CHANGELOG[currentName] ?: "Naye improvements aur bug fixes."
    return UpdateInfo(
      currentVersionName = currentName,
      currentVersionCode = currentCode,
      previousVersionName = if (prevName != currentName) prevName else "",
      latestSummary = summary,
      changelogEntries = CHANGELOG.entries.take(6).map { it.key to it.value },
    )
  }

  fun promptLine(context: Context): String {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val currentName = BuildConfig.VERSION_NAME
    val prevName = prefs.getString(KEY_PREV_VERSION_NAME, "").orEmpty()
    return if (prevName.isNotBlank() && prevName != currentName) {
      "App version: v$currentName (pehle v$prevName tha)."
    } else {
      "App version: v$currentName."
    }
  }

  fun describeForAssistant(context: Context): String {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val currentName = BuildConfig.VERSION_NAME
    val currentCode = BuildConfig.VERSION_CODE
    val prevName = prefs.getString(KEY_PREV_VERSION_NAME, "").orEmpty()
    val summary = CHANGELOG[currentName] ?: "Naye improvements aur bug fixes."
    val sb = StringBuilder()
    sb.append("Current version: v$currentName (build $currentCode).")
    if (prevName.isNotBlank() && prevName != currentName) {
      sb.append(" Pichla version: v$prevName.")
    }
    sb.append(" Is update me: $summary")
    return sb.toString()
  }

  private fun postUpdateNotification(
    context: Context,
    previousVersion: String,
    newVersion: String,
    summary: String,
  ) {
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
          PackageManager.PERMISSION_GRANTED
    ) {
      return
    }

    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          "App Updates",
          NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
          description = "Jarvis aur Sonic ke naye update notifications"
        }
      nm.createNotificationChannel(channel)
    }

    val openIntent =
      Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
      }
    val pendingIntent =
      PendingIntent.getActivity(
        context,
        NOTIFICATION_ID,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val title =
      if (previousVersion.isNotBlank()) {
        "Jarvis Update: v$previousVersion → v$newVersion"
      } else {
        "Jarvis Updated: v$newVersion"
      }

    val notification =
      NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(title)
        .setContentText(summary)
        .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setAutoCancel(true)
        .setContentIntent(pendingIntent)
        .build()

    try {
      NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    } catch (e: SecurityException) {
      AppLog.w("AppUpdate", "Notification permission missing: ${e.message}")
    }
  }
}
