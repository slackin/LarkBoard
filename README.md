# LarkBoard

<img src="brand/logo.svg" alt="LarkBoard logo" width="96" align="right">

An Android keyboard for voice dictation. Tap the mic, talk, tap stop: your words go into the text
field with punctuation added and the "um"s taken out, but otherwise just as you said them. Then
pick how you want it:

- **Original**: exactly what the speech recognizer heard.
- **Grammar**: grammar and spelling fixed, your wording kept.
- **Pro**: reworded to sound friendly and professional.
- **⋯**: for fun, reword it as Redneck, Pirate, Shakespeare, Australian, Pig Latin and more. Pick which in settings.

The buttons keep working after you edit the text. It's a regular keyboard too.

Website, help and privacy policy: https://halcyon.tel/larkboard/

**Download and setup guide:** <https://pugbot.net/larkboard/>. It's a test build, not on Google
Play, for Android 8 and newer.

## Cleanup engines

Pick one in the app's settings:

| Engine | Where it runs | Needs |
|---|---|---|
| **Gemma 4 E2B** (recommended) | On the phone, with [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) (GPU, CPU fallback) | A one-time 2.5 GB model download |
| **Gemini Nano** | On the phone, through Android AICore and the ML Kit Prompt API | A supported phone (recent Pixels, Galaxy S25) |
| **Claude** | Anthropic's API, in the cloud | Your own Anthropic API key |

With Gemma or Gemini Nano, nothing you say leaves the phone. LarkBoard never logs what you
dictate or type, the mic is off in password fields, and an API key is kept only in encrypted
storage on the phone.

## Building

Requires JDK 17 and the Android SDK (compileSdk 36).

```sh
./gradlew assembleDebug    # → app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest
```

Kotlin, plain Android Views for the keyboard (one custom view draws and handles the keys) and
Jetpack Compose with Material 3 for the settings screen. `CLAUDE.md` has a fuller tour of how it
works, and the debugging hooks for trying the cleanup prompts without a microphone.

## License

Copyright 2026 The LarkBoard Authors.

Licensed under the [Apache License, Version 2.0](LICENSE).

The app depends on, or downloads at run time, third-party software under its own terms,
including:

- [Gemma](https://ai.google.dev/gemma) 4 E2B model weights, Apache-2.0, downloaded from
  Hugging Face on request.
- [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM), Apache-2.0.
- The [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java), Apache-2.0.
- [ML Kit GenAI](https://developers.google.com/ml-kit/genai) (Gemini Nano), under Google's
  [ML Kit terms](https://developers.google.com/ml-kit/terms). It is not open source.
