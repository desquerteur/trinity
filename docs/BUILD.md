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

GitHub Actions are not used (billing). Releases are built locally on lexivers and published with`nscripts/release.py, which also uploads the `update.json` manifest the in-app updater reads:`n`n```bash`nexport GH_TOKEN=...            # token with contents:write on desquerteur/trinity`npython scripts/release.py release/trinity-0.1.1.apk 0.1.1 3 docs/release-notes/0.1.1.md`n# add --stable for a non-prerelease`n```n`nRaise `trinityVersionCode` in app/build.gradle.kts for every release (or pass`n`-PtrinityVersionName=... -PtrinityVersionCode=...`); the updater compares version codes.`n