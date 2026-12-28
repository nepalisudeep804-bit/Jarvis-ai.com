package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Foreground microphone service providing hands-free Wake Up Mode ("Wake up Jarvis" / "Jarvis")
 * via Android's built-in SpeechRecognizer. Automatically pauses while LiveSession holds the mic.
 */
class WakeWordService : Service() {
  private val handler = Handler(Looper.getMainLooper())
  private var speechRecognizer: SpeechRecognizer? = null
  private var isListening = false
  private var destroyed = false
  private var lastWakeTimeMs = 0L

  private val restartRunnable = Runnable {
    if (!destroyed && !pausedForSession && Prefs(this).wakeWordEnabled) {
      startListening()
    }
  }

  override fun onCreate() {
    super.onCreate()
    instance = this
    createNotificationChannels()
    startInForeground()
    AppLog.i(TAG, "WakeWordService started")
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        Prefs(this).wakeWordEnabled = false
        stopSelf()
        return START_NOT_STICKY
      }
      ACTION_PAUSE -> {
        pausedForSession = true
        releaseForLiveSession()
        return START_STICKY
      }
      ACTION_RESUME -> {
        pausedForSession = false
        scheduleRestart(450L)
        return START_STICKY
      }
    }
    if (!Prefs(this).wakeWordEnabled) {
      stopSelf()
      return START_NOT_STICKY
    }
    if (!pausedForSession) {
      scheduleRestart(250L)
    }
    return START_STICKY
  }

  override fun onDestroy() {
    destroyed = true
    handler.removeCallbacksAndMessages(null)
    destroyRecognizer()
    instance = null
    AppLog.i(TAG, "WakeWordService stopped")
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun startInForeground() {
    val openIntent =
      Intent(this, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    val openPending =
      PendingIntent.getActivity(
        this,
        101,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val stopIntent = Intent(this, WakeWordService::class.java).apply { action = ACTION_STOP }
    val stopPending =
      PendingIntent.getService(
        this,
        102,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val assistantName = Prefs(this).assistantName
    val notification: Notification =
      NotificationCompat.Builder(this, CHANNEL_FOREGROUND)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle("$assistantName Wake Up Mode ON")
        .setContentText("'Wake up $assistantName' ya '$assistantName' bolo")
        .setOngoing(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setContentIntent(openPending)
        .addAction(0, "Band karo", stopPending)
        .build()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun startListening() {
    if (destroyed || pausedForSession || isListening) return
    if (!SpeechRecognizer.isRecognitionAvailable(this)) {
      AppLog.w(TAG, "SpeechRecognizer unavailable on this device")
      return
    }
    try {
      if (speechRecognizer == null) {
        speechRecognizer =
          SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(listener)
          }
      }
      val intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
          putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
          putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
          putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
          putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
          putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
      isListening = true
      speechRecognizer?.startListening(intent)
    } catch (e: Exception) {
      isListening = false
      AppLog.w(TAG, "Wake listener start error: ${e.message}")
      destroyRecognizer()
      scheduleRestart(1500L)
    }
  }

  private fun stopListening() {
    handler.removeCallbacks(restartRunnable)
    isListening = false
    try {
      speechRecognizer?.cancel()
    } catch (_: Exception) {}
  }

  private fun releaseForLiveSession() {
    handler.removeCallbacks(restartRunnable)
    isListening = false
    try {
      speechRecognizer?.cancel()
    } catch (_: Exception) {}
    destroyRecognizer()
    AppLog.i(TAG, "WakeWordService released mic for live session")
  }

  private fun destroyRecognizer() {
    isListening = false
    try {
      speechRecognizer?.destroy()
    } catch (_: Exception) {}
    speechRecognizer = null
  }

  private fun scheduleRestart(delayMs: Long) {
    handler.removeCallbacks(restartRunnable)
    handler.postDelayed(restartRunnable, delayMs)
  }

  private val listener =
    object : RecognitionListener {
      override fun onReadyForSpeech(params: Bundle?) {}
      override fun onBeginningOfSpeech() {}
      override fun onRmsChanged(rmsdB: Float) {}
      override fun onBufferReceived(buffer: ByteArray?) {}
      override fun onEndOfSpeech() {
        isListening = false
      }

      override fun onError(error: Int) {
        isListening = false
        if (destroyed || pausedForSession) return
        val delay =
          when (error) {
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1500L
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> 5000L
            SpeechRecognizer.ERROR_AUDIO -> 1800L
            else -> 600L
          }
        if (error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_CLIENT) {
          destroyRecognizer()
        }
        scheduleRestart(delay)
      }

      override fun onResults(results: Bundle?) {
        isListening = false
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        if (checkForWakePhrase(matches)) return
        scheduleRestart(400L)
      }

      override fun onPartialResults(partialResults: Bundle?) {
        val matches =
          partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        checkForWakePhrase(matches)
      }

      override fun onEvent(eventType: Int, params: Bundle?) {}
    }

  private fun checkForWakePhrase(matches: List<String>): Boolean {
    if (pausedForSession || matches.isEmpty()) return false
    val now = System.currentTimeMillis()
    if (now - lastWakeTimeMs < WAKE_COOLDOWN_MS) return false

    val assistantName = Prefs(this).assistantName.trim().lowercase(Locale.ROOT)
    val hit =
      matches.any { raw ->
        val norm = raw.lowercase(Locale.ROOT)
        norm.contains(assistantName) ||
          norm.contains("jarvis") ||
          norm.contains("jarvish") ||
          norm.contains("jarves") ||
          norm.contains("charvis") ||
          raw.contains("जार्विस") ||
          raw.contains("जर्विस")
      }

    if (hit) {
      lastWakeTimeMs = now
      AppLog.i(TAG, "Wake phrase detected!")
      pausedForSession = true
      stopListening()
      destroyRecognizer()
      triggerWakeLaunch()
      return true
    }
    return false
  }

  private fun triggerWakeLaunch() {
    val wakeIntent =
      Intent(this, MainActivity::class.java).apply {
        action = ACTION_WAKE_TRIGGER
        putExtra(EXTRA_WAKE_TRIGGER, true)
        addFlags(
          Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
        )
      }

    try {
      startActivity(wakeIntent)
    } catch (e: Exception) {
      AppLog.w(TAG, "Direct wake activity launch blocked: ${e.message}")
    }

    // Full-screen/tap fallback notification for Android 10–15 background launch restrictions
    val pending =
      PendingIntent.getActivity(
        this,
        103,
        wakeIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val assistantName = Prefs(this).assistantName
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val wakeNotif =
      NotificationCompat.Builder(this, CHANNEL_WAKE)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle("$assistantName jag gaya!")
        .setContentText("Baat shuru karne ke liye tap karo")
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setAutoCancel(true)
        .setContentIntent(pending)
        .setFullScreenIntent(pending, true)
        .build()
    nm.notify(WAKE_NOTIFICATION_ID, wakeNotif)
  }

  private fun createNotificationChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      nm.createNotificationChannel(
        NotificationChannel(
          CHANNEL_FOREGROUND,
          "Wake Up Listening",
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = "Shows when Jarvis Wake Up Mode is listening in the background."
          setShowBadge(false)
        },
      )
      nm.createNotificationChannel(
        NotificationChannel(
          CHANNEL_WAKE,
          "Wake Up Alerts",
          NotificationManager.IMPORTANCE_HIGH,
        ).apply {
          description = "Opens Jarvis immediately when wake phrase is heard."
        },
      )
    }
  }

  companion object {
    private const val TAG = "WakeWordService"
    private const val CHANNEL_FOREGROUND = "jarvis_wake_fg"
    private const val CHANNEL_WAKE = "jarvis_wake_alert"
    private const val NOTIFICATION_ID = 7001
    private const val WAKE_NOTIFICATION_ID = 7002
    private const val WAKE_COOLDOWN_MS = 4000L

    const val ACTION_STOP = "com.example.ACTION_WAKE_STOP"
    const val ACTION_PAUSE = "com.example.ACTION_WAKE_PAUSE"
    const val ACTION_RESUME = "com.example.ACTION_WAKE_RESUME"
    const val ACTION_WAKE_TRIGGER = "com.example.ACTION_WAKE_TRIGGER"
    const val EXTRA_WAKE_TRIGGER = "extra_wake_trigger"

    @Volatile private var instance: WakeWordService? = null
    @Volatile private var pausedForSession = false

    fun isRunning(): Boolean = instance != null

    fun start(context: Context) {
      pausedForSession = false
      val intent = Intent(context.applicationContext, WakeWordService::class.java)
      ContextCompat.startForegroundService(context.applicationContext, intent)
    }

    fun stop(context: Context) {
      pausedForSession = false
      context.applicationContext.stopService(
        Intent(context.applicationContext, WakeWordService::class.java),
      )
    }

    fun setPausedForLiveSession(context: Context, paused: Boolean) {
      if (!Prefs(context).wakeWordEnabled) return
      val svc = instance
      if (paused) {
        pausedForSession = true
        if (svc != null) {
          if (Looper.myLooper() == Looper.getMainLooper()) {
            svc.releaseForLiveSession()
          } else {
            svc.handler.post { svc.releaseForLiveSession() }
          }
        }
        return
      }
      if (!pausedForSession && svc != null) return
      pausedForSession = false
      if (svc != null) {
        val intent =
          Intent(context.applicationContext, WakeWordService::class.java).apply {
            action = ACTION_RESUME
          }
        context.applicationContext.startService(intent)
      } else {
        start(context)
      }
    }
  }
}
