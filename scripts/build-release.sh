#!/bin/sh
set -eu
PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$PROJECT_DIR"
if [ ! -s keystore.properties ]; then
 echo 'Missing keystore.properties. See README.md, Build.' >&2
 exit 1
fi
VERSION=$(sed -n 's/.*versionName = "\(.*\)"/\1/p' app/build.gradle.kts)
APK="z-cleaner-$VERSION.apk"
./scripts/build-apk.sh :app:testDebugUnitTest :app:assembleRelease "$@"
cp app/build/outputs/apk/release/app-release.apk "dist/$APK"
JAVA_HOME="${JAVA_HOME:-/Volumes/Mac Mini 1tb Ext/Projects/Dev-Tools/jdk17}" "${ANDROID_HOME:-/Volumes/Mac Mini 1tb Ext/Projects/Dev-Tools/android-sdk}/build-tools/36.0.0/apksigner" verify --print-certs "dist/$APK"
cd dist && shasum -a 256 "$APK" | tee SHA256SUMS.txt
