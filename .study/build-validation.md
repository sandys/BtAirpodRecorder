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

`.github/workflows/validate.yml` runs on pushes, pull requests, and manual dispatch. It provisions Node 20.19.4, Temurin JDK 17, and Android platform/build-tools 35; uses workspace-local npm/Gradle caches; reconstructs the intentionally ignored wrapper JAR from the pinned React Native Gradle plugin; runs the same JS/native contract; and uploads APK, AAR, local Maven repository, and reports.

This is build validation, not Maven Central publication. Publishing to a remote registry requires credentials and an explicit release workflow and is intentionally absent.
