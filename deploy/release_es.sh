#!/bin/sh
# Publishes the es-419 test version as a GitHub pre-release with its APK. Pre-release, so it never shows as the
# repository's latest version. First: bump the version, write deploy/notes-es.md, commit and push.
set -eu
cd "$(dirname "$0")/.."
REPO=slackin/LarkBoard

[ "$(git branch --show-current)" = es-419 ] || { echo "Run this on the es-419 branch."; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "Commit your changes first."; exit 1; }
git fetch -q origin es-419
COMMIT=$(git rev-parse HEAD)
[ "$COMMIT" = "$(git rev-parse origin/es-419)" ] || { echo "Push first: the release is made from GitHub's copy."; exit 1; }
VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
TAG="v$VERSION"
! gh api "repos/$REPO/releases/tags/$TAG" >/dev/null 2>&1 || { echo "$TAG is already out: bump the version."; exit 1; }

./gradlew -q testDebugUnitTest assembleDebug
APK=app/build/outputs/apk/debug/app-debug.apk

# The notes hold the direct download link, by version. Their picture is deploy/guia-es.png on this branch.
NOTES=$(mktemp); trap 'rm -f "$NOTES"' EXIT
sed "s/@VERSION@/$VERSION/g" deploy/notes-es.md > "$NOTES"

# A draft until the APK is up, so nobody finds a release without one.
ID=$(gh api "repos/$REPO/releases" -f tag_name="$TAG" -f target_commitish="$COMMIT" -f name="LarkBoard ES $VERSION (prueba)" \
  -F body=@"$NOTES" -F prerelease=true -F draft=true --jq .id)
gh api -X POST "https://uploads.github.com/repos/$REPO/releases/$ID/assets?name=LarkBoard-ES-$VERSION.apk" \
  -H "Content-Type: application/vnd.android.package-archive" --input "$APK" --jq '"\(.name) \(.size) bytes"'
gh api -X PATCH "repos/$REPO/releases/$ID" -F draft=false --jq .html_url
