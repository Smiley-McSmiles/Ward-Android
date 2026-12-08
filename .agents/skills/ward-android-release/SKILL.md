---
name: ward-android-release
description: >-
  Use when building, testing, signing, or publishing a GitHub release APK for
  Ward Android (`Smiley-McSmiles/Ward-Android`).
---

# Ward Android Release Workflow

1. **Determine next version**: Check `git tag -l --sort=-v:refname | head -n 10` and `gh release list --repo Smiley-McSmiles/Ward-Android --limit 5`. Bump `versionCode` and `versionName` in `app/build.gradle.kts` and add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
2. **Test & build release APK** (Gradle 8.9 requires JDK 21, not system Java 25):
   ```bash
   ANDROID_HOME=/home/woosah/Android/Sdk JAVA_HOME=/home/woosah/jdk21 ./gradlew :app:testDebugUnitTest :app:assembleRelease
   ```
3. **Sign & verify with the keystore on file** (`/home/woosah/keystores/android-release.txt`):
   ```bash
   . /home/woosah/keystores/android-release.txt
   /home/woosah/Android/Sdk/build-tools/35.0.0/apksigner sign \
     --ks "$keystore" --ks-key-alias "$alias" \
     --ks-pass "pass:$storepass" --key-pass "pass:$keypass" \
     --out /tmp/ward-android-v<version>.apk \
     app/build/outputs/apk/release/app-release-unsigned.apk
   /home/woosah/Android/Sdk/build-tools/35.0.0/apksigner verify --print-certs /tmp/ward-android-v<version>.apk
   ```
   Confirm `Signer #1 certificate SHA-256 digest` is `515db23a1f68ff7bdfe11d5590929e77f3d9619e9d8e35a47b6699fedfac8c26`.
4. **Commit, tag, and publish**:
   - Commit, tag `v<version>`, push `origin main v<version>`, and attach `/tmp/ward-android-v<version>.apk` to `Smiley-McSmiles/Ward-Android`.
