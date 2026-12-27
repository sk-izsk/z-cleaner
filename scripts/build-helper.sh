#!/bin/sh
# Builds app/src/main/assets/tv/keys.dex from tools/helper/Keys.java. Needed only after that file changes.
set -eu
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/Volumes/Mac Mini 1tb Ext/Projects/Dev-Tools/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-/Volumes/Mac Mini 1tb Ext/Projects/Dev-Tools/android-sdk}"
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | tail -n 1)
android=$(ls -d "$ANDROID_HOME"/platforms/*/android.jar | tail -n 1)
out=$(mktemp -d)
trap 'rm -r "$out"' EXIT
"$JAVA_HOME/bin/javac" -nowarn --release 8 -cp "$android" -d "$out" tools/helper/Keys.java
PATH="$JAVA_HOME/bin:$PATH" "$tools/d8" --release --min-api 21 --lib "$android" --output "$out" "$out"/com/zsk/zcleaner/helper/*.class
cp "$out/classes.dex" app/src/main/assets/tv/keys.dex
