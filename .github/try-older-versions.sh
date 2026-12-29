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
for version in $versions; do
  older="$here/older/$version"
  [ -d "$older" ] || git worktree add --detach "$older" "$version"
  dotnet build "$older/windows" -c Release -p:Version="${version#v}"
  echo "::notice::This phone app with the PC app $version, which is then updated to this one"
  (cd android && ./gradlew.bat :transfer-test:run --console=plain --args="--older '$older/$app' '$here/$app'")
  echo "::notice::The phone app $version with this PC app"
  (cd "$older/android" && ./gradlew.bat :transfer-test:run --console=plain --args="--older '$here/$app' '$here/$app'")
done
