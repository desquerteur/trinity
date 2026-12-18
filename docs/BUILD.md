# Building Trinity

Requirements: JDK 17+ (tested with Temurin 21), Android SDK (platform 36), NDK `29.0.14206865`,
CMake `3.31.6` (both via `sdkmanager`), Git, Bash (Git Bash on Windows).

```bash
sdkmanager "ndk;29.0.14206865" "cmake;3.31.6" "platforms;android-36"
```

## 1. Prebuilt dependencies

```bash
bash scripts/fetch-deps.sh   # sherpa-onnx AAR (52 MB, SHA-256 checked) -> app/libs/
```

## 2. Native runtimes (llama.cpp, whisper.cpp)

```bash
ANDROID_HOME=~/Android/Sdk bash native/build-android.sh
```

* Fetches llama.cpp and whisper.cpp at the commits in `native/UPSTREAM.lock` into `native/src/`.
* Applies `native/patches/llama.cpp/*.patch`.
* Builds `llama-server`, `ggml-rpc-server` and `whisper-server` for arm64 in three CPU variants
  (`v8`, `v82` = dotprod+fp16, `v86` = +i8mm) and copies them, stripped, to
  `app/src/main/jniLibs/arm64-v8a/lib{llamaserver,rpcserver,whisperserver}_<variant>.so`.
* `ONLY=whisper` or `ONLY=llama` limits the build; `JOBS=n` sets parallelism.
* Takes 20-40 minutes on 8 cores. The `.so` files are build outputs and are not committed.

## 3. APK

```bash
./gradlew :app:testDebugUnitTest      # unit tests (roles, arbitration, election, routing, crypto, pairing)
./gradlew :app:assembleDebug          # debug APK
```

Release (signed):

```bash
export TRINITY_KEYSTORE=/path/to/trinity-release.jks
export TRINITY_KEYSTORE_PASSWORD=...  # key alias "trinity", same password
./gradlew :app:assembleRelease
# -> app/build/outputs/apk/release/trinity-<version>-release.apk
```

Without `TRINITY_KEYSTORE` the release build is signed with the debug key.
The official release key of desquerteur/trinity lives on the maintainer's build PC (lexivers);
its password is in the team's secrets catalog (`sec_trinity-keystore-password`). Updates must be
signed with the same key, otherwise Android refuses to install them over an existing installation.

## 4. Publishing a release

**Build, publish, then test immediately**, including for patch releases.

1. Raise `trinityVersionCode` and update `trinityVersionName` in
   `app/build.gradle.kts`. Build the signed APK locally. Verify its signing
   certificate, version and checksum. Confirm that remote `main` points
   to the source revision to be tagged. Record the last known good release.
2. Publish the signed APK without waiting for the JVM or Android suites.
   Supply `GH_TOKEN` from the secrets catalog (repository contents write
   permission). With the matching version name and code set in the shell:

   ```bash
   python scripts/release.py "release/trinity-$version.apk" "$version" "$code" "docs/release-notes/$version.md"
   ```

   The default is a prerelease; use `--stable` only for a stable release.
   Verify the published APK digest and size against the local artifact and
   the tag's `update.json`.
3. Immediately run `./gradlew :app:testReleaseUnitTest` on that revision,
   verify fresh release XML reports and run the relevant Android regression
   checks. For Piper playback changes, exercise AudioTrack at the affected
   rates, including after restart. Record the device, build and scope.
   A helper test is not a full APK test.
4. **On failure, immediately withdraw the failed release from the GitHub
   updater feed** by marking the release as a draft. Verify that the last
   good eligible release is selected from the public feed and notify the
   project manager. Do not wait for a fix to restore the previous offer.

Changing the GitHub “latest” label alone does not affect Trinity's version
ordering. Withdrawal does not downgrade installed apps or disable
[LAN offers](UPDATES.md#where-updates-come-from) from newer peers.
