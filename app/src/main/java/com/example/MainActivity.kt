package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.JarvisTheme
import com.example.ui.theme.MyApplicationTheme

private enum class AppRoute {
  MAIN,
  SETTINGS,
  MEMORIES,
  LOGS,
}

class MainActivity : ComponentActivity() {
  private val viewModel: JarvisViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.light(
        android.graphics.Color.TRANSPARENT,
        android.graphics.Color.TRANSPARENT,
      ),
      navigationBarStyle = SystemBarStyle.light(
        JarvisTheme.ClayBgBottom.toArgb(),
        JarvisTheme.ClayBgBottom.toArgb(),
      ),
    )

    setContent {
      var currentRoute by remember { mutableStateOf(AppRoute.MAIN) }
      val isDarkHudScreen = currentRoute != AppRoute.MAIN

      // Update status/navigation bar icon brightness smoothly between Clay light & HUD dark screens
      LaunchedEffect(isDarkHudScreen) {
        if (isDarkHudScreen) {
          enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(JarvisTheme.HudBg.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(JarvisTheme.HudBg.toArgb()),
          )
        } else {
          enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
              android.graphics.Color.TRANSPARENT,
              android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.light(
              JarvisTheme.ClayBgBottom.toArgb(),
              JarvisTheme.ClayBgBottom.toArgb(),
            ),
          )
        }
      }

      val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
      val chatItems by viewModel.chatItems.collectAsStateWithLifecycle()
      val isMuted by viewModel.isMuted.collectAsStateWithLifecycle()
      val micLevel by viewModel.micLevel.collectAsStateWithLifecycle()
      val speakerLevel by viewModel.speakerLevel.collectAsStateWithLifecycle()
      val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
      val settingsState by viewModel.settingsState.collectAsStateWithLifecycle()
      val logs by AppLog.entries.collectAsStateWithLifecycle()
      val contactsEvent by viewModel.requestContactsEvent.collectAsStateWithLifecycle()
      val locationEvent by viewModel.requestLocationEvent.collectAsStateWithLifecycle()
      val showBellBadge by viewModel.showBellBadge.collectAsStateWithLifecycle()
      val remoteUpdateState by viewModel.remoteUpdateState.collectAsStateWithLifecycle()
      val updateInfo by viewModel.updateInfo.collectAsStateWithLifecycle()

      val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          if (granted) {
            viewModel.toggleSession()
          }
        }

      val contactsPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
          AppLog.i("MainActivity", "Contacts permission dialog completed")
        }

      val locationPermissionLauncher =
        rememberLauncherForActivityResult(
          ActivityResultContracts.RequestMultiplePermissions(),
        ) { _ ->
          AppLog.i("MainActivity", "Location permission dialog completed")
        }

      val wakePermissionsLauncher =
        rememberLauncherForActivityResult(
          ActivityResultContracts.RequestMultiplePermissions(),
        ) { grants ->
          val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true
          if (micGranted) {
            viewModel.setWakeWordEnabled(true)
          }
        }

      LaunchedEffect(Unit) {
        if (viewModel.prefs.wakeWordEnabled && !WakeWordService.isRunning()) {
          val hasMic =
            ContextCompat.checkSelfPermission(
              this@MainActivity,
              Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
          if (hasMic) {
            WakeWordService.start(this@MainActivity)
          }
        }
        handleWakeIntent(intent)
      }

      LaunchedEffect(contactsEvent) {
        if (contactsEvent > 0) {
          contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
      }

      LaunchedEffect(locationEvent) {
        if (locationEvent > 0) {
          locationPermissionLauncher.launch(
            arrayOf(
              Manifest.permission.ACCESS_FINE_LOCATION,
              Manifest.permission.ACCESS_COARSE_LOCATION,
            )
          )
        }
      }

      MyApplicationTheme(darkTheme = isDarkHudScreen) {
        when (currentRoute) {
          AppRoute.MAIN -> {
            MainScreen(
              assistantName = settingsState.currentDisplayName,
              sessionState = sessionState,
              chatItems = chatItems,
              isMuted = isMuted,
              micLevel = micLevel,
              speakerLevel = speakerLevel,
              statusBanner = statusBanner,
              onOpenSettings = {
                viewModel.refreshAccessibilityStatus()
                viewModel.refreshMemories()
                currentRoute = AppRoute.SETTINGS
              },
              onToggleMute = { viewModel.toggleMute() },
              onToggleSession = {
                val active =
                  sessionState != SessionState.OFFLINE && sessionState != SessionState.ERROR
                if (active) {
                  viewModel.stopSession()
                } else {
                  val hasMic =
                    ContextCompat.checkSelfPermission(
                      this@MainActivity,
                      Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                  if (hasMic) {
                    viewModel.startSession()
                  } else {
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                  }
                }
              },
              onClearChat = { viewModel.clearChat() },
              onDismissBanner = { viewModel.dismissBanner() },
              onSendTextMessage = { viewModel.sendTextMessage(it) },
              activeCharacter = settingsState.activeCharacter,
              jarvisName = settingsState.assistantName,
              sonicName = settingsState.sonicName,
              onSwitchCharacter = { viewModel.switchCharacter(it) },
              hasUnreadUpdate = showBellBadge,
              updateInfo = updateInfo,
              onMarkUpdateRead = { viewModel.markUpdateNotificationRead() },
              remoteUpdateState = remoteUpdateState,
              onCheckForUpdates = { viewModel.checkForRemoteUpdates(manual = true) },
              onStartUpdateDownload = { viewModel.startUpdateDownload() },
              onCancelUpdateDownload = { viewModel.cancelUpdateDownload() },
              onUpdateLater = { viewModel.snoozeRemoteUpdate() },
              onInstallUpdate = { viewModel.installDownloadedUpdate() },
            )
          }

          AppRoute.SETTINGS -> {
            BackHandler { currentRoute = AppRoute.MAIN }
            SettingsScreen(
              state = settingsState,
              onBack = { currentRoute = AppRoute.MAIN },
              onSaveName = { viewModel.saveCurrentAssistantName(it) },
              onSelectVoice = { viewModel.saveVoiceName(it) },
              onSaveApiKey = { viewModel.saveApiKey(it) },
              onOpenMemories = {
                viewModel.refreshMemories()
                currentRoute = AppRoute.MEMORIES
              },
              onOpenAccessibilitySettings = {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
              },
              onOpenLogs = { currentRoute = AppRoute.LOGS },
              onSaveSonicName = { viewModel.saveSonicName(it) },
              onSelectSonicVoice = { viewModel.saveSonicVoiceName(it) },
              onSaveUserName = { viewModel.saveUserName(it) },
              onToggleWakeWord = { enable ->
                if (!enable) {
                  viewModel.setWakeWordEnabled(false)
                } else {
                  val needed = mutableListOf<String>()
                  if (
                    ContextCompat.checkSelfPermission(
                      this@MainActivity,
                      Manifest.permission.RECORD_AUDIO,
                    ) != PackageManager.PERMISSION_GRANTED
                  ) {
                    needed.add(Manifest.permission.RECORD_AUDIO)
                  }
                  if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                      ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS,
                      ) != PackageManager.PERMISSION_GRANTED
                  ) {
                    needed.add(Manifest.permission.POST_NOTIFICATIONS)
                  }
                  if (needed.isEmpty()) {
                    viewModel.setWakeWordEnabled(true)
                  } else {
                    wakePermissionsLauncher.launch(needed.toTypedArray())
                  }
                }
              },
            )
          }

          AppRoute.MEMORIES -> {
            BackHandler { currentRoute = AppRoute.SETTINGS }
            MemoriesScreen(
              memories = settingsState.memories,
              onBack = { currentRoute = AppRoute.SETTINGS },
              onDelete = { viewModel.deleteMemory(it) },
            )
          }

          AppRoute.LOGS -> {
            BackHandler { currentRoute = AppRoute.SETTINGS }
            LogsScreen(
              logs = logs,
              onBack = { currentRoute = AppRoute.SETTINGS },
              onClear = { AppLog.clear() },
            )
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleWakeIntent(intent)
  }

  private fun handleWakeIntent(intent: Intent?) {
    if (intent?.getBooleanExtra(WakeWordService.EXTRA_WAKE_TRIGGER, false) == true) {
      intent.removeExtra(WakeWordService.EXTRA_WAKE_TRIGGER)
      val hasMic =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
          PackageManager.PERMISSION_GRANTED
      if (hasMic) {
        val current = viewModel.sessionState.value
        if (current == SessionState.OFFLINE || current == SessionState.ERROR) {
          viewModel.startSession()
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    viewModel.refreshAccessibilityStatus()
    viewModel.refreshInstallPermissionState()
  }
}
