#!/usr/bin/env bash
# Tries the apps of this commit together with the ones that people already have. On Windows. Replaces the clipboard.
#   1. This phone app with the older PC app, which is then updated to this one.
#   2. The older phone app with this PC app.
set -euo pipefail
cd "$(dirname "$0")/.."
here=$(cygpath -m "$PWD")
versions=$(node .github/versions.mjs list)
if [ -z "$versions" ]; then echo "There is no older release to try yet."; exit 0; fi

app=windows/bin/Release/net48/PasteBounce.exe
dotnet build windows -c Release
failed=0
# attempt <what is tried> <folder with the phone app> <first PC app> <second PC app>
attempt() {
  echo "$1"
  (cd "$2/android" && ./gradlew.bat :transfer-test:run --console=plain --args="--older '$3' '$4'") && return
  echo "::error::This doesn't work: $1. People update their PC and their phone on different days, so this would stop them from transferring anything. CONTRIBUTING.md, \"Keep older versions working\", says how to do it instead."
  failed=1
}
for version in $versions; do
  older="$here/older/$version"
  [ -d "$older" ] || git worktree add --detach "$older" "$version"
  dotnet build "$older/windows" -c Release -p:Version="${version#v}"
  attempt "the new phone app with the PC app $version, which is then updated to the new one" . "$older/$app" "$here/$app"
  attempt "the phone app $version with the new PC app" "$older" "$here/$app" "$here/$app"
done
exit $failed
