# LarkBoard

<img src="brand/logo.svg" alt="LarkBoard logo" width="96" align="right">

**A free Android voice keyboard that cleans up what you say.** Tap the mic, talk, tap stop: your words go into the text
field with punctuation added, the "um"s taken out and the grammar fixed (or, on Basic, just as you said them). It works in English, Latin
American Spanish and Brazilian Portuguese, and translates between them.

**[Get LarkBoard on Google Play](https://play.google.com/store/apps/details?id=tel.halcyon.larkboard)** · Android 8 and
newer · no ads, no account · in beta

| You say | LarkBoard types |
|---|---|
| um yeah so me and jake aint gonna make it uh the the truck broke down can we do thursday at 3 no 4 | Yeah, so Jake and I aren't gonna make it. The truck broke down. Can we do Thursday at 4? |

<p>
<img src="store/screenshots/1-basic.png" alt="A dictated message in LarkBoard, with the Original, Grammar and Pro buttons above the keys" width="240">
<img src="store/screenshots/2-pro.png" alt="The same message after tapping Pro" width="240">
<img src="store/screenshots/3-pirate.png" alt="The same message as a pirate would say it" width="240">
</p>

## What it does

After you dictate, or type, one tap changes how your message reads:

- **Original**: exactly what the speech recognizer heard.
- **Grammar**: grammar and spelling fixed, your wording kept.
- **Pro**: reworded to sound friendly and professional.
- **Translation**: into English, Spanish or Portuguese. Switch it on under Dictation in the app
  ([how it works, with pictures](https://halcyon.tel/larkboard/translate/)).
- **Fun styles**: Redneck, Pirate, Shakespeare, Australian, Pig Latin and more. Pick which, or switch them all off.

The buttons keep working after you edit the text. If you correct yourself out loud ("at 3, no, 4"), it keeps the
correction. A personal dictionary spells names your way.

It's a full keyboard too, with swipe typing, suggestions, autocorrect, emoji search, and split keys on wide screens. Those
are worked out on the phone, and don't learn from what you type.

## Cleanup engines

You choose the AI that cleans up your words:

| Engine | Where it runs | Needs |
|---|---|---|
| **LarkBoard Cloud** (easiest) | Our own server, running Gemma 4 | Nothing. Free during the beta |
| **Gemma 4 E2B** (most private) | On the phone, with [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) (GPU, CPU fallback) | A one-time 2.5 GB model download |
| **Gemini Nano** | On the phone, through Android AICore and the ML Kit Prompt API | A supported phone (recent Pixels, Galaxy S25) |
| **Claude** | Anthropic's API, in the cloud | Your own Anthropic API key |
| **Your own server** | Any Ollama or OpenAI-compatible server | Its address |

LarkBoard Cloud is the most thoroughly tested; results from the engines on the phone may vary.

## Privacy

Your phone's own speech recognition service turns your voice into text; LarkBoard never records audio. With Gemma or Gemini
Nano, that text is cleaned up on the phone and doesn't leave it. LarkBoard Cloud doesn't store or log the text it's sent.
LarkBoard never logs what you dictate or type, the mic is off in password fields, and API keys are stored encrypted on the
phone. The [privacy policy](https://halcyon.tel/larkboard/privacy/) has the details.

## Links

- [Website](https://halcyon.tel/larkboard/) and [help](https://halcyon.tel/larkboard/support/)
- [Google Play](https://play.google.com/store/apps/details?id=tel.halcyon.larkboard)
- Bugs and ideas: [open an issue](https://github.com/slackin/LarkBoard/issues), or use Send feedback in the app
- Made by [Halcyon](https://halcyon.tel/), published on Google Play by Colonial Pool Company

## Building

Most people should get LarkBoard from [Google Play](https://play.google.com/store/apps/details?id=tel.halcyon.larkboard), which keeps it up to date; there are no APK
downloads here. To build it yourself: you need JDK 17 and the Android SDK (compileSdk 36).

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
- Word lists and phrase data from open sources, credited in the `*.NOTICE.txt` files in `app/src/main/assets`.
