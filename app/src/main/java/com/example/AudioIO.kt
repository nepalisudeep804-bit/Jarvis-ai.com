package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Full-duplex PCM audio I/O for Gemini Live with hardware + software echo protection.
 *
 * - Mic input: 16kHz, 16-bit mono PCM via VOICE_COMMUNICATION with AEC & NS enabled.
 * - Speaker output: 24kHz, 16-bit mono PCM via USAGE_VOICE_COMMUNICATION & CONTENT_TYPE_SPEECH.
 * - Routing: MODE_IN_COMMUNICATION + built-in speakerphone during active session, restored on stop.
 * - Echo gate: while Jarvis is speaking (+ 300ms tail), forwards only mic frames above
 *   BARGE_IN_RMS_THRESHOLD so user barge-in works while residual speaker echo is silenced.
 * - Quota-saving Silence Gate: sends ZERO frames while muted or silent; buffers ~240ms
 *   pre-roll before speech starts so the first word isn't clipped, holds 900ms hangover
 *   across natural pauses, and signals onSpeechEnded() when the user finishes speaking.
 */
class AudioIO(context: Context) {
  private val audioManager =
    context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

  private val _micLevel = MutableStateFlow(0f)
  val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

  private val _speakerLevel = MutableStateFlow(0f)
  val speakerLevel: StateFlow<Float> = _speakerLevel.asStateFlow()

  private val _isPlayingAudio = MutableStateFlow(false)
  val isPlayingAudio: StateFlow<Boolean> = _isPlayingAudio.asStateFlow()

  @Volatile private var running = false
  @Volatile private var muted = false
  @Volatile private var lastSpeakerWriteMs = 0L
  @Volatile private var onSpeechEndedCallback: (() -> Unit)? = null

  private var audioRecord: AudioRecord? = null
  private var audioTrack: AudioTrack? = null
  private var echoCanceler: AcousticEchoCanceler? = null
  private var noiseSuppressor: NoiseSuppressor? = null
  private var recordThread: Thread? = null
  private var playThread: Thread? = null
  private val playQueue = LinkedBlockingQueue<ByteArray>()
  private var savedAudioMode = AudioManager.MODE_NORMAL
  private var savedSpeakerphoneOn = false
  private var activeAudioSourceName = "VOICE_COMMUNICATION"
  private val trackLock = Any()

  fun setMuted(isMuted: Boolean) {
    val wasMuted = muted
    muted = isMuted
    if (isMuted) {
      _micLevel.value = 0f
      if (!wasMuted) {
        onSpeechEndedCallback?.invoke()
      }
    }
  }

  @SuppressLint("MissingPermission")
  fun start(
    onMicChunk: (ByteArray) -> Unit,
    onSpeechEnded: () -> Unit = {},
  ): Boolean {
    if (running) return true
    running = true
    onSpeechEndedCallback = onSpeechEnded
    enterCommunicationMode()

    val trackOk = setupAudioTrack()
    val recordOk = setupAudioRecord()
    if (!trackOk || !recordOk) {
      AppLog.e(TAG, "Audio init failed (trackOk=$trackOk, recordOk=$recordOk)")
      stop()
      return false
    }

    playQueue.clear()
    playThread =
      thread(start = true, name = "JarvisPlayThread") {
        while (running) {
          val pcm =
            try {
              playQueue.poll(120, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
              break
            } ?: continue
          synchronized(trackLock) {
            val track = audioTrack ?: continue
            try {
              if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.play()
              }
              track.write(pcm, 0, pcm.size)
            } catch (e: Exception) {
              AppLog.e(TAG, "AudioTrack write error", e)
            }
          }
        }
      }

    val chunkBytes = INPUT_FRAME_SAMPLES * 2
    val readBuffer = ByteArray(chunkBytes)
    val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES + 1)

    recordThread =
      thread(start = true, name = "JarvisMicThread") {
        var currentRecord = audioRecord ?: return@thread
        var triedMicFallback = activeAudioSourceName == "MIC"
        var consecutiveAllZeroFrames = 0
        var sentCount = 0L
        var skippedSilentCount = 0L
        var peakRmsWindow = 0f
        var isSpeechActive = false
        var consecutiveSpeechFrames = 0
        var lastSpeechMs = 0L
        var lastLogMs = System.currentTimeMillis()
        try {
          currentRecord.startRecording()
          if (currentRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            AppLog.w(TAG, "AudioRecord not in RECORDING state (${currentRecord.recordingState}), trying MIC fallback")
            val fallback = reopenRecordWithSource(MediaRecorder.AudioSource.MIC, "MIC")
            if (fallback != null) {
              currentRecord = fallback
              triedMicFallback = true
              currentRecord.startRecording()
            }
          }
          AppLog.i(TAG, "Mic recording started (source=$activeAudioSourceName, state=${currentRecord.recordingState}, micMuted=${audioManager.isMicrophoneMute})")
          while (running) {
            val read = currentRecord.read(readBuffer, 0, readBuffer.size)
            if (read <= 0) {
              if (read < 0) AppLog.w(TAG, "AudioRecord read error: $read")
              continue
            }

            val chunk = if (read == readBuffer.size) readBuffer.copyOf() else readBuffer.copyOf(read)
            val rms = computeRms(chunk)
            if (rms > peakRmsWindow) peakRmsWindow = rms

            // If VOICE_COMMUNICATION returns exact binary zeros continuously while unmuted,
            // switch once to plain MIC (some devices silence VOICE_COMMUNICATION streams).
            if (!muted && !triedMicFallback) {
              val allZero = chunk.all { it.toInt() == 0 }
              if (allZero) {
                consecutiveAllZeroFrames++
                if (consecutiveAllZeroFrames >= DEAD_MIC_ZERO_FRAMES) {
                  AppLog.w(TAG, "VOICE_COMMUNICATION returned $consecutiveAllZeroFrames silent zero frames — switching to AudioSource.MIC")
                  val fallback = reopenRecordWithSource(MediaRecorder.AudioSource.MIC, "MIC")
                  triedMicFallback = true
                  consecutiveAllZeroFrames = 0
                  if (fallback != null) {
                    currentRecord = fallback
                    currentRecord.startRecording()
                  }
                }
              } else {
                consecutiveAllZeroFrames = 0
              }
            }

            val now = System.currentTimeMillis()
            if (now - lastLogMs >= 5000L) {
              AppLog.d(
                TAG,
                "Mic telemetry: source=$activeAudioSourceName, sent=$sentCount, skipped=$skippedSilentCount, active=$isSpeechActive, peakRms=${"%.4f".format(peakRmsWindow)}, muted=$muted",
              )
              peakRmsWindow = 0f
              lastLogMs = now
            }

            val smoothed = (_micLevel.value * 0.45f) + (normalizeRms(rms) * 0.55f)
            _micLevel.value = if (muted) 0f else smoothed

            val withinSpeakerTail = (now - lastSpeakerWriteMs) <= ECHO_TAIL_MS
            if (!withinSpeakerTail && _isPlayingAudio.value) {
              _isPlayingAudio.value = false
              _speakerLevel.value = 0f
            }

            when {
              muted -> {
                consecutiveSpeechFrames = 0
                if (isSpeechActive) {
                  isSpeechActive = false
                  preRoll.clear()
                  onSpeechEnded()
                }
                skippedSilentCount++
              }
              withinSpeakerTail && rms < BARGE_IN_RMS_THRESHOLD -> {
                // Suppress residual speaker echo — send nothing instead of silence frames
                consecutiveSpeechFrames = 0
                if (isSpeechActive) {
                  isSpeechActive = false
                  preRoll.clear()
                }
                skippedSilentCount++
              }
              else -> {
                val threshold = if (withinSpeakerTail) BARGE_IN_RMS_THRESHOLD else SPEECH_RMS_THRESHOLD
                if (rms >= threshold) {
                  if (!isSpeechActive) {
                    consecutiveSpeechFrames++
                    if (consecutiveSpeechFrames >= SPEECH_START_FRAMES) {
                      // Confirmed speech onset: flush pre-roll so the opening syllable isn't clipped
                      while (preRoll.isNotEmpty()) {
                        onMicChunk(preRoll.removeFirst())
                        sentCount++
                      }
                      isSpeechActive = true
                      lastSpeechMs = now
                      onMicChunk(chunk)
                      sentCount++
                    } else {
                      // Brief click/tap guard: keep in local pre-roll until confirmed
                      if (preRoll.size >= PRE_ROLL_FRAMES) {
                        preRoll.removeFirst()
                      }
                      preRoll.addLast(chunk)
                      skippedSilentCount++
                    }
                  } else {
                    lastSpeechMs = now
                    onMicChunk(chunk)
                    sentCount++
                  }
                } else if (isSpeechActive && (now - lastSpeechMs) <= SPEECH_HANGOVER_MS) {
                  // Short pause inside a sentence — keep stream continuous
                  onMicChunk(chunk)
                  sentCount++
                } else if (isSpeechActive) {
                  // User stopped speaking — flush Gemini VAD immediately and pause audio streaming
                  isSpeechActive = false
                  consecutiveSpeechFrames = 0
                  preRoll.clear()
                  onSpeechEnded()
                  skippedSilentCount++
                } else {
                  // Quiet room: buffer tiny pre-roll locally, send ZERO frames to Gemini (saves quota)
                  consecutiveSpeechFrames = 0
                  if (preRoll.size >= PRE_ROLL_FRAMES) {
                    preRoll.removeFirst()
                  }
                  preRoll.addLast(chunk)
                  skippedSilentCount++
                }
              }
            }
          }
        } catch (e: Exception) {
          if (running) {
            AppLog.e(TAG, "Mic loop error", e)
          }
        } finally {
          preRoll.clear()
          _micLevel.value = 0f
        }
      }
    AppLog.i(TAG, "AudioIO started (MODE_IN_COMMUNICATION + Silence Gate, source=$activeAudioSourceName)")
    return true
  }

  fun playSpeakerChunk(pcm24k: ByteArray) {
    if (!running || pcm24k.isEmpty()) return
    val rms = computeRms(pcm24k)
    _speakerLevel.value = (_speakerLevel.value * 0.35f) + (normalizeRms(rms) * 0.65f)
    lastSpeakerWriteMs = System.currentTimeMillis()
    _isPlayingAudio.value = true
    playQueue.offer(pcm24k)
  }

  fun flushSpeaker() {
    playQueue.clear()
    synchronized(trackLock) {
      val track = audioTrack ?: return
      try {
        if (track.state == AudioTrack.STATE_INITIALIZED) {
          track.pause()
          track.flush()
          track.play()
        }
      } catch (e: Exception) {
        AppLog.w(TAG, "AudioTrack flush failed: ${e.message}")
      }
    }
    lastSpeakerWriteMs = 0L
    _isPlayingAudio.value = false
    _speakerLevel.value = 0f
  }

  fun stop() {
    if (!running && audioRecord == null && audioTrack == null) return
    running = false
    onSpeechEndedCallback = null
    playQueue.clear()

    try {
      recordThread?.join(400)
    } catch (_: InterruptedException) {}
    recordThread = null

    try {
      playThread?.interrupt()
      playThread?.join(400)
    } catch (_: InterruptedException) {}
    playThread = null

    try {
      echoCanceler?.release()
    } catch (_: Exception) {}
    echoCanceler = null

    try {
      noiseSuppressor?.release()
    } catch (_: Exception) {}
    noiseSuppressor = null

    try {
      audioRecord?.stop()
    } catch (_: Exception) {}
    try {
      audioRecord?.release()
    } catch (_: Exception) {}
    audioRecord = null

    synchronized(trackLock) {
      try {
        audioTrack?.pause()
        audioTrack?.flush()
        audioTrack?.stop()
      } catch (_: Exception) {}
      try {
        audioTrack?.release()
      } catch (_: Exception) {}
      audioTrack = null
    }

    _micLevel.value = 0f
    _speakerLevel.value = 0f
    _isPlayingAudio.value = false
    lastSpeakerWriteMs = 0L

    exitCommunicationMode()
    AppLog.i(TAG, "AudioIO stopped (MODE_NORMAL restored)")
  }

  private fun enterCommunicationMode() {
    try {
      savedAudioMode = audioManager.mode
      audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val speaker =
          audioManager.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
          }
        if (speaker != null) {
          audioManager.setCommunicationDevice(speaker)
        }
      } else {
        @Suppress("DEPRECATION")
        savedSpeakerphoneOn = audioManager.isSpeakerphoneOn
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = true
      }
    } catch (e: Exception) {
      AppLog.w(TAG, "Could not set communication mode: ${e.message}")
    }
  }

  private fun exitCommunicationMode() {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        audioManager.clearCommunicationDevice()
      } else {
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = savedSpeakerphoneOn
      }
      audioManager.mode = AudioManager.MODE_NORMAL
    } catch (e: Exception) {
      AppLog.w(TAG, "Could not restore audio mode: ${e.message}")
    }
  }

  private fun setupAudioTrack(): Boolean {
    return try {
      val minBuf =
        AudioTrack.getMinBufferSize(
          OUTPUT_SAMPLE_RATE,
          AudioFormat.CHANNEL_OUT_MONO,
          AudioFormat.ENCODING_PCM_16BIT,
        )
      val bufferSize = maxOf(minBuf, OUTPUT_SAMPLE_RATE * 2 / 5)
      val attributes =
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
      val format =
        AudioFormat.Builder()
          .setSampleRate(OUTPUT_SAMPLE_RATE)
          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
          .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
          .build()
      val track =
        AudioTrack.Builder()
          .setAudioAttributes(attributes)
          .setAudioFormat(format)
          .setBufferSizeInBytes(bufferSize)
          .setTransferMode(AudioTrack.MODE_STREAM)
          .build()
      if (track.state != AudioTrack.STATE_INITIALIZED) {
        track.release()
        return false
      }
      track.play()
      synchronized(trackLock) { audioTrack = track }
      true
    } catch (e: Exception) {
      AppLog.e(TAG, "AudioTrack setup failed", e)
      false
    }
  }

  @SuppressLint("MissingPermission")
  private fun setupAudioRecord(): Boolean {
    return try {
      val vc = createRecordWithSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION, "VOICE_COMMUNICATION")
      if (vc != null) {
        audioRecord = vc
        return true
      }
      val mic = createRecordWithSource(MediaRecorder.AudioSource.MIC, "MIC")
      if (mic != null) {
        audioRecord = mic
        return true
      }
      false
    } catch (e: Exception) {
      AppLog.e(TAG, "AudioRecord setup failed", e)
      false
    }
  }

  @SuppressLint("MissingPermission")
  private fun createRecordWithSource(source: Int, sourceName: String): AudioRecord? {
    return try {
      val minBuf =
        AudioRecord.getMinBufferSize(
          INPUT_SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT,
        )
      val bufferSize = maxOf(minBuf * 2, INPUT_FRAME_SAMPLES * 4)
      val record =
        AudioRecord(
          source,
          INPUT_SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT,
          bufferSize,
        )
      if (record.state != AudioRecord.STATE_INITIALIZED) {
        record.release()
        AppLog.w(TAG, "AudioRecord init failed for $sourceName")
        return null
      }

      if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
        val sessionId = record.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
          echoCanceler =
            AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
          noiseSuppressor =
            NoiseSuppressor.create(sessionId)?.apply { enabled = true }
        }
      }
      activeAudioSourceName = sourceName
      record
    } catch (e: Exception) {
      AppLog.e(TAG, "createRecordWithSource($sourceName) failed", e)
      null
    }
  }

  @SuppressLint("MissingPermission")
  private fun reopenRecordWithSource(source: Int, sourceName: String): AudioRecord? {
    try {
      echoCanceler?.release()
    } catch (_: Exception) {}
    echoCanceler = null
    try {
      noiseSuppressor?.release()
    } catch (_: Exception) {}
    noiseSuppressor = null
    try {
      audioRecord?.stop()
    } catch (_: Exception) {}
    try {
      audioRecord?.release()
    } catch (_: Exception) {}
    audioRecord = null

    val replacement = createRecordWithSource(source, sourceName)
    audioRecord = replacement
    return replacement
  }

  private fun computeRms(pcm16: ByteArray): Float {
    val sampleCount = pcm16.size / 2
    if (sampleCount == 0) return 0f
    var sumSquares = 0.0
    var i = 0
    while (i + 1 < pcm16.size) {
      val low = pcm16[i].toInt() and 0xFF
      val high = pcm16[i + 1].toInt()
      val sample = ((high shl 8) or low).toShort().toFloat() / 32768f
      sumSquares += (sample * sample).toDouble()
      i += 2
    }
    return sqrt(sumSquares / sampleCount).toFloat()
  }

  private fun normalizeRms(rms: Float): Float {
    return (rms * 5.2f).coerceIn(0f, 1f)
  }

  companion object {
    private const val TAG = "AudioIO"
    const val INPUT_SAMPLE_RATE = 16000
    const val OUTPUT_SAMPLE_RATE = 24000
    const val INPUT_FRAME_SAMPLES = 640 // 40ms @ 16kHz
    const val ECHO_TAIL_MS = 300L

    /**
     * Software echo gate threshold (normalized PCM RMS 0..1) applied while Jarvis is speaking
     * plus ECHO_TAIL_MS afterward. High enough to block residual speaker echo while letting
     * a nearby user interrupt cleanly.
     */
    const val BARGE_IN_RMS_THRESHOLD = 0.085f
    const val SPEECH_RMS_THRESHOLD = 0.016f
    const val SPEECH_HANGOVER_MS = 900L
    private const val SPEECH_START_FRAMES = 2 // 80ms debounce avoids single clicks/taps burning quota
    private const val PRE_ROLL_FRAMES = 6 // ~240ms @ 40ms frames
    private const val DEAD_MIC_ZERO_FRAMES = 25 // ~1.0s of exact zero PCM frames
  }
}
