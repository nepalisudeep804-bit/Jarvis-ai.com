# AGENTS.md — Jarvis Voice Assistant

## Ye App Kya Hai
**Jarvis** ek Android voice assistant app hai jo **Gemini Live** (`BidiGenerateContent` WebSocket) se real-time audio me baat karta hai. Isme 3D claymorphism main screen, dark HUD settings screen, bidirectional PCM audio with echo cancellation, device tools (torch, time, battery, app launcher, volume, WhatsApp message, YouTube player), aur persistent JSON diary memory shamil hai.

## Project Files Aur Unka Kaam
- `app/src/main/java/com/example/LiveSession.kt` — Gemini Live WebSocket session (`models/gemini-live-1`), `buildSetupMessage()`, `buildSystemPrompt()`, `buildTools()` (10 tools), audio chunk streaming, live transcription aur toolCall/toolResponse handling.
- `app/src/main/java/com/example/MainActivity.kt` — App entry point, edge-to-edge system bar switching (light icons on Clay main screen, dark on HUD settings), runtime permissions (`RECORD_AUDIO`, `READ_CONTACTS`), aur `MainScreen`/`SettingsScreen`/`MemoriesScreen`/`LogsScreen` navigation (`BackHandler` ke saath).
- `app/src/main/java/com/example/AudioIO.kt` — Full-duplex audio engine: mic input 16kHz PCM (`VOICE_COMMUNICATION`, `AcousticEchoCanceler`, `NoiseSuppressor`), speaker output 24kHz PCM (`USAGE_VOICE_COMMUNICATION`, `CONTENT_TYPE_SPEECH`), `MODE_IN_COMMUNICATION` loudspeaker routing, barge-in echo gate (`BARGE_IN_RMS_THRESHOLD` + 300ms tail), aur Orb ke liye live RMS levels.
- `app/src/main/java/com/example/OrbView.kt` — 3D claymorphism voice orb (radial pastel gradients, specular highlight, ground shadow, smooth breathing aur voice RMS squash-and-stretch; bina ghoomte rings ke).
- `app/src/main/java/com/example/Prefs.kt` — User preferences storage (`jarvis_prefs`): assistant name (default `Jarvis`), Gemini voice selection, aur Android Keystore AES-256-GCM encrypted API key (UI me sirf aakhri 4 akshar masked dikhte hain).
- `app/src/main/java/com/example/Memory.kt` — Pehli memory layer (`filesDir/memory.json`): atomic temp-file write + rename, max 50 entries, `add()`, `remove()`, `removeEntry()`, `all()`, aur `formattedForPrompt()`.
- `app/src/main/java/com/example/DeviceTools.kt` — Saare 10 tools ka implementation: `set_torch`, `get_time`, `get_battery`, `open_app`, `set_volume`, `whatsapp_message`, `play_youtube`, `remember`, `forget`, `list_memories`.
- `app/src/main/java/com/example/JarvisAccessibilityService.kt` — Flag-gated AccessibilityService sirf `com.whatsapp` (10s auto-send flag) aur `com.google.android.youtube` (15s non-ad video auto-play flag) ke liye.
- `app/src/main/java/com/example/ClayDrawable.kt` — Reusable `ClayDrawable` class aur Compose `Modifier.claySurface(...)` (soft outer shadow, highlight glow, inner bevel, aur pressed inverted state).
- `app/src/main/java/com/example/MainScreen.kt` — Soft pastel 3D claymorphism main screen UI.
- `app/src/main/java/com/example/SettingsScreen.kt` — Dark HUD settings screen (`#05080F`), Yaadein (Memories) screen, aur sanitized Logs screen.
- `app/src/main/java/com/example/JarvisViewModel.kt` — MVVM coordinator between `LiveSession`, `AudioIO`, `DeviceTools`, `Memory`, and Compose UI.
- `app/src/main/java/com/example/AppLog.kt` — Sanitized logger jo API key aur `key=` query strings ko hamesha `[REDACTED]` karta hai.

## Build Command
```bash
./gradlew :app:assembleDebug
```

## APK Output & Copy Location
- Gradle output APK: `app/build/outputs/apk/debug/app-debug.apk`
- Copy destination (Termux/local build ke liye): `~/storage/downloads/Jarvis.apk` (ya device par `cp app/build/outputs/apk/debug/app-debug.apk /sdcard/Download/Jarvis.apk`)

## Strict Rules (Niyam)
1. **Har badlav ke baad build karna hai** (`./gradlew :app:assembleDebug`).
2. **Har release/badlav par `versionName` ek point badhana hai** (`app/build.gradle.kts` me `versionName` + `versionCode`).
3. **API key kabhi code, git, ya log me nahi likhni** — user key sirf Settings screen se dalta hai aur `Prefs.kt` use Android Keystore AES-256-GCM se encrypt karke rakhta hai.
4. `AppLog` ke bina raw WebSocket URL ya headers print mat karo.
