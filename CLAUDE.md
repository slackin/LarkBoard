# lark-keyboard

Lark: an Android keyboard (IME) for voice dictation with AI cleanup.

## How it works

Mic tap → Android `SpeechRecognizer` (keeps listening across pauses until the user
taps stop) → transcript sent to Claude for grammar/punctuation/wording cleanup →
result committed into the focused text field, where the user reviews it before
sending. A "Use original" button swaps back to the raw transcript. If the AI step
fails, the raw transcript is inserted and the error is shown in the strip.

## Stack

- Kotlin, plain Views (no Compose), minSdk 26, compileSdk 36, AGP 8.13.2, Gradle 8.14.8.
- Speech-to-text: Android `SpeechRecognizer` (`VoiceCapture.kt`).
- Cleanup: Anthropic Java SDK (`com.anthropic:anthropic-java`), beta messages endpoint,
  model `claude-opus-5-5` at effort LOW, server-side refusal fallbacks on (`TextRefiner.kt`).
- API key and settings: `EncryptedSharedPreferences` (`Prefs.kt`), entered in `SettingsActivity`.

## Build & test

- `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.
- Debug builds include `DebugRefineReceiver` for testing the cleanup prompt without a mic:
  `adb shell am broadcast -n dev.lark.keyboard/.DebugRefineReceiver --es text "'um so can we meet at 3 no 4'"`
  then `adb logcat -s LarkRefine`.

## Guiding principles

- Keep signing keys, keystores and API keys out of git. The API key lives only on-device.
