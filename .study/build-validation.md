# Commit and GitHub Actions validation

Added: 2026-10-19.

## Local commit validation

`.githooks/pre-commit` runs `scripts/validate.sh`, which uses only project-local npm and Gradle caches and executes:

1. strict TypeScript;
2. Jest in-band;
3. ESLint with zero warnings;
4. router library JVM tests;
5. app JVM tests;
6. Android lint for library release and app debug;
7. router release AAR assembly;
8. project-local Maven publication smoke test;
9. app debug APK assembly.

Install the hook after this directory is initialized/cloned as a Git repository:

```sh
npm run hooks:install
```

The current directory was not a Git repository during setup, so no `core.hooksPath` could be activated here. Merely committing `.githooks/pre-commit` does not activate it; the install command is required once per clone.

The native part intentionally fails if JDK 17 or Android SDK platform 35 is missing. This prevents a commit from claiming native validation when only JS checks ran.

## GitHub Actions

`.github/workflows/validate.yml` runs on pushes, pull requests, and manual dispatch (docs-only changes to `*.md`, `.study/`, `.kiro/` are skipped). It uses only what GitHub's hosted `ubuntu-24.04` image already contains: Node 24 and Temurin JDK 17 from the runner tool cache, and the preinstalled Android SDK (platform 35, build-tools 35.0.0, NDK 27.3.13750724, CMake). Nothing is installed with `sdkmanager`; the NDK pin was moved from 27.1 to the image's 27.3 for this reason. The build records SDK packages before and after Gradle and annotates any download.

Incremental builds: `gradle/actions/setup-gradle` restores and saves the Gradle User Home (dependencies, wrapper distribution, local build cache; `org.gradle.caching=true`), so unchanged tasks are `FROM-CACHE` on later runs. It writes the cache only from the default branch; other branches read it. `setup-node` caches npm downloads. CI passes `-PreactNativeArchitectures=arm64-v8a` (native code for the phone ABI only) and `-PbundleJsInDebug=true` (JS bundle embedded so the debug APK runs without Metro).

The debug APK is signed with a CI debug key kept in the Actions cache (`ci-debug-keystore-v1`), so successive CI APKs install over each other. If that cache entry is ever evicted, a new key is generated, and the phone needs `adb uninstall com.robustbluetoothheadsetvoicenotes` once. `scripts/ci_report.py` fails the job unless the APK passes `apksigner verify` and contains `assets/index.android.bundle`.

Evidence is emitted as annotations (Gradle task counts executed/from-cache/up-to-date, build time, SDK downloads, APK signer digest, ABIs, bundle), readable for this public repo through the check-runs API without a token. Artifacts: `app-debug-apk` (installable APK) and `android-build-outputs` (AAR, local Maven repo, test results, lint reports).

This is build validation, not Maven Central publication. Publishing to a remote registry requires credentials and an explicit release workflow and is intentionally absent.
