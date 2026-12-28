package com.example

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Flag-gated AccessibilityService scoped strictly to WhatsApp and YouTube.
 * Never clicks anything unless explicitly armed by a voice tool call.
 */
class JarvisAccessibilityService : AccessibilityService() {
  private val handler = Handler(Looper.getMainLooper())
  private var youtubePollRunnable: Runnable? = null
  private var socialPollRunnable: Runnable? = null

  override fun onServiceConnected() {
    super.onServiceConnected()
    instance = this
    _isConnected.value = true
    AppLog.i(TAG, "AccessibilityService connected")
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    val pkg = event?.packageName?.toString() ?: return
    val now = System.currentTimeMillis()

    if (pkg == PKG_WHATSAPP && now <= whatsappArmedUntilMs) {
      attemptWhatsAppSend()
    } else if (pkg == PKG_WHATSAPP && now <= whatsappCallArmedUntilMs) {
      attemptWhatsAppCall()
    } else if (pkg == PKG_YOUTUBE && now <= youtubeArmedUntilMs) {
      attemptYouTubeClick()
    } else if (pkg == socialTargetPackage && now <= socialArmedUntilMs) {
      attemptSocialMessageStep()
    }
  }

  override fun onInterrupt() {
    AppLog.w(TAG, "AccessibilityService interrupted")
  }

  override fun onDestroy() {
    stopYouTubePolling()
    stopSocialPolling()
    instance = null
    _isConnected.value = false
    super.onDestroy()
  }

  private fun attemptWhatsAppSend() {
    val root = rootInActiveWindow ?: return
    if (root.packageName?.toString() != PKG_WHATSAPP) return

    val byId = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send")
    val target =
      byId.firstOrNull { it.isVisibleToUser && it.isClickable }
        ?: findSendByDescription(root)

    if (target != null) {
      val clicked = clickNodeOrParent(target)
      if (clicked) {
        AppLog.i(TAG, "WhatsApp Send button clicked")
        val cb = whatsappCallback
        clearWhatsAppArm()
        cb?.invoke(true)
      }
    }
  }

  private fun attemptWhatsAppCall() {
    val root = rootInActiveWindow ?: return
    if (root.packageName?.toString() != PKG_WHATSAPP) return

    val isVideo = whatsappCallIsVideo
    val candidateIds =
      if (isVideo) {
        listOf(
          "com.whatsapp:id/menuitem_video_call",
          "com.whatsapp:id/video_call",
          "com.whatsapp:id/call_video",
        )
      } else {
        listOf(
          "com.whatsapp:id/menuitem_call",
          "com.whatsapp:id/voice_call",
          "com.whatsapp:id/call_voice",
        )
      }

    var target: AccessibilityNodeInfo? = null
    for (id in candidateIds) {
      val found = root.findAccessibilityNodeInfosByViewId(id)
      val match = found.firstOrNull { it.isVisibleToUser }
      if (match != null) {
        target = match
        break
      }
    }

    if (target == null) {
      target = findCallButtonByDescription(root, isVideo)
    }

    if (target != null) {
      val clicked = clickNodeOrParent(target)
      if (clicked) {
        AppLog.i(TAG, "WhatsApp ${if (isVideo) "Video" else "Voice"} call button clicked")
        // If WhatsApp shows a confirmation dialog next, handle it on the subsequent window event
        if (whatsappCallStage == 0) {
          whatsappCallStage = 1
          val cb = whatsappCallCallback
          clearWhatsAppCallArm()
          cb?.invoke(true)
        }
      }
    }
  }

  private fun findCallButtonByDescription(
    node: AccessibilityNodeInfo?,
    isVideo: Boolean,
  ): AccessibilityNodeInfo? {
    if (node == null) return null
    if (node.isVisibleToUser) {
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val combined = "$desc $text".trim()
      val matches =
        if (isVideo) {
          combined.contains("video call") || combined.contains("start video call")
        } else {
          (combined.contains("voice call") ||
            combined.contains("audio call") ||
            desc == "call" ||
            text == "call") &&
            !combined.contains("video") &&
            !combined.contains("missed") &&
            !combined.contains("history")
        }
      if (matches) {
        return node
      }
    }
    for (i in 0 until node.childCount) {
      val found = findCallButtonByDescription(node.getChild(i), isVideo)
      if (found != null) return found
    }
    return null
  }

  private fun findSendByDescription(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
    if (node == null) return null
    val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT)
    val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT)
    if (node.isVisibleToUser && (desc == "send" || text == "send")) {
      return node
    }
    for (i in 0 until node.childCount) {
      val found = findSendByDescription(node.getChild(i))
      if (found != null) return found
    }
    return null
  }

  private fun startYouTubePollingInternal() {
    stopYouTubePolling()
    val runnable =
      object : Runnable {
        override fun run() {
          val now = System.currentTimeMillis()
          if (now > youtubeArmedUntilMs) {
            val cb = youtubeCallback
            clearYouTubeArm()
            cb?.invoke(null)
            return
          }
          val clicked = attemptYouTubeClick()
          if (!clicked && now <= youtubeArmedUntilMs) {
            handler.postDelayed(this, YOUTUBE_POLL_INTERVAL_MS)
          }
        }
      }
    youtubePollRunnable = runnable
    handler.postDelayed(runnable, YOUTUBE_POLL_INTERVAL_MS)
  }

  private fun stopYouTubePolling() {
    youtubePollRunnable?.let { handler.removeCallbacks(it) }
    youtubePollRunnable = null
  }

  private fun attemptYouTubeClick(): Boolean {
    if (System.currentTimeMillis() > youtubeArmedUntilMs) return false
    val root = rootInActiveWindow ?: return false
    if (root.packageName?.toString() != PKG_YOUTUBE) return false

    val candidates = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
    collectYouTubeVideos(root, candidates)
    val first = candidates.firstOrNull() ?: return false

    val clicked = clickNodeOrParent(first.first)
    if (clicked) {
      val title = first.second
      AppLog.i(TAG, "YouTube video clicked: $title")
      val cb = youtubeCallback
      clearYouTubeArm()
      stopYouTubePolling()
      cb?.invoke(title)
      return true
    }
    return false
  }

  private fun collectYouTubeVideos(
    node: AccessibilityNodeInfo?,
    out: MutableList<Pair<AccessibilityNodeInfo, String>>,
  ) {
    if (node == null || out.isNotEmpty()) return
    val desc = node.contentDescription?.toString()?.trim().orEmpty()
    val text = node.text?.toString()?.trim().orEmpty()
    val combined = "$desc $text".trim()
    val lower = combined.lowercase(Locale.ROOT)

    val isAdOrShort =
      AD_KEYWORDS.any { Regex("\\b$it\\b").containsMatchIn(lower) } ||
        lower.contains("shorts") ||
        lower.contains("#shorts")

    if (node.isVisibleToUser && !isAdOrShort && isLikelyRealVideoDescription(desc)) {
      val title = extractCleanTitle(desc)
      if (title.isNotBlank()) {
        out.add(node to title)
        return
      }
    }

    // Skip entire sponsored/ad/shorts containers
    if (
      (lower == "sponsored" || lower == "ad" || lower == "promoted" || lower == "shorts") &&
        node.childCount > 0
    ) {
      return
    }

    for (i in 0 until node.childCount) {
      collectYouTubeVideos(node.getChild(i), out)
      if (out.isNotEmpty()) return
    }
  }

  private fun isLikelyRealVideoDescription(desc: String): Boolean {
    if (desc.length < 18) return false
    val lower = desc.lowercase(Locale.ROOT)
    val hasViews = lower.contains("view") || lower.contains("views")
    val hasDuration =
      lower.contains("minute") ||
        lower.contains("second") ||
        lower.contains("hour") ||
        DURATION_REGEX.containsMatchIn(desc)
    return hasViews && hasDuration
  }

  private fun extractCleanTitle(desc: String): String {
    val firstSegment =
      desc
        .split(" - ", " • ", " by ", "\n")
        .firstOrNull { it.isNotBlank() }
        ?.trim()
        ?: desc.trim()
    return firstSegment.take(80)
  }

  // === Flag-gated auto-messaging for Facebook Messenger, Telegram, and Instagram ===

  private fun startSocialPollingInternal() {
    stopSocialPolling()
    val runnable =
      object : Runnable {
        override fun run() {
          val now = System.currentTimeMillis()
          if (now > socialArmedUntilMs) {
            val cb = socialCallback
            val appLabel = socialAppLabel
            val stageHint = socialStage.userHint(appLabel)
            clearSocialMessageArm()
            cb?.invoke(false, stageHint)
            return
          }
          val finished = attemptSocialMessageStep()
          if (!finished && now <= socialArmedUntilMs) {
            handler.postDelayed(this, SOCIAL_POLL_INTERVAL_MS)
          }
        }
      }
    socialPollRunnable = runnable
    handler.postDelayed(runnable, SOCIAL_INITIAL_DELAY_MS)
  }

  private fun stopSocialPolling() {
    socialPollRunnable?.let { handler.removeCallbacks(it) }
    socialPollRunnable = null
  }

  private fun attemptSocialMessageStep(): Boolean {
    val now = System.currentTimeMillis()
    if (now > socialArmedUntilMs) return true
    if (now - socialLastActionAtMs < SOCIAL_ACTION_COOLDOWN_MS) return false

    val targetPkg = socialTargetPackage ?: return true
    val root = rootInActiveWindow ?: return false
    if (root.packageName?.toString() != targetPkg) return false

    return try {
      when (socialStage) {
        SocialStage.OPEN_DM_LIST -> handleOpenDmList(root, targetPkg, now)
        SocialStage.OPEN_SEARCH -> handleOpenSearch(root, targetPkg, now)
        SocialStage.TYPE_RECIPIENT -> handleTypeRecipient(root, now)
        SocialStage.PICK_RECIPIENT -> handlePickRecipient(root, now)
        SocialStage.TYPE_MESSAGE -> handleTypeMessage(root, targetPkg, now)
        SocialStage.CLICK_SEND -> handleClickSend(root, targetPkg)
      }
    } catch (e: Exception) {
      AppLog.w(TAG, "Social step ${socialStage.name} failed safely: ${e.message}")
      false
    }
  }

  private fun handleOpenDmList(
    root: AccessibilityNodeInfo,
    targetPkg: String,
    now: Long,
  ): Boolean {
    // Only Instagram needs explicit navigation into DMs.
    if (targetPkg != PKG_INSTAGRAM) {
      socialStage = SocialStage.OPEN_SEARCH
      return false
    }

    // Already inside DM composer (rare direct resume) or DM list?
    if (findMessageComposer(root, targetPkg) != null && findRecipientInHeader(root, socialRecipientName)) {
      socialStage = SocialStage.TYPE_MESSAGE
      return false
    }
    if (isLikelyInstagramDmList(root)) {
      socialStage = SocialStage.OPEN_SEARCH
      return handleOpenSearch(root, targetPkg, now)
    }

    val dmIcon = findInstagramDmButton(root)
    if (dmIcon != null && clickNodeOrParent(dmIcon)) {
      socialLastActionAtMs = now
      socialStage = SocialStage.OPEN_SEARCH
      AppLog.i(TAG, "Instagram DM icon clicked")
      return false
    }

    // If user left Instagram on Profile/Reels/Explore tab without top-right DM icon, return to Home first.
    if (!socialTriedHomeTab && now - socialArmedAtMs > 1800L) {
      val homeTab = findInstagramHomeTab(root)
      if (homeTab != null && clickNodeOrParent(homeTab)) {
        socialTriedHomeTab = true
        socialLastActionAtMs = now
        AppLog.i(TAG, "Instagram Home tab clicked to locate DM icon")
      }
    }
    return false
  }

  private fun handleOpenSearch(
    root: AccessibilityNodeInfo,
    targetPkg: String,
    now: Long,
  ): Boolean {
    // If search input is already visible on screen, type recipient right away.
    val existingSearchInput = findSearchEditText(root)
    if (existingSearchInput != null) {
      socialStage = SocialStage.TYPE_RECIPIENT
      return handleTypeRecipient(root, now)
    }

    val searchTrigger = findSearchTrigger(root, targetPkg)
    if (searchTrigger != null && clickNodeOrParent(searchTrigger)) {
      socialLastActionAtMs = now
      socialStage = SocialStage.TYPE_RECIPIENT
      AppLog.i(TAG, "$socialAppLabel search button clicked")
      return false
    }
    return false
  }

  private fun handleTypeRecipient(
    root: AccessibilityNodeInfo,
    now: Long,
  ): Boolean {
    val input = findSearchEditText(root) ?: findAnyEditableText(root, excludePassword = true) ?: return false
    val query = socialRecipientName
    if (query.isBlank()) return false

    focusNodeSafe(input)
    val typed = setNodeTextSafe(input, query)
    if (typed) {
      socialLastActionAtMs = now
      socialStage = SocialStage.PICK_RECIPIENT
      socialPickAttempts = 0
      AppLog.i(TAG, "$socialAppLabel recipient query entered")
    }
    return false
  }

  private fun handlePickRecipient(
    root: AccessibilityNodeInfo,
    now: Long,
  ): Boolean {
    socialPickAttempts++
    // Allow brief window for search results list to populate before picking.
    if (socialPickAttempts == 1 && now - socialLastActionAtMs < SOCIAL_SEARCH_SETTLE_MS) {
      return false
    }

    val match = findBestRecipientResult(root, socialRecipientName)
    if (match != null && clickNodeOrParent(match)) {
      socialLastActionAtMs = now
      socialStage = SocialStage.TYPE_MESSAGE
      AppLog.i(TAG, "$socialAppLabel recipient result clicked")
      return false
    }

    // If search input was somehow closed or cleared, retry opening search once.
    if (socialPickAttempts >= 10 && findSearchEditText(root) == null && findMessageComposer(root, socialTargetPackage.orEmpty()) != null) {
      socialStage = SocialStage.TYPE_MESSAGE
    }
    return false
  }

  private fun handleTypeMessage(
    root: AccessibilityNodeInfo,
    targetPkg: String,
    now: Long,
  ): Boolean {
    val composer = findMessageComposer(root, targetPkg) ?: return false
    val message = socialMessageText
    if (message.isBlank()) return false

    focusNodeSafe(composer)
    val typed = setNodeTextSafe(composer, message)
    if (typed) {
      socialLastActionAtMs = now
      socialStage = SocialStage.CLICK_SEND
      AppLog.i(TAG, "$socialAppLabel message typed")
    }
    return false
  }

  private fun handleClickSend(
    root: AccessibilityNodeInfo,
    targetPkg: String,
  ): Boolean {
    val sendBtn = findSocialSendButton(root, targetPkg) ?: return false
    if (clickNodeOrParent(sendBtn)) {
      val cb = socialCallback
      val appLabel = socialAppLabel
      val recipient = socialRecipientName
      AppLog.i(TAG, "$appLabel Send button clicked")
      clearSocialMessageArm()
      cb?.invoke(true, "$appLabel par $recipient ko message bhej diya")
      return true
    }
    return false
  }

  private fun isLikelyInstagramDmList(root: AccessibilityNodeInfo): Boolean {
    var hasMessagesHeader = false
    var hasDmTabKeyword = false
    walkVisibleNodes(root) { node ->
      val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
      if (id.contains("direct_inbox") || id.contains("inbox_search") || id.contains("row_search")) {
        hasMessagesHeader = true
        hasDmTabKeyword = true
      }
      if (text == "primary" || text == "general" || text == "requests" || text == "messages" || text == "your note") {
        hasDmTabKeyword = true
      }
      if (desc.contains("new message") || desc.contains("create new message") || id.contains("header_action_button")) {
        hasMessagesHeader = true
      }
    }
    return hasMessagesHeader && hasDmTabKeyword
  }

  private fun findInstagramDmButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    val idCandidates =
      listOf(
        "com.instagram.android:id/action_bar_inbox_button",
        "com.instagram.android:id/direct_tab",
        "com.instagram.android:id/inbox_button",
      )
    for (id in idCandidates) {
      val found = root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser }
      if (found != null) return found
    }

    val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
    val rect = Rect()
    var best: AccessibilityNodeInfo? = null
    walkVisibleNodes(root) { node ->
      if (best != null) return@walkVisibleNodes
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
      node.getBoundsInScreen(rect)
      val inTopArea = rect.top < screenHeight * 0.22f
      val isDmDesc =
        desc == "direct" ||
          desc == "messages" ||
          desc == "messenger" ||
          desc.contains("unread message") ||
          desc.contains("direct messages") ||
          desc.contains("open messages")
      val isDmId = id.contains("inbox_button") || id.contains("action_bar_inbox")
      if ((inTopArea && isDmDesc) || isDmId) {
        best = node
      }
    }
    return best
  }

  private fun findInstagramHomeTab(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    val byId = root.findAccessibilityNodeInfosByViewId("com.instagram.android:id/feed_tab")
    byId.firstOrNull { it.isVisibleToUser }?.let { return it }

    val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
    val rect = Rect()
    var found: AccessibilityNodeInfo? = null
    walkVisibleNodes(root) { node ->
      if (found != null) return@walkVisibleNodes
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      if (desc == "home") {
        node.getBoundsInScreen(rect)
        if (rect.bottom > screenHeight * 0.80f) {
          found = node
        }
      }
    }
    return found
  }

  private fun findSearchTrigger(root: AccessibilityNodeInfo, targetPkg: String): AccessibilityNodeInfo? {
    val idCandidates =
      when (targetPkg) {
        PKG_FACEBOOK_MESSENGER ->
          listOf(
            "com.facebook.orca:id/search_bar",
            "com.facebook.orca:id/search_text",
            "com.facebook.orca:id/inbox_search_bar",
          )
        PKG_INSTAGRAM ->
          listOf(
            "com.instagram.android:id/search_row",
            "com.instagram.android:id/row_search_edit_text",
            "com.instagram.android:id/direct_inbox_search_bar",
          )
        else ->
          listOf(
            "$targetPkg:id/search",
            "$targetPkg:id/menu_search",
            "$targetPkg:id/search_button",
          )
      }

    for (id in idCandidates) {
      val found = root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser }
      if (found != null) return found
    }

    val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
    val rect = Rect()
    var bestNode: AccessibilityNodeInfo? = null
    var bestScore = 0

    walkVisibleNodes(root) { node ->
      if (node.isPassword) return@walkVisibleNodes
      node.getBoundsInScreen(rect)
      // Never tap bottom navigation bar tabs (e.g. Instagram "Search and explore")
      if (rect.top > screenHeight * 0.82f) return@walkVisibleNodes

      val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val hint = node.hintText?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
      val combined = "$text $desc $hint".trim()

      if (combined.contains("search and explore") || combined == "explore") return@walkVisibleNodes

      val score =
        when {
          desc == "search" || text == "search" -> 100
          id.contains("search") && (node.isClickable || node.isEditable) -> 90
          combined.startsWith("search") && combined.length <= 36 -> 80
          combined.contains("ask meta ai or search") || combined.contains("search meta ai") -> 75
          combined.contains("search") && rect.top < screenHeight * 0.25f -> 65
          else -> 0
        }

      if (score > bestScore) {
        bestScore = score
        bestNode = node
      }
    }
    return bestNode
  }

  private fun findSearchEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var best: AccessibilityNodeInfo? = null
    var bestScore = 0
    walkVisibleNodes(root) { node ->
      if (node.isPassword || !node.isEditable && !node.className.toString().contains("EditText")) {
        return@walkVisibleNodes
      }
      val hint = node.hintText?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
      val combined = "$hint $desc $text $id"
      val score =
        when {
          combined.contains("search") -> 100
          combined.contains("find") -> 80
          combined.contains("meta ai") -> 75
          node.isFocused -> 60
          else -> 0
        }
      if (score > bestScore) {
        bestScore = score
        best = node
      }
    }
    return best
  }

  private fun findAnyEditableText(
    root: AccessibilityNodeInfo,
    excludePassword: Boolean,
  ): AccessibilityNodeInfo? {
    var found: AccessibilityNodeInfo? = null
    walkVisibleNodes(root) { node ->
      if (found != null) return@walkVisibleNodes
      if (excludePassword && node.isPassword) return@walkVisibleNodes
      if (node.isEditable || node.className?.toString()?.contains("EditText") == true) {
        found = node
      }
    }
    return found
  }

  private fun findBestRecipientResult(
    root: AccessibilityNodeInfo,
    rawQuery: String,
  ): AccessibilityNodeInfo? {
    val query = rawQuery.trim().lowercase(Locale.ROOT).removePrefix("@")
    if (query.isEmpty()) return null
    val tokens = query.split(Regex("\\s+")).filter { it.length >= 2 }

    val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
    val rect = Rect()
    var bestNode: AccessibilityNodeInfo? = null
    var bestScore = 0

    walkVisibleNodes(root) { node ->
      if (node.isPassword || node.isEditable || node.className?.toString()?.contains("EditText") == true) {
        return@walkVisibleNodes
      }
      node.getBoundsInScreen(rect)
      // Skip top search/header area and very bottom nav bar
      if (rect.bottom < screenHeight * 0.14f || rect.top > screenHeight * 0.90f) {
        return@walkVisibleNodes
      }

      val text = node.text?.toString()?.trim().orEmpty()
      val desc = node.contentDescription?.toString()?.trim().orEmpty()
      val label = if (text.isNotEmpty()) text else desc
      val lower = label.lowercase(Locale.ROOT)
      if (lower.isEmpty() || lower.length > 80) return@walkVisibleNodes

      if (SOCIAL_SKIP_LABELS.contains(lower)) return@walkVisibleNodes
      if (lower.startsWith("search ") || lower.contains("meta ai") || lower.contains("see more results")) {
        return@walkVisibleNodes
      }
      // Avoid matching the exact query if the node is just a "Search for '<name>'" row
      if (lower.contains("search for") || lower.contains("find people")) return@walkVisibleNodes

      val score =
        when {
          lower == query -> 100
          lower.startsWith(query) -> 90
          lower.contains(query) -> 80
          tokens.isNotEmpty() && tokens.all { lower.contains(it) } -> 75
          tokens.isNotEmpty() && tokens.any { lower.contains(it) } -> 50
          else -> 0
        }

      if (score > bestScore && score >= 50) {
        bestScore = score
        bestNode = node
      }
    }
    return bestNode
  }

  private fun findRecipientInHeader(root: AccessibilityNodeInfo, rawQuery: String): Boolean {
    val query = rawQuery.trim().lowercase(Locale.ROOT).removePrefix("@")
    if (query.isEmpty()) return false
    val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
    val rect = Rect()
    var matched = false
    walkVisibleNodes(root) { node ->
      if (matched) return@walkVisibleNodes
      node.getBoundsInScreen(rect)
      if (rect.top > screenHeight * 0.16f) return@walkVisibleNodes
      val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      if (text.contains(query) || desc.contains(query)) {
        matched = true
      }
    }
    return matched
  }

  private fun findMessageComposer(
    root: AccessibilityNodeInfo,
    targetPkg: String,
  ): AccessibilityNodeInfo? {
    val idCandidates =
      when (targetPkg) {
        PKG_FACEBOOK_MESSENGER ->
          listOf(
            "com.facebook.orca:id/composer_input",
            "com.facebook.orca:id/text_input",
          )
        PKG_INSTAGRAM ->
          listOf(
            "com.instagram.android:id/row_thread_composer_edittext",
          )
        else -> emptyList()
      }
    for (id in idCandidates) {
      val found = root.findAccessibilityNodeInfosByViewId(id).firstOrNull {
        it.isVisibleToUser && !it.isPassword
      }
      if (found != null) return found
    }

    val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
    val rect = Rect()
    var best: AccessibilityNodeInfo? = null
    var bestScore = 0

    walkVisibleNodes(root) { node ->
      if (node.isPassword) return@walkVisibleNodes
      if (!node.isEditable && node.className?.toString()?.contains("EditText") != true) {
        return@walkVisibleNodes
      }
      val hint = node.hintText?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
      val combined = "$hint $text $desc $id"

      // Never type a message into a search box
      if (combined.contains("search")) return@walkVisibleNodes

      node.getBoundsInScreen(rect)
      val inLowerHalf = rect.top > screenHeight * 0.42f
      val score =
        when {
          combined.contains("composer") -> 100
          hint.contains("message") || hint.contains("write") || hint == "aa" -> 95
          desc.contains("message") || desc.contains("write") -> 85
          inLowerHalf -> 70
          else -> 0
        }
      if (score > bestScore) {
        bestScore = score
        best = node
      }
    }
    return best
  }

  private fun findSocialSendButton(
    root: AccessibilityNodeInfo,
    targetPkg: String,
  ): AccessibilityNodeInfo? {
    val idCandidates =
      when (targetPkg) {
        PKG_FACEBOOK_MESSENGER ->
          listOf(
            "com.facebook.orca:id/composer_send_button",
            "com.facebook.orca:id/send_button",
          )
        PKG_INSTAGRAM ->
          listOf(
            "com.instagram.android:id/row_thread_composer_button_send",
            "com.instagram.android:id/row_thread_composer_send_button_container",
            "com.instagram.android:id/send_button",
          )
        else -> emptyList()
      }
    for (id in idCandidates) {
      val found = root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser }
      if (found != null) return found
    }

    val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
    val rect = Rect()
    var best: AccessibilityNodeInfo? = null
    var bestScore = 0

    walkVisibleNodes(root) { node ->
      if (node.isEditable || node.className?.toString()?.contains("EditText") == true) {
        return@walkVisibleNodes
      }
      val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
      val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
      val combined = "$desc $text $id"

      if (
        combined.contains("voice") ||
          combined.contains("mic") ||
          combined.contains("emoji") ||
          combined.contains("sticker") ||
          combined.contains("gif") ||
          combined.contains("gallery") ||
          combined.contains("camera") ||
          combined.contains("send later") ||
          combined.contains("schedule") ||
          combined.contains("like") ||
          combined.contains("thumbs up")
      ) {
        return@walkVisibleNodes
      }

      node.getBoundsInScreen(rect)
      if (rect.top < screenHeight * 0.42f) return@walkVisibleNodes
      val isButtonLike = node.isClickable || node.parent?.isClickable == true
      val score =
        when {
          id.contains("composer") && id.contains("send") -> 100
          (desc == "send" || desc == "send message") && isButtonLike -> 98
          text == "send" && isButtonLike -> 92
          desc.startsWith("send") && isButtonLike -> 85
          id.endsWith("/send") || id.contains("send_button") -> 85
          else -> 0
        }
      if (score > bestScore) {
        bestScore = score
        best = node
      }
    }
    return best
  }

  private fun walkVisibleNodes(
    root: AccessibilityNodeInfo?,
    maxNodes: Int = 600,
    visitor: (AccessibilityNodeInfo) -> Unit,
  ) {
    if (root == null) return
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    var visited = 0
    while (queue.isNotEmpty() && visited < maxNodes) {
      val node = queue.removeFirst()
      visited++
      if (!node.isVisibleToUser) continue
      visitor(node)
      val count = node.childCount
      for (i in 0 until count) {
        val child = node.getChild(i) ?: continue
        queue.add(child)
      }
    }
  }

  private fun focusNodeSafe(node: AccessibilityNodeInfo) {
    try {
      node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
      node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    } catch (_: Exception) {
    }
  }

  private fun setNodeTextSafe(node: AccessibilityNodeInfo, text: String): Boolean {
    return try {
      val args = Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
      }
      node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    } catch (_: Exception) {
      false
    }
  }

  private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
    var current: AccessibilityNodeInfo? = node
    var depth = 0
    while (current != null && depth < 6) {
      if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
        return true
      }
      current = current.parent
      depth++
    }
    return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
  }

  companion object {
    private const val TAG = "JarvisA11y"
    const val PKG_WHATSAPP = "com.whatsapp"
    const val PKG_FACEBOOK_MESSENGER = "com.facebook.orca"
    const val PKG_TELEGRAM = "org.telegram.messenger"
    const val PKG_TELEGRAM_X = "org.thunderdog.challegram"
    const val PKG_TELEGRAM_WEB = "org.telegram.messenger.web"
    const val PKG_INSTAGRAM = "com.instagram.android"
    const val PKG_YOUTUBE = "com.google.android.youtube"
    const val WHATSAPP_TIMEOUT_MS = 10_000L
    const val YOUTUBE_TIMEOUT_MS = 15_000L
    const val SOCIAL_MSG_TIMEOUT_MS = 28_000L
    private const val YOUTUBE_POLL_INTERVAL_MS = 500L
    private const val SOCIAL_INITIAL_DELAY_MS = 700L
    private const val SOCIAL_POLL_INTERVAL_MS = 550L
    private const val SOCIAL_ACTION_COOLDOWN_MS = 450L
    private const val SOCIAL_SEARCH_SETTLE_MS = 900L

    private val SOCIAL_SKIP_LABELS =
      setOf(
        "search",
        "cancel",
        "clear",
        "back",
        "chats",
        "messages",
        "global search",
        "contacts",
        "recent",
        "suggested",
        "more people",
        "meta ai",
        "ask meta ai",
        "people",
        "groups",
        "primary",
        "general",
        "requests",
      )

    private val AD_KEYWORDS = listOf("ad", "sponsored", "promoted")
    private val DURATION_REGEX = Regex("\\b\\d{1,2}:\\d{2}\\b")

    private enum class SocialStage {
      OPEN_DM_LIST,
      OPEN_SEARCH,
      TYPE_RECIPIENT,
      PICK_RECIPIENT,
      TYPE_MESSAGE,
      CLICK_SEND;

      fun userHint(appLabel: String): String =
        when (this) {
          OPEN_DM_LIST -> "$appLabel ke DM/Messages screen nahi khul saki. App khol kar khud send karo."
          OPEN_SEARCH -> "$appLabel me Search button nahi mila. App me search karke khud bhej do."
          TYPE_RECIPIENT -> "$appLabel me search box nahi mila. Naam khud search karke bhej do."
          PICK_RECIPIENT -> "$appLabel me ye contact/user nahi mila. Sahi naam/username check karke dobara bolo."
          TYPE_MESSAGE -> "$appLabel me message box nahi mila. Chat khul gayi ho to message khud bhej do."
          CLICK_SEND -> "$appLabel me message type ho gaya par Send button nahi daba. Ek baar Send khud daba do."
        }
    }

    @Volatile private var instance: JarvisAccessibilityService? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    @Volatile private var whatsappArmedUntilMs = 0L
    @Volatile private var whatsappCallback: ((Boolean) -> Unit)? = null

    @Volatile private var whatsappCallArmedUntilMs = 0L
    @Volatile private var whatsappCallIsVideo = false
    @Volatile private var whatsappCallStage = 0
    @Volatile private var whatsappCallCallback: ((Boolean) -> Unit)? = null

    @Volatile private var youtubeArmedUntilMs = 0L
    @Volatile private var youtubeCallback: ((String?) -> Unit)? = null

    @Volatile private var socialArmedUntilMs = 0L
    @Volatile private var socialArmedAtMs = 0L
    @Volatile private var socialLastActionAtMs = 0L
    @Volatile private var socialTargetPackage: String? = null
    @Volatile private var socialAppLabel: String = ""
    @Volatile private var socialRecipientName: String = ""
    @Volatile private var socialMessageText: String = ""
    @Volatile private var socialStage: SocialStage = SocialStage.OPEN_SEARCH
    @Volatile private var socialPickAttempts: Int = 0
    @Volatile private var socialTriedHomeTab: Boolean = false
    @Volatile private var socialCallback: ((Boolean, String) -> Unit)? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var whatsappTimeoutRunnable: Runnable? = null
    private var whatsappCallTimeoutRunnable: Runnable? = null

    fun isServiceEnabled(context: Context): Boolean {
      if (_isConnected.value) return true
      val enabled =
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
      val expected = ComponentName(context, JarvisAccessibilityService::class.java).flattenToString()
      return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    fun armWhatsAppSend(onResult: (Boolean) -> Unit) {
      clearWhatsAppArm()
      whatsappCallback = onResult
      whatsappArmedUntilMs = System.currentTimeMillis() + WHATSAPP_TIMEOUT_MS
      val runnable = Runnable {
        if (whatsappCallback != null) {
          val cb = whatsappCallback
          clearWhatsAppArm()
          cb?.invoke(false)
        }
      }
      whatsappTimeoutRunnable = runnable
      timeoutHandler.postDelayed(runnable, WHATSAPP_TIMEOUT_MS)
      AppLog.i(TAG, "WhatsApp Send flag armed for 10s")
    }

    fun clearWhatsAppArm() {
      whatsappTimeoutRunnable?.let { timeoutHandler.removeCallbacks(it) }
      whatsappTimeoutRunnable = null
      whatsappArmedUntilMs = 0L
      whatsappCallback = null
    }

    fun armWhatsAppCall(isVideo: Boolean, onResult: (Boolean) -> Unit) {
      clearWhatsAppCallArm()
      whatsappCallIsVideo = isVideo
      whatsappCallStage = 0
      whatsappCallCallback = onResult
      whatsappCallArmedUntilMs = System.currentTimeMillis() + WHATSAPP_TIMEOUT_MS
      val runnable = Runnable {
        if (whatsappCallCallback != null) {
          val cb = whatsappCallCallback
          clearWhatsAppCallArm()
          cb?.invoke(false)
        }
      }
      whatsappCallTimeoutRunnable = runnable
      timeoutHandler.postDelayed(runnable, WHATSAPP_TIMEOUT_MS)
      AppLog.i(TAG, "WhatsApp ${if (isVideo) "Video" else "Voice"} call flag armed for 10s")
    }

    fun clearWhatsAppCallArm() {
      whatsappCallTimeoutRunnable?.let { timeoutHandler.removeCallbacks(it) }
      whatsappCallTimeoutRunnable = null
      whatsappCallArmedUntilMs = 0L
      whatsappCallStage = 0
      whatsappCallCallback = null
    }

    fun armYouTubePlay(onResult: (String?) -> Unit) {
      clearYouTubeArm()
      youtubeCallback = onResult
      youtubeArmedUntilMs = System.currentTimeMillis() + YOUTUBE_TIMEOUT_MS
      AppLog.i(TAG, "YouTube Play flag armed for 15s")
      instance?.startYouTubePollingInternal()
    }

    fun clearYouTubeArm() {
      youtubeArmedUntilMs = 0L
      youtubeCallback = null
      instance?.stopYouTubePolling()
    }

    fun armSocialMessage(
      targetPackage: String,
      appLabel: String,
      recipientName: String,
      message: String,
      skipToMessageBox: Boolean = false,
      onResult: (Boolean, String) -> Unit,
    ) {
      clearSocialMessageArm()
      val now = System.currentTimeMillis()
      socialTargetPackage = targetPackage
      socialAppLabel = appLabel
      socialRecipientName = recipientName.trim()
      socialMessageText = message.trim()
      socialStage =
        when {
          skipToMessageBox -> SocialStage.TYPE_MESSAGE
          targetPackage == PKG_INSTAGRAM -> SocialStage.OPEN_DM_LIST
          else -> SocialStage.OPEN_SEARCH
        }
      socialPickAttempts = 0
      socialTriedHomeTab = false
      socialArmedAtMs = now
      socialLastActionAtMs = 0L
      socialCallback = onResult
      socialArmedUntilMs = now + SOCIAL_MSG_TIMEOUT_MS
      AppLog.i(TAG, "Social message flag armed for $appLabel (start=${socialStage.name})")
      instance?.startSocialPollingInternal()
    }

    fun clearSocialMessageArm() {
      socialArmedUntilMs = 0L
      socialArmedAtMs = 0L
      socialLastActionAtMs = 0L
      socialTargetPackage = null
      socialAppLabel = ""
      socialRecipientName = ""
      socialMessageText = ""
      socialStage = SocialStage.OPEN_SEARCH
      socialPickAttempts = 0
      socialTriedHomeTab = false
      socialCallback = null
      instance?.stopSocialPolling()
    }

    sealed interface ScreenReadResult {
      data class Success(val appLabel: String, val text: String) : ScreenReadResult
      data class Error(val message: String) : ScreenReadResult
    }

    fun readCurrentScreen(context: Context): ScreenReadResult {
      val service = instance
      if (service == null) {
        return if (isServiceEnabled(context)) {
          ScreenReadResult.Error(
            "Accessibility service abhi connect ho rahi hai. Ek-do second baad dobara poocho."
          )
        } else {
          ScreenReadResult.Error(
            "Screen read karne ke liye Settings me jaakar Accessibility ON karo, phir mujhe dobara bolo."
          )
        }
      }
      return service.captureScreenText(context)
    }

    sealed interface NavActionResult {
      data class Success(val message: String) : NavActionResult
      data class Error(val message: String) : NavActionResult
    }

    fun performNavigationOrGesture(context: Context, rawAction: String): NavActionResult {
      val service = instance
      if (service == null) {
        return if (isServiceEnabled(context)) {
          NavActionResult.Error(
            "Accessibility service abhi connect ho rahi hai. Ek-do second baad dobara bolo."
          )
        } else {
          NavActionResult.Error(
            "Back, Home aur Scroll ke liye Settings me jaakar Accessibility ON karo, phir dobara bolo."
          )
        }
      }
      return service.executeNavAction(rawAction)
    }
  }

  private fun executeNavAction(rawAction: String): NavActionResult {
    val action = rawAction.trim().lowercase(Locale.ROOT).replace(" ", "_").replace("-", "_")
    return when (action) {
      "back", "go_back", "peeche", "piche" ->
        if (performGlobalAction(GLOBAL_ACTION_BACK)) {
          AppLog.i(TAG, "Global action: BACK")
          NavActionResult.Success("back chala gaya")
        } else {
          NavActionResult.Error("back nahi ho saka")
        }

      "home", "home_screen", "go_home" ->
        if (performGlobalAction(GLOBAL_ACTION_HOME)) {
          AppLog.i(TAG, "Global action: HOME")
          NavActionResult.Success("home screen par chala gaya")
        } else {
          NavActionResult.Error("home screen par nahi ja saka")
        }

      "recents", "recent", "recent_apps", "overview" ->
        if (performGlobalAction(GLOBAL_ACTION_RECENTS)) {
          AppLog.i(TAG, "Global action: RECENTS")
          NavActionResult.Success("recent apps khol diye")
        } else {
          NavActionResult.Error("recent apps nahi khul sake")
        }

      "notifications", "notification", "notification_shade" ->
        if (performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) {
          AppLog.i(TAG, "Global action: NOTIFICATIONS")
          NavActionResult.Success("notifications panel khol diya")
        } else {
          NavActionResult.Error("notifications panel nahi khul saka")
        }

      "quick_settings", "control_center", "settings_panel" ->
        if (performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)) {
          AppLog.i(TAG, "Global action: QUICK_SETTINGS")
          NavActionResult.Success("quick settings khol di")
        } else {
          NavActionResult.Error("quick settings nahi khul saki")
        }

      "scroll_down", "neeche", "niche", "down", "swipe_up" ->
        if (performScrollSwipe(direction = "down")) {
          NavActionResult.Success("neeche scroll kar diya")
        } else {
          NavActionResult.Error("scroll down nahi ho saka (Accessibility ko ek baar OFF/ON karke try karo)")
        }

      "scroll_up", "upar", "up", "swipe_down" ->
        if (performScrollSwipe(direction = "up")) {
          NavActionResult.Success("upar scroll kar diya")
        } else {
          NavActionResult.Error("scroll up nahi ho saka (Accessibility ko ek baar OFF/ON karke try karo)")
        }

      "scroll_left", "left", "baaye", "swipe_right" ->
        if (performScrollSwipe(direction = "left")) {
          NavActionResult.Success("left scroll kar diya")
        } else {
          NavActionResult.Error("left scroll nahi ho saka")
        }

      "scroll_right", "right", "daaye", "swipe_left" ->
        if (performScrollSwipe(direction = "right")) {
          NavActionResult.Success("right scroll kar diya")
        } else {
          NavActionResult.Error("right scroll nahi ho saka")
        }

      else ->
        NavActionResult.Error(
          "Anjaan gesture '$rawAction'. Available: home, back, recents, notifications, quick_settings, scroll_down, scroll_up, scroll_left, scroll_right."
        )
    }
  }

  private fun performScrollSwipe(direction: String): Boolean {
    val metrics = resources.displayMetrics
    val w = metrics.widthPixels.toFloat().coerceAtLeast(320f)
    val h = metrics.heightPixels.toFloat().coerceAtLeast(480f)

    val (x1, y1, x2, y2) =
      when (direction) {
        "down" -> floatArrayOf(w * 0.50f, h * 0.78f, w * 0.50f, h * 0.24f)
        "up" -> floatArrayOf(w * 0.50f, h * 0.24f, w * 0.50f, h * 0.78f)
        "left" -> floatArrayOf(w * 0.20f, h * 0.50f, w * 0.80f, h * 0.50f)
        "right" -> floatArrayOf(w * 0.80f, h * 0.50f, w * 0.20f, h * 0.50f)
        else -> return false
      }

    val path = Path().apply {
      moveTo(x1, y1)
      lineTo(x2, y2)
    }
    val stroke = GestureDescription.StrokeDescription(path, 0L, SCROLL_GESTURE_DURATION_MS)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()

    val dispatched =
      try {
        dispatchGesture(gesture, null, null)
      } catch (e: Exception) {
        AppLog.e(TAG, "dispatchGesture failed ($direction)", e)
        false
      }

    if (dispatched) {
      AppLog.i(TAG, "Dispatched scroll gesture: $direction")
      return true
    }

    // Fallback: try node-level scroll action for vertical scrolling
    if (direction == "down" || direction == "up") {
      val root = rootInActiveWindow ?: return false
      val nodeAction =
        if (direction == "down") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
      val scrollable = findScrollableNode(root)
      if (scrollable != null && scrollable.performAction(nodeAction)) {
        AppLog.i(TAG, "Fallback node scroll succeeded: $direction")
        return true
      }
    }
    return false
  }

  private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
    if (node == null) return null
    if (node.isVisibleToUser && node.isScrollable) return node
    for (i in 0 until node.childCount) {
      val found = findScrollableNode(node.getChild(i))
      if (found != null) return found
    }
    return null
  }

  private fun captureScreenText(context: Context): ScreenReadResult {
    return try {
      val root =
        rootInActiveWindow
          ?: windows
            ?.firstOrNull { it.isActive && it.root != null }
            ?.root
          ?: windows
            ?.firstOrNull { it.isFocused && it.root != null }
            ?.root

      if (root == null) {
        return ScreenReadResult.Error(
          "Abhi screen ka content nahi mil pa raha hai. Ek second baad dobara try karo."
        )
      }

      val pkgName = root.packageName?.toString().orEmpty()
      val appLabel = resolveAppLabel(context, pkgName)

      val seen = LinkedHashSet<String>()
      var visitedNodes = 0
      var totalChars = 0

      fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
        if (node == null || depth > SCREEN_MAX_DEPTH || visitedNodes >= SCREEN_MAX_NODES) return
        if (totalChars >= SCREEN_MAX_CHARS || seen.size >= SCREEN_MAX_ITEMS) return
        visitedNodes++

        if (!node.isVisibleToUser || node.isPassword) return

        val rawText = node.text?.toString()?.trim().orEmpty()
        val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()

        val candidate =
          when {
            rawText.isNotEmpty() -> rawText
            rawDesc.isNotEmpty() -> rawDesc
            else -> ""
          }

        if (candidate.isNotEmpty()) {
          val cleaned = candidate.replace(Regex("\\s+"), " ").trim()
          if (cleaned.length >= 2 && seen.add(cleaned)) {
            totalChars += cleaned.length + 1
          }
        }

        val count = node.childCount
        for (i in 0 until count) {
          if (totalChars >= SCREEN_MAX_CHARS || seen.size >= SCREEN_MAX_ITEMS) break
          traverse(node.getChild(i), depth + 1)
        }
      }

      traverse(root, 0)

      if (seen.isEmpty()) {
        return ScreenReadResult.Error(
          "Is screen ($appLabel) par padhne layak koi text nahi mila (ho sakta hai image, video ya secure screen ho)."
        )
      }

      val combined = seen.joinToString("\n").take(SCREEN_MAX_CHARS)
      AppLog.i(TAG, "Screen read: app=$appLabel, items=${seen.size}, chars=${combined.length}")
      ScreenReadResult.Success(appLabel = appLabel, text = combined)
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed to read current screen", e)
      ScreenReadResult.Error("Screen read karte waqt dikkat aayi: ${e.message ?: "error"}")
    }
  }

  private fun resolveAppLabel(context: Context, packageName: String): String {
    if (packageName.isBlank()) return "Current App"
    return try {
      val info = context.packageManager.getApplicationInfo(packageName, 0)
      context.packageManager.getApplicationLabel(info).toString().ifBlank { packageName }
    } catch (_: Exception) {
      packageName
    }
  }
}

private const val SCREEN_MAX_DEPTH = 32
private const val SCREEN_MAX_NODES = 1200
private const val SCREEN_MAX_ITEMS = 120
private const val SCREEN_MAX_CHARS = 3000
private const val SCROLL_GESTURE_DURATION_MS = 380L
