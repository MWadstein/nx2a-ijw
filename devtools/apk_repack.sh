#!/usr/bin/env bash
# Repack the debug APK into a small one: the same app without the zip's slack.
#
#   bash devtools/apk_repack.sh [apk]
#
# The Android build leaves a big hole in the debug APK (a few hundred megabytes) so that the next build can
# write into it; the app's own content is a few tens of megabytes. Installing that over adb sends the whole
# thing, which is slow for nothing. This writes the entries without the hole, aligns them and signs the
# result with the debug key — the same key the build used, so it installs over the build that is on the phone.
#
# The result is for installing on a phone (and for handing to someone); the release APK is built by the CI
# with the payload and is signed there.
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
root=$PWD

apk=${1:-$(ls -t "$root/android/app/build/outputs/apk/debug"/app-debug.apk 2>/dev/null | head -1)}
[[ -n ${apk:-} && -s $apk ]] || { echo "apk_repack: no APK to repack (build one first)" >&2; exit 1; }

# the build tools: apksigner and zipalign (the newest in the SDK)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
tools=$(ls -d "$sdk"/build-tools/*/ 2>/dev/null | sort -V | tail -1)
[[ -n ${tools:-} && -x ${tools}apksigner ]] || { echo "apk_repack: no apksigner in $sdk/build-tools" >&2; exit 1; }

creds_file=${NX2A_KEYSTORE_CREDENTIALS:-$HOME/.android/nx2a-ijw.credentials}
cred_keystore=""
cred_store_password=""
cred_key_password=""
cred_alias=""
if [[ -f $creds_file ]]; then
    while IFS='=' read -r k v || [[ -n $k || -n $v ]]; do
        k=${k//[[:space:]]/}
        [[ -z $k || $k == \#* ]] && continue
        v=${v#"${v%%[![:space:]]*}"}
        v=${v%"${v##*[![:space:]]}"}
        case "$k" in
            keystore) cred_keystore=$v ;;
            store_password) cred_store_password=$v ;;
            key_password) cred_key_password=$v ;;
            alias) cred_alias=$v ;;
        esac
    done < "$creds_file"
fi

key=${NX2A_KEYSTORE:-${cred_keystore:-$HOME/.android/nx2a-ijw.keystore}}
store_pass=${NX2A_KEYSTORE_PASSWORD:-$cred_store_password}
key_pass=${NX2A_KEY_PASSWORD:-${cred_key_password:-$store_pass}}
alias=${NX2A_KEYSTORE_ALIAS:-${NX2A_KEY_ALIAS:-${cred_alias:-nx2a-ijw}}}
[[ -f $key ]] || { echo "apk_repack: missing signing keystore ($key); refusing to fall back to debug.keystore" >&2; exit 1; }
[[ -n ${store_pass:-} ]] || { echo "apk_repack: missing signing password (set NX2A_KEYSTORE_PASSWORD or configure $creds_file); refusing to fall back to debug.keystore" >&2; exit 1; }

out=${apk%.apk}-small.apk
tmp=${apk%.apk}-repacked.apk
echo ">> repacking $(basename "$apk") ($(du -m "$apk" | cut -f1) MB)"
python3 "$root/devtools/apk_repack.py" "$apk" "$tmp"
"$tools/zipalign" -p -f 4 "$tmp" "$tmp.aligned"
rm -f "$tmp"
mv "$tmp.aligned" "$tmp"
"$tools/apksigner" sign --ks "$key" --ks-pass "pass:$store_pass" --key-pass "pass:$key_pass" --ks-key-alias "$alias" --out "$out" "$tmp"
rm -f "$tmp"
"$tools/apksigner" verify --print-certs "$out" >/dev/null || echo "   (the signature does not verify: it is a debug build)"
echo
echo "APK: $out ($(du -m "$out" | cut -f1) MB)"
