#!/bin/bash
# Manual APK build: aapt2 + javac + d8 + zipalign + apksigner. No Gradle.
set -e
cd "$(dirname "$0")"
SDK="${ANDROID_SDK:-$HOME/workspace/android-sdk}"
JAVA_HOME="${JAVA_HOME:-$SDK/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="${BUILD_TOOLS:-$SDK/build-tools/android-14}"
JAR="${ANDROID_JAR:-$SDK/platforms/android-34/android.jar}"
OUT=build
rm -rf "$OUT" && mkdir -p "$OUT/classes"

# Compile Java against android.jar (minSdk 26, target 34).
javac -encoding UTF-8 -source 8 -target 8 -classpath "$JAR" -d "$OUT/classes" \
  src/com/hassan/paas/*.java

# Dex.
"$BT/d8" --lib "$JAR" --min-api 21 --output "$OUT" \
  $(find "$OUT/classes" -name '*.class')

# Link manifest into an unsigned APK, add dex, align, sign (debug key).
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$JAR" "$OUT/res.zip" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 21 --target-sdk-version 28 \
  --version-code 5 --version-name 0.2.3
cd "$OUT" && zip -q unsigned.apk classes.dex && cd ..
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android \
    -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=ChatFast Nearby Debug,O=Hassan,C=PK"
fi
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out chatfast-nearby-debug.apk "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs chatfast-nearby-debug.apk
ls -lh chatfast-nearby-debug.apk
