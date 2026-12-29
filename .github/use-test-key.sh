#!/usr/bin/env bash
# For trying updates without the release key, which pull requests can't see. Makes a new key, puts its public half into
# the given copies of Updates.cs, and prints KEY=... and PASSWORD=... for sign-update.sh. Never commit the result.
set -euo pipefail
export MSYS_NO_PATHCONV=1
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
password=$(openssl rand -hex 16)
cd "$work"
openssl req -x509 -newkey rsa:4096 -nodes -days 2 -subj /CN=test-only -keyout key.pem -out certificate.pem 2> /dev/null
openssl pkcs12 -export -inkey key.pem -in certificate.pem -passout "pass:$password" -out key.p12
modulus=$(openssl rsa -in key.pem -noout -modulus | cut -d= -f2 | xxd -r -p | base64 -w0)
cd - > /dev/null
for file in "$@"; do
  # The key is one long text over several lines: the first becomes the new key, the others go.
  awk -v key="$modulus" '/^ +"[A-Za-z0-9+\/=]+"( \+|;)\r?$/ { if (!done++) print "            \"" key "\";"; next } { print }' "$file" > "$work/new"
  grep -qF "$modulus" "$work/new" || { echo "::error::No key found in $file."; exit 1; }
  cp "$work/new" "$file"
done
echo "KEY=$(base64 -w0 "$work/key.p12")"
echo "PASSWORD=$password"
