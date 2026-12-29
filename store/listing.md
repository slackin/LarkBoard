# Google Play listing

This is the English listing; `listing-es-419.md` and `listing-pt-BR.md` hold the translations, `countries.md` where it's offered and why.

Everything to paste into the Play Console. Images are in this folder: `icon-512.png` (app icon,
512×512), `feature-graphic.png` (1024×500) and `screenshots/` (four phone screenshots, 1080×1920).
Upload `app/build/outputs/bundle/release/app-release.aab` from `./gradlew bundleRelease`.

## Store settings

- **Developer account:** Colonial Pool Company (organization account; legal name Colonial Pool Company
  LLC; trader, so its address, appdev@colonialpool.co and phone show on the listing). The privacy
  policy and terms name it as the publisher, as Play requires; if the account's name differs, change
  `site/privacy/`, `site/terms/`, the site footer and the settings screen's About line to match.
- **Package name** (permanent after the first upload): `tel.halcyon.larkboard`
- **App name** (30 max): `LarkBoard: Voice Keyboard`
- **Category:** Productivity (Tools also fits)
- **Tags:** Keyboard, Productivity
- **Contact email:** larkboard@halcyon.tel
- **Website:** https://halcyon.tel/larkboard/
- **Privacy policy:** https://halcyon.tel/larkboard/privacy/
- **Price:** Free. **Ads:** No. **In-app purchases:** No.

## Short description (80 max)

```
Talk, and it types it, cleaned up. Then Grammar, Pro or Pirate in one tap.
```

## Full description (4000 max)

```
Say it. Lark types it.

LarkBoard is a keyboard for voice dictation. Tap the mic in any app, talk the way you normally would, and tap stop. Your words go in with punctuation added, the "um"s, stutters and false starts taken out, and grammar mistakes fixed. Prefer your exact wording? Choose Basic in the app. Read it over, then send.

PICK HOW IT SOUNDS
After you dictate, three buttons appear above the keys:
• Grammar fixes grammar mistakes and keeps your wording.
• Pro rewords it to sound friendly and professional.
• Original puts back exactly what the speech recognizer heard.
They keep working even after you edit the text. And just for fun, the ⋯ button turns it into Pirate, Shakespeare, Australian, Pig Latin and more: pick your favorites from 19 styles.

TRANSLATE
Switch on Translation, and LarkBoard turns what you say or type into English, Spanish or Portuguese. Someone writes in Spanish? Answer by talking in English.

TALK NATURALLY
Pause to think. Correct yourself ("let's meet at 3, no, 4") and LarkBoard keeps the correction. It keeps listening until you tap stop.

CHOOSE YOUR ENGINE
Pick the AI that cleans up your words:
• LarkBoard Cloud: works right away, with nothing to download and no key. Free during the beta. Your text is cleaned up on our server and never stored.
• Gemma: runs on your phone. Free and private, after a one-time 2.5 GB download.
• Gemini Nano: runs on your phone, on recent Pixels and the Galaxy S25.
• Claude: the best wording, in the cloud, with your own Anthropic API key.
With Gemma or Gemini Nano, what you say never leaves your phone. LarkBoard never stores or logs what you type, and the mic turns itself off in password fields.

LEARNS YOUR WORDS
If it keeps getting a name wrong, select it and tap "Add to dictionary". From then on, LarkBoard spells it your way.

A REAL KEYBOARD TOO
Swipe or type when you'd rather not talk. Slide over a word's letters to type it. Suggestions finish your words and offer the next one, and typos get fixed, all worked out on your phone. Emoji with search, accents and signs by holding a key, and keys that split on unfolded phones and tablets.

ENGLISH, ESPAÑOL, PORTUGUÊS
Works in English, Latin American Spanish and Brazilian Portuguese, and follows your phone's language.

FREE AND OPEN SOURCE
No ads, no accounts, no tracking. The code is on GitHub under the Apache 2.0 license: https://github.com/slackin/LarkBoard

Speech recognition and AI can make mistakes, so always read the text before you send it.

Help: https://halcyon.tel/larkboard/support/
```

## What's new (500 max)

```
Translation is here! Talk or type in your language, tap ⋯, and send it in English, Spanish or Portuguese. Switch it on in the LarkBoard app under Dictation.

Also new:
• Fun styles can be switched off entirely.
• In Spanish, Grammar and Pro keep your tú, vos or usted far more often.
• The app is much smaller.
```

## Data safety form

Answers that match the privacy policy:

- **Does the app collect or share user data?** Yes, because of two parts:
  - **Google ML Kit** (used for Gemini Nano) sends device info and error codes to Google for diagnostics and usage.
    Declare *App info and performance → Diagnostics*, and *Device or other IDs* if the form asks. It's collected,
    not shared, processed ephemerally: no. Not optional. Purpose: Analytics, App functionality.
    Source: https://developers.google.com/ml-kit/android-data-disclosure
  - **LarkBoard Cloud and Claude engines** (only if the user picks one): the dictated text, the chosen style
    and the dictionary words leave the phone. Cloud sends them to our own server (`server/`, nothing stored);
    Claude sends them to Anthropic. Declare *Messages → Other in-app messages*: **collected** yes, **shared**
    yes (Anthropic, for Claude), **processed ephemerally** no (Cloud's is, but Anthropic's isn't up to us),
    **optional** (the user picks the engine), purpose **App functionality**. Not audio: no sound is ever sent.
  - **In-app feedback** (only when the user sends it): their message, and their email if they give one.
    Declare *App activity → Other user-generated content* (collected, optional, purpose App functionality;
    approved reports may be posted publicly on GitHub, so also *shared*) and *Personal info → Email address*
    (collected, not shared, optional, purpose Developer communications). App version, Android version, phone
    model and engine go with it: *App info and performance → Diagnostics* (already declared above).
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

Done: the larkboard@halcyon.tel mailbox, targetSdk 36, the upload key and signed bundle, screenshots,
the name (LarkBoard) and package name.

1. Check that "LARKBOARD" is clear on the USPTO trademark search (tmsearch.uspto.gov).
2. In the Colonial Pool Company Play Console, create the app (LarkBoard: Voice Keyboard, free) and let
   Google manage the app signing key (Play App Signing). The bundle is signed with LarkBoard's own
   upload key, whose certificate SHA-256 is
   `AE:95:81:33:96:26:8B:79:E2:4E:1A:24:53:45:C5:3E:9D:12:56:E5:50:54:C0:26:4F:10:61:C0:87:D0:4B:03`.
3. Fill in the listing, Data safety, content rating and target audience from this file.
4. Promo video: `promo-video.mp4` (35 s, 1080p, silent; built by `video-src/` from an emulator screen recording). Play takes a YouTube link: upload it unlisted, with ads off.
5. Testing before production depends on the account type (Play Console → Settings → Developer account):
   - **Organization (this account):** no testing requirement; upload to Production (or an internal test first).
   - **Personal, created after November 13, 2023:** a closed test with at least 12 testers for 14 days,
     then apply for production access.
6. Testers who have the test build from pugbot.net must uninstall it first: Play's copy is signed with
   Google's app signing key, so it can't install over it.
