#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "Usage: $0 OWNER/REPO KEYSTORE" >&2
  exit 2
fi

repo="$1"
keystore="$2"
test -r "$keystore"
gh api "repos/$repo/actions/secrets/public-key" --silent

read -r -p "Signing key alias: " key_alias
read -r -s -p "Keystore password: " store_password
printf '\n'
read -r -s -p "Key password (Enter to reuse the keystore password): " key_password
printf '\n'
key_password="${key_password:-$store_password}"
[[ -n "$key_alias" && -n "$store_password" ]]


base64 < "$keystore" | tr -d '\n' | gh secret set ANDROID_KEYSTORE_BASE64 --repo "$repo"
printf '%s' "$store_password" | gh secret set ANDROID_KEYSTORE_PASSWORD --repo "$repo"
printf '%s' "$key_alias" | gh secret set ANDROID_KEY_ALIAS --repo "$repo"
printf '%s' "$key_password" | gh secret set ANDROID_KEY_PASSWORD --repo "$repo"
