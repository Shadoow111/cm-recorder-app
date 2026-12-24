#!/usr/bin/env bash
# Lancé dans l'émulateur par GitHub Actions : l'appli trouve la version 2, refuse un fichier abîmé, puis s'installe elle-même.
set -uo pipefail
P=fr.shadoow.cmrec; O=resultats; mkdir -p $O; D=/data/data/$P; N=0
trap 'adb logcat -d > $O/logcat.txt; kill $W 2>/dev/null' EXIT
annonce() { python3 -c "
import hashlib,json
b=open('site/cm-recorder.apk','rb').read()
json.dump({'version':2,'nom':'2.0.2','octets':len(b),'sha256':'$1' or hashlib.sha256(b).hexdigest(),'nouveautes':['Essai']},open('site/version.json','w'))"; }
cap() { N=$((N+1)); adb exec-out screencap -p > "$O/$N-$1.png"; }
voir() { for _ in $(seq "${2:-8}"); do adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb exec-out cat /sdcard/u.xml > $O/u.xml; XY=$(python3 ci/toucher.py $O/u.xml "$1"); [ -n "$XY" ] && return 0; sleep 2; done; return 1; }
toucher() { voir "$1" "${2:-8}" || { echo "RATÉ introuvable : $1"; cap echec; exit 1; }; adb shell input tap $XY; echo "ok   touché : $1"; sleep 2; }
lancer() { adb shell am force-stop $P; adb shell am start -W -n $P/.ui.MainActivity >/dev/null; sleep 4; }
version() { adb shell dumpsys package $P | grep -o 'versionCode=[0-9]*' | head -1; }

(cd site && exec python3 -m http.server 8792 >/dev/null 2>&1) & W=$!
adb root >/dev/null; sleep 5; adb wait-for-device
adb install ancienne.apk && [ "$(version)" = versionCode=1 ] || { echo "RATÉ installation"; exit 1; }
U=$(adb shell stat -c %u $D | tr -d '\r')
printf '<?xml version="1.0" encoding="utf-8"?>\n<map><boolean name="onboarded" value="true" /><int name="schema" value="3" /></map>\n' > p.xml
adb shell mkdir -p $D/shared_prefs; adb push p.xml $D/shared_prefs/cmrec.xml >/dev/null; adb shell "chown -R $U:$U $D/shared_prefs; restorecon -R $D"

annonce "$(printf '0%.0s' {1..64})"; lancer
voir '^(Add a subject|Settings)$' || { echo "RATÉ accueil"; cap echec; exit 1; }
voir '^(Install|Download \()' 3 && ! voir '^Download \(' 1 && { echo "RATÉ fichier abîmé accepté"; cap echec; exit 1; }
cap abime; echo "ok   fichier à la mauvaise empreinte refusé"

annonce ""; lancer
voir '^Download \(' 4 && toucher '^Download \('          # connexion vue comme limitée par l'émulateur
voir '2\.0\.2' || { echo "RATÉ version non annoncée"; cap echec; exit 1; }; cap trouvee
toucher '^Install$' 15; cap accord
toucher '^(Allow from this source|android:id/switch_widget)$'; adb shell input keyevent BACK; sleep 4
# selon la version d'Android, donner l'accord ferme l'appli : on repart alors de l'accueil
voir ':id/(button1|ok_button)$' 4 || { lancer; toucher '^Install$' 10; }
cap confirmation; toucher ':id/(button1|ok_button)$'
for _ in $(seq 20); do [ "$(version)" = versionCode=2 ] && break; sleep 2; done
[ "$(version)" = versionCode=2 ] || { echo "RATÉ toujours $(version)"; cap echec; exit 1; }
sleep 20        # le numéro change avant la fin de l'installation, qui ferme encore l'appli
lancer; voir '^(Add a subject|Settings)$' || { echo "RATÉ ouverture après mise à jour"; cap echec; exit 1; }; cap apres
voir '^Install$' 2 && { echo "RATÉ mise à jour encore proposée"; exit 1; }
adb shell cat $D/shared_prefs/cmrec.xml | grep -q 'onboarded" value="true"' || { echo "RATÉ réglages perdus"; exit 1; }
echo "ok   mise à jour installée depuis l'appli, réglages gardés"
