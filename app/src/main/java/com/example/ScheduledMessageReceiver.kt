package com.example

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.net.URLEncoder

/**
 * Registers/cancels AlarmManager alarms for scheduled WhatsApp messages.
 * Uses exact alarms when permitted and falls back safely to inexact idle-allowed alarms.
 */
object MessageScheduler {
  const val ACTION_SEND_SCHEDULED = "com.example.ACTION_SEND_SCHEDULED_WHATSAPP"
  const val EXTRA_MESSAGE_ID = "scheduled_message_id"

  fun scheduleAlarm(context: Context, item: ScheduledMessage) {
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val pendingIntent = buildPendingIntent(context, item.id)
    val canExact =
      Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

    try {
      if (canExact) {
        alarmManager.setExactAndAllowWhileIdle(
          AlarmManager.RTC_WAKEUP,
          item.triggerAtMs,
          pendingIntent,
        )
      } else {
        alarmManager.setAndAllowWhileIdle(
          AlarmManager.RTC_WAKEUP,
          item.triggerAtMs,
          pendingIntent,
        )
      }
      AppLog.i(
        "MessageScheduler",
        "Alarm scheduled (${if (canExact) "exact" else "approx"}) for ${item.name} at ${item.formattedTime()}",
      )
    } catch (e: SecurityException) {
      alarmManager.setAndAllowWhileIdle(
        AlarmManager.RTC_WAKEUP,
        item.triggerAtMs,
        pendingIntent,
      )
      AppLog.w("MessageScheduler", "Exact alarm blocked, used fallback: ${e.message}")
    }
  }

  fun cancelAlarm(context: Context, id: String) {
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    alarmManager.cancel(buildPendingIntent(context, id))
  }

  private fun buildPendingIntent(context: Context, id: String): PendingIntent {
    val intent =
      Intent(context.applicationContext, ScheduledMessageReceiver::class.java).apply {
        action = ACTION_SEND_SCHEDULED
        putExtra(EXTRA_MESSAGE_ID, id)
      }
    return PendingIntent.getBroadcast(
      context.applicationContext,
      id.hashCode(),
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }
}

/**
 * Fires scheduled WhatsApp messages when their alarm triggers and restores pending alarms after reboot.
 */
class ScheduledMessageReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val store = ScheduledMessages(context)
    when (intent.action) {
      Intent.ACTION_BOOT_COMPLETED -> {
        val pending = store.pending()
        pending.forEach { MessageScheduler.scheduleAlarm(context, it) }
        AppLog.i(TAG, "Restored ${pending.size} scheduled WhatsApp message alarms after boot")
      }
      MessageScheduler.ACTION_SEND_SCHEDULED -> {
        val id = intent.getStringExtra(MessageScheduler.EXTRA_MESSAGE_ID) ?: return
        val item = store.removeById(id) ?: return
        dispatchWhatsApp(context, item)
      }
    }
  }

  private fun dispatchWhatsApp(context: Context, item: ScheduledMessage) {
    val last4 = item.phoneNumber.takeLast(4)
    val encoded = URLEncoder.encode(item.message, "UTF-8")
    val waIntent =
      Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${item.phoneNumber}?text=$encoded")).apply {
        setPackage(JarvisAccessibilityService.PKG_WHATSAPP)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }

    if (JarvisAccessibilityService.isServiceEnabled(context)) {
      JarvisAccessibilityService.armWhatsAppSend { sent ->
        if (sent) {
          AppLog.i(TAG, "Scheduled WhatsApp sent to ${item.name} (••••$last4)")
        } else {
          AppLog.w(TAG, "Scheduled WhatsApp chat opened for ${item.name} (••••$last4) but Send not clicked")
        }
      }
    } else {
      AppLog.w(TAG, "Accessibility off when scheduled WhatsApp fired for ${item.name} (••••$last4)")
    }

    try {
      context.startActivity(waIntent)
    } catch (e: Exception) {
      JarvisAccessibilityService.clearWhatsAppArm()
      AppLog.e(TAG, "Failed to open WhatsApp for scheduled message", e)
    }
  }

  companion object {
    private const val TAG = "ScheduledMsgReceiver"
  }
}
