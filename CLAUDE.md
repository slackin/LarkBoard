# lark-keyboard

LarkBoard: an Android keyboard (IME) for voice dictation with AI cleanup, in English, Spanish, Portuguese, Canadian French and Swedish. Made by Halcyon, published
on Google Play from the Colonial Pool Company developer account (the privacy policy and terms name both).

## How it works

Mic tap → Android `SpeechRecognizer` (keeps listening across pauses until the user
taps stop) → a *basic* cleanup by the selected engine (punctuation, capitals, fillers,
stutters, self-corrections; the user's words and grammar stay) → committed into the focused
text field, where the user reviews it before sending. Three buttons then replace the strip's
status: **Original** (the raw transcript), **Grammar** (grammar fixed, wording kept) and
**Pro** (reworded to sound friendly and professional). Grammar and Pro are made on demand and
kept; tapping the selected button goes back to the basic version. They work however the user
edited the text (it is found again by the text around it, `DictatedSpan.kt`), and an edit
becomes what Grammar and Pro start from. A "⋯" button opens a row of fun styles that work the same way: eight to start
with (Redneck, Victorian, Pirate, Shakespeare, Gen Z, Australian, Pig Latin, Klingon) and eleven more, picked on
their own page in settings (`Prefs.funStyles`, `FunStylesPage`). Every version is a `CleanupPrompt` style (`Style`
in `Refiner.kt`; a fun style is one entry there with its voice and example, then `server/deploy.sh`). Pig Latin
is made by rule on the phone (`PigLatin.kt`, `Style.byRule`): models get it wrong. Fun styles can be switched off altogether (`Prefs.funOn`). Translation (`Prefs.translate`, off by default) puts buttons
for LarkBoard's other languages before them, or those the user picks (`Style.translations`, `Prefs.translations`): `TO_ENGLISH`, `TO_SWEDISH`…, one prompt each
whatever the keyboard's language, made from the basic cleanup, or from Grammar or Pro while that is showing. Number self-corrections ("at 3 no 4" → "at 4") are fixed by rule before the basic
cleanup (`SpokenFixes.kt`): Gemma turns them into "3 or 4" even with that exact example in its
prompt. If the AI step fails, the raw transcript is inserted and the error is shown in the strip.

## Stack

- App ID (Play package name, permanent once uploaded): `tel.halcyon.larkboard`. The Kotlin package and
  `namespace` stay `dev.lark.keyboard`, so components are `tel.halcyon.larkboard/dev.lark.keyboard.X`.
- Kotlin, plain Views (no Compose), minSdk 26, compileSdk 36, AGP 9.5.3 (it compiles Kotlin itself), Gradle 9.9.4.
- Kotlin 2.4 (required: LiteRT-LM ships Kotlin 2.4 metadata), set in the root `build.gradle.kts`.
- Settings screen: Jetpack Compose + Material 3 with dynamic (wallpaper) colors. Compose BOM is
  pinned to 2026.06.01, the last release that works with compileSdk 36; newer ones need 37.
- Keyboard UI: plain Views styled from `KeyboardPalette` (Material You system colors, light and
  dark; System / Light / Dark is chosen in settings, `Prefs.theme`, and applies to both screens), vector icons in `res/drawable/ic_*.xml`. The keys are one custom view
  (`KeyboardView.kt`) that draws them and handles touch itself: no dead zones (a touch goes to
  the nearest key), a key types on lift wherever the finger slid, rollover types the held key
  when the next finger lands, and changing shift or layout only redraws. Don't go back to a
  view per key: margins between them and rebuilds mid-touch made taps go missing.
- `res/xml/method.xml` sets `languageSettingsActivity` too: that's the gear next to LarkBoard in the
  Android 16+ keyboard picker.
- Speech-to-text: Android `SpeechRecognizer` (`VoiceCapture.kt`).
- Cleanup engines, behind the `Refiner` interface (`Refiner.kt`, which also holds the shared
  prompt `CleanupPrompt`). Settings asks the user to pick one on first run (`Prefs.engineChosen`),
  with LarkBoard Cloud pre-selected (one tap); until they pick, the keyboard uses Gemma, even before
  its model is downloaded, so nothing goes to the cloud without a choice. Nano is greyed out where it
  doesn't run.
  - **LarkBoard Cloud** (`CloudRefiner.kt`): our hosted engine, free during the beta (may become a
    paid "LarkBoard Pro" later). Gemma 4 E4B (`gemma4:e4b-32k`, a tag made with num_ctx 8192 despite its name; Blue AI has two slots (`OLLAMA_NUM_PARALLEL=2`, `70-parallel.conf`) but the gateway sends it one at a time, as two at once only share its speed; kept loaded
    forever with `LARK_KEEP_ALIVE=-1`, sent on every request; chosen 2026-12-24 over Qwen 3 8B for better
    results, and it's faster too: ~0.3 s a sentence. Blue AI is LarkBoard's alone except for Honcho's small embedder;
    the portal and home dashboard use qwen3.8:27b-32k on 10.42.1.40) on Ollama on Blue AI (blueai.house.pugbot.net,
    10.42.1.53, LAN only). The app POSTs `{style, text, vocabulary}` to
    `https://larkboard.slack.pugbot.net/v1/cleanup` (built in; `site/cloud.json` can move it or pause the
    service, checked at most daily when the keyboard opens). The gateway (`server/gateway.py`, on the
    home router 10.42.1.1 as OpenRC service `larkboard-cloud`, 127.0.0.1:8795, behind Apache with a
    mod_md certificate) builds the prompt from the app's own prompts (exported by the
    `CloudPromptExport` unit test, examples turned into chat turns), fixes model and temperature 0,
    and caps size, rate per IP (30/min, 500/day) and concurrency. Blue AI gets one at a time (all Ollama does there); while it's busy or down the next goes to Fireplace
    (10.42.1.40, a Windows PC with the same model: `LARK_OLLAMA_SPARE`, 2 at once; it has `OLLAMA_NUM_PARALLEL=4` and its
    copy of the tag has num_ctx 8192, as 4 x 32K spills out of its graphics memory and halves the speed), and the rest wait in a strict first-come line (`Line`: 6 s and
    20 long at most, then 503; set in conf.d). `watch` checks both servers every 5 s; one without the model loaded isn't used. It never logs text; `server/timings.py` sums up its log (`wait`, `ahead`, `ms`), `server/test_line.py` tests the line. Deploy with
    `server/deploy.sh`, which also re-exports the prompts; re-run it whenever `CleanupPrompt` changes.
    The model and Ollama host are settings on the router, `/etc/conf.d/larkboard-cloud` (`LARK_MODEL`,
    `LARK_OLLAMA`; deploy.sh installs it only once), then `rc-service larkboard-cloud restart`: phones
    need no update. The privacy policy and home page name the model (Gemma 4); update them too.
    DNS: CNAME to slack.pugbot.net (follows the home IP) in the pugbot.net zone on 10.10.0.4.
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
  - **Your Ollama server / OpenAI-compatible server** (`ServerRefiners.kt`): the user types an
    address (`ServerAddress` fills in http:// and Ollama's port, or finds `/v1`), taps Connect, and
    picks from the server's model list (`/api/tags`, `/models`; embedders etc. left out). Requests use
    `CleanupPrompt.chat` (examples as chat turns, like the Cloud gateway), temperature 0, Ollama with
    `think: false`. Cleartext http is allowed app-wide for home servers (`network_security_config.xml`);
    settings warns for http outside private ranges. Test against Blue AI with the Cloud model (`gemma4:e4b-32k`) only: another large model can evict it.
  - Settings' AI engine page shows Cloud, Gemma and Nano; Claude and the two server engines are one page further,
    "Advanced engines". The first-run chooser offers only the three.
  - **Claude** (`ClaudeRefiner.kt`): Anthropic Java SDK, beta messages endpoint, model
    `claude-opus-5-5` at effort LOW, server-side refusal fallbacks on. Needs the user's API key.
- Backup on the phone (`FallbackRefiner.kt`, `Prefs.localFallback`, off by default): when a remote engine fails or
  exceeds 8 s + 12 ms a letter, Gemma (if downloaded) or Nano does the job, and keeps it for 2 minutes. The switch
  works only while one of those is ready, and that is checked again on each use.
- In-app feedback (`Feedback.kt`, settings → Send feedback): kind, message, optional email, and
  device details shown before sending, POSTed to the gateway's `/v1/feedback` (address also in
  `site/cloud.json`). `server/feedback.py` keeps them in SQLite on the router
  (/var/lib/larkboard-cloud/feedback.sqlite) for review at https://larkboard.slack.pugbot.net/admin/
  (home network and WireGuard only, Apache `Require ip`), and emails each new one to larkboard@halcyon.tel (`announce`,
  through 10.10.0.4 over WireGuard; that mailbox forwards to Justin's). Reply-To is the reporter, if they gave an email. Approve files a public GitHub issue without the
  email: via the API if /etc/larkboard-cloud/github-token holds a token, else GitHub's prefilled form.
- Usage and health: https://larkboard.slack.pugbot.net/admin/stats/ (home network and WireGuard, like the feedback page; `server/stats.py`,
  `server/stats.html`, data at `/admin/stats.json?range=24h|7d|30d|all`). SQLite on the router (stats.sqlite): a row per request (never text
  or addresses) and a health check a minute, both for 31 days as the privacy policy promises, then only each day's totals.
- Bottom padding (`LarkImeService.padForNavBar`): with gesture navigation Android draws its own hide and
  switch-keyboard buttons over the bottom of the keyboard's window, in a 48dp strip reported as
  `captionBar()`; `navigationBars()` is only the thin bar (15dp on Samsung, 24dp on Pixel). Pad by the
  larger. Check gestures and three buttons, light and dark, after touching it.
- The screen is kept on while dictating (`LarkImeService.stayAwake`): with a short screen timeout the phone
  slept mid-sentence, which closes the keyboard and ends the dictation. Released after 60 s without words.
- On mic tap, `Refiner.prepare` has Cloud (`/v1/warm`) and the user's Ollama read the instructions of the
  styles to come (no user text), so the cached prompt is ready by the time they stop.
- What a dictation goes in as (`Prefs.cleanupLevel`, in the AI cleanup card): Basic, Advanced (= the Grammar
  style; the default since 0.24.0) or Professional (= Pro). Every level runs Basic first, then the style on its result
  (`furtherCleaned`), exactly as tapping the button would; if that step fails, Basic goes in.
- `SpokenFixes` also removes "um"/"uh" before the AI and a comma-ed "you know" after it: some models leave them in.
- Quiet background voices (`VoiceGate.kt`, `Prefs.quietBackground`, on by default, Android 13+): records
  with the phone's call processing (`VOICE_COMMUNICATION` + `NoiseSuppressor`) and mutes sound well below
  the speaker's own loudness. Plain noise suppression keeps other people's voices, so it isn't enough.
- Auto capitals (`updateAutoShift`): Shift turns on by itself where the app's field asks for a capital
  (`getCursorCapsMode`); a tap turns it off there, a double tap locks. Two quick spaces after a word type
  ". " (`space()`), except in email, password and dictionary-word entry.
- Grammar / Pro / styles also work on typed text: once a prose field holds a couple of words the strip shows them
  (`typedTextHere`), and a tap makes an `Inserted(typed = true)` of the selection, the field, or (over 1500
  characters) the paragraph (`typedText`). Nothing typed is sent before that tap; the privacy policy says so.
- Number pads (`padHere`/`padRows`): number, phone, date/time and PIN fields (by input type) get a pad with four
  rows like the letters; ABC on it shows the letters until the next field (`padOff`).
  Holding ?123 opens a pad in any field (`askPad`, `padAsked`), with math signs, until ABC or the next field.
- Terminal keys (`toolRows`, `Prefs.toolKeys`, off by default): a page behind >_ on the symbols pages. Keys are
  sent as real `KeyEvent`s; Ctrl/Alt are held (`held`) for one key, tapped on the letters, then it returns.
- Autocorrect (`Autocorrect.kt`, `Prefs.autocorrect`, on by default): on space or punctuation, a word just
  tapped out (`tapped`) that isn't in the word list becomes the likeliest one, by slip (neighboring keys,
  swaps) and frequency. Cautious on purpose: known words, capitals mid-sentence, slang (`CASUAL`) and the
  user's dictionary are left alone, and unclear cases too. Backspace right after, or the quoted word in the
  strip, undoes it for the session (`leaveAlone`, never stored). Off in address, name and no-suggestions fields.
- Swipe typing (`Glide.kt`, on by default, `Prefs.glide`): `KeyboardView` reports a finger's path once it
  clearly leaves its first key (further right after a tap, so fast typing isn't mistaken for it), and
  `GlideDecoder` finds the best words by position, shape, letters passed, turns, length and word
  frequency (after SHARK2). `LarkImeService.onGlide` types the first with spaces and capitals and offers
  three others in the strip; backspace takes the whole word back. On-device only, off in password fields,
  never logs words. Words: `assets/words_en.txt`, built by `tools/make_wordlist.py` from AOSP's Apache-2.0
  list (attribution ships in `words_en.NOTICE.txt`) plus `tools/words_extra.txt`. Weights are fitted
  with `tools/fit_glide.py` on the public FUTO swipe dataset (MIT, not in the repo; see
  `GlideAccuracyTest`): on held-out real swipes the first guess is right ~88-90%, top four ~96%. Speed on
  a phone: `DebugRefineReceiver --es text x --ez glide true`.
- Suggestions (`Suggest.kt`, `Prefs.suggestions`, on by default): `NextWords` holds which words follow which (word
  pairs and triples, `assets/next_en.bin`, built by `tools/make_nextwords.py` from Tatoeba, Taskmaster-1 and
  `tools/phrases_extra.txt`; credits in `next_en.NOTICE.txt`). `Suggester` finishes the word being typed, shows what
  autocorrect will do (colored; the typed word in quotes keeps it), and offers the next word. The same counts rank
  swiped words ("me too" / "want to") and typo fixes. A real word is never replaced, only suggested over ("form" →
  "from"). While `typing`, the strip shows these; the ✦ button there brings Grammar / Pro / styles, and a dictation
  shows them by itself. Works off the main thread (`refreshSuggestions`). Learns and stores nothing.
- Emoji (`EmojiPanel.kt`): a page in place of the keys, from `assets/emoji.txt` (`tools/make_emoji.py`, Unicode data),
  less what the phone can't draw. Search types into the strip (`emojiSearch`, like `wordEdit`; both are `spelling`).
  The last ones used and the skin tone are kept on the phone (`EmojiMemory`), not from incognito fields.
- Holding a key (`Key.alternates`, `ALTERNATES`): the sign in its corner, then accents, in a row above the key that can
  reach over the strip (so the root doesn't clip its children). Holding the globe opens the keyboard picker.
- Holding the space bar and sliding moves the cursor (`KeyboardView.Slider`, `LarkImeService.CursorSlider`, `CursorSlide.kt`): sideways by
  whole characters with `setSelection`, up and down with arrow keys (only the app knows its lines), never past the ends (an arrow key there
  leaves the field). The keys go blank and `CursorLens` in the strip shows the text at the cursor enlarged, except in password fields. Held
  without sliding, it types a space.
- Wide and low screens (`wide` ≥ 600 dp, `low` < 480 dp high, set in `onCreateInputView`, which Android calls again on
  every rotation or unfolding): split keys (`Prefs.splitWide`, on by default, `Row.left`), number pads kept narrow,
  shorter keys sideways, and never Android's full-screen text box. Emulate a Fold with `adb shell wm size 1856x2160`
  + `wm density 420` (then `reset` both); force-stopping LarkBoard makes Android switch to another keyboard.
- Languages: English, Brazilian Portuguese, Latin American Spanish, Canadian French and Swedish (`Lang.packs`). `Lang.pack` is the language: null for English, else a
  `LanguagePack` (`Lang.kt`): `Portuguese.kt`, `Spanish.kt`, `French.kt`, `Swedish.kt`, with prompts, fun styles, spoken fixes, autocorrect's exceptions, accents
  and texts. It follows the phone, or `Prefs.language` (settings → Appearance and language), and is chosen again each time the
  keyboard opens (`Lang.choose`, `forgetLanguage`): never keep something from it in a `val`. Tests set it with `Lang.use` and put it back.
  - The app's own texts: `tr("English text {0}", value)` where they're used, translated in `PortugueseText.kt`, `SpanishText.kt`,
    `FrenchText.kt` and `SwedishText.kt`, found by the English. `TranslationTest` fails for a `tr` without its translations; new texts need `tr` and all four.
  - Keys: `LanguagePack.rows`; letters beyond Z (`extraKeys`) count as the 27th letter on in `Glide.kt`. Ñ and É words can be swiped over N and E too;
    Å, Ä and Ö are letters of their own (`extrasAreLetters`).
  - French: QWERTY as in Canada, with É. No space before "?" and "!". A word after an apostrophe or hyphen is looked up by itself (`elision`) unless the list
    has the whole ("c'est", "peut-être"): autocorrect, `NextWords.id` and `make_nextwords.py` must agree on that.
  - Swedish: a word made of two known ones isn't a typo (`compounds`).
  - Spanish: Ñ has a key. "¿" and "¡" open a
    sentence (`wantsCapital`, `startsSentence`, `NextWords.context`); question words get their accent after "¿" (`accentAfter`).
    Speech is es-US. Keep the user's tú / vos / usted; never vosotros. `coger` and the like count as offensive (`words_extra_es.txt`).
  - Words: `tools/make_wordlist_other.py pt|es|fr|sv`, then `tools/make_nextwords.py --pt|--es|--fr|--sv`; emoji: `tools/make_emoji.py`, likewise. A new language also needs
    its privacy policy page (`site/privacy/XX/`: the app links to it) and its names in `server/stats.py` and `stats.html`.
  - Cloud: asks for styles named `PT_BASIC`, `ES_BASIC`. The unit test `CloudPromptExport` writes them to `server/prompts-XX.json`,
    and `server/deploy.sh` adds them to the English ones: commit the file and deploy whenever a prompt changes.
- Personal dictionary (`Dictionary.kt`): words spelled the user's way plus the mishearings
  seen for each. Added by selecting text in any field and tapping "Add to dictionary" on the
  keyboard (the keys then type into the word, not the field), or in settings. Used three ways:
  speech recognizer hints (`EXTRA_BIASING_STRINGS`, dropped automatically if the recognizer
  rejects them), whole-word replacement of known mishearings before and after cleanup, and a
  `<vocabulary>` block in the cleanup prompt's user message.
- Settings: `EncryptedSharedPreferences` (`Prefs.kt`), edited in `SettingsActivity`: a short home page of rows (`Page`,
  `LinkRow`) that each show what's set, in red when it needs the user, and open their own page. Keep the home page to
  these six rows and the Try it box (setup steps show only until done): a new setting goes on a sub-page, as a `SwitchRow`
  in a `Group`, with one short line of explanation.

## Build & test

- `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.
- Website: `site/` (home, help, privacy policy, terms: the pages Google Play links to), published by
  `deploy/deploy_site.sh` to https://halcyon.tel/larkboard/ (only ever writes inside `larkboard/` of
  Halcyon's docroot on halcyon.tel; the vhost is Virtualmin-managed, don't edit it). The server's CSP
  allows no inline styles, and CSS/SVG/PNG are cached for a week: rename a changed asset
  (`larkboard-N.css`, now 6). The app's settings link to these pages.
- `site/translate/` (also `es/`, `pt/`) walks through translation with screenshots (`translate-XX-N.webp`): reshoot them if those screens change.
- Home page recordings (`site/assets/demo-*.mp4`, `levels-2.jpg`): filmed on the emulator in Google
  Messages with LarkBoard Cloud, real speed. The sentences on the page and in the button strip are the
  engine's real output for them; refilm and update both together if they change. In debug builds a
  long-press on the mic plays the sample dictation word by word.
- Logo: `brand/logo.svg` (rounded tile) and `brand/logo-square.svg` (full bleed, for Play and iOS);
  the launcher icon is the adaptive `mipmap-anydpi-v26/ic_launcher.xml`. Play listing text, Data safety
  answers and graphics: `store/`.
- Play release: `./gradlew bundleRelease` → `app/build/outputs/bundle/release/app-release.aab`, signed
  with the upload key in `~/.android-keys/larkboard/` (`upload.jks` + `keystore.properties`; never in
  the repo). Without that file release builds are unsigned. Release is shrunk and obfuscated (Google Play
  requires 25%; `r8.json` in the bundle's metadata has the figures): with
  `android.r8.strictFullModeForKeepRules=false`, as without it WorkManager (from ML Kit) loses a constructor and the app crashes at start. The Anthropic SDK brings its rules; LiteRT-LM is kept whole in `proguard-rules.pro`. After changing a library,
  test the shrunk code: `./gradlew assembleRelease -PdevCopy` is LarkBoard Dev made this way, with `DebugRefineReceiver` (`--es engine
  CLAUDE --es claudeUrl http://10.0.2.2:PORT` tries the SDK against a stand-in server). Gemma on the emulator needs `-memory 8192`.
- The phone has LarkBoard from Play (Google-signed), so debug builds can't update it, and uninstalling
  it loses the user's data. Test there with `./gradlew assembleDebug -PdevCopy`: "LarkBoard Dev",
  `tel.halcyon.larkboard.dev`, installs next to it (then `adb shell ime enable|set
  tel.halcyon.larkboard.dev/dev.lark.keyboard.LarkImeService`, and `pm grant ... RECORD_AUDIO`).
- Users get LarkBoard from Google Play only: no APKs or releases on GitHub, and https://pugbot.net/larkboard/ just points to Play
  (2026-12-28). `deploy/publish.sh` would put a test download page back there, so don't run it unless asked.
- Publish a build for the phone (retired): `deploy/publish.sh` → https://pugbot.net/larkboard/
  (static files in `/home/pugbot.net/public_html/larkboard` on 10.10.0.2; keeps the five
  newest APKs plus `larkboard-latest.apk`). Bump `versionCode` so it installs as an update.
- Debug builds include `DebugRefineReceiver` for testing the cleanup prompt without a mic:
  `adb shell am broadcast -n tel.halcyon.larkboard/dev.lark.keyboard.DebugRefineReceiver --es text "'um so can we meet at 3 no 4'"`
  then `adb logcat -s LarkRefine`. Extras: `--es engine GEMMA|CLAUDE|NANO`, `--es style
  BASIC|GRAMMAR|PRO`, `--ei repeat N`, `--ez dry true`; several samples separated by ` || `.
  (Nano's foreground screen shows up on the phone while it runs.)
- Test emulators: `lark-test` (Android 14, `emulator -avd lark-test -port 5560`) and `lark-test-36`
  (Android 16, `-port 5562`; edge-to-edge behaviour like the S25 shows only here). `cpc-test`
  belongs to other projects; don't use or stop it. Three-button nav:
  `adb shell cmd overlay enable com.android.internal.systemui.navbar.threebutton`.
- In debug builds, long-pressing the keyboard's mic runs a sample transcript through the
  selected engine; `adb logcat -s LarkIme` shows the engine, time taken and output.

## Guiding principles

- Keep signing keys, keystores and API keys out of git. The API key lives only on-device.
- Never log what the user dictated or typed (the phone runs debug builds, so "debug only" isn't
  enough). Log engines, timings and lengths; only the built-in sample transcript's output is logged.
- Password fields (text/web/visible password, numeric password): the mic is off, and selections
  are never offered to the dictionary. Held dictation text waits for an ordinary field.
