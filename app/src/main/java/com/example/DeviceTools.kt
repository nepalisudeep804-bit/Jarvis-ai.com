package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.roundToInt

data class ToolExecutionResult(
  val message: String,
  val isError: Boolean = false,
)

/**
 * Executes all Jarvis device & memory tools with honest, accurate status reporting.
 */
class DeviceTools(
  private val context: Context,
  private val memory: Memory,
  private val onMemoryChanged: () -> Unit,
  private val onRequestContactsPermission: () -> Unit,
  private val onRequestLocationPermission: () -> Unit = {},
) {
  private val weatherAndLocation =
    WeatherAndLocationTools(context, onRequestLocationPermission)

  suspend fun execute(name: String, args: JSONObject): ToolExecutionResult {
    return try {
      when (name) {
        "set_torch" -> setTorch(args.optBoolean("on", true))
        "get_time" -> getTime()
        "get_battery" -> getBattery()
        "open_app" -> openApp(args.optString("name", ""))
        "set_volume" -> setVolume(args.optInt("percent", 50))
        "whatsapp_message" ->
          sendWhatsAppMessage(
            args.optString("name", ""),
            args.optString("message", ""),
          )
        "send_messenger_message" ->
          sendSocialMessage(
            args.optString("app", ""),
            args.optString("name", ""),
            args.optString("message", ""),
          )
        "whatsapp_call" ->
          startWhatsAppCall(
            args.optString("name", ""),
            args.optBoolean("video", false),
          )
        "schedule_whatsapp_message" ->
          scheduleWhatsAppMessage(
            args.optString("name", ""),
            args.optString("message", ""),
            args.optString("datetime", ""),
          )
        "list_scheduled_messages" -> listScheduledMessages()
        "cancel_scheduled_message" ->
          cancelScheduledMessage(args.optString("query", ""))
        "get_news" ->
          getNews(
            args.optString("query", ""),
            args.optString("language", "hi"),
          )
        "get_weather" -> weatherAndLocation.getWeather(args.optString("location", ""))
        "get_current_location" -> weatherAndLocation.getCurrentLocation()
        "open_google_maps" ->
          weatherAndLocation.openGoogleMaps(
            rawDestination = args.optString("destination", ""),
            rawOrigin = args.optString("origin", ""),
            rawMode = args.optString("mode", "driving"),
            navigate = args.optBoolean("navigate", true),
          )
        "read_screen" -> readScreen()
        "navigate_gesture" -> navigateGesture(args.optString("action", ""))
        "get_app_version" -> ToolExecutionResult(AppUpdateTracker.describeForAssistant(context))
        "play_youtube" -> playYouTube(args.optString("query", ""))
        "remember" -> rememberFact(args.optString("fact", ""))
        "forget" -> forgetFact(args.optString("about", ""))
        "list_memories" -> listMemories()
        else -> ToolExecutionResult("unknown tool: $name", isError = true)
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Tool $name crashed", e)
      ToolExecutionResult("error: ${e.message ?: "unexpected failure"}", isError = true)
    }
  }

  private fun setTorch(on: Boolean): ToolExecutionResult {
    return try {
      val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
      val rearCameraId =
        cameraManager.cameraIdList.firstOrNull { id ->
          val chars = cameraManager.getCameraCharacteristics(id)
          val facing = chars.get(CameraCharacteristics.LENS_FACING)
          val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
          facing == CameraCharacteristics.LENS_FACING_BACK && hasFlash
        } ?: cameraManager.cameraIdList.firstOrNull { id ->
          cameraManager.getCameraCharacteristics(id)
            .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }

      if (rearCameraId == null) {
        return ToolExecutionResult("torch available nahi hai", isError = true)
      }
      cameraManager.setTorchMode(rearCameraId, on)
      ToolExecutionResult(if (on) "torch on" else "torch off")
    } catch (e: Exception) {
      ToolExecutionResult("torch fail: ${e.message ?: "camera busy"}", isError = true)
    }
  }

  private fun getTime(): ToolExecutionResult {
    val formatter = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.ENGLISH)
    return ToolExecutionResult(formatter.format(Date()))
  }

  private fun getBattery(): ToolExecutionResult {
    val intent =
      context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?: return ToolExecutionResult("battery info nahi mili", isError = true)

    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val percent =
      if (level >= 0 && scale > 0) ((level * 100f) / scale).roundToInt().coerceIn(0, 100) else -1

    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)

    val isFull = status == BatteryManager.BATTERY_STATUS_FULL || percent >= 100
    val isCharging =
      plugged != 0 ||
        status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL

    val source =
      when (plugged) {
        BatteryManager.BATTERY_PLUGGED_AC -> "AC"
        BatteryManager.BATTERY_PLUGGED_USB -> "USB"
        BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
        else -> null
      }

    val statusText =
      when {
        isFull && source != null -> "poori charge ($source charger laga hai)"
        isFull -> "poori charge"
        isCharging && source != null -> "charging ho rahi hai ($source se)"
        isCharging -> "charging ho rahi hai"
        else -> "charging nahi ho rahi"
      }

    return ToolExecutionResult("$percent%, $statusText")
  }

  private fun openApp(requestedName: String): ToolExecutionResult {
    val query = requestedName.trim()
    if (query.isEmpty()) {
      return ToolExecutionResult("app ka naam nahi mila", isError = true)
    }

    val pm = context.packageManager
    val launcherIntent =
      Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
    val resolveInfos = pm.queryIntentActivities(launcherIntent, 0)

    val installed =
      resolveInfos
        .mapNotNull { info ->
          val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
          val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
          if (label.isEmpty()) null else Triple(label, pkg, scoreNameMatch(query, label))
        }
        .distinctBy { it.second }
        .sortedByDescending { it.third }

    val best = installed.firstOrNull()
    if (best != null && best.third >= 0.52f) {
      val launchIntent = pm.getLaunchIntentForPackage(best.second)
      if (launchIntent != null) {
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return ToolExecutionResult("opened ${best.first}")
      }
    }

    val suggestions = installed.take(3).joinToString(", ") { it.first }
    val msg =
      if (suggestions.isNotEmpty()) {
        "app nahi mili: $query (paas ke naam: $suggestions)"
      } else {
        "app nahi mili: $query"
      }
    return ToolExecutionResult(msg, isError = true)
  }

  private fun setVolume(rawPercent: Int): ToolExecutionResult {
    val clamped = rawPercent.coerceIn(0, 100)
    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val musicMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val musicTarget = ((musicMax * clamped) / 100f).roundToInt().coerceIn(0, musicMax)
    am.setStreamVolume(AudioManager.STREAM_MUSIC, musicTarget, 0)

    val voiceMax = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL).coerceAtLeast(1)
    val voiceTarget = ((voiceMax * clamped) / 100f).roundToInt().coerceIn(0, voiceMax)
    am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, voiceTarget, 0)

    val actualMusicPct = ((am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f) / musicMax).roundToInt()
    return ToolExecutionResult("volume $actualMusicPct% set (media aur call)")
  }

  private suspend fun sendWhatsAppMessage(
    requestedName: String,
    message: String,
  ): ToolExecutionResult {
    val name = requestedName.trim()
    val text = message.trim()
    if (name.isEmpty() || text.isEmpty()) {
      return ToolExecutionResult("naam ya message khaali hai", isError = true)
    }

    val hasPermission =
      ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasPermission) {
      onRequestContactsPermission()
      return ToolExecutionResult("contacts permission chahiye, allow karke dobara bolo", isError = true)
    }

    val lookup = lookupContact(name)
    when (lookup) {
      is ContactLookup.NotFound -> {
        val hint =
          if (lookup.suggestions.isNotEmpty()) {
            " (milte naam: ${lookup.suggestions.joinToString(", ")})"
          } else {
            ""
          }
        return ToolExecutionResult("contact nahi mila: $name$hint", isError = true)
      }
      is ContactLookup.Multiple -> {
        val names = lookup.contacts.joinToString(", ") { it.displayName }
        return ToolExecutionResult(
          "multiple contacts mile: $names. Poora naam batao.",
          isError = true,
        )
      }
      is ContactLookup.Found -> {
        val contact = lookup.contact
        val waNumber = formatWhatsAppNumber(contact.rawNumber)
        val last4 = waNumber.takeLast(4)
        val encodedMsg = URLEncoder.encode(text, "UTF-8")
        val uri = Uri.parse("https://wa.me/$waNumber?text=$encodedMsg")

        val intent =
          Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(JarvisAccessibilityService.PKG_WHATSAPP)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }

        val a11yEnabled = JarvisAccessibilityService.isServiceEnabled(context)
        if (!a11yEnabled) {
          return try {
            context.startActivity(intent)
            ToolExecutionResult(
              "Accessibility band hai, Settings me on karo, abhi Send khud dabao (${contact.displayName} ••••$last4)",
              isError = true,
            )
          } catch (e: Exception) {
            ToolExecutionResult("WhatsApp open nahi hua: ${e.message}", isError = true)
          }
        }

        val sendResult =
          suspendCancellableCoroutine<Boolean> { cont ->
            JarvisAccessibilityService.armWhatsAppSend { sent ->
              if (cont.isActive) cont.resume(sent)
            }
            try {
              context.startActivity(intent)
            } catch (e: Exception) {
              JarvisAccessibilityService.clearWhatsAppArm()
              if (cont.isActive) cont.resume(false)
            }
            cont.invokeOnCancellation { JarvisAccessibilityService.clearWhatsAppArm() }
          }

        return if (sendResult) {
          ToolExecutionResult("${contact.displayName} (••••$last4) ko message bhej diya")
        } else {
          ToolExecutionResult(
            "chat khol di par Send nahi daba, khud dabao (${contact.displayName} ••••$last4)",
            isError = true,
          )
        }
      }
    }
  }

  private suspend fun sendSocialMessage(
    rawApp: String,
    requestedName: String,
    message: String,
  ): ToolExecutionResult {
    val appKey = rawApp.trim().lowercase(Locale.ROOT)
    val recipient = requestedName.trim()
    val text = message.trim()

    if (recipient.isEmpty() || text.isEmpty()) {
      return ToolExecutionResult("naam ya message khaali hai", isError = true)
    }

    val pm = context.packageManager
    val (appLabel, candidatePackages) =
      when {
        appKey.contains("whatsapp") || appKey == "wa" ->
          return sendWhatsAppMessage(recipient, text)
        appKey.contains("messenger") || appKey.contains("facebook") || appKey == "fb" ->
          "Facebook Messenger" to listOf(JarvisAccessibilityService.PKG_FACEBOOK_MESSENGER)
        appKey.contains("telegram") || appKey == "tg" ->
          "Telegram" to
            listOf(
              JarvisAccessibilityService.PKG_TELEGRAM,
              JarvisAccessibilityService.PKG_TELEGRAM_X,
              JarvisAccessibilityService.PKG_TELEGRAM_WEB,
            )
        appKey.contains("instagram") || appKey.contains("insta") || appKey == "ig" ->
          "Instagram" to listOf(JarvisAccessibilityService.PKG_INSTAGRAM)
        else ->
          return ToolExecutionResult(
            "abhi auto-message sirf WhatsApp, Facebook Messenger, Telegram aur Instagram ke liye ready hai",
            isError = true,
          )
      }

    val targetPkg =
      candidatePackages.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
        ?: return ToolExecutionResult("$appLabel phone me install nahi mila", isError = true)

    val launchIntent =
      pm.getLaunchIntentForPackage(targetPkg)?.apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      } ?: return ToolExecutionResult("$appLabel open nahi ho saka", isError = true)

    // For Telegram @username handles, try jumping directly into the chat thread first.
    val isTelegramHandle =
      appLabel == "Telegram" &&
        recipient.startsWith("@") &&
        !recipient.contains(" ") &&
        TELEGRAM_USERNAME_REGEX.matches(recipient.removePrefix("@"))

    val directTelegramIntent =
      if (isTelegramHandle) {
        val handle = recipient.removePrefix("@")
        Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?domain=$handle")).apply {
          setPackage(targetPkg)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }.takeIf { it.resolveActivity(pm) != null }
      } else {
        null
      }

    val intentToStart = directTelegramIntent ?: launchIntent
    val skipToMessageBox = directTelegramIntent != null

    if (!JarvisAccessibilityService.isServiceEnabled(context)) {
      return try {
        context.startActivity(intentToStart)
        ToolExecutionResult(
          "$appLabel khol diya, par Accessibility band hai — auto-send ke liye Settings me Jarvis Accessibility ON karo",
          isError = true,
        )
      } catch (e: Exception) {
        ToolExecutionResult("$appLabel open nahi hua: ${e.message}", isError = true)
      }
    }

    val (sent, statusMsg) =
      suspendCancellableCoroutine<Pair<Boolean, String>> { cont ->
        JarvisAccessibilityService.armSocialMessage(
          targetPackage = targetPkg,
          appLabel = appLabel,
          recipientName = recipient,
          message = text,
          skipToMessageBox = skipToMessageBox,
        ) { success, detail ->
          if (cont.isActive) cont.resume(success to detail)
        }
        try {
          context.startActivity(intentToStart)
        } catch (e: Exception) {
          JarvisAccessibilityService.clearSocialMessageArm()
          if (cont.isActive) {
            cont.resume(false to "$appLabel open nahi hua: ${e.message}")
          }
        }
        cont.invokeOnCancellation { JarvisAccessibilityService.clearSocialMessageArm() }
      }

    return ToolExecutionResult(statusMsg, isError = !sent)
  }

  private suspend fun startWhatsAppCall(
    requestedName: String,
    isVideo: Boolean,
  ): ToolExecutionResult {
    val name = requestedName.trim()
    val callLabel = if (isVideo) "video call" else "voice call"
    if (name.isEmpty()) {
      return ToolExecutionResult("jisko call lagani hai uska naam nahi mila", isError = true)
    }

    val hasPermission =
      ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasPermission) {
      onRequestContactsPermission()
      return ToolExecutionResult("contacts permission chahiye, allow karke dobara bolo", isError = true)
    }

    val lookup = lookupContact(name)
    when (lookup) {
      is ContactLookup.NotFound -> {
        val hint =
          if (lookup.suggestions.isNotEmpty()) {
            " (milte naam: ${lookup.suggestions.joinToString(", ")})"
          } else {
            ""
          }
        return ToolExecutionResult("contact nahi mila: $name$hint", isError = true)
      }
      is ContactLookup.Multiple -> {
        val names = lookup.contacts.joinToString(", ") { it.displayName }
        return ToolExecutionResult(
          "multiple contacts mile: $names. Poora naam batao.",
          isError = true,
        )
      }
      is ContactLookup.Found -> {
        val contact = lookup.contact
        val waNumber = formatWhatsAppNumber(contact.rawNumber)
        val last4 = waNumber.takeLast(4)
        val mimeType =
          if (isVideo) "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
          else "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"

        // Method A: Direct WhatsApp VoIP/Video call MIME URI (instant, no button tap needed)
        val dataId = findWhatsAppCallDataId(contact.normalizedLast10, mimeType)
        if (dataId != null) {
          val directIntent =
            Intent(Intent.ACTION_VIEW).apply {
              setDataAndType(
                Uri.withAppendedPath(ContactsContract.Data.CONTENT_URI, dataId),
                mimeType,
              )
              setPackage(JarvisAccessibilityService.PKG_WHATSAPP)
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
          val startedDirect =
            try {
              context.startActivity(directIntent)
              true
            } catch (e: Exception) {
              AppLog.w(TAG, "Direct WhatsApp call MIME failed: ${e.message}")
              false
            }
          if (startedDirect) {
            return ToolExecutionResult("${contact.displayName} (••••$last4) ko WhatsApp $callLabel laga di")
          }
        }

        // Method B: Fallback — open chat and tap the call button via AccessibilityService
        val chatIntent =
          Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$waNumber")).apply {
            setPackage(JarvisAccessibilityService.PKG_WHATSAPP)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }

        val a11yEnabled = JarvisAccessibilityService.isServiceEnabled(context)
        if (!a11yEnabled) {
          return try {
            context.startActivity(chatIntent)
            ToolExecutionResult(
              "WhatsApp chat khol di, Accessibility band hai — $callLabel button khud dabao (${contact.displayName} ••••$last4)",
              isError = true,
            )
          } catch (e: Exception) {
            ToolExecutionResult("WhatsApp open nahi hua: ${e.message}", isError = true)
          }
        }

        val callClicked =
          suspendCancellableCoroutine<Boolean> { cont ->
            JarvisAccessibilityService.armWhatsAppCall(isVideo) { clicked ->
              if (cont.isActive) cont.resume(clicked)
            }
            try {
              context.startActivity(chatIntent)
            } catch (e: Exception) {
              JarvisAccessibilityService.clearWhatsAppCallArm()
              if (cont.isActive) cont.resume(false)
            }
            cont.invokeOnCancellation { JarvisAccessibilityService.clearWhatsAppCallArm() }
          }

        return if (callClicked) {
          ToolExecutionResult("${contact.displayName} (••••$last4) ko WhatsApp $callLabel laga di")
        } else {
          ToolExecutionResult(
            "chat khol di par $callLabel button nahi mila, khud dabao (${contact.displayName} ••••$last4)",
            isError = true,
          )
        }
      }
    }
  }

  private fun findWhatsAppCallDataId(normalizedLast10: String, mimeType: String): String? {
    if (normalizedLast10.isEmpty()) return null
    return try {
      val projection =
        arrayOf(
          ContactsContract.Data._ID,
          ContactsContract.Data.DATA1,
          ContactsContract.Data.DATA3,
        )
      context.contentResolver
        .query(
          ContactsContract.Data.CONTENT_URI,
          projection,
          "${ContactsContract.Data.MIMETYPE} = ?",
          arrayOf(mimeType),
          null,
        )
        ?.use { cursor ->
          val idIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
          val d1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
          val d3Idx = cursor.getColumnIndex(ContactsContract.Data.DATA3)
          while (cursor.moveToNext()) {
            val d1Digits = if (d1Idx >= 0) cursor.getString(d1Idx).orEmpty().filter { it.isDigit() } else ""
            val d3Digits = if (d3Idx >= 0) cursor.getString(d3Idx).orEmpty().filter { it.isDigit() } else ""
            if (d1Digits.endsWith(normalizedLast10) || d3Digits.endsWith(normalizedLast10)) {
              if (idIdx >= 0) return cursor.getString(idIdx)
            }
          }
          null
        }
    } catch (e: Exception) {
      AppLog.w(TAG, "WhatsApp call Data row lookup failed: ${e.message}")
      null
    }
  }

  private fun scheduleWhatsAppMessage(
    requestedName: String,
    message: String,
    datetimeRaw: String,
  ): ToolExecutionResult {
    val name = requestedName.trim()
    val text = message.trim()
    val dtStr = datetimeRaw.trim()
    if (name.isEmpty() || text.isEmpty() || dtStr.isEmpty()) {
      return ToolExecutionResult("naam, message ya time khaali hai", isError = true)
    }

    val hasPermission =
      ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasPermission) {
      onRequestContactsPermission()
      return ToolExecutionResult("contacts permission chahiye, allow karke dobara bolo", isError = true)
    }

    val triggerAtMs = parseScheduleDateTime(dtStr)
      ?: return ToolExecutionResult(
        "time samajh nahi aaya: '$dtStr'. Format yyyy-MM-dd HH:mm bhejo.",
        isError = true,
      )

    if (triggerAtMs <= System.currentTimeMillis() + 5_000L) {
      return ToolExecutionResult("ye time nikal chuka hai, koi future time batao", isError = true)
    }

    val lookup = lookupContact(name)
    when (lookup) {
      is ContactLookup.NotFound -> {
        val hint =
          if (lookup.suggestions.isNotEmpty()) {
            " (milte naam: ${lookup.suggestions.joinToString(", ")})"
          } else {
            ""
          }
        return ToolExecutionResult("contact nahi mila: $name$hint", isError = true)
      }
      is ContactLookup.Multiple -> {
        val names = lookup.contacts.joinToString(", ") { it.displayName }
        return ToolExecutionResult(
          "multiple contacts mile: $names. Poora naam batao.",
          isError = true,
        )
      }
      is ContactLookup.Found -> {
        val contact = lookup.contact
        val waNumber = formatWhatsAppNumber(contact.rawNumber)
        val last4 = waNumber.takeLast(4)
        val store = ScheduledMessages(context)
        val entry =
          store.add(
            name = contact.displayName,
            phoneNumber = waNumber,
            message = text,
            triggerAtMs = triggerAtMs,
          )
        MessageScheduler.scheduleAlarm(context, entry)

        val a11yNote =
          if (JarvisAccessibilityService.isServiceEnabled(context)) {
            ""
          } else {
            " (note: auto-send ke liye Settings me Accessibility on kar lena)"
          }

        return ToolExecutionResult(
          "schedule ho gaya: ${contact.displayName} (••••$last4) ko ${entry.formattedTime()} par message jayega$a11yNote",
        )
      }
    }
  }

  private fun listScheduledMessages(): ToolExecutionResult {
    val store = ScheduledMessages(context)
    val items = store.pending()
    if (items.isEmpty()) {
      return ToolExecutionResult("abhi koi message schedule nahi hai")
    }
    val summary =
      items.joinToString(" | ") { item ->
        "${item.name} (••••${item.phoneNumber.takeLast(4)}) @ ${item.formattedTime()}: \"${item.message}\""
      }
    return ToolExecutionResult(summary)
  }

  private fun cancelScheduledMessage(queryRaw: String): ToolExecutionResult {
    val query = queryRaw.trim()
    if (query.isEmpty()) {
      return ToolExecutionResult("kisko ya kaunsa scheduled message cancel karna hai, naam batao", isError = true)
    }
    val store = ScheduledMessages(context)
    val removed = store.removeMatching(query)
    if (removed.isEmpty()) {
      return ToolExecutionResult("koi scheduled message nahi mila: $query", isError = true)
    }
    removed.forEach { MessageScheduler.cancelAlarm(context, it.id) }
    val first = removed.first()
    return ToolExecutionResult(
      if (removed.size == 1) {
        "cancel kar diya: ${first.name} (${first.formattedTime()})"
      } else {
        "${removed.size} scheduled messages cancel kar diye ($query)"
      },
    )
  }

  private fun parseScheduleDateTime(raw: String): Long? {
    val clean = raw.trim()
    clean.toLongOrNull()?.let { epoch ->
      return if (epoch < 10_000_000_000L) epoch * 1000L else epoch
    }
    val formats =
      listOf(
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd'T'HH:mm",
      )
    for (pattern in formats) {
      try {
        val sdf = SimpleDateFormat(pattern, Locale.ENGLISH).apply { isLenient = false }
        val date = sdf.parse(clean)
        if (date != null) return date.time
      } catch (_: Exception) {}
    }
    return null
  }

  private suspend fun playYouTube(queryRaw: String): ToolExecutionResult {
    val query = queryRaw.trim()
    if (query.isEmpty()) {
      return ToolExecutionResult("gaane ka naam nahi mila", isError = true)
    }

    val intent =
      Intent(Intent.ACTION_SEARCH).apply {
        setPackage(JarvisAccessibilityService.PKG_YOUTUBE)
        putExtra("query", query)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }

    val canOpenYt = intent.resolveActivity(context.packageManager) != null
    val fallbackIntent =
      Intent(
        Intent.ACTION_VIEW,
        Uri.parse("https://www.youtube.com/results?search_query=${URLEncoder.encode(query, "UTF-8")}"),
      ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    val a11yEnabled = JarvisAccessibilityService.isServiceEnabled(context)
    if (!a11yEnabled || !canOpenYt) {
      return try {
        context.startActivity(if (canOpenYt) intent else fallbackIntent)
        ToolExecutionResult("search khol di, gaana khud chuno")
      } catch (e: Exception) {
        ToolExecutionResult("YouTube nahi khula: ${e.message}", isError = true)
      }
    }

    val clickedTitle =
      suspendCancellableCoroutine<String?> { cont ->
        JarvisAccessibilityService.armYouTubePlay { title ->
          if (cont.isActive) cont.resume(title)
        }
        try {
          context.startActivity(intent)
        } catch (e: Exception) {
          JarvisAccessibilityService.clearYouTubeArm()
          if (cont.isActive) cont.resume(null)
        }
        cont.invokeOnCancellation { JarvisAccessibilityService.clearYouTubeArm() }
      }

    return if (!clickedTitle.isNullOrBlank()) {
      ToolExecutionResult("chala diya: $clickedTitle")
    } else {
      ToolExecutionResult("search khol di, gaana khud chuno")
    }
  }

  private fun rememberFact(fact: String): ToolExecutionResult {
    val saved = memory.add(fact) ?: return ToolExecutionResult("yaad rakhne wali line khaali hai", isError = true)
    onMemoryChanged()
    return ToolExecutionResult("yaad rakh liya: ${saved.text}")
  }

  private fun forgetFact(about: String): ToolExecutionResult {
    val removed = memory.remove(about)
    onMemoryChanged()
    return if (removed.isNotEmpty()) {
      ToolExecutionResult("bhool gaya: ${removed.first().text}")
    } else {
      ToolExecutionResult("is baare me koi yaad nahi mili: $about", isError = true)
    }
  }

  private fun listMemories(): ToolExecutionResult {
    val items = memory.all()
    if (items.isEmpty()) {
      return ToolExecutionResult("abhi koi yaad save nahi hai")
    }
    return ToolExecutionResult(items.joinToString(" | ") { it.text })
  }

  private fun readScreen(): ToolExecutionResult {
    return when (val result = JarvisAccessibilityService.readCurrentScreen(context)) {
      is JarvisAccessibilityService.Companion.ScreenReadResult.Success ->
        ToolExecutionResult("Screen (${result.appLabel}) par likha hai:\n${result.text}")
      is JarvisAccessibilityService.Companion.ScreenReadResult.Error ->
        ToolExecutionResult(result.message, isError = true)
    }
  }

  private fun navigateGesture(rawAction: String): ToolExecutionResult {
    return when (val result = JarvisAccessibilityService.performNavigationOrGesture(context, rawAction)) {
      is JarvisAccessibilityService.Companion.NavActionResult.Success ->
        ToolExecutionResult(result.message)
      is JarvisAccessibilityService.Companion.NavActionResult.Error ->
        ToolExecutionResult(result.message, isError = true)
    }
  }

  private fun getNews(rawQuery: String, rawLang: String): ToolExecutionResult {
    val query = rawQuery.trim()
    val preferredEnglish = rawLang.trim().equals("en", ignoreCase = true)
    val primaryLang = if (preferredEnglish) "en" else "hi"
    val fallbackLang = if (preferredEnglish) "hi" else "en"

    var primaryError: String? = null
    val primaryItems =
      try {
        fetchNewsRss(query, primaryLang)
      } catch (e: Exception) {
        primaryError = e.message ?: "network error"
        AppLog.e(TAG, "Primary news fetch failed ($primaryLang, q='$query')", e)
        emptyList()
      }

    val combined = LinkedHashMap<String, NewsItem>()
    for (item in primaryItems) {
      combined.putIfAbsent(item.title.lowercase(Locale.ROOT), item)
    }

    // For small places, villages, or global topics, Hindi RSS can be sparse — try fallback language.
    if (combined.size < 3 && (query.isNotBlank() || combined.isEmpty())) {
      try {
        val fallbackItems = fetchNewsRss(query, fallbackLang)
        for (item in fallbackItems) {
          combined.putIfAbsent(item.title.lowercase(Locale.ROOT), item)
        }
      } catch (e: Exception) {
        AppLog.e(TAG, "Fallback news fetch failed ($fallbackLang, q='$query')", e)
        if (primaryError == null && combined.isEmpty()) {
          primaryError = e.message ?: "network error"
        }
      }
    }

    if (combined.isEmpty()) {
      return if (primaryError != null) {
        ToolExecutionResult(
          "news laane me network dikkat aayi ($primaryError), internet check karke dobara try karo",
          isError = true,
        )
      } else if (query.isNotBlank()) {
        ToolExecutionResult(
          "'$query' ki koi taaza khabar abhi nahi mili; aas-paas ke shehar ya state ka naam batao",
          isError = true,
        )
      } else {
        ToolExecutionResult("abhi koi taaza khabar nahi mili", isError = true)
      }
    }

    val nowMs = System.currentTimeMillis()
    val freshest =
      combined.values
        .sortedByDescending { it.publishedAtMs }
        .take(5)

    val header =
      if (query.isNotBlank()) "Taaza khabrein ($query):" else "Aaj ki taaza khabrein:"
    val lines =
      freshest.mapIndexed { idx, item ->
        val metaParts = mutableListOf<String>()
        if (item.source.isNotBlank()) metaParts.add(item.source)
        val age = formatNewsAge(item.publishedAtMs, nowMs)
        if (age.isNotBlank()) metaParts.add(age)
        val meta = if (metaParts.isNotEmpty()) " (${metaParts.joinToString(", ")})" else ""
        "${idx + 1}. ${item.title}$meta"
      }
    return ToolExecutionResult("$header\n${lines.joinToString("\n")}")
  }

  private fun fetchNewsRss(query: String, lang: String): List<NewsItem> {
    val url = buildNewsRssUrl(query, lang)
    val request =
      Request.Builder()
        .url(url)
        .header("User-Agent", "Mozilla/5.0 (Android; Mobile) JarvisNews/1.0")
        .get()
        .build()

    newsClient.newCall(request).execute().use { response ->
      if (!response.isSuccessful) {
        throw IllegalStateException("HTTP ${response.code}")
      }
      val xml = response.body?.string().orEmpty()
      if (xml.isBlank()) return emptyList()
      return parseNewsRss(xml, limit = 10)
    }
  }

  // === Improved WhatsApp Contact Matching (Prompt [7]) ===

  private data class ContactCandidate(
    val displayName: String,
    val rawNumber: String,
    val normalizedLast10: String,
    val isWhatsAppAccount: Boolean,
    val isMobile: Boolean,
  )

  private sealed interface ContactLookup {
    data class Found(val contact: ContactCandidate) : ContactLookup
    data class Multiple(val contacts: List<ContactCandidate>) : ContactLookup
    data class NotFound(val suggestions: List<String>) : ContactLookup
  }

  private fun lookupContact(queryRaw: String): ContactLookup {
    val query = queryRaw.trim()
    val rawEntries = mutableListOf<ContactCandidate>()

    val projection =
      arrayOf(
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        ContactsContract.CommonDataKinds.Phone.NUMBER,
        ContactsContract.CommonDataKinds.Phone.TYPE,
        ContactsContract.RawContacts.ACCOUNT_TYPE,
      )

    context.contentResolver
      .query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        projection,
        null,
        null,
        null,
      )
      ?.use { cursor ->
        val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
        val accIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)

        while (cursor.moveToNext()) {
          val displayName = cursor.getString(nameIdx)?.trim().orEmpty()
          val rawNum = cursor.getString(numIdx)?.trim().orEmpty()
          val digits = rawNum.filter { it.isDigit() }
          if (displayName.isEmpty() || digits.length < 7) continue
          val last10 = digits.takeLast(10)
          val phoneType = if (typeIdx >= 0) cursor.getInt(typeIdx) else 0
          val accountType = if (accIdx >= 0) cursor.getString(accIdx).orEmpty() else ""

          rawEntries.add(
            ContactCandidate(
              displayName = displayName,
              rawNumber = rawNum,
              normalizedLast10 = last10,
              isWhatsAppAccount = accountType.equals("com.whatsapp", ignoreCase = true),
              isMobile = phoneType == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
            )
          )
        }
      }

    if (rawEntries.isEmpty()) {
      return ContactLookup.NotFound(emptyList())
    }

    // 1. Deduplicate entries sharing the same normalized last-10-digit number
    val dedupedByNumber =
      rawEntries
        .groupBy { it.normalizedLast10 }
        .map { (_, group) ->
          group.sortedWith(
            compareByDescending<ContactCandidate> { it.isWhatsAppAccount }
              .thenByDescending { it.isMobile }
          ).first()
        }

    // Group per person name so a contact with multiple numbers picks WhatsApp > mobile
    val dedupedByPerson =
      dedupedByNumber
        .groupBy { it.displayName.lowercase(Locale.ROOT) }
        .map { (_, numbers) ->
          numbers.sortedWith(
            compareByDescending<ContactCandidate> { it.isWhatsAppAccount }
              .thenByDescending { it.isMobile }
          ).first()
        }

    // 2. Exact full-name match (case-insensitive) wins immediately
    val exactMatches = dedupedByPerson.filter { it.displayName.equals(query, ignoreCase = true) }
    if (exactMatches.size == 1) {
      return ContactLookup.Found(exactMatches.first())
    }

    // 3. Fuzzy / partial match
    val scored =
      dedupedByPerson
        .map { it to scoreNameMatch(query, it.displayName) }
        .sortedByDescending { it.second }

    val strongMatches = scored.filter { it.second >= 0.62f }
    if (strongMatches.isEmpty()) {
      return ContactLookup.NotFound(scored.take(3).map { it.first.displayName })
    }

    // If top match clearly beats second match, pick it directly
    val topScore = strongMatches.first().second
    val closeContenders = strongMatches.filter { topScore - it.second <= 0.12f }.map { it.first }
    return if (closeContenders.size == 1) {
      ContactLookup.Found(closeContenders.first())
    } else {
      ContactLookup.Multiple(closeContenders.take(5))
    }
  }

  private fun formatWhatsAppNumber(raw: String): String {
    val digits = raw.filter { it.isDigit() }
    return if (digits.length == 10) "91$digits" else digits
  }

  private fun scoreNameMatch(queryRaw: String, candidateRaw: String): Float {
    val q = queryRaw.trim().lowercase(Locale.ROOT)
    val c = candidateRaw.trim().lowercase(Locale.ROOT)
    if (q.isEmpty() || c.isEmpty()) return 0f
    if (q == c) return 1f
    if (c.startsWith(q)) return 0.9f
    val cWords = c.split(Regex("\\s+"))
    if (cWords.any { it == q }) return 0.85f
    if (c.contains(q)) return 0.78f
    if (q.contains(c) && c.length >= 3) return 0.72f
    val dist = levenshtein(q, c)
    val maxLen = maxOf(q.length, c.length).toFloat()
    val sim = 1f - (dist / maxLen)
    // Also compare against each individual word
    val bestWordSim =
      cWords.maxOfOrNull { word ->
        1f - (levenshtein(q, word) / maxOf(q.length, word.length).toFloat())
      } ?: 0f
    return maxOf(sim, bestWordSim * 0.92f)
  }

  private fun levenshtein(a: String, b: String): Int {
    val dp = Array(a.length + 1) { IntArray(b.length + 1) }
    for (i in 0..a.length) dp[i][0] = i
    for (j in 0..b.length) dp[0][j] = j
    for (i in 1..a.length) {
      for (j in 1..b.length) {
        val cost = if (a[i - 1] == b[j - 1]) 0 else 1
        dp[i][j] = min(min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost)
      }
    }
    return dp[a.length][b.length]
  }

  internal data class NewsItem(
    val title: String,
    val source: String,
    val publishedAtMs: Long,
  )

  companion object {
    private const val TAG = "DeviceTools"
    private const val MAX_NEWS_TITLE_LEN = 180
    private val TELEGRAM_USERNAME_REGEX = Regex("^[A-Za-z0-9_]{3,32}$")

    private val newsClient: OkHttpClient by lazy {
      OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    }

    internal fun buildNewsRssUrl(query: String, lang: String): String {
      val isEnglish = lang.equals("en", ignoreCase = true)
      val localeParams =
        if (isEnglish) "hl=en-IN&gl=IN&ceid=IN:en" else "hl=hi&gl=IN&ceid=IN:hi"
      return if (query.isBlank()) {
        "https://news.google.com/rss?$localeParams"
      } else {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        "https://news.google.com/rss/search?q=$encoded&$localeParams"
      }
    }

    internal fun parseNewsRss(xml: String, limit: Int = 5): List<NewsItem> {
      val items = mutableListOf<NewsItem>()
      val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
      val parser = factory.newPullParser()
      parser.setInput(StringReader(xml))

      var inItem = false
      var currentTag = ""
      var title = ""
      var source = ""
      var pubDate = ""

      var eventType = parser.eventType
      while (eventType != XmlPullParser.END_DOCUMENT && items.size < limit) {
        when (eventType) {
          XmlPullParser.START_TAG -> {
            val tag = parser.name?.lowercase(Locale.ROOT).orEmpty()
            if (tag == "item") {
              inItem = true
              title = ""
              source = ""
              pubDate = ""
            } else if (inItem) {
              currentTag = tag
            }
          }
          XmlPullParser.TEXT -> {
            if (inItem && currentTag.isNotEmpty()) {
              when (currentTag) {
                "title" -> title += parser.text.orEmpty()
                "source" -> source += parser.text.orEmpty()
                "pubdate" -> pubDate += parser.text.orEmpty()
              }
            }
          }
          XmlPullParser.END_TAG -> {
            val tag = parser.name?.lowercase(Locale.ROOT).orEmpty()
            if (tag == "item" && inItem) {
              val cleanSource = source.trim()
              var cleanTitle =
                title
                  .replace(Regex("<[^>]*>"), " ")
                  .replace(Regex("\\s+"), " ")
                  .trim()
              if (cleanSource.isNotEmpty()) {
                val suffix = " - $cleanSource"
                if (cleanTitle.endsWith(suffix, ignoreCase = true)) {
                  cleanTitle = cleanTitle.dropLast(suffix.length).trim()
                }
              }
              if (cleanTitle.isNotEmpty()) {
                if (cleanTitle.length > MAX_NEWS_TITLE_LEN) {
                  cleanTitle = cleanTitle.take(MAX_NEWS_TITLE_LEN).trimEnd() + "..."
                }
                items.add(
                  NewsItem(
                    title = cleanTitle,
                    source = cleanSource,
                    publishedAtMs = parseRssDate(pubDate.trim()),
                  )
                )
              }
              inItem = false
              currentTag = ""
            } else if (tag == currentTag) {
              currentTag = ""
            }
          }
        }
        eventType = parser.next()
      }
      return items
    }

    private fun parseRssDate(raw: String): Long {
      if (raw.isBlank()) return 0L
      val patterns =
        listOf(
          "EEE, dd MMM yyyy HH:mm:ss z",
          "EEE, dd MMM yyyy HH:mm:ss Z",
          "EEE, d MMM yyyy HH:mm:ss z",
        )
      for (pattern in patterns) {
        try {
          val sdf = SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
          }
          val parsed = sdf.parse(raw)
          if (parsed != null) return parsed.time
        } catch (_: Exception) {
          // Try next RFC-822 variant
        }
      }
      return 0L
    }

    private fun formatNewsAge(publishedAtMs: Long, nowMs: Long): String {
      if (publishedAtMs <= 0L) return ""
      val diffMin = ((nowMs - publishedAtMs) / 60_000L).coerceAtLeast(0L)
      return when {
        diffMin < 1L -> "abhi"
        diffMin < 60L -> "${diffMin}m pehle"
        diffMin < 24L * 60L -> "${diffMin / 60L}h pehle"
        else -> SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date(publishedAtMs))
      }
    }
  }
}
