#!/usr/bin/env bash
# Writes the three lines that the PC app looks at: version, SHA-256, and a signature over both.
# Usage: KEY=<base64 of the .p12> PASSWORD=<its password> sign-update.sh <program> <version> <output>
set -euo pipefail
program=$1 version=$2 output=$3
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
hash=$(sha256sum "$program" | cut -d' ' -f1)
printf 'pastebounce-windows.exe\n%s\n%s\n' "$version" "$hash" > "$work/message"
base64 -d <<< "$KEY" > "$work/key.p12"
openssl pkcs12 -in "$work/key.p12" -nocerts -nodes -passin env:PASSWORD -out "$work/key.pem"
signature=$(openssl dgst -sha256 -sign "$work/key.pem" "$work/message" | base64 -w0)

# A signature that the app wouldn't accept must never be published.
openssl pkcs12 -in "$work/key.p12" -nokeys -passin env:PASSWORD -out "$work/certificate.pem"
modulus=$(openssl x509 -in "$work/certificate.pem" -pubkey -noout | openssl rsa -pubin -noout -modulus | cut -d= -f2 | xxd -r -p | base64 -w0)
known=$(sed -nE 's#^ +"([A-Za-z0-9+/=]+)"( \+|;)$#\1#p' "$(dirname "$0")/../windows/src/Updates.cs" | tr -d '\n')
[ "$modulus" = "$known" ] || { echo "::error::The signing key isn't the one in windows/src/Updates.cs."; exit 1; }

printf '%s\n%s\n%s\n' "$version" "$hash" "$signature" > "$output"
