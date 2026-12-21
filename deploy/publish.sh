#!/bin/sh
# Build LarkBoard's debug APK and publish it at https://pugbot.net/larkboard/
# (static files in the pugbot.net web root on 10.10.0.2, the host DNS uses for pugbot.net).
#   deploy/publish.sh            build, upload, refresh the download page
#   SKIP_BUILD=1 deploy/publish.sh   upload the APK already built
# The APK holds no secrets: API keys are entered on the phone.
set -e
HOST="${HOST:-root@10.10.0.2}"
DEST=/home/pugbot.net/public_html/larkboard
URL=https://pugbot.net/larkboard
cd "$(dirname "$0")/.."

[ -n "$SKIP_BUILD" ] || ./gradlew -q assembleDebug
APK=app/build/outputs/apk/debug/app-debug.apk
VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
STAMP=$(date +%Y%m%d-%H%M)
NAME="larkboard-$VERSION-$STAMP.apk"

ssh "$HOST" "install -d -m 755 -o pugbot.net -g pugbot.net $DEST"
rsync -a --chmod=F644 "$APK" "$HOST:$DEST/$NAME"
ssh "$HOST" "set -e; cd $DEST
  cp -f $NAME larkboard-latest.apk
  # Keep the five newest builds.
  ls -1t larkboard-*-*.apk | tail -n +6 | xargs -r rm -f
  chown pugbot.net:pugbot.net *.apk; chmod 644 *.apk"

BUILDS=$(ssh "$HOST" "cd $DEST && ls -1t larkboard-*-*.apk")
SIZE=$(du -m "$APK" | cut -f1)
PAGE=$(mktemp)
{
cat <<HTML
<!doctype html>
<html lang="en"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>LarkBoard</title>
<style>
  :root { color-scheme: light dark; --bg:#f6f7f9; --fg:#1b1d23; --dim:#5d6370; --card:#fff; --accent:#3b66d6; }
  @media (prefers-color-scheme: dark) { :root { --bg:#14161b; --fg:#eceef2; --dim:#9aa0ab; --card:#1f2229; --accent:#7aa2f7; } }
  body { margin:0; background:var(--bg); color:var(--fg); font:16px/1.5 system-ui, sans-serif; }
  main { max-width:560px; margin:0 auto; padding:32px 16px; }
  h1 { margin:0 0 4px; font-size:28px; }
  p { color:var(--dim); margin:0 0 20px; }
  .btn { display:block; text-align:center; background:var(--accent); color:#fff; text-decoration:none;
         font-weight:600; padding:16px; border-radius:12px; font-size:18px; }
  .card { background:var(--card); border-radius:12px; padding:16px; margin-top:24px; }
  .card h2 { font-size:17px; margin:0 0 8px; }
  .card h3 { font-size:15px; margin:20px 0 6px; }
  .card p { margin:0 0 8px; }
  .small { font-size:14px; color:var(--dim); }
  .center { text-align:center; margin:12px 0 0; }
  li { margin:4px 0; }
  li ul { margin-top:4px; }
  ol, ul { margin:0; padding-left:20px; color:var(--dim); }
  a { color:var(--accent); }
</style></head><body><main>
<h1>LarkBoard</h1>
<p>A keyboard for Android that turns what you say into clean text. Tap the mic, talk, tap stop:
your words go into the box with punctuation added and the "um"s taken out, ready to review and send.
Version $VERSION, built $STAMP (${SIZE} MB).</p>
<a class="btn" href="$NAME">Download LarkBoard $VERSION</a>
<p class="small center">New to LarkBoard? <a href="#howto">Here's how to install and set it up.</a></p>
<div class="card"><h2>What's new</h2>
HTML
cat deploy/whats-new.html
cat <<HTML
</div>
HTML
cat deploy/howto.html
cat <<HTML
<div class="card"><h2>Updating</h2><ol>
  <li>Tap the download button, then open the file.</li>
  <li>Tap <b>Update</b>; your settings, dictionary and downloaded models are kept.</li>
</ol></div>
<div class="card"><h2>Good to know</h2><ul>
  <li>This is a test build for Android 8 and newer; it isn't on Google Play.</li>
  <li>With Gemma or Gemini Nano, what you say never leaves your phone. With Claude, the text is
    sent to Anthropic's API using your key.</li>
  <li>LarkBoard never logs what you dictate or type, and voice is off in password fields.</li>
  <li>LarkBoard is open source under the Apache 2.0 license:
    <a href="https://github.com/slackin/LarkBoard">github.com/slackin/LarkBoard</a>.</li>
  <li>LarkBoard's home page, with help and the privacy policy:
    <a href="https://halcyon.tel/larkboard/">halcyon.tel/larkboard</a>.</li>
  <li>Found a problem or have an idea? Email <a href="mailto:larkboard@halcyon.tel">larkboard@halcyon.tel</a>,
    or tell whoever sent you this link.</li>
</ul></div>
<div class="card"><h2>Recent builds</h2><ul>
HTML
for b in $BUILDS; do echo "  <li><a href=\"$b\">$b</a></li>"; done
cat <<HTML
</ul></div>
</main></body></html>
HTML
} > "$PAGE"
rsync -a --chmod=F644 "$PAGE" "$HOST:$DEST/index.html"
rm -f "$PAGE"
ssh "$HOST" "chown pugbot.net:pugbot.net $DEST/index.html"
echo "$URL/"
