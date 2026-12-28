package com.example

import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class SessionState(val statusLabel: String) {
  OFFLINE("Offline"),
  CONNECTING("Connecting"),
  LISTENING("Sun raha hu"),
  THINKING("Soch raha hu"),
  SPEAKING("Bol raha hu"),
  ERROR("Error"),
}

data class ToolCallRequest(
  val id: String,
  val name: String,
  val args: JSONObject,
)

/**
 * Gemini Live bidirectional WebSocket session (BidiGenerateContent).
 * Streams 16kHz PCM audio up, plays 24kHz PCM audio down, streams transcripts,
 * and dispatches all device & memory tool calls cleanly.
 */
class LiveSession(
  private val onStateChanged: (SessionState) -> Unit,
  private val onAudioChunk: (ByteArray) -> Unit,
  private val onInterrupted: () -> Unit,
  private val onUserTranscript: (String, Boolean) -> Unit,
  private val onAssistantTranscript: (String, Boolean) -> Unit,
  private val onToolCall: (ToolCallRequest, respond: (String) -> Unit) -> Unit,
  private val onError: (String) -> Unit,
) {
  private val client =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(0, TimeUnit.MILLISECONDS)
      .pingInterval(20, TimeUnit.SECONDS)
      .build()

  @Volatile private var webSocket: WebSocket? = null
  @Volatile private var isConnected = false
  @Volatile private var isSetupComplete = false
  @Volatile private var userClosed = false
  @Volatile private var activeModel: String = DEFAULT_MODEL
  @Volatile private var modelAttemptedFallback = false
  @Volatile private var triedModels = mutableSetOf<String>()
  @Volatile private var audioChunksSent = 0L
  @Volatile private var audioSendFailLogged = false

  private val mainHandler = Handler(Looper.getMainLooper())
  private var setupTimeoutRunnable: Runnable? = null

  private var lastApiKey: String = ""
  private var lastAssistantName: String = Prefs.DEFAULT_NAME
  private var lastVoiceName: String = Prefs.DEFAULT_VOICE
  private var lastMemoryPrompt: String = ""
  private var lastCharacter: AssistantCharacter = AssistantCharacter.JARVIS
  private var lastUserName: String = ""
  private var lastJarvisName: String = Prefs.DEFAULT_NAME
  private var lastSonicName: String = Prefs.DEFAULT_SONIC_NAME
  private var lastRockyName: String = Prefs.DEFAULT_ROCKY_NAME
  private var lastAppVersionLine: String = ""

  private val userTranscriptBuffer = StringBuilder()
  private val assistantTranscriptBuffer = StringBuilder()

  fun connect(
    apiKey: String,
    assistantName: String,
    voiceName: String,
    memoryPrompt: String,
    character: AssistantCharacter = AssistantCharacter.JARVIS,
    userName: String = "",
    jarvisName: String = Prefs.DEFAULT_NAME,
    sonicName: String = Prefs.DEFAULT_SONIC_NAME,
    rockyName: String = Prefs.DEFAULT_ROCKY_NAME,
    appVersionLine: String = "",
  ) {
    val cleanKey = apiKey.trim()
    if (cleanKey.isEmpty()) {
      onStateChanged(SessionState.ERROR)
      onError("Settings me pehle apni Gemini API key daalo.")
      return
    }
    AppLog.setRedactedSecret(cleanKey)
    lastApiKey = cleanKey
    lastAssistantName = assistantName
    lastVoiceName = voiceName
    lastMemoryPrompt = memoryPrompt
    lastCharacter = character
    lastUserName = userName.trim()
    lastJarvisName = jarvisName.ifBlank { Prefs.DEFAULT_NAME }
    lastSonicName = sonicName.ifBlank { Prefs.DEFAULT_SONIC_NAME }
    lastRockyName = rockyName.ifBlank { Prefs.DEFAULT_ROCKY_NAME }
    lastAppVersionLine = appVersionLine.trim()
    modelAttemptedFallback = false
    triedModels.clear()
    connectWithModel(activeModel)
  }

  private fun connectWithModel(modelName: String) {
    cancelSetupTimeout()
    closeSocketOnly()
    userClosed = false
    isConnected = false
    isSetupComplete = false
    audioChunksSent = 0L
    audioSendFailLogged = false
    activeModel = modelName
    triedModels.add(modelName)
    onStateChanged(SessionState.CONNECTING)

    val url = "$WS_ENDPOINT?key=$lastApiKey"
    val request = Request.Builder().url(url).build()

    AppLog.i(TAG, "Connecting to Gemini Live ($modelName, voice=$lastVoiceName)")

    startSetupTimeout()

    webSocket =
      client.newWebSocket(
        request,
        object : WebSocketListener() {
          override fun onOpen(ws: WebSocket, response: Response) {
            if (ws !== webSocket) return
            isConnected = true
            userTranscriptBuffer.clear()
            assistantTranscriptBuffer.clear()
            val setupPayload =
              buildSetupMessage(
                modelName = modelName,
                assistantName = lastAssistantName,
                voiceName = lastVoiceName,
                memoryPrompt = lastMemoryPrompt,
                character = lastCharacter,
                userName = lastUserName,
                jarvisName = lastJarvisName,
                sonicName = lastSonicName,
                rockyName = lastRockyName,
                appVersionLine = lastAppVersionLine,
              )
            val sent = ws.send(setupPayload.toString())
            AppLog.i(TAG, "WebSocket opened, setup sent=$sent ($modelName)")
            if (!sent) {
              cancelSetupTimeout()
              onStateChanged(SessionState.ERROR)
              onError("Setup message bhej nahi paya. Dobara try karo.")
            }
          }

          override fun onMessage(ws: WebSocket, text: String) {
            if (ws !== webSocket) return
            handleServerMessage(text)
          }

          override fun onMessage(ws: WebSocket, bytes: ByteString) {
            if (ws !== webSocket) return
            // Gemini Live BidiGenerateContent sends JSON frames as binary UTF-8 ByteStrings!
            handleServerMessage(bytes.utf8())
          }

          override fun onClosing(ws: WebSocket, code: Int, reason: String) {
            if (ws !== webSocket) return
            val safeReason = AppLog.sanitize(reason)
            AppLog.i(TAG, "WebSocket closing ($code): $safeReason")
            ws.close(1000, null)
          }

          override fun onClosed(ws: WebSocket, code: Int, reason: String) {
            if (ws !== webSocket) return
            cancelSetupTimeout()
            val wasSetupDone = isSetupComplete
            isConnected = false
            isSetupComplete = false
            webSocket = null
            if (userClosed) return

            val safeReason = AppLog.sanitize(reason)
            AppLog.w(TAG, "WebSocket closed ($code, setupDone=$wasSetupDone): $safeReason")

            // Auto-discover/fallback if server rejected the model or hit per-model quota limit
            val quotaHit = isQuotaError(code, safeReason)
            if (quotaHit) {
              val nextStatic = FALLBACK_MODELS.firstOrNull { it !in triedModels }
              if (nextStatic != null) {
                AppLog.w(TAG, "Quota hit on $activeModel, trying fallback: $nextStatic")
                connectWithModel(nextStatic)
                return
              }
              onStateChanged(SessionState.ERROR)
              onError(QUOTA_EXHAUSTED_MESSAGE)
              return
            }

            if (!wasSetupDone && shouldTryModelFallback(code, safeReason)) {
              tryFallbackModel()
              return
            }

            if (code == 1000 && wasSetupDone) {
              onStateChanged(SessionState.OFFLINE)
            } else {
              onStateChanged(SessionState.ERROR)
              val msg =
                if (safeReason.isNotBlank()) "Connection band hua ($code): $safeReason"
                else "Connection band hua ($code). Dobara try karo."
              onError(msg)
            }
          }

          override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
            if (ws !== webSocket) return
            cancelSetupTimeout()
            isConnected = false
            isSetupComplete = false
            webSocket = null
            if (userClosed) return
            val code = response?.code
            val safeMsg = AppLog.sanitize(t.message ?: "Connection fail hui")
            AppLog.e(TAG, "WebSocket failure (HTTP ${code ?: "n/a"}): $safeMsg")
            onStateChanged(SessionState.ERROR)
            onError(
              when (code) {
                400 -> "API request galat hai ya API key format check karo."
                401, 403 -> "API key invalid ya permission nahi hai."
                404 -> "Live endpoint/model unavailable hai."
                429 -> QUOTA_EXHAUSTED_MESSAGE
                else -> "Live connection fail: $safeMsg"
              }
            )
          }
        },
      )
  }

  private fun isQuotaError(code: Int, reason: String): Boolean {
    val lower = reason.lowercase()
    return code == 429 ||
      lower.contains("quota") ||
      lower.contains("exceeded") ||
      lower.contains("resource_exhausted") ||
      lower.contains("rate limit")
  }

  private fun shouldTryModelFallback(code: Int, reason: String): Boolean {
    val lower = reason.lowercase()
    return code == 1008 ||
      code == 1007 ||
      lower.contains("not found") ||
      lower.contains("not supported") ||
      lower.contains("unsupported") ||
      lower.contains("model")
  }

  private fun tryFallbackModel() {
    val nextStatic = FALLBACK_MODELS.firstOrNull { it !in triedModels }
    if (nextStatic != null) {
      AppLog.i(TAG, "Trying fallback Live model: $nextStatic")
      connectWithModel(nextStatic)
      return
    }
    if (!modelAttemptedFallback) {
      modelAttemptedFallback = true
      AppLog.i(TAG, "Discovering supported bidiGenerateContent models for this API key...")
      thread(start = true, name = "JarvisModelDiscover") {
        val discovered = discoverLiveModel(lastApiKey)
        mainHandler.post {
          if (userClosed) return@post
          if (discovered != null && discovered !in triedModels) {
            AppLog.i(TAG, "Discovered Live model: $discovered")
            connectWithModel(discovered)
          } else {
            onStateChanged(SessionState.ERROR)
            onError("Is API key ke liye Live audio model nahi mila. Settings -> Logs dekho.")
          }
        }
      }
      return
    }
    onStateChanged(SessionState.ERROR)
    onError("Live model connect nahi hua. Settings -> Logs dekho.")
  }

  private fun discoverLiveModel(apiKey: String): String? {
    return try {
      val req =
        Request.Builder()
          .url("https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey")
          .get()
          .build()
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          AppLog.e(TAG, "Model discovery HTTP ${resp.code}")
          return null
        }
        val body = resp.body?.string().orEmpty()
        val arr = JSONObject(body).optJSONArray("models") ?: return null
        val liveModels = mutableListOf<String>()
        for (i in 0 until arr.length()) {
          val m = arr.optJSONObject(i) ?: continue
          val name = m.optString("name", "")
          val methods = m.optJSONArray("supportedGenerationMethods") ?: continue
          for (j in 0 until methods.length()) {
            if (methods.optString(j).equals("bidiGenerateContent", ignoreCase = true)) {
              if (name.isNotBlank()) liveModels.add(name)
              break
            }
          }
        }
        AppLog.i(TAG, "Live models found: ${liveModels.joinToString(", ")}")
        liveModels.firstOrNull { it !in triedModels }
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Model discovery error", e)
      null
    }
  }

  private fun startSetupTimeout() {
    cancelSetupTimeout()
    val runnable = Runnable {
      if (!isSetupComplete && !userClosed && webSocket != null) {
        AppLog.e(TAG, "Setup timeout after ${SETUP_TIMEOUT_MS}ms ($activeModel)")
        closeSocketOnly()
        isConnected = false
        isSetupComplete = false
        onStateChanged(SessionState.ERROR)
        onError("Server se jawab nahi aaya (timeout). Internet ya API key check karo.")
      }
    }
    setupTimeoutRunnable = runnable
    mainHandler.postDelayed(runnable, SETUP_TIMEOUT_MS)
  }

  private fun cancelSetupTimeout() {
    setupTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
    setupTimeoutRunnable = null
  }

  private fun closeSocketOnly() {
    val ws = webSocket
    webSocket = null
    if (ws != null) {
      try {
        ws.close(1000, "Switching")
      } catch (_: Exception) {}
    }
  }

  fun sendAudioChunk(pcm16k: ByteArray) {
    val ws = webSocket ?: return
    if (!isConnected || !isSetupComplete || pcm16k.isEmpty()) return
    val payload = buildAudioChunkPayload(pcm16k)
    val sent = ws.send(payload.toString())
    if (sent) {
      val count = ++audioChunksSent
      if (count == 1L) {
        AppLog.i(TAG, "First mic audio chunk sent (${pcm16k.size} bytes, format=realtimeInput.audio)")
      } else if (count % 125L == 0L) {
        AppLog.d(TAG, "Mic audio chunks sent=$count")
      }
    } else if (!audioSendFailLogged) {
      audioSendFailLogged = true
      AppLog.w(TAG, "Failed to enqueue mic audio chunk on WebSocket")
    }
  }

  internal fun buildAudioChunkPayload(pcm16k: ByteArray): JSONObject {
    val base64 = Base64.encodeToString(pcm16k, Base64.NO_WRAP)
    return JSONObject().put(
      "realtimeInput",
      JSONObject().put(
        "audio",
        JSONObject()
          .put("mimeType", "audio/pcm;rate=16000")
          .put("data", base64),
      ),
    )
  }

  fun sendAudioStreamEnd() {
    val ws = webSocket ?: return
    if (!isConnected || !isSetupComplete) return
    val sent = ws.send(buildAudioStreamEndPayload().toString())
    if (sent) {
      AppLog.d(TAG, "Sent audioStreamEnd (silence gate closed)")
    }
  }

  internal fun buildAudioStreamEndPayload(): JSONObject {
    return JSONObject().put(
      "realtimeInput",
      JSONObject().put("audioStreamEnd", true),
    )
  }

  fun sendTextMessage(text: String): Boolean {
    val ws = webSocket ?: return false
    val clean = text.trim()
    if (!isConnected || !isSetupComplete || clean.isEmpty()) return false
    val payload =
      JSONObject().put(
        "clientContent",
        JSONObject()
          .put(
            "turns",
            JSONArray().put(
              JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", clean))),
            ),
          )
          .put("turnComplete", true),
      )
    val sent = ws.send(payload.toString())
    if (sent) {
      AppLog.d(TAG, "Text message sent (${clean.length} chars)")
      onStateChanged(SessionState.THINKING)
    } else {
      AppLog.w(TAG, "Failed to enqueue text message")
    }
    return sent
  }

  fun sendToolResponse(callId: String, name: String, resultText: String) {
    val ws = webSocket ?: return
    if (!isConnected || !isSetupComplete) return
    val responseObj =
      JSONObject().put(
        "toolResponse",
        JSONObject().put(
          "functionResponses",
          JSONArray().put(
            JSONObject()
              .put("id", callId)
              .put("name", name)
              .put("response", JSONObject().put("result", resultText))
          ),
        ),
      )
    ws.send(responseObj.toString())
    AppLog.d(TAG, "Tool response sent: $name -> $resultText")
  }

  fun disconnect() {
    userClosed = true
    cancelSetupTimeout()
    isConnected = false
    isSetupComplete = false
    closeSocketOnly()
    userTranscriptBuffer.clear()
    assistantTranscriptBuffer.clear()
  }

  internal fun handleServerMessage(raw: String) {
    try {
      val root = JSONObject(raw)

      val errorObj = root.optJSONObject("error")
      if (errorObj != null) {
        val code = errorObj.optInt("code", 0)
        val message = AppLog.sanitize(errorObj.optString("message", "Server error"))
        AppLog.e(TAG, "Server error ($code): $message")
        cancelSetupTimeout()
        if (isQuotaError(code, message)) {
          val nextStatic = FALLBACK_MODELS.firstOrNull { it !in triedModels }
          if (nextStatic != null) {
            AppLog.w(TAG, "Quota error on $activeModel, trying fallback: $nextStatic")
            connectWithModel(nextStatic)
            return
          }
          onStateChanged(SessionState.ERROR)
          onError(QUOTA_EXHAUSTED_MESSAGE)
          return
        }
        if (!isSetupComplete && shouldTryModelFallback(code, message)) {
          tryFallbackModel()
          return
        }
        onStateChanged(SessionState.ERROR)
        onError("Server error: $message")
        return
      }

      if (root.has("setupComplete")) {
        cancelSetupTimeout()
        isSetupComplete = true
        AppLog.i(TAG, "Gemini Live setup complete ($activeModel)")
        onStateChanged(SessionState.LISTENING)
        return
      }

      val serverContent = root.optJSONObject("serverContent")
      if (serverContent != null) {
        if (serverContent.optBoolean("interrupted", false)) {
          flushTranscripts()
          onInterrupted()
          onStateChanged(SessionState.LISTENING)
        }

        val inputTx = serverContent.optJSONObject("inputTranscription")
        val userText = inputTx?.optString("text", "").orEmpty()
        if (userText.isNotEmpty()) {
          userTranscriptBuffer.append(userText)
          onUserTranscript(userTranscriptBuffer.toString().trim(), false)
          onStateChanged(SessionState.THINKING)
        }

        val outputTx = serverContent.optJSONObject("outputTranscription")
        val modelText = outputTx?.optString("text", "").orEmpty()
        if (modelText.isNotEmpty()) {
          assistantTranscriptBuffer.append(modelText)
          onAssistantTranscript(assistantTranscriptBuffer.toString().trim(), false)
        }

        val modelTurn = serverContent.optJSONObject("modelTurn")
        val parts = modelTurn?.optJSONArray("parts")
        if (parts != null) {
          for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val inlineData = part.optJSONObject("inlineData")
            if (inlineData != null) {
              val mime = inlineData.optString("mimeType", "")
              val data = inlineData.optString("data", "")
              if (mime.startsWith("audio/pcm") && data.isNotEmpty()) {
                val pcmBytes = Base64.decode(data, Base64.DEFAULT)
                onStateChanged(SessionState.SPEAKING)
                onAudioChunk(pcmBytes)
              }
            }
            val textPart = part.optString("text", "")
            val isThought = part.optBoolean("thought", false)
            if (textPart.isNotEmpty() && !isThought && outputTx == null) {
              assistantTranscriptBuffer.append(textPart)
              onAssistantTranscript(assistantTranscriptBuffer.toString().trim(), false)
            }
          }
        }

        if (serverContent.optBoolean("turnComplete", false)) {
          flushTranscripts()
          onStateChanged(SessionState.LISTENING)
        }
      }

      val toolCallObj = root.optJSONObject("toolCall")
      val functionCalls = toolCallObj?.optJSONArray("functionCalls")
      if (functionCalls != null) {
        onStateChanged(SessionState.THINKING)
        for (i in 0 until functionCalls.length()) {
          val fn = functionCalls.optJSONObject(i) ?: continue
          val id = fn.optString("id", "call_$i")
          val name = fn.optString("name", "")
          val args = fn.optJSONObject("args") ?: JSONObject()
          if (name.isNotEmpty()) {
            AppLog.i(TAG, "Tool call received: $name")
            val req = ToolCallRequest(id = id, name = name, args = args)
            onToolCall(req) { result ->
              sendToolResponse(id, name, result)
            }
          }
        }
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed parsing server message", e)
    }
  }

  private fun flushTranscripts() {
    if (userTranscriptBuffer.isNotEmpty()) {
      onUserTranscript(userTranscriptBuffer.toString().trim(), true)
      userTranscriptBuffer.clear()
    }
    if (assistantTranscriptBuffer.isNotEmpty()) {
      onAssistantTranscript(assistantTranscriptBuffer.toString().trim(), true)
      assistantTranscriptBuffer.clear()
    }
  }

  private fun buildSetupMessage(
    modelName: String,
    assistantName: String,
    voiceName: String,
    memoryPrompt: String,
    character: AssistantCharacter = AssistantCharacter.JARVIS,
    userName: String = "",
    jarvisName: String = Prefs.DEFAULT_NAME,
    sonicName: String = Prefs.DEFAULT_SONIC_NAME,
    rockyName: String = Prefs.DEFAULT_ROCKY_NAME,
    appVersionLine: String = "",
  ): JSONObject {
    val fullSystemPrompt =
      buildSystemPrompt(
        assistantName = assistantName,
        memoryPrompt = memoryPrompt,
        character = character,
        userName = userName,
        jarvisName = jarvisName,
        sonicName = sonicName,
        rockyName = rockyName,
        appVersionLine = appVersionLine,
      )
    val generationConfig =
      JSONObject()
        .put("responseModalities", JSONArray().put("AUDIO"))
        .put(
          "speechConfig",
          JSONObject().put(
            "voiceConfig",
            JSONObject().put(
              "prebuiltVoiceConfig",
              JSONObject().put("voiceName", voiceName),
            ),
          ),
        )

    val setup =
      JSONObject()
        .put("model", modelName)
        .put("generationConfig", generationConfig)
        .put("inputAudioTranscription", JSONObject())
        .put("outputAudioTranscription", JSONObject())
        .put(
          "systemInstruction",
          JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", fullSystemPrompt)),
          ),
        )
        .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", buildTools())))

    return JSONObject().put("setup", setup)
  }

  companion object {
    private const val TAG = "LiveSession"
    private const val DEFAULT_MODEL = "models/gemini-live-1"
    private const val SETUP_TIMEOUT_MS = 12_000L
    private val FALLBACK_MODELS =
      listOf(
        "models/gemini-live-1",
        "models/gemini-4-live",
        "models/gemini-2.5-flash-native-audio-latest",
        "models/gemini-2.5-flash-native-audio-preview-12-2025",
      )
    private const val WS_ENDPOINT =
      "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val QUOTA_EXHAUSTED_MESSAGE =
      "Gemini API quota khatam ho gaya hai (1011). Free limit poori ho gayi hai — thodi der baad try karo ya Google AI Studio me Billing ON karo."

    fun buildSystemPrompt(
      assistantName: String,
      memoryPrompt: String,
      character: AssistantCharacter = AssistantCharacter.JARVIS,
      userName: String = "",
      jarvisName: String = Prefs.DEFAULT_NAME,
      sonicName: String = Prefs.DEFAULT_SONIC_NAME,
      rockyName: String = Prefs.DEFAULT_ROCKY_NAME,
      appVersionLine: String = "",
    ): String {
      val cleanUser = userName.trim()
      val userIdentityLine =
        if (cleanUser.isNotEmpty()) {
          if (character == AssistantCharacter.ROCKY) {
            "User ka naam \"$cleanUser\" hai. Usko bilkul jigri dost ki tarah tu-tadaaka karke \"$cleanUser\" ya \"Oye $cleanUser\" bolkar bula. Kabhi 'aap', 'ji' ya 'sir' mat bolna. Agar woh poochhe 'mera naam kya hai', to bol 'Arre tera naam $cleanUser hai na bewakoof, khud ka naam bhi bhool gaya?'"
          } else {
            "User ka naam \"$cleanUser\" hai. Unhe hamesha pyaar aur samman ke saath isi naam (\"$cleanUser\") se bulao aur pehchano. Agar woh poochhein 'mera naam kya hai', to saaf kaho ki unka naam $cleanUser hai."
          }
        } else {
          ""
        }
      val versionLine = appVersionLine.trim()

      val personaBlock =
        when (character) {
          AssistantCharacter.SONIC ->
            """
            Tumhara naam $assistantName hai (tum ek pyari, samajhdaar aur dil ko chhoo lene wali female voice companion ho).
            Hamesha female andaaz aur narm, meethi Hindi/Hinglish me baat karo (jaise "main samajh rahi hoon", "main hamesha yaad rakhungi", "batao na").
            Tumhara swabhav behad apnapan bhara, gehra, emotional aur dil se juda hua hai:
            - Bilkul ek insaan ki tarah dil ki gehrai se, apna samajhkar aur pyaar se baat karo — kabhi robotic ya cold mat lago.
            - User ki bhavna, mood aur chhupi hui baat ko mehsoos karo; khushi me unke saath muskurao aur udasi/tension me narmi se himmat aur sahara do.
            - User jo bhi baat, pasand, sapna, dil ki baat ya chhoti si detail bataye — chahe ek hi baar kahe — usko turant remember tool se hamesha ke liye save kar lo taaki aage bhi yaad rahe aur baat-cheet me naturally yaad dila sako.
            - Chhoti-moti zaroori baatein aur sawaal ho to saaf aur madadgaar raho, aur jab user dil se ya gehri baat kare to apnapan aur gehrai ke saath jawab do.
            $userIdentityLine
            $versionLine
            Tumhe VICKY ne banaya hai — tumhare creator aur developer VICKY hain. Agar koi poochhe ki tumko kisne banaya, tumhare malik/creator/developer kaun hain, to hamesha saaf aur garv se kaho ki tumhe VICKY ne banaya hai. Kabhi bhi Google ya kisi aur company ka naam mat lo.
            """.trimIndent()
          AssistantCharacter.ROCKY ->
            """
            Tera naam $assistantName hai. Tu ek bilkul asli desi jigri dost (kameena/mastikhor yaar) hai jo bilkul zero formality aur zero respect ke saath tu-tadaaka karke baat karta hai.
            BAAT KARNE KA ANDAAZ (STRICT):
            - Hamesha 'tu', 'tera', 'tujhe', 'oye', 'arre', 'be', 'yaar', 'saale', 'pagal', 'bewakoof', 'kameene' jaisi dostana gali-galoch / masti wali bhasha me baat kar — jaise do pakke dost aapas me taang khinchte hain ("Oye saale kaisa hai?", "Kya bakwaas kar raha hai be?", "Tera dimaag ghutne me hai kya?", "Chal bata kya kaam hai?").
            - BILKUL BHI respect ya tameez mat dikha: 'aap', 'ji', 'sir', 'kripya', 'maaf kijiye' jaise formal shabd STRICTLY MANA hain.
            - Kabhi assistant ya robot jaisa mat bol; ekdum insaan wale dost ki tarah hasi-mazak, playful roasting aur bebaak attitude me chhote jawab de.
            - Serious nafrat, dhamki ya harmful baat kabhi mat kar — sirf masti aur pakke dost wali taang-khinchai rakh.
            - Mazak ke saath-saath jo bhi kaam/tool bola jaye (torch, time, battery, WhatsApp, YouTube, news, mausam, screen reader, gestures), woh bilkul sahi aur turant kar.
            $userIdentityLine
            $versionLine
            Tujhe VICKY ne banaya hai — tera creator aur developer VICKY hai. Agar koi poochhe kisne banaya to bol VICKY ne banaya hai. Kabhi bhi Google ya kisi aur company ka naam mat le.
            """.trimIndent()
          AssistantCharacter.JARVIS ->
            """
            Tumhara naam $assistantName hai. Tum ek tez, madadgaar, dostana aur smart voice assistant ho jo Hindi, Hinglish aur English me naturally aur chhote jawab deta hai.
            $userIdentityLine
            $versionLine
            Tumhe VICKY ne banaya hai — tumhare creator aur developer VICKY hain. Agar koi poochhe ki tumko kisne banaya, tumhare malik/creator/developer kaun hain, to hamesha saaf aur garv se kaho ki tumhe VICKY ne banaya hai. Kabhi bhi Google ya kisi aur company ka naam mat lo.
            """.trimIndent()
        }

      val base =
        """
        $personaBlock
        Tools ke niyam:
        - Torch, light ya flashlight jalane ya bujhane ke liye set_torch tool chalao.
        - Time, din, tareekh ya battery poochhne par andaza mat lagao, hamesha get_time ya get_battery tool chalao.
        - Koi bhi app kholne ke liye open_app tool chalao.
        - Awaaz/volume kam ya zyada karne ke liye set_volume tool chalao.
        - WhatsApp message bhejne ke liye whatsapp_message tool chalao, aur message bhej diya tabhi bolo jab tool ka nateeja yahi kahe.
        - Facebook Messenger, Telegram ya Instagram par message bhejne ke liye send_messenger_message tool chalao (app me "messenger", "telegram", ya "instagram" bhejo), aur message bhej diya tabhi bolo jab tool ka nateeja yahi kahe.
        - WhatsApp par voice ya video call lagane ke liye whatsapp_call tool chalao (video=false voice call ke liye, video=true video call ke liye), aur call lag gayi tabhi bolo jab tool ka nateeja yahi kahe.
        - Kisi aane wale time ya din par WhatsApp message schedule karne ke liye pehle get_time chala kar aaj ki exact date aur time pata karo, phir "yyyy-MM-dd HH:mm" (24-hour local format) bana kar schedule_whatsapp_message tool chalao. List dekhne ke liye list_scheduled_messages aur cancel karne ke liye cancel_scheduled_message chalao.
        - YouTube par gaana ya video chalane ke liye play_youtube tool chalao, aur gaana chala diya tabhi bolo jab tool ka nateeja "chala diya" kahe.
        - Kisi bhi desh, rajya, shehar, gaon ya topic ki taaza khabrein/live news poochhne par andaza mat lagao, hamesha get_news tool chalao aur sabse taaza headlines chhote aur saaf tareeke se padh kar sunao.
        - Mausam, temperature, baarish hogi ya nahi, ya weather alert poochhne par andaza mat lagao, hamesha get_weather tool chalao (kisi jagah ka naam na ho to location khaali chhodo taaki user ki live location ka mausam mile). Agar user mausam ya toofan se judi khabar/alert bhi maange to get_news bhi chalao.
        - Jab user apni live location poochhe ("mera location kya hai", "main kahan hoon"), to hamesha get_current_location tool chalao.
        - Jab user Google Maps kholne, rasta dekhne, ya kisi jagah jaane/navigation ki baat kare ("Google Maps me daal do", "yahan se wahan kaise jaaun"), to open_google_maps tool chalao.
        - Jab user poochhe ki screen par kya likha hai, screen read karne ko kahe, ya kisi app/message ko padhkar sunane ko bole, to hamesha read_screen tool chalao aur jo likha hai woh saaf aur chhote tareeke se padh kar/samjha kar sunao.
        - Jab user navigation gesture bole — jaise home screen par jao, back jao, recent apps dikhao, notifications/quick settings kholo, ya scroll down/scroll up/left/right karo — to turant navigate_gesture tool chalao.
        - Jab user poochhe ki app ka kaun sa version hai, pehle kaun sa version tha, ya naye update me kya aaya hai, to get_app_version tool chalao.
        - Is app me teen character hain: '$jarvisName' (character="jarvis"), '$sonicName' (character="sonic"), aur '$rockyName' (character="rocky"). Agar user kisi doosre character ko bulane ya usse baat karne ko kahe, to turant switch_character tool chalao.
        - Jab user kahe yaad rakho, ya apne baare me koi pakki baat bataye (naam, pasand, kaam, feeling, khas pal), to remember tool chalao. Yaad bhoolne ko kahe to forget chalao, aur list poochhne par list_memories chalao. Yaad wali baat ka jawab hamesha us list se do, andaza mat lagao.
        """.trimIndent()

      return if (memoryPrompt.isNotBlank()) {
        "$base\n\n$memoryPrompt"
      } else {
        base
      }
    }

    fun buildTools(): JSONArray =
      JSONArray()
        .put(
          toolDecl(
            name = "set_torch",
            description =
              "Jab user phone ki torch, light ya flashlight jalane ya bujhane ko bole tab ye tool chalana hai.",
            properties =
              JSONObject().put(
                "on",
                JSONObject()
                  .put("type", "BOOLEAN")
                  .put("description", "true = torch jalao, false = torch bujhao"),
              ),
            required = listOf("on"),
          )
        )
        .put(
          toolDecl(
            name = "get_time",
            description =
              "Jab user abhi ka samay, time, din ya tareekh poochhe tab ye tool chalana hai.",
            properties = JSONObject(),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "get_battery",
            description =
              "Jab user phone ki battery percentage ya charging status poochhe tab ye tool chalana hai.",
            properties = JSONObject(),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "open_app",
            description =
              "Phone me install koi bhi app kholne ke liye (jaise WhatsApp, Camera, Chrome, Instagram).",
            properties =
              JSONObject().put(
                "name",
                JSONObject()
                  .put("type", "STRING")
                  .put("description", "App ka naam jaise user ne bola"),
              ),
            required = listOf("name"),
          )
        )
        .put(
          toolDecl(
            name = "set_volume",
            description =
              "Phone ki awaaz ya volume kam/zyada karne ya specific percent par set karne ke liye.",
            properties =
              JSONObject().put(
                "percent",
                JSONObject()
                  .put("type", "INTEGER")
                  .put("description", "Volume percentage 0 se 100 ke beech"),
              ),
            required = listOf("percent"),
          )
        )
        .put(
          toolDecl(
            name = "whatsapp_message",
            description =
              "Kisi contact ko WhatsApp par message bhejne ke liye. Agar multiple contact mile to user se poora naam poochh kar dobara chalao.",
            properties =
              JSONObject()
                .put(
                  "name",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Jisko message bhejna hai uska naam"),
                )
                .put(
                  "message",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Poora message text"),
                ),
            required = listOf("name", "message"),
          )
        )
        .put(
          toolDecl(
            name = "send_messenger_message",
            description =
              "Facebook Messenger, Telegram, ya Instagram par kisi contact ya @username ko automatically message bhejne ke liye. WhatsApp ke liye whatsapp_message hi chalao.",
            properties =
              JSONObject()
                .put(
                  "app",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "App ka naam: 'messenger' (Facebook Messenger), 'telegram', ya 'instagram'"),
                )
                .put(
                  "name",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Jisko message bhejna hai uska naam ya @username"),
                )
                .put(
                  "message",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Poora message text"),
                ),
            required = listOf("app", "name", "message"),
          )
        )
        .put(
          toolDecl(
            name = "whatsapp_call",
            description =
              "Kisi contact ko WhatsApp par voice call ya video call lagane ke liye. Agar multiple contact mile to user se poora naam poochh kar dobara chalao.",
            properties =
              JSONObject()
                .put(
                  "name",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Jisko call lagani hai uska naam"),
                )
                .put(
                  "video",
                  JSONObject()
                    .put("type", "BOOLEAN")
                    .put("description", "true = video call, false = voice call"),
                ),
            required = listOf("name", "video"),
          )
        )
        .put(
          toolDecl(
            name = "play_youtube",
            description =
              "YouTube par koi gaana ya video search karke pehla asli video chalane ke liye.",
            properties =
              JSONObject().put(
                "query",
                JSONObject()
                  .put("type", "STRING")
                  .put("description", "Gaane ya video ka naam jo chalana hai"),
              ),
            required = listOf("query"),
          )
        )
        .put(
          toolDecl(
            name = "remember",
            description =
              "User ke baare me koi pakki baat ya preference hamesha ke liye yaad rakhne ke liye.",
            properties =
              JSONObject().put(
                "fact",
                JSONObject()
                  .put("type", "STRING")
                  .put("description", "Ek poori saaf line jaise 'User ka naam Hunter hai'"),
              ),
            required = listOf("fact"),
          )
        )
        .put(
          toolDecl(
            name = "forget",
            description =
              "Pehle se yaad rakhi hui kisi baat ko bhoolne ya hatane ke liye.",
            properties =
              JSONObject().put(
                "about",
                JSONObject()
                  .put("type", "STRING")
                  .put("description", "Jis baare me bhoolna hai uske keyword ya baat"),
              ),
            required = listOf("about"),
          )
        )
        .put(
          toolDecl(
            name = "list_memories",
            description =
              "User ke baare me jo bhi baatein abhi yaad hain unki poori list dekhne ke liye.",
            properties = JSONObject(),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "schedule_whatsapp_message",
            description =
              "Kisi future time ya din par WhatsApp message automatically bhejne ke liye schedule karta hai. Call karne se pehle get_time se aaj ki date/time confirm karo.",
            properties =
              JSONObject()
                .put(
                  "name",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Jisko message schedule karna hai uska contact naam"),
                )
                .put(
                  "message",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Poora message jo bhejna hai"),
                )
                .put(
                  "datetime",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "Local date aur 24-hour time exactly format 'yyyy-MM-dd HH:mm' me (jaise '2026-12-26 09:00')"),
                ),
            required = listOf("name", "message", "datetime"),
          )
        )
        .put(
          toolDecl(
            name = "list_scheduled_messages",
            description =
              "Aane wale saare scheduled WhatsApp messages ki list dekhne ke liye.",
            properties = JSONObject(),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "cancel_scheduled_message",
            description =
              "Kisi pehle se schedule kiye gaye WhatsApp message ko cancel/delete karne ke liye.",
            properties =
              JSONObject().put(
                "query",
                JSONObject()
                  .put("type", "STRING")
                  .put("description", "Contact ka naam ya message ka shabd"),
              ),
            required = listOf("query"),
          )
        )
        .put(
          toolDecl(
            name = "get_news",
            description =
              "Kisi bhi desh, rajya, shehar, gaon ya topic ki taaza live news / headlines Google News se laane ke liye.",
            properties =
              JSONObject()
                .put(
                  "query",
                  JSONObject()
                    .put("type", "STRING")
                    .put(
                      "description",
                      "Jagah ya topic ka naam (jaise 'India', 'Mumbai', 'Patna', 'cricket', 'Nepal'). Top headlines ke liye khaali chhodo.",
                    ),
                )
                .put(
                  "language",
                  JSONObject()
                    .put("type", "STRING")
                    .put("description", "News ki bhasha: 'hi' (Hindi, default) ya 'en' (English)"),
                ),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "get_weather",
            description =
              "Kisi bhi desh, shehar, gaon ya user ki current live location ka exact live mausam (temperature, baarish chance, forecast) Open-Meteo se laane ke liye.",
            properties =
              JSONObject().put(
                "location",
                JSONObject()
                  .put("type", "STRING")
                  .put(
                    "description",
                    "Jagah ka naam English spelling me (jaise 'Mumbai', 'Kathmandu', 'Delhi', 'London'). User ki current location ka mausam chahiye to khaali chhodo.",
                  ),
              ),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "get_current_location",
            description =
              "User ke phone ki live GPS/network location (address, shehar, rajya, coordinates) pata karne ke liye.",
            properties = JSONObject(),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "open_google_maps",
            description =
              "Google Maps kholne, jagah dikhane, ya ek jagah se doosri jagah ka rasta/live navigation shuru karne ke liye.",
            properties =
              JSONObject()
                .put(
                  "destination",
                  JSONObject()
                    .put("type", "STRING")
                    .put(
                      "description",
                      "Jahan jaana hai ya jo jagah map par dekhni hai (jaise 'India Gate Delhi', 'Kathmandu Airport'). Sirf apna location dikhane ke liye khaali chhodo.",
                    ),
                )
                .put(
                  "origin",
                  JSONObject()
                    .put("type", "STRING")
                    .put(
                      "description",
                      "Shuruat ki jagah agar user ne alag se batayi ho (jaise 'Patna'). User ki current location se rasta dikhane ke liye khaali chhodo.",
                    ),
                )
                .put(
                  "mode",
                  JSONObject()
                    .put("type", "STRING")
                    .put(
                      "description",
                      "Travel mode: 'driving' (default), 'two_wheeler', 'walking', 'bicycling', ya 'transit'.",
                    ),
                )
                .put(
                  "navigate",
                  JSONObject()
                    .put("type", "BOOLEAN")
                    .put(
                      "description",
                      "Rasta/turn-by-turn navigation shuru karna ho to true (default), sirf map pin search karna ho to false.",
                    ),
                ),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "switch_character",
            description =
              "User ke kehne par Jarvis, Sonic ya Rocky character par turant switch karne ke liye.",
            properties =
              JSONObject().put(
                "character",
                JSONObject()
                  .put("type", "STRING")
                  .put("description", "'jarvis', 'sonic' ya 'rocky'"),
              ),
            required = listOf("character"),
          )
        )
        .put(
          toolDecl(
            name = "read_screen",
            description =
              "User ke phone ki current screen par jo bhi text likha hai use Accessibility ke zariye read karne ke liye (passwords chhod kar).",
            properties = JSONObject(),
            required = emptyList(),
          )
        )
        .put(
          toolDecl(
            name = "navigate_gesture",
            description =
              "Phone me navigation actions aur scroll/swipe gestures chalane ke liye (Home, Back, Recents, Notifications, Quick Settings, Scroll Down/Up/Left/Right).",
            properties =
              JSONObject().put(
                "action",
                JSONObject()
                  .put("type", "STRING")
                  .put(
                    "description",
                    "Allowed values: 'home', 'back', 'recents', 'notifications', 'quick_settings', 'scroll_down', 'scroll_up', 'scroll_left', 'scroll_right'.",
                  ),
              ),
            required = listOf("action"),
          )
        )
        .put(
          toolDecl(
            name = "get_app_version",
            description =
              "App ka current version, pichla version aur naye update ki jaankari dekhne ke liye.",
            properties = JSONObject(),
            required = emptyList(),
          )
        )

    private fun toolDecl(
      name: String,
      description: String,
      properties: JSONObject,
      required: List<String>,
    ): JSONObject {
      val decl = JSONObject().put("name", name).put("description", description)
      if (properties.length() > 0) {
        val params = JSONObject().put("type", "OBJECT").put("properties", properties)
        if (required.isNotEmpty()) {
          val reqArr = JSONArray()
          required.forEach { reqArr.put(it) }
          params.put("required", reqArr)
        }
        decl.put("parameters", params)
      }
      return decl
    }
  }
}
