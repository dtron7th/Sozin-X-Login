#!/bin/bash
# Builds "Sozin-X Login.apk" on Ubuntu.
# Needs: sudo apt install default-jdk aapt apksigner zipalign dalvik-exchange libandroid-23-java
# and your private key in signing/ (sozin-x-login.keystore + password.txt).
set -euo pipefail
cd "$(dirname "$0")"
SDK=/usr/lib/android-sdk/platforms/android-23/android.jar
rm -rf build && mkdir -p build/gen build/classes
aapt package -f -m -J build/gen -M app/AndroidManifest.xml -S app/res -A app/assets -I "$SDK" -F build/app.apk
javac -nowarn -source 8 -target 8 -bootclasspath "$SDK" -cp libs/zxing-core.jar -d build/classes \
  $(find app/java build/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=24 --output=build/classes.dex build/classes libs/zxing-core.jar
(cd build && aapt add app.apk classes.dex >/dev/null)
zipalign -f -p 4 build/app.apk build/aligned.apk
apksigner sign --ks signing/sozin-x-login.keystore --ks-key-alias sozinxlogin \
  --ks-pass file:signing/password.txt --out "Sozin-X Login.apk" build/aligned.apk
rm -f "Sozin-X Login.apk.idsig"
# version.json tells installed apps about this build. Push it together with the APK.
CODE=$(sed -n 's/.*versionCode="\([0-9]*\)".*/\1/p' app/AndroidManifest.xml)
NAME=$(sed -n 's/.*versionName="\([^"]*\)".*/\1/p' app/AndroidManifest.xml)
cat > version.json <<JSON
{
  "versionCode": $CODE,
  "versionName": "$NAME",
  "url": "https://raw.githubusercontent.com/dtron7th/Sozin-X-Login/main/Sozin-X%20Login.apk",
  "size": $(stat -c %s "Sozin-X Login.apk"),
  "sha256": "$(sha256sum "Sozin-X Login.apk" | cut -d' ' -f1)"
}
JSON
echo "Done: Sozin-X Login.apk $NAME"
