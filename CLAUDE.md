# lark-keyboard

Lark: an Android keyboard (IME) for voice dictation with AI cleanup.

## How it works

Mic tap → Android `SpeechRecognizer` (keeps listening across pauses until the user
taps stop) → transcript cleaned up by the selected engine (grammar, punctuation, wording) →
result committed into the focused text field, where the user reviews it before
sending. A "Use original" button swaps back to the raw transcript. If the AI step
fails, the raw transcript is inserted and the error is shown in the strip.

## Stack

- Kotlin, plain Views (no Compose), minSdk 26, compileSdk 36, AGP 8.13.2, Gradle 8.14.8.
- Kotlin 2.4 (required: LiteRT-LM ships Kotlin 2.4 metadata).
- Settings screen: Jetpack Compose + Material 3 with dynamic (wallpaper) colors. Compose BOM is
  pinned to 2026.06.01, the last release that works with AGP 8.13 / compileSdk 36; newer ones
  need AGP 9.1+ and compileSdk 37.
- Keyboard UI: plain Views styled from `KeyboardPalette` (Material You system colors, light and
  dark), vector icons in `res/drawable/ic_*.xml`.
- `res/xml/method.xml` sets `languageSettingsActivity` too: that's the gear next to Lark in the
  Android 16+ keyboard picker.
- Speech-to-text: Android `SpeechRecognizer` (`VoiceCapture.kt`).
- Cleanup engines, behind the `Refiner` interface (`Refiner.kt`, which also holds the shared
  prompt `CleanupPrompt`). Picked in settings; until the user picks, the default is Gemma once
  its model is downloaded, otherwise Gemini Nano.
  - **Gemini Nano** (`NanoRefiner.kt`): ML Kit Prompt API (`genai-prompt`) on Android AICore.
    Free, on-device, no key; only on supported phones (Galaxy S25, recent Pixels).
    AICore only serves the *top* foreground app (foreground services are blocked), and a
    keyboard doesn't count, so each cleanup briefly opens an invisible, unfocusable activity
    (`ForegroundShim.kt`). That costs the app its top spot, and Chrome hides the keyboard when
    it happens; no shim change can avoid it. The shim waits for the app to get focus back
    before text is inserted (Chrome drops text sent earlier).
    On an S25 Ultra, warm Gemma beat Nano: ~0.6 s for a sentence, ~2.7 s for 95 words.
  - **Gemma** (`GemmaRefiner.kt`): Gemma 4 E2B (`gemma-4-E2B-it.litertlm`, Apache-2.0,
    ungated on Hugging Face, ~2.5 GB) run with LiteRT-LM, GPU first, CPU fallback.
    Downloaded with `DownloadManager` into the app's external files dir.
  - **Claude** (`ClaudeRefiner.kt`): Anthropic Java SDK, beta messages endpoint, model
    `claude-opus-5-5` at effort LOW, server-side refusal fallbacks on. Needs the user's API key.
- Personal dictionary (`Dictionary.kt`): words spelled the user's way plus the mishearings
  seen for each. Added by selecting text in any field and tapping "Add to dictionary" on the
  keyboard (the keys then type into the word, not the field), or in settings. Used three ways:
  speech recognizer hints (`EXTRA_BIASING_STRINGS`, dropped automatically if the recognizer
  rejects them), whole-word replacement of known mishearings before and after cleanup, and a
  `<vocabulary>` block in the cleanup prompt's user message.
- Settings: `EncryptedSharedPreferences` (`Prefs.kt`), edited in `SettingsActivity`.

## Build & test

- `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.
- Publish a build for the phone: `deploy/publish.sh` → https://pugbot.net/larkboard/
  (static files in `/home/pugbot.net/public_html/larkboard` on 10.10.0.2; keeps the five
  newest APKs plus `larkboard-latest.apk`). Bump `versionCode` so it installs as an update.
- Debug builds include `DebugRefineReceiver` for testing the cleanup prompt without a mic:
  `adb shell am broadcast -n dev.lark.keyboard/.DebugRefineReceiver --es text "'um so can we meet at 3 no 4'"`
  then `adb logcat -s LarkRefine`. (Nano fails here: a broadcast isn't foreground.)
- Test emulator: use the `lark-test` AVD (`emulator -avd lark-test -port 5560`). `cpc-test`
  belongs to other projects; don't use or stop it.
- In debug builds, long-pressing the keyboard's mic runs a sample transcript through the
  selected engine; `adb logcat -s LarkIme` shows the engine, time taken and output.

## Guiding principles

- Keep signing keys, keystores and API keys out of git. The API key lives only on-device.
- Never log what the user dictated or typed (the phone runs debug builds, so "debug only" isn't
  enough). Log engines, timings and lengths; only the built-in sample transcript's output is logged.
- Password fields (text/web/visible password, numeric password): the mic is off, and selections
  are never offered to the dictionary. Held dictation text waits for an ordinary field.
