#!/usr/bin/env bash
# Lancé dans l'émulateur par GitHub Actions : tests, puis mise à jour par-dessus la version 1.
set -uo pipefail
P=fr.shadoow.cmrec; OUT=resultats; mkdir -p $OUT; RC=0
APK=$(ls android/app/build/outputs/apk/release/*.apk | head -1)
TAPK=$(ls android/app/build/outputs/apk/androidTest/release/*.apk | head -1)
adb shell settings put global hide_error_dialogs 1   # l'émulateur neuf est lent : « System UI ne répond pas »
adb logcat -G 16M; adb install -r "$APK" >/dev/null && adb install -r "$TAPK" >/dev/null
for c in UnitTest UiTest FlowTest; do
  timeout 600 adb shell am instrument -w -r -e class $P.$c -e stockage http://10.0.2.2:8790 $P.test/androidx.test.runner.AndroidJUnitRunner | tee $OUT/$c.txt
  adb logcat -d > $OUT/logcat-$c.txt; adb exec-out screencap -p > $OUT/fin-$c.png
  grep -q '^OK (' $OUT/$c.txt || RC=1
done
adb pull /sdcard/Android/data/$P/files $OUT/captures >/dev/null
cat $OUT/logcat-*.txt > $OUT/logcat.txt
for s in acces-1 renouvellement- code-bon sk-or-essai cle-de-test sk-de-test sk-ant-de-test ntn_test jeton-bot ntn_tres_secret jeton-secret-v1 jeton-de-test-0123456789; do
  if grep -q "$s" $OUT/logcat.txt; then echo "SECRET DANS LES LOGS : $s"; RC=1; fi
done

echo "== mise à jour depuis la version 1"
adb uninstall $P.test >/dev/null; adb uninstall $P >/dev/null
adb root >/dev/null; sleep 5; adb wait-for-device
adb install v1.apk
adb shell monkey -p $P -c android.intent.category.LAUNCHER 1 >/dev/null; sleep 5; adb shell am force-stop $P
D=/data/data/$P; U=$(adb shell stat -c %u $D | tr -d '\r')
PDF=$(ls $OUT/captures/exemple.pdf $OUT/captures/files/exemple.pdf 2>/dev/null | head -1)
adb shell "mkdir -p $D/files/pdfs/R1.01 $D/files/pdfs/R1.03 $D/shared_prefs"
adb push "$PDF" $D/files/pdfs/R1.01/R101_2026-12-15.pdf >/dev/null
printf '<?xml version="1.0" encoding="utf-8"?>\n<map><boolean name="onboarded" value="true" /><string name="server">http://10.0.2.2:8790</string><string name="token">jeton-de-test-0123456789</string><string name="title_R1.09">Mon titre</string></map>\n' > v1.xml
adb push v1.xml $D/shared_prefs/cmrec.xml >/dev/null
adb shell "chown -R $U:$U $D/files $D/shared_prefs; restorecon -R $D"
curl -s -X PUT -H 'Authorization: Bearer jeton-de-test-0123456789' --data-binary @"$PDF" http://127.0.0.1:8790/api/pdfs/R1.04/R104_2026-12-15.pdf >/dev/null
adb install -r "$APK" || RC=1
adb shell monkey -p $P -c android.intent.category.LAUNCHER 1 >/dev/null; sleep 20
adb exec-out screencap -p > $OUT/captures/mise-a-jour.png
adb shell "cat $D/files/subjects.json; echo; cat $D/files/courses/*; echo; ls -lR $D/files/pdfs; cat $D/shared_prefs/cmrec.xml" | tee $OUT/maj.txt
adb pull $D/files/pdfs/R1.01/R101_2026-12-15.pdf apres.pdf >/dev/null; cmp "$PDF" apres.pdf || { echo "PDF MODIFIÉ"; RC=1; }
for w in '"R1.01"' '"R1.04"' 'Mon titre'; do grep -q "$w" $OUT/maj.txt || { echo "MANQUE $w"; RC=1; }; done
grep -q '"id":"R1.03"' $OUT/maj.txt && { echo "R1.03 aurait dû partir"; RC=1; }
grep -q "\"archived\":true" $OUT/maj.txt || { echo "R1.01 devrait être aux archives"; RC=1; }
grep -q 'jeton-de-test' $OUT/maj.txt && { echo "JETON EN CLAIR"; RC=1; }
exit $RC
