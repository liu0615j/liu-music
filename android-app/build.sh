#!/usr/bin/env bash
set -euo pipefail
export LANG=C.UTF-8
export LC_ALL=C.UTF-8
APP_DIR="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/android-sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
BUILD_DIR="$APP_DIR/build"
GEN_DIR="$BUILD_DIR/gen"
CLASSES_DIR="$BUILD_DIR/classes"
DEX_DIR="$BUILD_DIR/dex"
OUT_APK="${1:-$HOME/workspace/your_files/在线音乐-安卓版.apk}"
KEYSTORE="$APP_DIR/liu-music-release.keystore"
KEY_PASS_FILE="$APP_DIR/.keystore-password"

for required in "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/d8" "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner" "$ANDROID_JAR"; do
  if [ ! -e "$required" ]; then echo "Missing $required" >&2; exit 1; fi
done

# 正式签名不在仓库里。缺钥匙时默认停下，绝不悄悄生成新签名：
# 新签名 APK 不能覆盖安装旧版，卸载又会丢本地歌曲和作品。
# 只有全新安装、明确要建新签名时，才允许 ALLOW_NEW_SIGNING=1。
if [ ! -f "$KEYSTORE" ] && [ "${ALLOW_NEW_SIGNING:-0}" != "1" ]; then
  echo "Missing release keystore: $KEYSTORE" >&2
  echo "Refusing to generate a new signing key. Restore the original keystore, or set ALLOW_NEW_SIGNING=1 only for a fresh install." >&2
  exit 1
fi
if [ -f "$KEYSTORE" ] && [ ! -f "$KEY_PASS_FILE" ]; then
  echo "Missing keystore password file: $KEY_PASS_FILE" >&2
  exit 1
fi

rm -rf "$BUILD_DIR"
mkdir -p "$GEN_DIR" "$CLASSES_DIR" "$DEX_DIR" "$(dirname "$OUT_APK")"

"$BUILD_TOOLS/aapt2" compile --dir "$APP_DIR/app/src/main/res" -o "$BUILD_DIR/resources.zip"
"$BUILD_TOOLS/aapt2" link \
  -o "$BUILD_DIR/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP_DIR/app/src/main/AndroidManifest.xml" \
  -A "$APP_DIR/app/src/main/assets" \
  --java "$GEN_DIR" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code 19 \
  --version-name 2.8 \
  "$BUILD_DIR/resources.zip"

find "$APP_DIR/app/src/main/java" "$GEN_DIR" -name '*.java' > "$BUILD_DIR/sources.txt"
javac -encoding UTF-8 -classpath "$ANDROID_JAR" -d "$CLASSES_DIR" @"$BUILD_DIR/sources.txt"
find "$CLASSES_DIR" -name '*.class' -print0 | xargs -0 "$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$DEX_DIR"

python3 - "$BUILD_DIR/unsigned.apk" "$DEX_DIR/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', compression=zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
PY

"$BUILD_TOOLS/zipalign" -p -f 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
  if [ ! -f "$KEY_PASS_FILE" ]; then
    python3 - <<'PY' > "$KEY_PASS_FILE"
import secrets, string
alphabet = string.ascii_letters + string.digits
print(''.join(secrets.choice(alphabet) for _ in range(32)))
PY
    # apksigner consumes one line for the keystore password and one for the key password.
    cp "$KEY_PASS_FILE" "$KEY_PASS_FILE.tmp"
    cat "$KEY_PASS_FILE.tmp" >> "$KEY_PASS_FILE"
    rm -f "$KEY_PASS_FILE.tmp"
    chmod 600 "$KEY_PASS_FILE"
  fi
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass:file "$KEY_PASS_FILE" \
    -keypass:file "$KEY_PASS_FILE" \
    -alias liu-music \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=liu0615j, OU=Personal, O=liu0615j, L=Baoding, ST=Hebei, C=CN" >/dev/null
  chmod 600 "$KEYSTORE"
fi

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias liu-music \
  --ks-pass "file:$KEY_PASS_FILE" \
  --key-pass "file:$KEY_PASS_FILE" \
  --out "$OUT_APK" \
  "$BUILD_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$OUT_APK"
"$BUILD_TOOLS/aapt2" dump badging "$OUT_APK" | sed -n "1,20p"
ls -lh "$OUT_APK"
sha256sum "$OUT_APK"
