package com.example

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveSessionTest {

  private fun createSession(
    states: MutableList<SessionState> = mutableListOf(),
    audioChunks: MutableList<ByteArray> = mutableListOf(),
    userTx: MutableList<Pair<String, Boolean>> = mutableListOf(),
    assistantTx: MutableList<Pair<String, Boolean>> = mutableListOf(),
    toolCalls: MutableList<ToolCallRequest> = mutableListOf(),
    errors: MutableList<String> = mutableListOf(),
  ): LiveSession {
    return LiveSession(
      onStateChanged = { states.add(it) },
      onAudioChunk = { audioChunks.add(it) },
      onInterrupted = {},
      onUserTranscript = { text, isFinal -> userTx.add(text to isFinal) },
      onAssistantTranscript = { text, isFinal -> assistantTx.add(text to isFinal) },
      onToolCall = { req, _ -> toolCalls.add(req) },
      onError = { errors.add(it) },
    )
  }

  @Test
  fun handleServerMessage_setupComplete_transitionsToListening() {
    val states = mutableListOf<SessionState>()
    val session = createSession(states = states)

    session.handleServerMessage("""{"setupComplete":{}}""")

    assertEquals(listOf(SessionState.LISTENING), states)
  }

  @Test
  fun handleServerMessage_audioPcmAndOutputTranscription_parsedCorrectly() {
    val states = mutableListOf<SessionState>()
    val audioChunks = mutableListOf<ByteArray>()
    val assistantTx = mutableListOf<Pair<String, Boolean>>()
    val session =
      createSession(
        states = states,
        audioChunks = audioChunks,
        assistantTx = assistantTx,
      )

    val expectedPcm = byteArrayOf(1, 2, 3, 4, 5, 6)
    val b64 = Base64.encodeToString(expectedPcm, Base64.NO_WRAP)

    val msg =
      JSONObject()
        .put(
          "serverContent",
          JSONObject()
            .put("outputTranscription", JSONObject().put("text", "Namaste Vicky!"))
            .put(
              "modelTurn",
              JSONObject().put(
                "parts",
                JSONArray().put(
                  JSONObject().put(
                    "inlineData",
                    JSONObject()
                      .put("mimeType", "audio/pcm;rate=24000")
                      .put("data", b64),
                  )
                ),
              ),
            )
            .put("turnComplete", true),
        )
        .toString()

    session.handleServerMessage(msg)

    assertEquals(1, audioChunks.size)
    assertArrayEquals(expectedPcm, audioChunks[0])
    assertTrue(states.contains(SessionState.SPEAKING))
    assertEquals(SessionState.LISTENING, states.last())
    assertTrue(assistantTx.any { it.first == "Namaste Vicky!" && it.second })
  }

  @Test
  fun handleServerMessage_textPartFallback_multiChunkWithoutOutputTranscription() {
    val assistantTx = mutableListOf<Pair<String, Boolean>>()
    val session = createSession(assistantTx = assistantTx)

    val chunk1 =
      JSONObject()
        .put(
          "serverContent",
          JSONObject().put(
            "modelTurn",
            JSONObject().put(
              "parts",
              JSONArray().put(JSONObject().put("text", "Hello ")),
            ),
          ),
        )
        .toString()
    val chunk2 =
      JSONObject()
        .put(
          "serverContent",
          JSONObject()
            .put(
              "modelTurn",
              JSONObject().put(
                "parts",
                JSONArray().put(JSONObject().put("text", "Vicky")),
              ),
            )
            .put("turnComplete", true),
        )
        .toString()

    session.handleServerMessage(chunk1)
    session.handleServerMessage(chunk2)

    assertTrue(assistantTx.any { it.first == "Hello Vicky" && it.second })
  }

  @Test
  fun handleServerMessage_thoughtPart_isIgnored() {
    val assistantTx = mutableListOf<Pair<String, Boolean>>()
    val session = createSession(assistantTx = assistantTx)

    val thoughtMsg =
      JSONObject()
        .put(
          "serverContent",
          JSONObject().put(
            "modelTurn",
            JSONObject().put(
              "parts",
              JSONArray().put(
                JSONObject().put("text", "internal reasoning").put("thought", true)
              ),
            ),
          ),
        )
        .toString()

    session.handleServerMessage(thoughtMsg)
    assertTrue(assistantTx.isEmpty())
  }

  @Test
  fun handleServerMessage_serverError_surfacesErrorAndRedactsKey() {
    val states = mutableListOf<SessionState>()
    val errors = mutableListOf<String>()
    val session = createSession(states = states, errors = errors)
    AppLog.setRedactedSecret("AIzaTestSecretKey1234567890")

    session.handleServerMessage(
      """{"error":{"code":400,"message":"Invalid key AIzaTestSecretKey1234567890"}}"""
    )

    assertEquals(listOf(SessionState.ERROR), states)
    assertEquals(1, errors.size)
    assertFalse(errors[0].contains("AIzaTestSecretKey1234567890"))
  }

  @Test
  fun handleServerMessage_toolCall_dispatchedCleanly() {
    val toolCalls = mutableListOf<ToolCallRequest>()
    val session = createSession(toolCalls = toolCalls)

    val msg =
      JSONObject()
        .put(
          "toolCall",
          JSONObject().put(
            "functionCalls",
            JSONArray().put(
              JSONObject()
                .put("id", "c1")
                .put("name", "get_battery")
                .put("args", JSONObject()),
            ),
          ),
        )
        .toString()

    session.handleServerMessage(msg)

    assertEquals(1, toolCalls.size)
    assertEquals("get_battery", toolCalls[0].name)
    assertEquals("c1", toolCalls[0].id)
  }

  @Test
  fun sendTextMessage_beforeSetupComplete_returnsFalse() {
    val session = createSession()
    assertFalse(session.sendTextMessage("hlo"))
  }

  @Test
  fun buildAudioChunkPayload_usesRealtimeInputAudioSchema() {
    val session = createSession()
    val pcm = byteArrayOf(0, 1, 2, 3, -1, -2)
    val payload = session.buildAudioChunkPayload(pcm)

    val rt = payload.getJSONObject("realtimeInput")
    assertFalse(rt.has("mediaChunks"))
    val audio = rt.getJSONObject("audio")
    assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
    val decoded = Base64.decode(audio.getString("data"), Base64.NO_WRAP)
    assertArrayEquals(pcm, decoded)
  }

  @Test
  fun buildAudioStreamEndPayload_setsFlagCorrectly() {
    val session = createSession()
    val payload = session.buildAudioStreamEndPayload()
    val rt = payload.getJSONObject("realtimeInput")
    assertTrue(rt.getBoolean("audioStreamEnd"))
  }
}
