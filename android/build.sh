#!/bin/bash
set -e

export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/android-sdk}
PLATFORM=$ANDROID_HOME/platforms/android-34/android.jar
BUILD_TOOLS=$ANDROID_HOME/build-tools/34.0.0

PROJECT="$(cd "$(dirname "$0")" && pwd)"
SRC=$PROJECT/app/src/main
OUT=$PROJECT/build
PKG_PATH=dev/linjian/peek

if [ ! -f "$PLATFORM" ]; then
  echo "Android platform not found: $PLATFORM"
  echo "Install Android SDK platform 34 first."
  exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/apk" "$OUT/compiled_res"
MANIFEST="$SRC/AndroidManifest.xml"
ASSETS=()
APK="$PROJECT/Zhangxinchuang-public-v0.3.9.4.apk"
RES="$SRC/res"
if [ "${LIFE_TEST_BUILD:-0}" = "1" ]; then
    RES="$OUT/res"
    cp -R "$SRC/res" "$RES"
    MANIFEST="$OUT/AndroidManifest.xml"
    python3 - "$SRC/AndroidManifest.xml" "$MANIFEST" "$RES" "${LIFE_REVIEW_FILE:-}" <<'PYTEST'
from pathlib import Path
import sys
source, target, res = map(Path, sys.argv[1:4])
offline = bool(sys.argv[4])
suffix, badge = ("验收", "#657DB7") if offline else ("测试", "#BD6553")
strings = res / "values/strings.xml"
strings.write_text(strings.read_text().replace("先生的小口袋", "先生的小口袋·" + suffix))
mark = res / "drawable/pocket_mark.xml"
dot = f'<path android:fillColor="{badge}" android:strokeColor="#FFF8E9" android:strokeWidth="1.6" android:pathData="M69,35a6,6 0,1 0,12 0a6,6 0,1 0,-12 0"/>'
mark.write_text(mark.read_text().replace("</vector>", dot + "</vector>"))
s = source.read_text().replace('package="dev.linjian.peek"', 'package="dev.linjian.peek.lifetest"')
s = s.replace('android:name=".', 'android:name="dev.linjian.peek.')
s = s.replace('android:versionName="0.3.9.4"', 'android:versionName="0.4.1-life-test"')
s = s.replace('android:versionCode="30904"', 'android:versionCode="40001"')
# Launchers may truncate after the first two CJK characters.
s = s.replace('android:name="dev.linjian.peek.LifeActivity"', f'android:name="dev.linjian.peek.LifeActivity" android:label="{suffix}·先生的小口袋"')
target.write_text(s)
PYTEST
    APK="$PROJECT/Zhangxinchuang-life-test.apk"
    if [ -n "${LIFE_REVIEW_FILE:-}" ]; then
        mkdir -p "$OUT/review"
        cp "$LIFE_REVIEW_FILE" "$OUT/review/review.json"
        ASSETS=(-A "$OUT/review")
        sed -i -e 's/peek.lifetest"/peek.lifetest.review"/' -e '/android.permission.INTERNET/d' "$MANIFEST"
        APK="$PROJECT/Zhangxinchuang-life-review.apk"
    fi
elif [ "${LIFE_CANDIDATE_BUILD:-0}" = "1" ]; then
    MANIFEST="$OUT/AndroidManifest.xml"
    sed -e 's/versionCode="30904"/versionCode="40000"/' -e 's/versionName="0.3.9.4"/versionName="0.4.0-rc1"/' "$SRC/AndroidManifest.xml" > "$MANIFEST"
    APK="$PROJECT/Pocket-candidate.apk"
fi

echo "=== Compiling resources ==="
$BUILD_TOOLS/aapt2 compile --dir "$RES" -o "$OUT/compiled_res/"

echo "=== Linking resources ==="
$BUILD_TOOLS/aapt2 link \
    -o "$OUT/apk/app.unsigned.apk" \
    -I "$PLATFORM" \
    "${ASSETS[@]}" --manifest "$MANIFEST" \
    --custom-package dev.linjian.peek \
    --java "$OUT/gen" \
    --auto-add-overlay \
    -R "$OUT/compiled_res"/*.flat

echo "=== Compiling Java ==="
find "$SRC/java" -name "*.java" > "$OUT/sources.txt"
# Keep service reports and About aligned with the installed variant.
python3 - "$MANIFEST" "$OUT/gen/$PKG_PATH/BuildVersion.java" <<'PYVERSION'
import sys, xml.etree.ElementTree as ET
manifest = ET.parse(sys.argv[1]).getroot()
ns = "{http://schemas.android.com/apk/res/android}"
with open(sys.argv[2], "w") as out:
    out.write('package dev.linjian.peek; final class BuildVersion { static final String NAME = "%s"; static final int CODE = %d; }' %
              (manifest.get(ns + "versionName"), int(manifest.get(ns + "versionCode"))))
PYVERSION
find "$OUT/gen" -name "*.java" >> "$OUT/sources.txt"
javac -encoding UTF-8 -source 11 -target 11 -classpath "$PLATFORM" -d "$OUT/classes" @"$OUT/sources.txt"

echo "=== Creating DEX ==="
$BUILD_TOOLS/d8 --output "$OUT/apk/" --lib "$PLATFORM" $(find "$OUT/classes" -name "*.class")

echo "=== Building APK ==="
cd "$OUT/apk"
cp app.unsigned.apk app.tmp.apk
zip -d app.tmp.apk classes.dex 2>/dev/null || true
zip -j app.tmp.apk classes.dex
mv app.tmp.apk app.unsigned.apk

echo "=== Loading fixed PUBLIC signing key ==="
PUBLIC_KS=$PROJECT/signing/zhangxinchuang-public-release.p12
PUBLIC_KS_PASSWORD=${PUBLIC_KS_PASSWORD:-zhangxinchuang-public-30600}
if [ ! -f "$PUBLIC_KS" ]; then
    echo "Public release keystore not found: $PUBLIC_KS"
    exit 1
fi

echo "=== Aligning ==="
$BUILD_TOOLS/zipalign -f 4 app.unsigned.apk app.aligned.apk

echo "=== Signing public APK ==="
$BUILD_TOOLS/apksigner sign \
    --ks "$PUBLIC_KS" \
    --ks-type PKCS12 \
    --ks-pass pass:"$PUBLIC_KS_PASSWORD" \
    --key-pass pass:"$PUBLIC_KS_PASSWORD" \
    --ks-key-alias zhangxinchuang-public \
    --out "$APK" \
    app.aligned.apk

echo "=== Verifying fixed public signature ==="
VERIFY_OUTPUT=$($BUILD_TOOLS/apksigner verify --verbose --print-certs "$APK")
echo "$VERIFY_OUTPUT"
echo "$VERIFY_OUTPUT" | grep -qi "aea75c9b2b5f5c42d56b72d4a69a79a38e1c57f27db021017be8656bc8f002fb"

echo ""
echo "=== Done ==="
echo "APK: $APK"
ls -lh "$APK"
