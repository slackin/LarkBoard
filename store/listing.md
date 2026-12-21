# Google Play listing

Everything to paste into the Play Console. Images are in this folder:
`icon-512.png` (app icon, 512×512) and `feature-graphic.png` (1024×500). The phone screenshots
(2–8, 9:16, at least 1080 px on the short side) are still to be taken on a real phone.

## Store settings

- **App name** (30 max): `LarkBoard: Voice Keyboard`
- **Category:** Productivity (Tools also fits)
- **Tags:** Keyboard, Productivity
- **Contact email:** larkboard@halcyon.tel
- **Website:** https://halcyon.tel/larkboard/
- **Privacy policy:** https://halcyon.tel/larkboard/privacy/
- **Price:** Free. **Ads:** No. **In-app purchases:** No.

## Short description (80 max)

```
Talk, and it types: cleaned up, private, then Grammar, Pro or Pirate in one tap.
```

## Full description (4000 max)

```
Say it. Lark types it.

LarkBoard is a keyboard for voice dictation. Tap the mic in any app, talk the way you normally would, and tap stop. Your words go in with punctuation added and the "um"s, stutters and false starts taken out, but otherwise exactly as you said them. Read it over, then send.

PICK HOW IT SOUNDS
After you dictate, three buttons appear above the keys:
• Grammar fixes grammar mistakes and keeps your wording.
• Pro rewords it to sound friendly and professional.
• Original puts back exactly what the speech recognizer heard.
They keep working even after you edit the text. And just for fun, the ⋯ button turns it into Redneck, Victorian, Pirate, Shakespeare or Gen Z.

TALK NATURALLY
Pause to think. Correct yourself ("let's meet at 3, no, 4") and Lark keeps the correction. It keeps listening until you tap stop.

PRIVATE BY DEFAULT
Choose the engine that cleans up your words:
• Gemma: runs on your phone. Free and private, after a one-time 2.5 GB download.
• Gemini Nano: runs on your phone, on recent Pixels and the Galaxy S25.
• Claude: the best wording, in the cloud, with your own Anthropic API key.
With Gemma or Gemini Nano, what you say never leaves your phone. LarkBoard never stores or logs what you type, and the mic turns itself off in password fields.

LEARNS YOUR WORDS
If it keeps getting a name wrong, select it and tap "Add to dictionary". From then on, Lark spells it your way.

A REAL KEYBOARD TOO
Type normally when you'd rather not talk. Fast typing doesn't drop letters.

FREE AND OPEN SOURCE
No ads, no accounts, no tracking. The code is on GitHub under the Apache 2.0 license: https://github.com/slackin/LarkBoard

Speech recognition and AI can make mistakes, so always read the text before you send it.

Help: https://halcyon.tel/larkboard/support/
```

## Data safety form

Answers that match the privacy policy:

- **Does the app collect or share user data?** Yes, because of two parts:
  - **Google ML Kit** (used for Gemini Nano) sends device info and error codes to Google for diagnostics and usage.
    Declare *App info and performance → Diagnostics*, and *Device or other IDs* if the form asks. It's collected,
    not shared, processed ephemerally: no. Not optional. Purpose: Analytics, App functionality.
    Source: https://developers.google.com/ml-kit/android-data-disclosure
  - **Claude engine** (only if the user picks it): the dictated text and dictionary words go to Anthropic.
    Declare *Messages → Other in-app messages* as *shared*, optional, purpose App functionality. Not audio:
    no sound is ever sent.
- **Encrypted in transit:** Yes.
- **Can users request deletion:** Yes. Everything is on the phone; https://halcyon.tel/larkboard/privacy/#delete
- **Speech recognition:** done by the phone's own recognition service, not by LarkBoard; no audio is collected by the app.

## Other Play Console forms

- **Content rating:** Utility/Productivity. No violence, sexual content, gambling or user-to-user chat.
  The fun styles are text rewrites of the user's own words.
- **Target audience:** 13 and older (the policy says it isn't directed at children under 13).
- **Ads:** none. **Government app:** no. **Financial features:** none. **Health:** none.
- **Permissions:** `RECORD_AUDIO` is used only while the user is dictating. Keyboards (`BIND_INPUT_METHOD`)
  need no special declaration.
- **App access:** everything works without an account (Claude needs the user's own API key, not a login).

## Before the first release

1. Create the mailbox larkboard@halcyon.tel.
2. Raise `targetSdk` to 36: new apps must target Android 16 (API 36) since August 31, 2026.
3. Make an upload key (keep it out of git) and build an Android App Bundle: `./gradlew bundleRelease`.
4. Take 2–8 phone screenshots.
5. A new personal developer account must run a closed test with at least 12 testers for 14 days
   before it can publish to production.
