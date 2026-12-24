#!/usr/bin/env bash
# Récupère l'APK compilé par GitHub Actions et le signe ici : la clé ne quitte pas cette machine.
# Usage : deploy/publish-apk.sh [--release] [ID_DU_RUN]     (défaut : dernier run réussi)
# Réglages (variables d'environnement) : CM_KS, CM_KS_PASS (fichier), CM_KS_ALIAS, CM_BUILD_TOOLS
set -euo pipefail
cd "$(dirname "$0")/.."
RELEASE=; [ "${1:-}" = --release ] && { RELEASE=1; shift; }
REPO=$(gh repo view --json nameWithOwner -q .nameWithOwner)
BT=${CM_BUILD_TOOLS:-$HOME/.local/share/android-sdk/build-tools/35.0.0}
KS=${CM_KS:-$HOME/.secrets/cm-recorder-release.jks}
RUN=${1:-$(gh run list -R "$REPO" -w android.yml -s success -L 1 --json databaseId -q '.[0].databaseId')}
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
gh run download "$RUN" -R "$REPO" -n apk-unsigned -D "$W"
"$BT/zipalign" -f -p 4 "$W"/*-unsigned.apk "$W/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias "${CM_KS_ALIAS:-cmrec}" \
  --ks-pass "file:${CM_KS_PASS:-$HOME/.secrets/cm-recorder-keystore.pw}" --v4-signing-enabled false --out cm-recorder.apk "$W/aligned.apk" 2>/dev/null
"$BT/apksigner" verify cm-recorder.apk 2>/dev/null
V=$("$BT/aapt2" dump badging cm-recorder.apk | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
if [ -n "$RELEASE" ]; then
  gh release create "v$V" cm-recorder.apk -R "$REPO" --title "CM recorder $V" --notes "APK signé, version $V." --latest
fi
echo "APK $V signé : $PWD/cm-recorder.apk"
