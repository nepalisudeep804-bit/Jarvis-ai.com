package com.example

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.ui.theme.JarvisTheme

/**
 * Main Screen in soft 3D Claymorphism style (Prompt [11]).
 * - Pastel background gradient (#EEF1FB -> #DCE3F6) with 3 soft blurred blobs.
 * - Header with wide-tracked assistant name, status line, and circular clay Settings button.
 * - Large 3D clay Orb (~60% width) reactive to live mic/speaker RMS levels.
 * - Scrollable chat with right sky-blue clay user bubbles, left white clay Jarvis bubbles,
 *   and colored clay tool chips.
 * - Bottom bar with 3 tactile clay buttons that depress/invert shadows on press.
 */
@Composable
fun MainScreen(
  assistantName: String,
  sessionState: SessionState,
  chatItems: List<ChatItem>,
  isMuted: Boolean,
  micLevel: Float,
  speakerLevel: Float,
  statusBanner: String?,
  onOpenSettings: () -> Unit,
  onToggleMute: () -> Unit,
  onToggleSession: () -> Unit,
  onClearChat: () -> Unit,
  onDismissBanner: () -> Unit,
  onSendTextMessage: (String) -> Unit = {},
  activeCharacter: AssistantCharacter = AssistantCharacter.JARVIS,
  jarvisName: String = Prefs.DEFAULT_NAME,
  sonicName: String = Prefs.DEFAULT_SONIC_NAME,
  onSwitchCharacter: (AssistantCharacter) -> Unit = {},
  hasUnreadUpdate: Boolean = false,
  updateInfo: AppUpdateTracker.UpdateInfo? = null,
  onMarkUpdateRead: () -> Unit = {},
  remoteUpdateState: GitHubUpdater.RemoteUpdateState = GitHubUpdater.RemoteUpdateState.Idle,
  onCheckForUpdates: () -> Unit = {},
  onStartUpdateDownload: () -> Unit = {},
  onCancelUpdateDownload: () -> Unit = {},
  onUpdateLater: () -> Unit = {},
  onInstallUpdate: () -> Unit = {},
) {
  var showUpdateDialog by remember { mutableStateOf(false) }
  val isSonic = activeCharacter == AssistantCharacter.SONIC
  val isRocky = activeCharacter == AssistantCharacter.ROCKY
  val displayStatusText =
    if (isSonic) {
      when (sessionState) {
        SessionState.LISTENING -> "Sun rahi hu"
        SessionState.THINKING -> "Soch rahi hu"
        SessionState.SPEAKING -> "Bol rahi hu"
        else -> sessionState.statusLabel
      }
    } else {
      sessionState.statusLabel
    }
  val activeOrbLevel =
    when (sessionState) {
      SessionState.SPEAKING -> speakerLevel
      SessionState.LISTENING -> if (isMuted) 0f else micLevel
      SessionState.THINKING -> 0.14f
      else -> 0f
    }
  val isSessionActive =
    sessionState != SessionState.OFFLINE && sessionState != SessionState.ERROR

  val listState = rememberLazyListState()
  LaunchedEffect(chatItems.size, chatItems.lastOrNull()) {
    if (chatItems.isNotEmpty()) {
      listState.animateScrollToItem(chatItems.lastIndex)
    }
  }

  Box(modifier = Modifier.fillMaxSize()) {
    // 1. Pastel Gradient Background + 3 large soft blurred pastel blobs
    ClayBackgroundCanvas(modifier = Modifier.fillMaxSize())

    // 2. Main vertical layout respecting system bar safe areas
    Column(
      modifier =
        Modifier.fillMaxSize()
          .statusBarsPadding()
          .navigationBarsPadding()
          .imePadding()
          .widthIn(max = 640.dp)
          .align(Alignment.Center),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      // Header
      ClayHeader(
        title = assistantName.uppercase(),
        statusText = displayStatusText,
        state = sessionState,
        isSonic = isSonic,
        isRocky = isRocky,
        hasUnreadUpdate = hasUnreadUpdate,
        onOpenNotifications = {
          showUpdateDialog = true
          if (hasUnreadUpdate) {
            onMarkUpdateRead()
          }
        },
        onOpenSettings = onOpenSettings,
      )

      // Single sleek 3D Clay Character Pill (shows ONLY active character name)
      ClayCharacterSwitcher(
        activeCharacter = activeCharacter,
        activeName = assistantName,
        onCycleCharacter = { onSwitchCharacter(activeCharacter.next()) },
      )

      // Optional subtle clay error/info banner
      AnimatedVisibility(visible = !statusBanner.isNullOrBlank()) {
        if (!statusBanner.isNullOrBlank()) {
          Row(
            modifier =
              Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                .fillMaxWidth()
                .claySurface(
                  color = JarvisTheme.ChipError,
                  cornerRadius = 22.dp,
                  depth = 6.dp,
                )
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Rounded.ErrorOutline,
              contentDescription = null,
              tint = JarvisTheme.ChipErrorAccent,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = statusBanner,
              style = MaterialTheme.typography.bodySmall,
              color = JarvisTheme.ClayTextPrimary,
              modifier = Modifier.weight(1f),
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
            )
            Box(
              modifier =
                Modifier.size(48.dp)
                  .clip(CircleShape)
                  .clickable(onClick = onDismissBanner),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Dismiss message",
                tint = JarvisTheme.ClayTextSecondary,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }

      // Large 3D Clay Orb (~58% width, capped cleanly for tall/wide screens)
      BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        contentAlignment = Alignment.Center,
      ) {
        val orbSize = minOf(maxWidth * 0.60f, 244.dp)
        OrbView(
          state = sessionState,
          level = activeOrbLevel,
          modifier = Modifier.size(orbSize),
          isSonic = isSonic,
          isRocky = isRocky,
        )
      }

      // Chat Area
      Box(
        modifier = Modifier.weight(1f).fillMaxWidth(),
      ) {
        if (chatItems.isEmpty()) {
          EmptyChatHint(
            assistantName = assistantName,
            isRocky = isRocky,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
          )
        } else {
          LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            items(items = chatItems, key = { it.id }) { item ->
              val visibleState = remember {
                androidx.compose.animation.core.MutableTransitionState(false).apply {
                  targetState = true
                }
              }
              androidx.compose.animation.AnimatedVisibility(
                visibleState = visibleState,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it / 3 }),
              ) {
                when (item) {
                  is ChatItem.UserMessage -> ClayUserBubble(text = item.text)
                  is ChatItem.AssistantMessage ->
                    ClayAssistantBubble(label = assistantName, text = item.text)
                  is ChatItem.ToolChip -> ClayToolChip(item = item)
                }
              }
            }
          }
        }
      }

      // Optional Typed Text Message Bar (matches 3D clay style)
      ClayTextInputBar(onSend = onSendTextMessage)

      // Bottom Tactile 3D Clay Controls
      ClayBottomControls(
        isMuted = isMuted,
        isSessionActive = isSessionActive,
        onToggleMute = onToggleMute,
        onToggleSession = onToggleSession,
        onClearChat = onClearChat,
      )
    }

    if (showUpdateDialog) {
      UpdateNotificationsDialog(
        updateInfo = updateInfo,
        remoteUpdateState = remoteUpdateState,
        onCheckForUpdates = onCheckForUpdates,
        onStartUpdateDownload = onStartUpdateDownload,
        onCancelUpdateDownload = onCancelUpdateDownload,
        onUpdateLater = {
          onUpdateLater()
          showUpdateDialog = false
        },
        onInstallUpdate = onInstallUpdate,
        onDismiss = { showUpdateDialog = false },
      )
    }
  }
}

@Composable
private fun ClayBackgroundCanvas(modifier: Modifier = Modifier) {
  Canvas(
    modifier =
      modifier.background(
        brush =
          Brush.verticalGradient(
            colors = listOf(JarvisTheme.ClayBgTop, JarvisTheme.ClayBgBottom),
          ),
      ),
  ) {
    // Soft large pastel pink blob (top-right)
    drawCircle(
      brush =
        Brush.radialGradient(
          colors =
            listOf(
              JarvisTheme.ClayBlobPink.copy(alpha = 0.42f),
              JarvisTheme.ClayBlobPink.copy(alpha = 0f),
            ),
          center = Offset(size.width * 0.88f, size.height * 0.16f),
          radius = size.width * 0.65f,
        ),
      radius = size.width * 0.65f,
      center = Offset(size.width * 0.88f, size.height * 0.16f),
    )

    // Soft large sky blue blob (center-left)
    drawCircle(
      brush =
        Brush.radialGradient(
          colors =
            listOf(
              JarvisTheme.ClayBlobBlue.copy(alpha = 0.46f),
              JarvisTheme.ClayBlobBlue.copy(alpha = 0f),
            ),
          center = Offset(size.width * 0.14f, size.height * 0.46f),
          radius = size.width * 0.68f,
        ),
      radius = size.width * 0.68f,
      center = Offset(size.width * 0.14f, size.height * 0.46f),
    )

    // Soft large lavender blob (bottom-right)
    drawCircle(
      brush =
        Brush.radialGradient(
          colors =
            listOf(
              JarvisTheme.ClayBlobLavender.copy(alpha = 0.42f),
              JarvisTheme.ClayBlobLavender.copy(alpha = 0f),
            ),
          center = Offset(size.width * 0.78f, size.height * 0.82f),
          radius = size.width * 0.70f,
        ),
      radius = size.width * 0.70f,
      center = Offset(size.width * 0.78f, size.height * 0.82f),
    )
  }
}

@Composable
private fun ClayHeader(
  title: String,
  statusText: String,
  state: SessionState,
  isSonic: Boolean = false,
  isRocky: Boolean = false,
  hasUnreadUpdate: Boolean = false,
  onOpenNotifications: () -> Unit = {},
  onOpenSettings: () -> Unit,
) {
  val dotColor =
    when (state) {
      SessionState.OFFLINE -> JarvisTheme.ClayTextMuted
      SessionState.CONNECTING ->
        when {
          isSonic -> JarvisTheme.SonicOrbConnectBottom
          isRocky -> JarvisTheme.RockyOrbConnectBottom
          else -> JarvisTheme.OrbConnectBottom
        }
      SessionState.LISTENING -> JarvisTheme.ChipSuccessAccent
      SessionState.THINKING ->
        when {
          isSonic -> JarvisTheme.SonicOrbThinkBottom
          isRocky -> JarvisTheme.RockyOrbThinkBottom
          else -> JarvisTheme.OrbThinkBottom
        }
      SessionState.SPEAKING ->
        when {
          isSonic -> JarvisTheme.SonicAccent
          isRocky -> JarvisTheme.RockyAccent
          else -> JarvisTheme.OrbBlue
        }
      SessionState.ERROR -> JarvisTheme.ChipErrorAccent
    }

  Box(
    modifier =
      Modifier.fillMaxWidth()
        .padding(horizontal = 22.dp, vertical = 14.dp),
  ) {
    // Left: Notification bell button (inline with Settings)
    Box(
      modifier = Modifier.align(Alignment.CenterStart),
      contentAlignment = Alignment.Center,
    ) {
      ClayCircleButton(
        icon = Icons.Outlined.Notifications,
        contentDescription = stringResource(R.string.cd_notifications_button),
        size = 52.dp,
        iconSize = 22.dp,
        backgroundColor = JarvisTheme.ClaySurfaceControl,
        iconTint = JarvisTheme.ClayTextPrimary,
        onClick = onOpenNotifications,
        testTag = "notifications_button",
      )
      if (hasUnreadUpdate) {
        Box(
          modifier =
            Modifier.align(Alignment.TopEnd)
              .padding(top = 4.dp, end = 4.dp)
              .size(12.dp)
              .clip(CircleShape)
              .background(JarvisTheme.ClaySurfaceControl)
              .padding(2.dp)
              .clip(CircleShape)
              .background(JarvisTheme.ChipErrorAccent)
              .testTag("notifications_unread_dot"),
        )
      }
    }

    // Center: Assistant title and status indicator
    Column(
      modifier =
        Modifier.align(Alignment.Center)
          .padding(horizontal = 64.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall.copy(letterSpacing = 4.sp),
        color = JarvisTheme.ClayTextPrimary,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(modifier = Modifier.height(2.dp))
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
      ) {
        Box(
          modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = statusText,
          style = MaterialTheme.typography.labelMedium,
          color = JarvisTheme.ClayTextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }

    // Right: Settings button
    ClayCircleButton(
      icon = Icons.Outlined.Settings,
      contentDescription = stringResource(R.string.cd_settings_button),
      size = 52.dp,
      iconSize = 22.dp,
      backgroundColor = JarvisTheme.ClaySurfaceControl,
      iconTint = JarvisTheme.ClayTextPrimary,
      onClick = onOpenSettings,
      testTag = "settings_button",
      modifier = Modifier.align(Alignment.CenterEnd),
    )
  }
}

@Composable
private fun UpdateNotificationsDialog(
  updateInfo: AppUpdateTracker.UpdateInfo?,
  remoteUpdateState: GitHubUpdater.RemoteUpdateState,
  onCheckForUpdates: () -> Unit,
  onStartUpdateDownload: () -> Unit,
  onCancelUpdateDownload: () -> Unit,
  onUpdateLater: () -> Unit,
  onInstallUpdate: () -> Unit,
  onDismiss: () -> Unit,
) {
  val currentVersion = updateInfo?.currentVersionName ?: BuildConfig.VERSION_NAME
  val previousVersion = updateInfo?.previousVersionName.orEmpty()
  val latestSummary = updateInfo?.latestSummary ?: "Naye improvements aur bug fixes."

  val headerTitle =
    when (remoteUpdateState) {
      is GitHubUpdater.RemoteUpdateState.Available,
      is GitHubUpdater.RemoteUpdateState.Downloading,
      is GitHubUpdater.RemoteUpdateState.Verifying,
      is GitHubUpdater.RemoteUpdateState.ReadyToInstall -> "JARVIS Update Available"
      is GitHubUpdater.RemoteUpdateState.Checking -> "Update Check"
      else -> "Naya Update"
    }

  val versionLine =
    when (remoteUpdateState) {
      is GitHubUpdater.RemoteUpdateState.Available ->
        "v$currentVersion  →  v${remoteUpdateState.release.versionName}"
      is GitHubUpdater.RemoteUpdateState.Downloading ->
        "v$currentVersion  →  v${remoteUpdateState.release.versionName}"
      is GitHubUpdater.RemoteUpdateState.Verifying ->
        "v$currentVersion  →  v${remoteUpdateState.release.versionName}"
      is GitHubUpdater.RemoteUpdateState.ReadyToInstall ->
        "v$currentVersion  →  v${remoteUpdateState.release.versionName}"
      else ->
        if (previousVersion.isNotBlank()) {
          "v$previousVersion  →  v$currentVersion"
        } else {
          "Version v$currentVersion"
        }
    }

  Dialog(onDismissRequest = onDismiss) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .claySurface(
            color = JarvisTheme.ClaySurfaceWhite,
            cornerRadius = JarvisTheme.ClayCardRadius,
            depth = 10.dp,
          )
          .padding(22.dp)
          .testTag("updates_dialog"),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = headerTitle,
            style = MaterialTheme.typography.titleLarge,
            color = JarvisTheme.ClayTextPrimary,
            fontWeight = FontWeight.Bold,
          )
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = versionLine,
            style = MaterialTheme.typography.labelMedium,
            color = JarvisTheme.OrbBlue,
            fontWeight = FontWeight.SemiBold,
          )
        }
        Box(
          modifier =
            Modifier.size(48.dp)
              .clip(CircleShape)
              .clickable(onClick = onDismiss),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Close",
            tint = JarvisTheme.ClayTextSecondary,
            modifier = Modifier.size(20.dp),
          )
        }
      }

      Spacer(modifier = Modifier.height(14.dp))

      when (remoteUpdateState) {
        is GitHubUpdater.RemoteUpdateState.Checking -> {
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ClaySurfaceUser)
                .padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(20.dp),
              strokeWidth = 2.dp,
              color = JarvisTheme.OrbBlue,
            )
            Text(
              text = "GitHub se naya version check ho raha hai…",
              style = MaterialTheme.typography.bodyMedium,
              color = JarvisTheme.ClayTextPrimary,
            )
          }
        }

        is GitHubUpdater.RemoteUpdateState.Available -> {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ClaySurfaceUser)
                .padding(horizontal = 14.dp, vertical = 14.dp),
          ) {
            Text(
              text = "What's New (v${remoteUpdateState.release.versionName})",
              style = MaterialTheme.typography.labelMedium,
              color = JarvisTheme.ClayTextPrimary,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = remoteUpdateState.release.changelog,
              style = MaterialTheme.typography.bodyMedium,
              color = JarvisTheme.ClayTextPrimary,
            )
          }
        }

        is GitHubUpdater.RemoteUpdateState.Downloading -> {
          val progressFraction = (remoteUpdateState.percent / 100f).coerceIn(0f, 1f)
          val downloadedMb = remoteUpdateState.downloadedBytes / (1024f * 1024f)
          val totalMb = remoteUpdateState.totalBytes / (1024f * 1024f)
          val sizeLabel =
            if (remoteUpdateState.totalBytes > 0L) {
              String.format(java.util.Locale.US, "%.1f / %.1f MB", downloadedMb, totalMb)
            } else {
              String.format(java.util.Locale.US, "%.1f MB", downloadedMb)
            }
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ClaySurfaceUser)
                .padding(horizontal = 14.dp, vertical = 14.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "Download ho raha hai… ${remoteUpdateState.percent}%",
                style = MaterialTheme.typography.labelMedium,
                color = JarvisTheme.ClayTextPrimary,
                fontWeight = FontWeight.Bold,
              )
              Text(
                text = sizeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = JarvisTheme.ClayTextSecondary,
              )
            }
            Spacer(modifier = Modifier.height(10.dp))
            if (remoteUpdateState.totalBytes > 0L) {
              LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                color = JarvisTheme.OrbBlue,
                trackColor = JarvisTheme.ClaySurfaceWhite,
              )
            } else {
              LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                color = JarvisTheme.OrbBlue,
                trackColor = JarvisTheme.ClaySurfaceWhite,
              )
            }
          }
        }

        is GitHubUpdater.RemoteUpdateState.Verifying -> {
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ClaySurfaceUser)
                .padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(20.dp),
              strokeWidth = 2.dp,
              color = JarvisTheme.OrbBlue,
            )
            Text(
              text = "SHA-256 aur APK signature verify ho raha hai…",
              style = MaterialTheme.typography.bodyMedium,
              color = JarvisTheme.ClayTextPrimary,
            )
          }
        }

        is GitHubUpdater.RemoteUpdateState.ReadyToInstall -> {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ChipSuccess)
                .padding(horizontal = 14.dp, vertical = 14.dp),
          ) {
            Text(
              text = "Verified! Install karne ke liye taiyar",
              style = MaterialTheme.typography.labelMedium,
              color = JarvisTheme.ChipSuccessAccent,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text =
                if (remoteUpdateState.needsInstallPermission) {
                  "SHA-256 aur signature match ho gaya. Install ke liye 'Install unknown apps' permission ON karo."
                } else {
                  "SHA-256 aur official APK signature verify ho gaya hai. Install Now dabao."
                },
              style = MaterialTheme.typography.bodySmall,
              color = JarvisTheme.ClayTextPrimary,
            )
          }
        }

        is GitHubUpdater.RemoteUpdateState.Error -> {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ChipError)
                .padding(horizontal = 14.dp, vertical = 14.dp),
          ) {
            Text(
              text = "Update error",
              style = MaterialTheme.typography.labelMedium,
              color = JarvisTheme.ChipErrorAccent,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = remoteUpdateState.message,
              style = MaterialTheme.typography.bodySmall,
              color = JarvisTheme.ClayTextPrimary,
            )
          }
        }

        is GitHubUpdater.RemoteUpdateState.NotConfigured -> {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ClaySurfaceUser)
                .padding(horizontal = 14.dp, vertical = 14.dp),
          ) {
            Text(
              text = "Is naye update me kya badla (v$currentVersion)",
              style = MaterialTheme.typography.labelMedium,
              color = JarvisTheme.ClayTextPrimary,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = latestSummary,
              style = MaterialTheme.typography.bodyMedium,
              color = JarvisTheme.ClayTextPrimary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
              text = "Remote check ke liye GITHUB_UPDATE_REPO (owner/repo) set karo.",
              style = MaterialTheme.typography.labelSmall,
              color = JarvisTheme.ClayTextSecondary,
            )
          }
        }

        is GitHubUpdater.RemoteUpdateState.UpToDate,
        GitHubUpdater.RemoteUpdateState.Idle -> {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(JarvisTheme.ClaySurfaceUser)
                .padding(horizontal = 14.dp, vertical = 14.dp),
          ) {
            Text(
              text =
                if (remoteUpdateState is GitHubUpdater.RemoteUpdateState.UpToDate) {
                  "Aapka JARVIS up-to-date hai (v$currentVersion)"
                } else {
                  "Is naye update me kya badla (v$currentVersion)"
                },
              style = MaterialTheme.typography.labelMedium,
              color = JarvisTheme.ClayTextPrimary,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = latestSummary,
              style = MaterialTheme.typography.bodyMedium,
              color = JarvisTheme.ClayTextPrimary,
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(16.dp))

      when (remoteUpdateState) {
        is GitHubUpdater.RemoteUpdateState.Available -> {
          Button(
            onClick = onStartUpdateDownload,
            shape = RoundedCornerShape(18.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = JarvisTheme.OrbBlue,
                contentColor = Color.White,
              ),
            modifier =
              Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("update_now_button"),
          ) {
            Text(
              text = "Update Now",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
            )
          }
          Spacer(modifier = Modifier.height(8.dp))
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            OutlinedButton(
              onClick = onUpdateLater,
              shape = RoundedCornerShape(18.dp),
              modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("update_later_button"),
            ) {
              Text("Update Later", color = JarvisTheme.ClayTextSecondary)
            }
            TextButton(
              onClick = onCheckForUpdates,
              modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("check_updates_button"),
            ) {
              Text("Check Again", color = JarvisTheme.OrbBlue)
            }
          }
        }

        is GitHubUpdater.RemoteUpdateState.Downloading -> {
          OutlinedButton(
            onClick = onCancelUpdateDownload,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("cancel_update_button"),
          ) {
            Text("Cancel Download", color = JarvisTheme.ChipErrorAccent)
          }
        }

        is GitHubUpdater.RemoteUpdateState.Verifying -> {
          OutlinedButton(
            onClick = onDismiss,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
          ) {
            Text("Hide", color = JarvisTheme.ClayTextSecondary)
          }
        }

        is GitHubUpdater.RemoteUpdateState.ReadyToInstall -> {
          Button(
            onClick = onInstallUpdate,
            shape = RoundedCornerShape(18.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = JarvisTheme.ChipSuccessAccent,
                contentColor = Color.White,
              ),
            modifier =
              Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("install_update_button"),
          ) {
            Text(
              text =
                if (remoteUpdateState.needsInstallPermission) "Allow & Install"
                else "Install Now",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
            )
          }
          Spacer(modifier = Modifier.height(8.dp))
          TextButton(
            onClick = onUpdateLater,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("update_later_button"),
          ) {
            Text("Update Later", color = JarvisTheme.ClayTextSecondary)
          }
        }

        is GitHubUpdater.RemoteUpdateState.Error -> {
          val retryAction =
            if (remoteUpdateState.release != null) onStartUpdateDownload else onCheckForUpdates
          Button(
            onClick = retryAction,
            shape = RoundedCornerShape(18.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = JarvisTheme.OrbBlue,
                contentColor = Color.White,
              ),
            modifier =
              Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("check_updates_button"),
          ) {
            Text(
              text = if (remoteUpdateState.release != null) "Retry Update" else "Check for Updates",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
            )
          }
          Spacer(modifier = Modifier.height(6.dp))
          TextButton(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("update_later_button"),
          ) {
            Text("Update Later", color = JarvisTheme.ClayTextSecondary)
          }
        }

        is GitHubUpdater.RemoteUpdateState.Checking -> {
          OutlinedButton(
            onClick = onDismiss,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
          ) {
            Text("Close", color = JarvisTheme.ClayTextSecondary)
          }
        }

        is GitHubUpdater.RemoteUpdateState.NotConfigured,
        is GitHubUpdater.RemoteUpdateState.UpToDate,
        GitHubUpdater.RemoteUpdateState.Idle -> {
          Button(
            onClick = onCheckForUpdates,
            shape = RoundedCornerShape(18.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = JarvisTheme.OrbBlue,
                contentColor = Color.White,
              ),
            modifier =
              Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("check_updates_button"),
          ) {
            Text(
              text = "Check for Updates",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
            )
          }
          Spacer(modifier = Modifier.height(6.dp))
          TextButton(
            onClick = onDismiss,
            modifier =
              Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("close_updates_dialog_button"),
          ) {
            Text("Theek hai", color = JarvisTheme.ClayTextSecondary)
          }
        }
      }
    }
  }
}

@Composable
private fun ClayCharacterSwitcher(
  activeCharacter: AssistantCharacter,
  activeName: String,
  onCycleCharacter: () -> Unit,
) {
  val pillBg =
    when (activeCharacter) {
      AssistantCharacter.JARVIS -> JarvisTheme.OrbBlue
      AssistantCharacter.SONIC -> JarvisTheme.SonicAccent
      AssistantCharacter.ROCKY -> JarvisTheme.RockyAccent
    }

  Row(
    modifier =
      Modifier.padding(horizontal = 24.dp, vertical = 2.dp)
        .claySurface(
          color = JarvisTheme.ClaySurfaceControl,
          cornerRadius = 26.dp,
          depth = 5.dp,
        )
        .padding(4.dp)
        .clip(CircleShape)
        .background(pillBg)
        .testTag("switch_character_button")
        .semantics { contentDescription = "Switch character, current: $activeName" }
        .clickable(role = Role.Button, onClick = onCycleCharacter)
        .heightIn(min = 48.dp)
        .padding(horizontal = 24.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = activeName,
      style = MaterialTheme.typography.labelLarge,
      color = Color.White,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Icon(
      imageVector = Icons.Rounded.SwapHoriz,
      contentDescription = null,
      tint = Color.White.copy(alpha = 0.88f),
      modifier = Modifier.size(18.dp),
    )
  }
}

@Composable
private fun EmptyChatHint(
  assistantName: String,
  isRocky: Boolean = false,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier
        .claySurface(
          color = JarvisTheme.ClaySurfaceWhite,
          cornerRadius = JarvisTheme.ClayCardRadius,
          depth = 8.dp,
        )
        .padding(horizontal = 24.dp, vertical = 20.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(
      text = if (isRocky) "Oye! Main $assistantName hu" else "Namaste! Main $assistantName hu",
      style = MaterialTheme.typography.titleMedium,
      color = JarvisTheme.ClayTextPrimary,
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
      text =
        if (isRocky) {
          "Neeche button daba aur bol be — torch, time, battery, WhatsApp, YouTube ya jo kaam hai seedha bata!"
        } else {
          "Neeche wala button dabao aur bolo — torch, time, battery, WhatsApp, YouTube ya kuch bhi yaad rakhwao."
        },
      style = MaterialTheme.typography.bodySmall,
      color = JarvisTheme.ClayTextSecondary,
    )
  }
}

@Composable
private fun ClayUserBubble(text: String) {
  Column(
    modifier = Modifier.fillMaxWidth(),
    horizontalAlignment = Alignment.End,
  ) {
    Text(
      text = "AAP",
      style = MaterialTheme.typography.labelMedium,
      color = JarvisTheme.ClayTextMuted,
      modifier = Modifier.padding(end = 12.dp, bottom = 4.dp),
    )
    Box(
      modifier =
        Modifier.widthIn(max = 280.dp)
          .claySurface(
            color = JarvisTheme.ClaySurfaceUser,
            cornerRadius = JarvisTheme.ClayBubbleRadius,
            depth = 7.dp,
          )
          .padding(horizontal = 18.dp, vertical = 13.dp),
    ) {
      Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = JarvisTheme.ClayTextPrimary,
      )
    }
  }
}

@Composable
private fun ClayAssistantBubble(label: String, text: String) {
  Column(
    modifier = Modifier.fillMaxWidth(),
    horizontalAlignment = Alignment.Start,
  ) {
    Text(
      text = label.uppercase(),
      style = MaterialTheme.typography.labelMedium,
      color = JarvisTheme.ClayTextMuted,
      modifier = Modifier.padding(start = 12.dp, bottom = 4.dp),
    )
    Box(
      modifier =
        Modifier.widthIn(max = 290.dp)
          .claySurface(
            color = JarvisTheme.ClaySurfaceWhite,
            cornerRadius = JarvisTheme.ClayBubbleRadius,
            depth = 7.dp,
          )
          .padding(horizontal = 18.dp, vertical = 13.dp),
    ) {
      Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = JarvisTheme.ClayTextPrimary,
      )
    }
  }
}

@Composable
private fun ClayToolChip(item: ChatItem.ToolChip) {
  val bgColor =
    when (item.status) {
      ToolChipStatus.RUNNING -> JarvisTheme.ChipRunning
      ToolChipStatus.SUCCESS -> JarvisTheme.ChipSuccess
      ToolChipStatus.ERROR -> JarvisTheme.ChipError
    }
  val accentColor =
    when (item.status) {
      ToolChipStatus.RUNNING -> JarvisTheme.ChipRunningAccent
      ToolChipStatus.SUCCESS -> JarvisTheme.ChipSuccessAccent
      ToolChipStatus.ERROR -> JarvisTheme.ChipErrorAccent
    }

  Box(
    modifier = Modifier.fillMaxWidth(),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      modifier =
        Modifier.widthIn(max = 310.dp)
          .claySurface(
            color = bgColor,
            cornerRadius = JarvisTheme.ClayChipRadius,
            depth = 5.dp,
          )
          .padding(horizontal = 14.dp, vertical = 9.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      when (item.status) {
        ToolChipStatus.RUNNING -> {
          CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = accentColor,
          )
        }
        ToolChipStatus.SUCCESS -> {
          Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(16.dp),
          )
        }
        ToolChipStatus.ERROR -> {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(16.dp),
          )
        }
      }
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = "${item.toolName}: ${item.resultText}",
        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
        color = JarvisTheme.ClayTextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun ClayTextInputBar(onSend: (String) -> Unit) {
  var text by remember { mutableStateOf("") }
  val canSend = text.isNotBlank()

  val submit = {
    val clean = text.trim()
    if (clean.isNotEmpty()) {
      onSend(clean)
      text = ""
    }
  }

  Row(
    modifier =
      Modifier.fillMaxWidth()
        .padding(horizontal = 20.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Box(
      modifier =
        Modifier.weight(1f)
          .claySurface(
            color = JarvisTheme.ClaySurfaceWhite,
            cornerRadius = 24.dp,
            depth = 6.dp,
          )
          .padding(horizontal = 18.dp, vertical = 14.dp),
      contentAlignment = Alignment.CenterStart,
    ) {
      if (text.isEmpty()) {
        Text(
          text = "Message likho…",
          style = MaterialTheme.typography.bodyMedium,
          color = JarvisTheme.ClayTextMuted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      BasicTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        textStyle =
          MaterialTheme.typography.bodyMedium.copy(
            color = JarvisTheme.ClayTextPrimary,
          ),
        cursorBrush = SolidColor(JarvisTheme.OrbBlue),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { submit() }),
        modifier = Modifier.fillMaxWidth().testTag("text_message_input"),
      )
    }

    ClayCircleButton(
      icon = Icons.AutoMirrored.Rounded.Send,
      contentDescription = stringResource(R.string.cd_send_message_button),
      size = 50.dp,
      iconSize = 20.dp,
      backgroundColor = if (canSend) JarvisTheme.OrbBlue else JarvisTheme.ClaySurfaceControl,
      iconTint = if (canSend) Color.White else JarvisTheme.ClayTextMuted,
      depth = 6.dp,
      onClick = submit,
      testTag = "send_message_button",
    )
  }
}

@Composable
private fun ClayBottomControls(
  isMuted: Boolean,
  isSessionActive: Boolean,
  onToggleMute: () -> Unit,
  onToggleSession: () -> Unit,
  onClearChat: () -> Unit,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .padding(horizontal = 28.dp, vertical = 20.dp),
    horizontalArrangement = Arrangement.SpaceEvenly,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    ClayCircleButton(
      icon = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
      contentDescription = stringResource(R.string.cd_mute_button),
      size = 58.dp,
      iconSize = 24.dp,
      backgroundColor = if (isMuted) JarvisTheme.MuteActiveBg else JarvisTheme.ClaySurfaceControl,
      iconTint = if (isMuted) JarvisTheme.MuteActiveIcon else JarvisTheme.ClayTextPrimary,
      onClick = onToggleMute,
      testTag = "mute_button",
    )

    ClayCircleButton(
      icon = if (isSessionActive) Icons.Rounded.Stop else Icons.Rounded.Mic,
      contentDescription = stringResource(R.string.cd_start_stop_button),
      size = 78.dp,
      iconSize = 32.dp,
      backgroundColor = if (isSessionActive) JarvisTheme.OrbCyan else JarvisTheme.OrbBlue,
      iconTint = Color.White,
      glowColor = if (isSessionActive) JarvisTheme.ActiveCyanGlow else Color.Transparent,
      depth = 11.dp,
      onClick = onToggleSession,
      testTag = "start_stop_button",
    )

    ClayCircleButton(
      icon = Icons.Outlined.DeleteOutline,
      contentDescription = stringResource(R.string.cd_clear_chat_button),
      size = 58.dp,
      iconSize = 24.dp,
      backgroundColor = JarvisTheme.ClaySurfaceControl,
      iconTint = JarvisTheme.ClayTextPrimary,
      onClick = onClearChat,
      testTag = "clear_chat_button",
    )
  }
}

@Composable
private fun ClayCircleButton(
  icon: ImageVector,
  contentDescription: String,
  size: Dp,
  iconSize: Dp,
  backgroundColor: Color,
  iconTint: Color,
  onClick: () -> Unit,
  testTag: String,
  modifier: Modifier = Modifier,
  depth: Dp = 8.dp,
  glowColor: Color = Color.Transparent,
) {
  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val scale by
    animateFloatAsState(
      targetValue = if (isPressed) 0.92f else 1f,
      animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium),
      label = "clay_btn_scale",
    )

  Box(
    modifier =
      modifier.size(size)
        .scale(scale)
        .claySurface(
          color = backgroundColor,
          depth = depth,
          pressed = isPressed,
          isCircle = true,
          glowColor = glowColor,
        )
        .clip(CircleShape)
        .testTag(testTag)
        .semantics { this.contentDescription = contentDescription }
        .clickable(
          interactionSource = interactionSource,
          indication = null,
          role = Role.Button,
          onClick = onClick,
        ),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = iconTint,
      modifier = Modifier.size(iconSize),
    )
  }
}
