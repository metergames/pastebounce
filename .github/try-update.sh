#!/usr/bin/env bash
# Installs the last release on a clean Windows machine and lets it update itself. Only on GitHub, see try-update.mjs.
# As long as there is no last release, this source plays that part as version 0.0.1.
#
# Usage: try-update.sh [folder with a new pastebounce-windows.exe and its update.txt]
# Without a folder, it builds this source as the new version and signs it with a key made on the spot.
set -euo pipefail
cd "$(dirname "$0")/.."
new=${1:-}
last=$(node .github/versions.mjs last)
source=.
if [ -n "$last" ]; then
  source="older/$last"
  [ -d "$source" ] || git worktree add --detach "$source" "$last"
fi
app=windows/bin/Release/net48/PasteBounce.exe

if [ -z "$new" ]; then
  new=new
  mkdir -p "$new"
  files=(windows/src/Updates.cs)
  [ "$source" = . ] || files+=("$source/windows/src/Updates.cs")
  made=$(bash .github/use-test-key.sh "${files[@]}")
  export KEY PASSWORD
  KEY=$(sed -n 's/^KEY=//p' <<< "$made")
  PASSWORD=$(sed -n 's/^PASSWORD=//p' <<< "$made")
  dotnet build windows -c Release -p:Version=99.0.0
  cp "$app" "$new/pastebounce-windows.exe"
  bash .github/sign-update.sh "$new/pastebounce-windows.exe" 99.0.0 "$new/update.txt"
fi

version=${last#v}
dotnet build "$source/windows" -c Release -p:Version="${version:-0.0.1}"
echo "From ${last:-this source as 0.0.1} to $(head -1 "$new/update.txt"):"
node .github/try-update.mjs "$source/$app" "$new"
