#!/bin/bash
# build.sh — build timtweaks.apk (pure java, no ndk, no gradle)
set -e
cd "$(dirname "$0")"

ZA=/opt/android/build-tools/26.0.0/zipalign
AJAR=/opt/android/platforms/android-26/android.jar

W=build
rm -rf $W; mkdir -p $W/classes $W/apk

echo "== javac"
javac -source 8 -target 8 -bootclasspath $AJAR -d $W/classes src/x/t/*.java 2>/dev/null

echo "== dx"
/opt/android/build-tools/28.0.0/dx --dex --output=$W/apk/classes.dex $W/classes 2>&1 | head -5
ls -la $W/apk/classes.dex

echo "== aapt2"
aapt2 compile --dir res -o $W/res.zip
aapt2 link -o $W/base.apk -I $AJAR --manifest AndroidManifest.xml --java $W $W/res.zip 2>&1 | grep -i error || true
ls -la $W/base.apk

echo "== assemble"
cp $W/base.apk $W/full.apk
cd $W/apk
zip -r ../full.apk classes.dex >/dev/null
cd ../..
$ZA -f 4 $W/full.apk $W/aligned.apk

echo "== sign"
if [ ! -f key.jks ]; then
    keytool -genkeypair -v -keystore key.jks -alias a -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass timtweaks -keypass timtweaks -dname "CN=a" 2>/dev/null
fi
apksigner sign --ks key.jks --ks-pass pass:timtweaks --key-pass pass:timtweaks \
    --out timtweaks.apk $W/aligned.apk
ls -la timtweaks.apk
echo OK
