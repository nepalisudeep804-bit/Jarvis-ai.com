package com.example

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class ToolChipStatus {
  RUNNING,
  SUCCESS,
  ERROR,
}

sealed class ChatItem(open val id: Long) {
  data class UserMessage(override val id: Long, val text: String) : ChatItem(id)
  data class AssistantMessage(override val id: Long, val text: String) : ChatItem(id)
  data class ToolChip(
    override val id: Long,
    val toolName: String,
    val resultText: String,
    val status: ToolChipStatus,
  ) : ChatItem(id)
}

data class SettingsUiState(
  val assistantName: String = Prefs.DEFAULT_NAME,
  val voiceName: String = Prefs.DEFAULT_VOICE,
  val apiKey: String = "",
  val memories: List<MemoryEntry> = emptyList(),
  val isAccessibilityEnabled: Boolean = false,
  val wakeWordEnabled: Boolean = false,
  val activeCharacter: AssistantCharacter = AssistantCharacter.JARVIS,
  val sonicName: String = Prefs.DEFAULT_SONIC_NAME,
  val sonicVoiceName: String = Prefs.DEFAULT_SONIC_VOICE,
  val rockyName: String = Prefs.DEFAULT_ROCKY_NAME,
  val rockyVoiceName: String = Prefs.DEFAULT_ROCKY_VOICE,
  val userName: String = "",
) {
  val currentDisplayName: String
    get() =
      when (activeCharacter) {
        AssistantCharacter.SONIC -> sonicName
        AssistantCharacter.ROCKY -> rockyName
        AssistantCharacter.JARVIS -> assistantName
      }
}

class JarvisViewModel(application: Application) : AndroidViewModel(application) {
  val prefs = Prefs(application)
  val memory = Memory(application)
  private val audioIO = AudioIO(application)

  private val idGen = AtomicLong(1L)
  private var activeUserBubbleId: Long? = null
  private var activeAssistantBubbleId: Long? = null
  @Volatile private var pendingTextMessage: String? = null
  @Volatile private var lastActivityMs: Long = 0L
  private var idleCheckJob: Job? = null

  private val _sessionState = MutableStateFlow(SessionState.OFFLINE)
  val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

  private val _chatItems = MutableStateFlow<List<ChatItem>>(emptyList())
  val chatItems: StateFlow<List<ChatItem>> = _chatItems.asStateFlow()

  private val _isMuted = MutableStateFlow(false)
  val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

  private val _statusBanner = MutableStateFlow<String?>(null)
  val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

  private val _settingsState = MutableStateFlow(loadSettingsSnapshot())
  val settingsState: StateFlow<SettingsUiState> = _settingsState.asStateFlow()

  val micLevel: StateFlow<Float> = audioIO.micLevel
  val speakerLevel: StateFlow<Float> = audioIO.speakerLevel

  private val _requestContactsEvent = MutableStateFlow(0)
  val requestContactsEvent: StateFlow<Int> = _requestContactsEvent.asStateFlow()

  private val _requestLocationEvent = MutableStateFlow(0)
  val requestLocationEvent: StateFlow<Int> = _requestLocationEvent.asStateFlow()

  private val _hasUnreadUpdate = MutableStateFlow(false)
  val hasUnreadUpdate: StateFlow<Boolean> = _hasUnreadUpdate.asStateFlow()

  private val _remoteUpdateState =
    MutableStateFlow<GitHubUpdater.RemoteUpdateState>(GitHubUpdater.RemoteUpdateState.Idle)
  val remoteUpdateState: StateFlow<GitHubUpdater.RemoteUpdateState> =
    _remoteUpdateState.asStateFlow()

  private val _showBellBadge = MutableStateFlow(false)
  val showBellBadge: StateFlow<Boolean> = _showBellBadge.asStateFlow()

  private val _updateInfo = MutableStateFlow(AppUpdateTracker.getUpdateInfo(application))
  val updateInfo: StateFlow<AppUpdateTracker.UpdateInfo> = _updateInfo.asStateFlow()

  private var updateCheckJob: Job? = null
  private var updateDownloadJob: Job? = null

  init {
    AppUpdateTracker.checkAndNotifyOnLaunch(application)
    _hasUnreadUpdate.value = AppUpdateTracker.hasUnreadUpdate(application)
    _updateInfo.value = AppUpdateTracker.getUpdateInfo(application)
    recomputeBellBadge()
    checkForRemoteUpdates(manual = false)
  }

  private val deviceTools =
    DeviceTools(
      context = application,
      memory = memory,
      onMemoryChanged = { refreshMemories() },
      onRequestContactsPermission = { _requestContactsEvent.update { it + 1 } },
      onRequestLocationPermission = { _requestLocationEvent.update { it + 1 } },
    )

  private val liveSession =
    LiveSession(
      onStateChanged = { state ->
        _sessionState.value = state
        val app = getApplication<Application>()
        if (state == SessionState.LISTENING) {
          markActivity()
          startIdleWatchdog()
          WakeWordService.setPausedForLiveSession(app, true)
          val pending = pendingTextMessage
          if (!pending.isNullOrBlank()) {
            pendingTextMessage = null
            flushPendingText(pending)
          }
        } else if (state == SessionState.THINKING || state == SessionState.SPEAKING) {
          markActivity()
        } else if (state == SessionState.OFFLINE || state == SessionState.ERROR) {
          cancelIdleWatchdog()
          audioIO.stop()
          activeUserBubbleId = null
          activeAssistantBubbleId = null
          if (state == SessionState.ERROR) {
            pendingTextMessage = null
          }
          WakeWordService.setPausedForLiveSession(app, false)
        }
      },
      onAudioChunk = { pcm24k ->
        markActivity()
        audioIO.playSpeakerChunk(pcm24k)
      },
      onInterrupted = {
        markActivity()
        audioIO.flushSpeaker()
        activeAssistantBubbleId = null
      },
      onUserTranscript = { text, isFinal ->
        markActivity()
        if (text.isNotBlank()) upsertUserMessage(text, isFinal)
      },
      onAssistantTranscript = { text, isFinal ->
        markActivity()
        if (text.isNotBlank()) upsertAssistantMessage(text, isFinal)
      },
      onToolCall = { req, respond ->
        markActivity()
        handleToolCall(req, respond)
      },
      onError = { message ->
        _statusBanner.value = message
      },
    )

  fun toggleSession() {
    val current = _sessionState.value
    if (current == SessionState.OFFLINE || current == SessionState.ERROR) {
      startSession()
    } else {
      stopSession()
    }
  }

  fun startSession(allowWithoutMic: Boolean = false) {
    val key = prefs.apiKey
    if (key.isBlank()) {
      _sessionState.value = SessionState.ERROR
      _statusBanner.value = "Settings me apni Gemini API key daalo."
      pendingTextMessage = null
      return
    }
    _statusBanner.value = null
    markActivity()
    // Release Wake Up Mode microphone BEFORE opening AudioRecord to avoid silent mic contention.
    WakeWordService.setPausedForLiveSession(getApplication(), true)
    val audioStarted =
      audioIO.start(
        onMicChunk = { micChunk ->
          markActivity()
          liveSession.sendAudioChunk(micChunk)
        },
        onSpeechEnded = {
          liveSession.sendAudioStreamEnd()
        },
      )
    if (!audioStarted) {
      if (allowWithoutMic) {
        _statusBanner.value = "Mic band hai — sirf text mode me connect ho raha hai."
      } else {
        WakeWordService.setPausedForLiveSession(getApplication(), false)
        _sessionState.value = SessionState.ERROR
        _statusBanner.value = "Mic start nahi hua. Audio permission check karo."
        return
      }
    } else {
      audioIO.setMuted(_isMuted.value)
    }
    val memoryPrompt = memory.formattedForPrompt()
    val character = prefs.activeCharacter
    liveSession.connect(
      apiKey = key,
      assistantName = prefs.currentAssistantName(),
      voiceName = prefs.currentVoiceName(),
      memoryPrompt = memoryPrompt,
      character = character,
      userName = prefs.userName,
      jarvisName = prefs.assistantName,
      sonicName = prefs.sonicName,
      rockyName = prefs.rockyName,
      appVersionLine = AppUpdateTracker.promptLine(getApplication()),
    )
  }

  fun stopSession() {
    cancelIdleWatchdog()
    liveSession.disconnect()
    audioIO.stop()
    activeUserBubbleId = null
    activeAssistantBubbleId = null
    _sessionState.value = SessionState.OFFLINE
  }

  private fun markActivity() {
    lastActivityMs = System.currentTimeMillis()
  }

  private fun startIdleWatchdog() {
    cancelIdleWatchdog()
    idleCheckJob =
      viewModelScope.launch {
        while (true) {
          delay(2_000L)
          val state = _sessionState.value
          if (state == SessionState.OFFLINE || state == SessionState.ERROR) {
            break
          }
          if (state == SessionState.LISTENING) {
            val idleMs = System.currentTimeMillis() - lastActivityMs
            if (idleMs >= IDLE_AUTO_STOP_MS) {
              AppLog.i("JarvisVM", "Auto-stopping idle session after ${idleMs / 1000}s to save quota")
              stopSession()
              _statusBanner.value = "30 second khamoshi — quota bachane ke liye session band kar diya."
              break
            }
          }
        }
      }
  }

  private fun cancelIdleWatchdog() {
    idleCheckJob?.cancel()
    idleCheckJob = null
  }

  fun toggleMute() {
    val next = !_isMuted.value
    _isMuted.value = next
    audioIO.setMuted(next)
  }

  fun clearChat() {
    _chatItems.value = emptyList()
    activeUserBubbleId = null
    activeAssistantBubbleId = null
  }

  fun sendTextMessage(rawText: String) {
    val clean = rawText.trim()
    if (clean.isEmpty()) return
    markActivity()

    activeUserBubbleId = null
    activeAssistantBubbleId = null
    _chatItems.update { items -> items + ChatItem.UserMessage(idGen.getAndIncrement(), clean) }

    val current = _sessionState.value
    if (current == SessionState.OFFLINE || current == SessionState.ERROR) {
      if (prefs.apiKey.isBlank()) {
        _statusBanner.value = "Settings me apni Gemini API key daalo."
        return
      }
      pendingTextMessage = clean
      startSession(allowWithoutMic = true)
    } else if (current == SessionState.CONNECTING) {
      pendingTextMessage = clean
    } else {
      val sent = liveSession.sendTextMessage(clean)
      if (!sent) {
        pendingTextMessage = clean
        startSession(allowWithoutMic = true)
      }
    }
  }

  private fun flushPendingText(text: String) {
    liveSession.sendTextMessage(text)
  }

  fun dismissBanner() {
    _statusBanner.value = null
  }

  fun markUpdateNotificationRead() {
    AppUpdateTracker.markUpdateRead(getApplication())
    _hasUnreadUpdate.value = false
    recomputeBellBadge()
  }

  fun checkForRemoteUpdates(manual: Boolean = true) {
    if (updateDownloadJob?.isActive == true) return
    if (updateCheckJob?.isActive == true) return
    if (manual) {
      _remoteUpdateState.value = GitHubUpdater.RemoteUpdateState.Checking
    }
    updateCheckJob =
      viewModelScope.launch(Dispatchers.IO) {
        val result = GitHubUpdater.checkLatestRelease(getApplication())
        // Don't overwrite silent auto-check errors with intrusive banners if offline
        if (!manual && result is GitHubUpdater.RemoteUpdateState.Error) {
          AppLog.w("GitHubUpdater", "Silent auto-check skipped: ${result.message}")
          _remoteUpdateState.value = GitHubUpdater.RemoteUpdateState.Idle
        } else {
          _remoteUpdateState.value = result
        }
        recomputeBellBadge()
      }
  }

  fun startUpdateDownload() {
    val release =
      when (val state = _remoteUpdateState.value) {
        is GitHubUpdater.RemoteUpdateState.Available -> state.release
        is GitHubUpdater.RemoteUpdateState.Error -> state.release
        else -> null
      } ?: return

    if (updateDownloadJob?.isActive == true) return
    _remoteUpdateState.value =
      GitHubUpdater.RemoteUpdateState.Downloading(
        release = release,
        downloadedBytes = 0L,
        totalBytes = release.expectedSizeBytes,
        percent = 0,
      )
    recomputeBellBadge()

    updateDownloadJob =
      viewModelScope.launch(Dispatchers.IO) {
        val app = getApplication<Application>()
        val result =
          GitHubUpdater.downloadAndVerifyApk(
            context = app,
            release = release,
            onProgress = { downloaded, total, pct ->
              _remoteUpdateState.value =
                GitHubUpdater.RemoteUpdateState.Downloading(
                  release = release,
                  downloadedBytes = downloaded,
                  totalBytes = total,
                  percent = pct,
                )
            },
            onVerifying = {
              _remoteUpdateState.value = GitHubUpdater.RemoteUpdateState.Verifying(release)
            },
          )
        _remoteUpdateState.value = result
        recomputeBellBadge()
        if (result is GitHubUpdater.RemoteUpdateState.ReadyToInstall && !result.needsInstallPermission) {
          GitHubUpdater.launchInstaller(app, result.apkFile)
        }
      }
  }

  fun cancelUpdateDownload() {
    GitHubUpdater.cancelDownload()
    updateDownloadJob?.cancel()
    updateDownloadJob = null
    val current = _remoteUpdateState.value
    if (current is GitHubUpdater.RemoteUpdateState.Downloading) {
      _remoteUpdateState.value =
        GitHubUpdater.RemoteUpdateState.Available(
          release = current.release,
          snoozed = GitHubUpdater.isReleaseSnoozed(getApplication(), current.release.tagName),
        )
    }
    recomputeBellBadge()
  }

  fun snoozeRemoteUpdate() {
    val current = _remoteUpdateState.value
    val app = getApplication<Application>()
    when (current) {
      is GitHubUpdater.RemoteUpdateState.Available -> {
        GitHubUpdater.snoozeRelease(app, current.release.tagName)
        _remoteUpdateState.value = current.copy(snoozed = true)
      }
      is GitHubUpdater.RemoteUpdateState.ReadyToInstall -> {
        GitHubUpdater.snoozeRelease(app, current.release.tagName)
      }
      else -> Unit
    }
    recomputeBellBadge()
  }

  fun installDownloadedUpdate() {
    val current = _remoteUpdateState.value as? GitHubUpdater.RemoteUpdateState.ReadyToInstall ?: return
    val app = getApplication<Application>()
    when (val launch = GitHubUpdater.launchInstaller(app, current.apkFile)) {
      GitHubUpdater.InstallLaunchResult.Launched -> {
        _remoteUpdateState.value = current.copy(needsInstallPermission = false)
      }
      GitHubUpdater.InstallLaunchResult.NeedsPermission -> {
        _remoteUpdateState.value = current.copy(needsInstallPermission = true)
      }
      is GitHubUpdater.InstallLaunchResult.Failed -> {
        _remoteUpdateState.value = GitHubUpdater.RemoteUpdateState.Error(launch.reason, current.release)
      }
    }
    recomputeBellBadge()
  }

  fun refreshInstallPermissionState() {
    val current = _remoteUpdateState.value as? GitHubUpdater.RemoteUpdateState.ReadyToInstall ?: return
    val needsPerm =
      android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
        !getApplication<Application>().packageManager.canRequestPackageInstalls()
    if (needsPerm != current.needsInstallPermission) {
      _remoteUpdateState.value = current.copy(needsInstallPermission = needsPerm)
    }
  }

  private fun recomputeBellBadge() {
    val remoteBadge =
      when (val remote = _remoteUpdateState.value) {
        is GitHubUpdater.RemoteUpdateState.Available -> !remote.snoozed
        is GitHubUpdater.RemoteUpdateState.Downloading -> true
        is GitHubUpdater.RemoteUpdateState.Verifying -> true
        is GitHubUpdater.RemoteUpdateState.ReadyToInstall -> true
        else -> false
      }
    _showBellBadge.value = _hasUnreadUpdate.value || remoteBadge
  }

  fun saveAssistantName(name: String) {
    prefs.assistantName = name
    _settingsState.update { it.copy(assistantName = prefs.assistantName) }
  }

  fun saveVoiceName(voice: String) {
    prefs.voiceName = voice
    _settingsState.update { it.copy(voiceName = prefs.voiceName) }
  }

  fun saveSonicName(name: String) {
    prefs.sonicName = name
    _settingsState.update { it.copy(sonicName = prefs.sonicName) }
  }

  fun saveRockyName(name: String) {
    prefs.rockyName = name
    _settingsState.update { it.copy(rockyName = prefs.rockyName) }
  }

  fun saveCurrentAssistantName(name: String) {
    when (prefs.activeCharacter) {
      AssistantCharacter.JARVIS -> saveAssistantName(name)
      AssistantCharacter.SONIC -> saveSonicName(name)
      AssistantCharacter.ROCKY -> saveRockyName(name)
    }
  }

  fun saveSonicVoiceName(voice: String) {
    prefs.sonicVoiceName = voice
    _settingsState.update { it.copy(sonicVoiceName = prefs.sonicVoiceName) }
  }

  fun saveUserName(name: String) {
    prefs.userName = name
    _settingsState.update { it.copy(userName = prefs.userName) }
  }

  fun switchCharacter(target: AssistantCharacter) {
    if (prefs.activeCharacter == target) return
    prefs.activeCharacter = target
    activeUserBubbleId = null
    activeAssistantBubbleId = null
    _settingsState.update { it.copy(activeCharacter = target) }

    val wasActive =
      _sessionState.value != SessionState.OFFLINE && _sessionState.value != SessionState.ERROR
    if (wasActive && prefs.apiKey.isNotBlank()) {
      stopSession()
      startSession(allowWithoutMic = true)
    }
  }

  fun saveApiKey(key: String) {
    prefs.apiKey = key
    _settingsState.update { it.copy(apiKey = prefs.apiKey) }
    _statusBanner.value = null
  }

  fun refreshMemories() {
    _settingsState.update { it.copy(memories = memory.all()) }
  }

  fun deleteMemory(entry: MemoryEntry) {
    memory.removeEntry(entry)
    refreshMemories()
  }

  fun refreshAccessibilityStatus() {
    val enabled = JarvisAccessibilityService.isServiceEnabled(getApplication())
    _settingsState.update {
      it.copy(
        isAccessibilityEnabled = enabled,
        wakeWordEnabled = prefs.wakeWordEnabled,
      )
    }
  }

  fun setWakeWordEnabled(enabled: Boolean) {
    prefs.wakeWordEnabled = enabled
    val app = getApplication<Application>()
    if (enabled) {
      WakeWordService.start(app)
      val active =
        _sessionState.value != SessionState.OFFLINE && _sessionState.value != SessionState.ERROR
      if (active) WakeWordService.setPausedForLiveSession(app, true)
    } else {
      WakeWordService.stop(app)
    }
    _settingsState.update { it.copy(wakeWordEnabled = enabled) }
  }

  private fun loadSettingsSnapshot(): SettingsUiState {
    return SettingsUiState(
      assistantName = prefs.assistantName,
      voiceName = prefs.voiceName,
      apiKey = prefs.apiKey,
      memories = memory.all(),
      isAccessibilityEnabled = JarvisAccessibilityService.isServiceEnabled(getApplication()),
      wakeWordEnabled = prefs.wakeWordEnabled,
      activeCharacter = prefs.activeCharacter,
      sonicName = prefs.sonicName,
      sonicVoiceName = prefs.sonicVoiceName,
      rockyName = prefs.rockyName,
      rockyVoiceName = prefs.rockyVoiceName,
      userName = prefs.userName,
    )
  }

  private fun upsertUserMessage(text: String, isFinal: Boolean) {
    _chatItems.update { items ->
      val currentId = activeUserBubbleId
      if (currentId != null) {
        items.map { item ->
          if (item is ChatItem.UserMessage && item.id == currentId) item.copy(text = text) else item
        }
      } else {
        val newId = idGen.getAndIncrement()
        activeUserBubbleId = if (isFinal) null else newId
        items + ChatItem.UserMessage(newId, text)
      }
    }
    if (isFinal) activeUserBubbleId = null
  }

  private fun upsertAssistantMessage(text: String, isFinal: Boolean) {
    _chatItems.update { items ->
      val currentId = activeAssistantBubbleId
      if (currentId != null) {
        items.map { item ->
          if (item is ChatItem.AssistantMessage && item.id == currentId) item.copy(text = text) else item
        }
      } else {
        val newId = idGen.getAndIncrement()
        activeAssistantBubbleId = if (isFinal) null else newId
        items + ChatItem.AssistantMessage(newId, text)
      }
    }
    if (isFinal) activeAssistantBubbleId = null
  }

  private fun handleToolCall(req: ToolCallRequest, respond: (String) -> Unit) {
    val chipId = idGen.getAndIncrement()
    _chatItems.update { items ->
      items +
        ChatItem.ToolChip(
          id = chipId,
          toolName = req.name,
          resultText = "chal raha hai…",
          status = ToolChipStatus.RUNNING,
        )
    }

    if (req.name == "switch_character") {
      val targetRaw = req.args.optString("character", "").trim()
      val targetChar =
        when {
          targetRaw.equals(prefs.sonicName, ignoreCase = true) ||
            targetRaw.equals("sonic", ignoreCase = true) -> AssistantCharacter.SONIC
          targetRaw.equals(prefs.rockyName, ignoreCase = true) ||
            targetRaw.equals("rocky", ignoreCase = true) -> AssistantCharacter.ROCKY
          else -> AssistantCharacter.JARVIS
        }
      val targetLabel =
        when (targetChar) {
          AssistantCharacter.SONIC -> prefs.sonicName
          AssistantCharacter.ROCKY -> prefs.rockyName
          AssistantCharacter.JARVIS -> prefs.assistantName
        }
      val msg =
        if (prefs.activeCharacter == targetChar) {
          "Abhi pehle se hi $targetLabel active hai."
        } else {
          "$targetLabel se connect kar raha hoon..."
        }
      _chatItems.update { items ->
        items.map { item ->
          if (item is ChatItem.ToolChip && item.id == chipId) {
            item.copy(resultText = msg, status = ToolChipStatus.SUCCESS)
          } else {
            item
          }
        }
      }
      respond(msg)
      if (prefs.activeCharacter != targetChar) {
        viewModelScope.launch(Dispatchers.Main) {
          delay(350L)
          switchCharacter(targetChar)
        }
      }
      return
    }

    viewModelScope.launch(Dispatchers.IO) {
      val result = deviceTools.execute(req.name, req.args)
      _chatItems.update { items ->
        items.map { item ->
          if (item is ChatItem.ToolChip && item.id == chipId) {
            item.copy(
              resultText = result.message,
              status = if (result.isError) ToolChipStatus.ERROR else ToolChipStatus.SUCCESS,
            )
          } else {
            item
          }
        }
      }
      respond(result.message)
    }
  }

  override fun onCleared() {
    GitHubUpdater.cancelDownload()
    updateCheckJob?.cancel()
    updateDownloadJob?.cancel()
    cancelIdleWatchdog()
    liveSession.disconnect()
    audioIO.stop()
    super.onCleared()
  }

  companion object {
    private const val IDLE_AUTO_STOP_MS = 30_000L
  }
}
