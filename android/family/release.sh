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
# Devices only take a higher number. Checked before anything in the folder changes.
if [ -e "$out/latest.json" ]; then
  old=$(sed -n 's/.*"versionCode": *\([0-9][0-9]*\).*/\1/p' "$out/latest.json") || old=
  case $old in ''|*[!0-9]*) echo "cannot read the versionCode in $out/latest.json" >&2; exit 1;; esac
  [ "$code" -gt "$old" ] || { echo "versionCode $code is not higher than the published $old: raise it in build.gradle.kts" >&2; exit 1; }
fi
mkdir -p "$out"
cp build/outputs/apk/release/family-release.apk "$out/$file"
sha=$(shasum -a 256 "$out/$file" | cut -d' ' -f1)
printf '{"versionCode":%s,"versionName":"%s","file":"%s","sha256":"%s"}\n' "$code" "$name" "$file" "$sha" > "$out/latest.json"
chmod a+r "$out/$file" "$out/latest.json" # the web server has no right to read private files
cat "$out/latest.json"
