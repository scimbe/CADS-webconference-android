#!/bin/sh
# Builds the signed app and the folder the web server offers it from (Updates.kt reads latest.json there):
#   ./release.sh <output folder>
set -eu
cd "$(dirname "$0")"
out=${1:?output folder}
[ -f "${FAMILIENRUF_SIGNING:-$HOME/.config/familienruf/signing.properties}" ] || { echo "signing key missing" >&2; exit 1; }
[ -f google-services.json ] || { echo "google-services.json missing: closed apps would never ring" >&2; exit 1; }
(cd .. && ./gradlew -q --configure-on-demand :family:testDebugUnitTest :family:assembleRelease)
meta=build/outputs/apk/release/output-metadata.json
code=$(sed -n 's/.*"versionCode": *\([0-9]*\).*/\1/p' $meta)
name=$(sed -n 's/.*"versionName": *"\([^"]*\)".*/\1/p' $meta)
file=Familienruf-$name.apk
mkdir -p "$out"
cp build/outputs/apk/release/family-release.apk "$out/$file"
sha=$(shasum -a 256 "$out/$file" | cut -d' ' -f1)
printf '{"versionCode":%s,"versionName":"%s","file":"%s","sha256":"%s"}\n' "$code" "$name" "$file" "$sha" > "$out/latest.json"
chmod a+r "$out/$file" "$out/latest.json" # the web server has no right to read private files
cat "$out/latest.json"
