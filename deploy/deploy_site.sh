#!/bin/sh
# Publish site/ to https://halcyon.tel/larkboard/ (privacy policy, terms, help: the pages Google Play links to).
#
# The server's docroot also holds Halcyon's own site: this only ever writes inside larkboard/.
# Apache's vhost is managed by Virtualmin; don't edit it by hand.
# CSS, SVG and PNG are cached for a week: when one changes, give it a new file name.
set -eu
cd "$(dirname "$0")/.."

HOST=root@halcyon.tel
SSH="ssh -o HostKeyAlias=66.96.82.50"   # halcyon.tel isn't in known_hosts under its name; same key as the IP
DEST=/home/halcyon/public_html/larkboard

$SSH "$HOST" "mkdir -p $DEST"
rsync -rlt --delete --chmod=D755,F644 -e "$SSH" site/ "$HOST:$DEST/"
$SSH "$HOST" "chown -R halcyon:halcyon $DEST"

for page in "" cloud.json sitemap.xml googleede4080bab695ee4.html privacy/ terms/ support/ translate/ translate/es/ translate/pt/ assets/translate-en-1.webp assets/larkboard-6.css assets/home-2.js assets/bricolage-latin.woff2 assets/demo-dictate-1.mp4 assets/demo-swipe-1.mp4 assets/logo.svg assets/og-image.png; do
  printf '%s  https://halcyon.tel/larkboard/%s\n' "$(curl -s -o /dev/null -w '%{http_code}' "https://halcyon.tel/larkboard/$page")" "$page"
done
