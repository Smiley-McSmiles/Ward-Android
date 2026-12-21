---
name: ward-android-release
description: >-
  Use when building, testing, signing, or publishing a GitHub release APK for
  Ward Android (`Smiley-McSmiles/Ward-Android`).
---

# Ward Android Release Workflow

1. **Determine next version**: Check `git tag -l --sort=-v:refname | head -n 10` and `gh release list --repo Smiley-McSmiles/Ward-Android --limit 5`. Bump `versionCode` and `versionName` in `app/build.gradle.kts` and add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
2. **Rebuild Matrix JNI libraries (whenever `Ward-Rust/crates/ward-matrix` or `ward-matrix-jni` changed)**:
   ```sh
   cd /home/woosah/Projects/Ward-Rust/crates/ward-matrix-jni
   cargo test
   ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/27.2.12479018 \
     cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
     -o /home/woosah/Projects/ward-android/app/src/main/jniLibs build --release
   ```
   Verify JNI exports with `nm -D /home/woosah/Projects/ward-android/app/src/main/jniLibs/arm64-v8a/libward_matrix_jni.so | grep -c Java_org_ward_android_matrix_MatrixBridge_`.
3. **Test & build release APK** (Gradle 8.9 requires JDK 17 or 21, not system Java 25):
   ```sh
   ANDROID_HOME=$HOME/Android/Sdk JAVA_HOME=$HOME/.local/jdk-17 ./gradlew :app:testDebugUnitTest :app:assembleRelease
   ```
4. **Sign & verify with the keystore on file** (`/home/woosah/keystores/android-release.txt`):
   ```sh
   . /home/woosah/keystores/android-release.txt
   /home/woosah/Android/Sdk/build-tools/35.0.0/apksigner sign \
     --ks "$keystore" --ks-key-alias "$alias" \
     --ks-pass "pass:$storepass" --key-pass "pass:$keypass" \
     --out /tmp/ward-android-v<version>.apk \
     app/build/outputs/apk/release/app-release-unsigned.apk
   /home/woosah/Android/Sdk/build-tools/35.0.0/apksigner verify --print-certs /tmp/ward-android-v<version>.apk
   ```
   Confirm `Signer #1 certificate SHA-256 digest` is `515db23a1f68ff7bdfe11d5590929e77f3d9619e9d8e35a47b6699fedfac8c26`.
5. **Commit, tag, and publish**:
   - Commit, tag `v<version>`, push `origin main v<version>`, and attach `/tmp/ward-android-v<version>.apk` to `Smiley-McSmiles/Ward-Android`.
