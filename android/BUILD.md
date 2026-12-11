# Robust-Bluetooth-Headset-VoiceNotes — Android build bootstrap

Robust-Bluetooth-Headset-VoiceNotes is an Android-only bare React Native project pinned to:

- React Native `0.76.5`, React `18.3.1`
- Android Gradle Plugin `8.6.1`, Gradle `8.10.2`
- Kotlin `2.0.21`, JDK `17`, NDK `27.3.13750724` (preinstalled on GitHub runners)
- `minSdk 31` (Android 12), `compileSdk 35`, `targetSdk 35`

## One-time bootstrap (requires a local JDK 17 + Android SDK)

The Gradle wrapper jar is git-ignored as a local binary; `scripts/validate-native.sh`
(and CI) copy it from the project-local React Native Gradle plugin into
`android/gradle/wrapper/gradle-wrapper.jar`. `android/gradlew` is the standard
generated Gradle start script from that same plugin.

A JDK 17 and Android SDK can be kept project-local (git-ignored) under `.cache/`:

```sh
export JAVA_HOME="$PWD/.cache/jdk17" PATH="$PWD/.cache/jdk17/bin:$PATH"
export ANDROID_SDK_ROOT="$PWD/.cache/android-sdk" ANDROID_USER_HOME="$PWD/.cache/android-user"
npm run validate
```

A debug keystore is optional for compilation/tests. Without one, Gradle produces
an unsigned debug APK (CI generates and caches its own key; see
`.study/build-validation.md`). To install a local build, create this **project-local** key:

```sh
keytool -genkeypair -v \
  -keystore android/app/debug.keystore \
  -storepass android -keypass android \
  -alias androiddebugkey \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
```

## Caches stay project-local (never under $HOME)

All package/build caches are redirected into the repo and gitignored:

```sh
export npm_config_cache="$PWD/.cache/npm"
export GRADLE_USER_HOME="$PWD/.cache/gradle"
```

`.npmrc` already pins the cache and logs under this project's `.cache/npm`.

## Build & run

```sh
npm install                 # uses .cache/npm
npm run android             # Metro + install debug build on a device
# or, inside android/:
GRADLE_USER_HOME="$PWD/../.cache/gradle" ./gradlew :app:assembleDebug
```

## Unit tests

```sh
# JVM Kotlin unit tests (pure logic: state machine, route-loss, route truth):
GRADLE_USER_HOME="$PWD/../.cache/gradle" ./gradlew :app:testDebugUnitTest

# JS bridge tests:
npm test
```

## Physical validation (mandatory, decision 14)

Automated tests prove the state machine and API usage. Physical microphone
routing MUST be validated on a Galaxy S25 and a Pixel. Verify that
`route.verifiedOnRequestedDevice` is `true` only when the selected headset
actually supplies samples (`getRoutedDevice` match), and that disconnecting the
headset mid-recording produces a debounced `PAUSED_ROUTE_LOST`, with resume
only after the same device returns.
