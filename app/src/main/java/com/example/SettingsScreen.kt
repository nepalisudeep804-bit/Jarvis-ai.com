package com.example

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.JarvisTheme

/**
 * Full-screen Dark HUD Settings Screen (Prompt [10]).
 * Preserves the exact dark cyan-slate HUD aesthetic intentionally.
 */
@Composable
fun SettingsScreen(
  state: SettingsUiState,
  onBack: () -> Unit,
  onSaveName: (String) -> Unit,
  onSelectVoice: (String) -> Unit,
  onSaveApiKey: (String) -> Unit,
  onOpenMemories: () -> Unit,
  onOpenAccessibilitySettings: () -> Unit,
  onOpenLogs: () -> Unit,
  onToggleWakeWord: (Boolean) -> Unit = {},
  onSaveSonicName: (String) -> Unit = {},
  onSelectSonicVoice: (String) -> Unit = {},
  onSaveUserName: (String) -> Unit = {},
) {
  var nameDraft by remember(state.activeCharacter, state.currentDisplayName) {
    mutableStateOf(state.currentDisplayName)
  }
  var userNameDraft by remember(state.userName) { mutableStateOf(state.userName) }
  var keyDraft by remember(state.apiKey) { mutableStateOf(state.apiKey) }
  var isEditingKey by remember { mutableStateOf(state.apiKey.isEmpty()) }
  var showFullKey by remember { mutableStateOf(false) }
  var keySavedBanner by remember { mutableStateOf(false) }
  var nameSavedBanner by remember(state.activeCharacter) { mutableStateOf(false) }
  var userNameSavedBanner by remember { mutableStateOf(false) }

  Box(
    modifier = Modifier.fillMaxSize().background(JarvisTheme.HudBg),
  ) {
    Column(
      modifier =
        Modifier.fillMaxSize()
          .statusBarsPadding()
          .navigationBarsPadding()
          .widthIn(max = 640.dp)
          .align(Alignment.Center),
    ) {
      HudTopBar(
        title = "SETTINGS",
        onBack = onBack,
      )

      Column(
        modifier =
          Modifier.weight(1f)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        // 1. Active AI Assistant Name (edits whichever character is currently selected)
        val saveBtnColor =
          when (state.activeCharacter) {
            AssistantCharacter.SONIC -> JarvisTheme.SonicAccent
            AssistantCharacter.ROCKY -> JarvisTheme.RockyAccent
            AssistantCharacter.JARVIS -> JarvisTheme.HudCyan
          }
        val saveBtnTextColor =
          if (state.activeCharacter == AssistantCharacter.JARVIS) JarvisTheme.HudBg else Color.White

        HudCard(
          icon = Icons.Rounded.Badge,
          title = "AI Assistant ka Naam",
          subtitle = "Abhi '${state.currentDisplayName}' active hai — badalne par isi character ka naam change hoga.",
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            OutlinedTextField(
              value = nameDraft,
              onValueChange = {
                nameDraft = it
                nameSavedBanner = false
              },
              singleLine = true,
              placeholder = { Text(state.currentDisplayName, color = JarvisTheme.HudTextSecondary) },
              colors = hudTextFieldColors(),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.weight(1f).testTag("assistant_name_input"),
            )
            Button(
              onClick = {
                onSaveName(nameDraft)
                nameSavedBanner = true
              },
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = saveBtnColor,
                  contentColor = saveBtnTextColor,
                ),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.height(52.dp).testTag("save_name_button"),
            ) {
              Text(if (nameSavedBanner) "Saved" else "Save", fontWeight = FontWeight.Bold)
            }
          }
        }

        // 2. User Name (used by all characters)
        HudCard(
          icon = Icons.Rounded.Badge,
          title = "Aapka Naam (User Name)",
          subtitle = "Sabhi characters aapko isi naam se bulayenge aur pehchanenge.",
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            OutlinedTextField(
              value = userNameDraft,
              onValueChange = {
                userNameDraft = it
                userNameSavedBanner = false
              },
              singleLine = true,
              placeholder = { Text("Jaise: VICKY", color = JarvisTheme.HudTextSecondary) },
              colors = hudTextFieldColors(),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.weight(1f).testTag("user_name_input"),
            )
            Button(
              onClick = {
                onSaveUserName(userNameDraft)
                userNameSavedBanner = true
              },
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = JarvisTheme.HudCyan,
                  contentColor = JarvisTheme.HudBg,
                ),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.height(52.dp).testTag("save_user_name_button"),
            ) {
              Text(if (userNameSavedBanner) "Saved" else "Save", fontWeight = FontWeight.Bold)
            }
          }
        }

        // 2. Voice Selection (Jarvis)
        HudCard(
          icon = Icons.Outlined.RecordVoiceOver,
          title = "Jarvis ki Awaaz",
          subtitle = "Agli baar connect karne par Jarvis is Gemini Live awaaz me bolega.",
        ) {
          Row(
            modifier =
              Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Prefs.AVAILABLE_VOICES.forEach { voice ->
              val selected = state.voiceName == voice
              Row(
                modifier =
                  Modifier.clip(RoundedCornerShape(14.dp))
                    .background(
                      if (selected) JarvisTheme.HudCyan.copy(alpha = 0.18f)
                      else JarvisTheme.HudSurfaceElevated,
                    )
                    .border(
                      width = 1.dp,
                      color = if (selected) JarvisTheme.HudCyan else JarvisTheme.HudBorder,
                      shape = RoundedCornerShape(14.dp),
                    )
                    .clickable { onSelectVoice(voice) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                if (selected) {
                  Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = JarvisTheme.HudCyan,
                    modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                  text = Prefs.voiceLabel(voice),
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (selected) JarvisTheme.HudCyan else JarvisTheme.HudTextPrimary,
                  fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
              }
            }
          }
        }

        // 2b. Sonic Voice Selection (Female voices first)
        HudCard(
          icon = Icons.Outlined.RecordVoiceOver,
          title = "Sonic ki Awaaz (Female)",
          subtitle = "Sonic ke liye pyaari female awaaz chuno (Aoede, Leda, Kore, Zephyr).",
        ) {
          Row(
            modifier =
              Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Prefs.SONIC_RECOMMENDED_VOICES.forEach { voice ->
              val selected = state.sonicVoiceName == voice
              Row(
                modifier =
                  Modifier.clip(RoundedCornerShape(14.dp))
                    .background(
                      if (selected) JarvisTheme.SonicAccent.copy(alpha = 0.22f)
                      else JarvisTheme.HudSurfaceElevated,
                    )
                    .border(
                      width = 1.dp,
                      color = if (selected) JarvisTheme.SonicAccent else JarvisTheme.HudBorder,
                      shape = RoundedCornerShape(14.dp),
                    )
                    .clickable { onSelectSonicVoice(voice) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                if (selected) {
                  Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = JarvisTheme.SonicOrbSpeakTop,
                    modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                  text = Prefs.voiceLabel(voice),
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (selected) JarvisTheme.SonicOrbSpeakTop else JarvisTheme.HudTextPrimary,
                  fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
              }
            }
          }
        }

        // 3. Masked API Key (Last 4 visible, eye button reveals full)
        HudCard(
          icon = Icons.Outlined.Key,
          title = "Gemini API Key",
          subtitle = "Key phone me encrypted rehti hai aur Logs me kabhi nahi chhapti.",
        ) {
          if (!isEditingKey && state.apiKey.isNotEmpty()) {
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(14.dp))
                  .background(JarvisTheme.HudSurfaceElevated)
                  .border(1.dp, JarvisTheme.HudBorder, RoundedCornerShape(14.dp))
                  .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = if (showFullKey) state.apiKey else Prefs.maskKey(state.apiKey),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp),
                color = JarvisTheme.HudCyan,
                modifier = Modifier.weight(1f),
                maxLines = 1,
              )
              IconButton(
                onClick = { showFullKey = !showFullKey },
                modifier = Modifier.testTag("toggle_key_visibility_button"),
              ) {
                Icon(
                  imageVector =
                    if (showFullKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                  contentDescription = stringResource(R.string.cd_toggle_api_key_visibility),
                  tint = JarvisTheme.HudTextSecondary,
                )
              }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              TextButton(
                onClick = {
                  keyDraft = state.apiKey
                  isEditingKey = true
                  keySavedBanner = false
                },
              ) {
                Text("Badlo", color = JarvisTheme.HudCyan)
              }
              if (keySavedBanner) {
                Text(
                  text = "Save ho gayi",
                  style = MaterialTheme.typography.bodySmall,
                  color = JarvisTheme.HudSuccess,
                  modifier = Modifier.align(Alignment.CenterVertically),
                )
              }
            }
          } else {
            OutlinedTextField(
              value = keyDraft,
              onValueChange = {
                keyDraft = it
                keySavedBanner = false
              },
              singleLine = true,
              visualTransformation =
                if (showFullKey) VisualTransformation.None else PasswordVisualTransformation(),
              placeholder = { Text("AIza... yahan paste karo", color = JarvisTheme.HudTextSecondary) },
              trailingIcon = {
                IconButton(onClick = { showFullKey = !showFullKey }) {
                  Icon(
                    imageVector =
                      if (showFullKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = stringResource(R.string.cd_toggle_api_key_visibility),
                    tint = JarvisTheme.HudTextSecondary,
                  )
                }
              },
              colors = hudTextFieldColors(),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().testTag("api_key_input"),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(
              onClick = {
                onSaveApiKey(keyDraft)
                showFullKey = false
                isEditingKey = keyDraft.isBlank()
                keySavedBanner = true
              },
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = JarvisTheme.HudCyan,
                  contentColor = JarvisTheme.HudBg,
                ),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().height(48.dp).testTag("save_api_key_button"),
            ) {
              Text("Key Save Karo", fontWeight = FontWeight.Bold)
            }
          }
        }

        // 4. Memories ("Yaadein")
        HudNavCard(
          icon = Icons.Outlined.Psychology,
          title = "Yaadein",
          subtitle = "${state.memories.size} / ${Memory.MAX_ENTRIES} save ki gayi baatein — dekho ya hatao.",
          badgeText = "${state.memories.size}",
          badgeColor = JarvisTheme.HudBlue,
          onClick = onOpenMemories,
          testTag = "memories_button",
        )

        // 5. Accessibility Status & Enable Button
        HudCard(
          icon = Icons.Outlined.AccessibilityNew,
          title = "Accessibility",
          subtitle = "WhatsApp pe Send dabane aur YouTube pe pehla gaana chalane ke liye zaroori.",
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Box(
                modifier =
                  Modifier.size(10.dp)
                    .clip(CircleShape)
                    .background(
                      if (state.isAccessibilityEnabled) JarvisTheme.HudSuccess
                      else JarvisTheme.HudError,
                    ),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = if (state.isAccessibilityEnabled) "ON hai" else "Band hai",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color =
                  if (state.isAccessibilityEnabled) JarvisTheme.HudSuccess
                  else JarvisTheme.HudError,
              )
            }

            Button(
              onClick = onOpenAccessibilitySettings,
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = JarvisTheme.HudSurfaceElevated,
                  contentColor = JarvisTheme.HudCyan,
                ),
              shape = RoundedCornerShape(14.dp),
              modifier =
                Modifier.border(1.dp, JarvisTheme.HudCyan.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                  .height(48.dp)
                  .testTag("accessibility_button"),
            ) {
              Text("Accessibility on karo", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            }
          }
        }

        // 5b. Wake Up Mode
        HudCard(
          icon = Icons.Outlined.RecordVoiceOver,
          title = "Wake Up Mode",
          subtitle = "'Wake up ${state.assistantName}' ya '${state.assistantName}' bolte hi app apne-aap jag jayega.",
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Box(
                modifier =
                  Modifier.size(10.dp)
                    .clip(CircleShape)
                    .background(
                      if (state.wakeWordEnabled) JarvisTheme.HudSuccess
                      else JarvisTheme.HudTextSecondary,
                    ),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = if (state.wakeWordEnabled) "ON hai" else "Band hai",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color =
                  if (state.wakeWordEnabled) JarvisTheme.HudSuccess
                  else JarvisTheme.HudTextSecondary,
              )
            }

            Button(
              onClick = { onToggleWakeWord(!state.wakeWordEnabled) },
              colors =
                ButtonDefaults.buttonColors(
                  containerColor =
                    if (state.wakeWordEnabled) JarvisTheme.HudError.copy(alpha = 0.2f)
                    else JarvisTheme.HudSurfaceElevated,
                  contentColor =
                    if (state.wakeWordEnabled) JarvisTheme.HudError
                    else JarvisTheme.HudCyan,
                ),
              shape = RoundedCornerShape(14.dp),
              modifier =
                Modifier.border(
                  1.dp,
                  if (state.wakeWordEnabled) JarvisTheme.HudError.copy(alpha = 0.6f)
                  else JarvisTheme.HudCyan.copy(alpha = 0.6f),
                  RoundedCornerShape(14.dp),
                )
                  .height(48.dp)
                  .testTag("wake_word_toggle_button"),
            ) {
              Text(
                text = if (state.wakeWordEnabled) "Band karo" else "On karo",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }

        // 6. Sanitized Logs
        HudNavCard(
          icon = Icons.Outlined.Terminal,
          title = "Logs",
          subtitle = "Connection aur tool calls ka sanitized record (API key hamesha chhupi).",
          badgeText = "VIEW",
          badgeColor = JarvisTheme.HudCyan,
          onClick = onOpenLogs,
          testTag = "logs_button",
        )

        Spacer(modifier = Modifier.height(16.dp))
      }
    }
  }
}

@Composable
fun MemoriesScreen(
  memories: List<MemoryEntry>,
  onBack: () -> Unit,
  onDelete: (MemoryEntry) -> Unit,
) {
  Box(modifier = Modifier.fillMaxSize().background(JarvisTheme.HudBg)) {
    Column(
      modifier =
        Modifier.fillMaxSize()
          .statusBarsPadding()
          .navigationBarsPadding()
          .widthIn(max = 640.dp)
          .align(Alignment.Center),
    ) {
      HudTopBar(title = "YAADEIN", onBack = onBack)

      if (memories.isEmpty()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Icon(
              imageVector = Icons.Outlined.Psychology,
              contentDescription = null,
              tint = JarvisTheme.HudCyan.copy(alpha = 0.7f),
              modifier = Modifier.size(48.dp),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
              text = "Abhi koi yaad save nahi hai",
              style = MaterialTheme.typography.titleMedium,
              color = JarvisTheme.HudTextPrimary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = "Jarvis se bolo: 'Yaad rakho mera naam Hunter hai'.",
              style = MaterialTheme.typography.bodySmall,
              color = JarvisTheme.HudTextSecondary,
            )
          }
        }
      } else {
        LazyColumn(
          modifier = Modifier.weight(1f),
          contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          items(memories.reversed(), key = { "${it.time}_${it.text}" }) { entry ->
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(JarvisTheme.HudCardRadius))
                  .background(JarvisTheme.HudSurface)
                  .border(1.dp, JarvisTheme.HudBorder, RoundedCornerShape(JarvisTheme.HudCardRadius))
                  .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = entry.text,
                  style = MaterialTheme.typography.bodyMedium,
                  color = JarvisTheme.HudTextPrimary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                  text = entry.formattedTime(),
                  style = MaterialTheme.typography.labelSmall,
                  color = JarvisTheme.HudTextSecondary,
                )
              }
              IconButton(
                onClick = { onDelete(entry) },
                modifier = Modifier.testTag("delete_memory_button"),
              ) {
                Icon(
                  imageVector = Icons.Outlined.DeleteOutline,
                  contentDescription = stringResource(R.string.cd_delete_memory),
                  tint = JarvisTheme.HudError,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun LogsScreen(
  logs: List<LogEntry>,
  onBack: () -> Unit,
  onClear: () -> Unit,
) {
  Box(modifier = Modifier.fillMaxSize().background(JarvisTheme.HudBg)) {
    Column(
      modifier =
        Modifier.fillMaxSize()
          .statusBarsPadding()
          .navigationBarsPadding()
          .widthIn(max = 640.dp)
          .align(Alignment.Center),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("back_button")) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.cd_back_button),
            tint = JarvisTheme.HudCyan,
          )
        }
        Text(
          text = "LOGS",
          style = MaterialTheme.typography.titleMedium.copy(letterSpacing = 3.sp),
          color = JarvisTheme.HudTextPrimary,
          modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onClear, modifier = Modifier.testTag("clear_logs_button")) {
          Icon(
            imageVector = Icons.Outlined.DeleteOutline,
            contentDescription = stringResource(R.string.cd_clear_logs),
            tint = JarvisTheme.HudTextSecondary,
          )
        }
      }

      if (logs.isEmpty()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          Text(
            text = "Abhi koi log nahi hai.",
            style = MaterialTheme.typography.bodyMedium,
            color = JarvisTheme.HudTextSecondary,
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier.weight(1f),
          contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          items(logs.reversed()) { entry ->
            val levelColor =
              when (entry.level) {
                "E" -> JarvisTheme.HudError
                "W" -> JarvisTheme.HudWarning
                "I" -> JarvisTheme.HudCyan
                else -> JarvisTheme.HudTextSecondary
              }
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .background(JarvisTheme.HudSurface)
                  .padding(horizontal = 10.dp, vertical = 7.dp),
              verticalAlignment = Alignment.Top,
            ) {
              Text(
                text = entry.timestamp,
                style = MaterialTheme.typography.labelSmall,
                color = JarvisTheme.HudTextSecondary,
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = "[${entry.tag}] ${entry.message}",
                style = MaterialTheme.typography.labelSmall,
                color = levelColor,
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun HudTopBar(title: String, onBack: () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(onClick = onBack, modifier = Modifier.testTag("back_button")) {
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
        contentDescription = stringResource(R.string.cd_back_button),
        tint = JarvisTheme.HudCyan,
      )
    }
    Text(
      text = title,
      style = MaterialTheme.typography.titleMedium.copy(letterSpacing = 3.sp),
      color = JarvisTheme.HudTextPrimary,
    )
  }
}

@Composable
private fun HudCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  content: @Composable () -> Unit,
) {
  Column(
    modifier =
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(JarvisTheme.HudCardRadius))
        .background(JarvisTheme.HudSurface)
        .border(1.dp, JarvisTheme.HudBorder, RoundedCornerShape(JarvisTheme.HudCardRadius))
        .padding(18.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = JarvisTheme.HudCyan,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(10.dp))
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = JarvisTheme.HudTextPrimary,
      )
    }
    Spacer(modifier = Modifier.height(4.dp))
    Text(
      text = subtitle,
      style = MaterialTheme.typography.bodySmall,
      color = JarvisTheme.HudTextSecondary,
    )
    Spacer(modifier = Modifier.height(14.dp))
    content()
  }
}

@Composable
private fun HudNavCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  badgeText: String,
  badgeColor: Color,
  onClick: () -> Unit,
  testTag: String,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(JarvisTheme.HudCardRadius))
        .background(JarvisTheme.HudSurface)
        .border(1.dp, JarvisTheme.HudBorder, RoundedCornerShape(JarvisTheme.HudCardRadius))
        .testTag(testTag)
        .clickable(onClick = onClick)
        .padding(18.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = JarvisTheme.HudCyan,
      modifier = Modifier.size(22.dp),
    )
    Spacer(modifier = Modifier.width(12.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = JarvisTheme.HudTextPrimary,
      )
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = JarvisTheme.HudTextSecondary,
      )
    }
    Spacer(modifier = Modifier.width(8.dp))
    Box(
      modifier =
        Modifier.clip(RoundedCornerShape(10.dp))
          .background(badgeColor.copy(alpha = 0.16f))
          .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
      Text(
        text = badgeText,
        style = MaterialTheme.typography.labelSmall,
        color = badgeColor,
      )
    }
    Spacer(modifier = Modifier.width(4.dp))
    Icon(
      imageVector = Icons.Rounded.ChevronRight,
      contentDescription = null,
      tint = JarvisTheme.HudTextSecondary,
    )
  }
}

@Composable
private fun hudTextFieldColors() =
  OutlinedTextFieldDefaults.colors(
    focusedBorderColor = JarvisTheme.HudCyan,
    unfocusedBorderColor = JarvisTheme.HudBorder,
    focusedTextColor = JarvisTheme.HudTextPrimary,
    unfocusedTextColor = JarvisTheme.HudTextPrimary,
    cursorColor = JarvisTheme.HudCyan,
    focusedContainerColor = JarvisTheme.HudSurfaceElevated,
    unfocusedContainerColor = JarvisTheme.HudSurfaceElevated,
  )
