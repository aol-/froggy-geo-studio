#!/usr/bin/env bash
set -euo pipefail

# Zero-sudo portable build & sign pipeline for Froggy Geo Studio Android APK (v2.2.0)
# - Caches portable Eclipse Temurin OpenJDK 17 & Android SDK 34 under ~/.cache/froggy-android-sdk
# - Runs pure-JVM OptimizerSelfTest before packaging
# - Builds with aapt2 + javac + d8 (min-api 30) + zipalign (-P 16 for Pixel 16KB pages) + apksigner
# - Signs with persistent release keystore stored OUTSIDE git at ~/.config/froggy-geo-studio/release.jks

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
VERSION="${FROGGY_VERSION:-2.2.0}"

SDK_ROOT="${HOME}/.cache/froggy-android-sdk"
JDK_DIR="${SDK_ROOT}/jdk17"
BUILD_DIR="${SCRIPT_DIR}/build"
DIST_DIR="${REPO_DIR}/dist"
OUT_APK="${DIST_DIR}/froggy-geo-studio-v${VERSION}.apk"

KEYSTORE_DIR="${HOME}/.config/froggy-geo-studio"
KEYSTORE_PATH="${KEYSTORE_DIR}/release.jks"
KEYPASS_PATH="${KEYSTORE_DIR}/keystore.pass"
KEY_ALIAS="froggy_release"

mkdir -p "${SDK_ROOT}" "${BUILD_DIR}" "${DIST_DIR}"

echo "=== [1/6] Ensuring Portable OpenJDK 17 ==="
if [ -x "${JDK_DIR}/bin/javac" ]; then
    export JAVA_HOME="${JDK_DIR}"
elif command -v javac >/dev/null 2>&1 && javac -version 2>&1 | grep -qE "javac (17|21)\."; then
    export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
else
    echo "Downloading portable Eclipse Temurin OpenJDK 17 (linux-x64)..."
    TMP_JDK_TAR="${SDK_ROOT}/temurin17.tar.gz"
    curl -fsSL -o "${TMP_JDK_TAR}" \
        "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
    rm -rf "${JDK_DIR}"
    mkdir -p "${JDK_DIR}"
    tar -xzf "${TMP_JDK_TAR}" -C "${JDK_DIR}" --strip-components=1
    rm -f "${TMP_JDK_TAR}"
    export JAVA_HOME="${JDK_DIR}"
fi
export PATH="${JAVA_HOME}/bin:${PATH}"
java -version

echo "=== [2/6] Ensuring Android SDK 34 & Build-Tools 34.0.0 ==="
export ANDROID_SDK_ROOT="${SDK_ROOT}"
export ANDROID_HOME="${SDK_ROOT}"
CMDLINE_DIR="${SDK_ROOT}/cmdline-tools/latest"
ANDROID_JAR="${SDK_ROOT}/platforms/android-34/android.jar"
BUILD_TOOLS="${SDK_ROOT}/build-tools/34.0.0"

if [ ! -x "${CMDLINE_DIR}/bin/sdkmanager" ]; then
    echo "Downloading Google Android Command-Line Tools..."
    TMP_CLT="${SDK_ROOT}/cmdline-tools.zip"
    curl -fsSL -o "${TMP_CLT}" \
        "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
    rm -rf "${SDK_ROOT}/cmdline-tools"
    mkdir -p "${SDK_ROOT}/cmdline-tools"
    python3 - "${TMP_CLT}" "${SDK_ROOT}/cmdline-tools" <<'PY'
import sys, zipfile
zip_path, dest = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(zip_path) as zf:
    zf.extractall(dest)
PY
    mv "${SDK_ROOT}/cmdline-tools/cmdline-tools" "${CMDLINE_DIR}"
    chmod +x "${CMDLINE_DIR}/bin/"*
    rm -f "${TMP_CLT}"
fi

if [ ! -f "${ANDROID_JAR}" ] || [ ! -x "${BUILD_TOOLS}/aapt2" ]; then
    echo "Accepting Android SDK licenses & installing android-34 + build-tools;34.0.0..."
    yes | "${CMDLINE_DIR}/bin/sdkmanager" --sdk_root="${SDK_ROOT}" --licenses >/dev/null || true
    "${CMDLINE_DIR}/bin/sdkmanager" --sdk_root="${SDK_ROOT}" \
        "platforms;android-34" \
        "build-tools;34.0.0"
fi

AAPT2="${BUILD_TOOLS}/aapt2"
D8="${BUILD_TOOLS}/d8"
ZIPALIGN="${BUILD_TOOLS}/zipalign"
APKSIGNER="${BUILD_TOOLS}/apksigner"

echo "=== [3/6] Running Pure-JVM OptimizerSelfTest ==="
rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}/test-classes" "${BUILD_DIR}/gen" "${BUILD_DIR}/obj" "${BUILD_DIR}/res-flat" "${BUILD_DIR}/dex"

javac --release 11 \
    -d "${BUILD_DIR}/test-classes" \
    "${SCRIPT_DIR}/src/com/yuup/froggygeostudio/FroggyCore.java" \
    "${SCRIPT_DIR}/src/com/yuup/froggygeostudio/OptimizerSelfTest.java"
java -cp "${BUILD_DIR}/test-classes" com.yuup.froggygeostudio.OptimizerSelfTest

echo "=== [4/6] Compiling Android Resources & Java -> DEX (min-api 30) ==="
"${AAPT2}" compile --dir "${SCRIPT_DIR}/res" -o "${BUILD_DIR}/res-flat/resources.zip"

"${AAPT2}" link \
    -o "${BUILD_DIR}/unaligned.apk" \
    -I "${ANDROID_JAR}" \
    --manifest "${SCRIPT_DIR}/AndroidManifest.xml" \
    --java "${BUILD_DIR}/gen" \
    --min-sdk-version 30 \
    --target-sdk-version 34 \
    --version-code 20200 \
    --version-name "${VERSION}" \
    "${BUILD_DIR}/res-flat/resources.zip"

javac --release 11 \
    -classpath "${ANDROID_JAR}" \
    -d "${BUILD_DIR}/obj" \
    "${BUILD_DIR}/gen/com/yuup/froggygeostudio/R.java" \
    "${SCRIPT_DIR}/src/com/yuup/froggygeostudio/FroggyCore.java" \
    "${SCRIPT_DIR}/src/com/yuup/froggygeostudio/FroggyKeepAliveService.java" \
    "${SCRIPT_DIR}/src/com/yuup/froggygeostudio/FroggyAccessibilityService.java" \
    "${SCRIPT_DIR}/src/com/yuup/froggygeostudio/MainActivity.java"

CLASS_FILES=()
while IFS= read -r -d '' f; do
    CLASS_FILES+=("$f")
done < <(find "${BUILD_DIR}/obj" -name '*.class' -print0)

"${D8}" --release --min-api 30 --lib "${ANDROID_JAR}" --output "${BUILD_DIR}/dex" "${CLASS_FILES[@]}"

# Insert classes.dex uncompressed (ZIP_STORED) for optimal Android API 30+ ART memory mapping
python3 - "${BUILD_DIR}/unaligned.apk" "${BUILD_DIR}/dex/classes.dex" <<'PY'
import sys, zipfile
apk_path, dex_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, "a", compression=zipfile.ZIP_STORED) as zf:
    zf.write(dex_path, arcname="classes.dex")
PY

echo "=== [5/6] Aligning & Signing APK ==="
"${ZIPALIGN}" -p -f 4 "${BUILD_DIR}/unaligned.apk" "${BUILD_DIR}/aligned.apk"

mkdir -p "${KEYSTORE_DIR}"
chmod 700 "${KEYSTORE_DIR}"
if [ ! -f "${KEYSTORE_PATH}" ] || [ ! -f "${KEYPASS_PATH}" ]; then
    echo "Generating persistent release signing keystore at ${KEYSTORE_PATH} (outside git)..."
    umask 077
    python3 -c 'import secrets; print(secrets.token_urlsafe(24))' > "${KEYPASS_PATH}"
    chmod 600 "${KEYPASS_PATH}"
    KS_PASS="$(cat "${KEYPASS_PATH}")"
    keytool -genkeypair \
        -keystore "${KEYSTORE_PATH}" \
        -storetype PKCS12 \
        -storepass "${KS_PASS}" \
        -keypass "${KS_PASS}" \
        -alias "${KEY_ALIAS}" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -dname "CN=YUUP Labs, OU=Froggy Geo Studio, O=YUUP Labs, L=Internet, S=NA, C=US"
    chmod 600 "${KEYSTORE_PATH}"
fi

FROGGY_KS_PASS="$(cat "${KEYPASS_PATH}")" \
"${APKSIGNER}" sign \
    --ks "${KEYSTORE_PATH}" \
    --ks-key-alias "${KEY_ALIAS}" \
    --ks-pass "env:FROGGY_KS_PASS" \
    --key-pass "env:FROGGY_KS_PASS" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --v4-signing-enabled false \
    --out "${OUT_APK}" \
    "${BUILD_DIR}/aligned.apk"

echo "=== [6/6] Verifying APK Signature ==="
"${APKSIGNER}" verify --verbose --print-certs "${OUT_APK}"
ls -lh "${OUT_APK}"
echo "SUCCESS: Built & verified ${OUT_APK}"
