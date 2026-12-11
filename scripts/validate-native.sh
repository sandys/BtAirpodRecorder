#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
# Project-local by default (never under $HOME); CI may point it at its cached location.
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$ROOT/.cache/gradle}"

if ! command -v java >/dev/null 2>&1; then
  echo "error: JDK 17 is required for native validation." >&2
  exit 1
fi

JAVA_VERSION=$(java -version 2>&1 | head -n 1)
case "$JAVA_VERSION" in
  *" 17."*|*"\"17"*) ;;
  *) echo "error: JDK 17 required; found: $JAVA_VERSION" >&2; exit 1 ;;
esac

SDK_ROOT=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
if [ -z "$SDK_ROOT" ] || [ ! -f "$SDK_ROOT/platforms/android-35/android.jar" ]; then
  echo "error: Android SDK platform 35 is required (ANDROID_SDK_ROOT/ANDROID_HOME)." >&2
  exit 1
fi

WRAPPER="$ROOT/android/gradle/wrapper/gradle-wrapper.jar"
PLUGIN_WRAPPER="$ROOT/node_modules/@react-native/gradle-plugin/gradle/wrapper/gradle-wrapper.jar"
if [ ! -f "$WRAPPER" ]; then
  if [ ! -f "$PLUGIN_WRAPPER" ]; then
    echo "error: run npm ci first; React Native Gradle wrapper source is missing." >&2
    exit 1
  fi
  mkdir -p "$(dirname "$WRAPPER")"
  cp "$PLUGIN_WRAPPER" "$WRAPPER"
fi

cd "$ROOT/android"
chmod +x ./gradlew
# Extra arguments are passed to Gradle, e.g. -PreactNativeArchitectures=arm64-v8a
./gradlew --no-daemon --stacktrace "$@" \
  :bluetooth-audio-router:testDebugUnitTest \
  :app:testDebugUnitTest \
  :bluetooth-audio-router:lintRelease \
  :app:lintDebug \
  :bluetooth-audio-router:assembleRelease \
  :bluetooth-audio-router:publishReleasePublicationToLocalProjectRepository \
  :app:processReleaseMainManifest \
  :app:assembleDebug
