# In-app updates

Trinity updates itself without a store and without a server of its own.

## Where updates come from

1. **GitHub Releases** of `desquerteur/trinity` (public API, no account, no identifiers sent).
   Every release carries three assets, written by `scripts/release.py`:
   - `trinity-<version>.apk`: the signed APK
   - `trinity-<version>.apk.sha256`: its checksum
   - `update.json`: `{versionCode, versionName, apk, sha256, size, minSdk}`. Only releases that have
     this manifest are offered.
2. **Other phones of the same Trinity system.** Every node advertises its build (`appVersionCode`,
   `appVersionName`, `apkSha256`, `apkSize` in `DeviceStatus`) with its heartbeat, and serves its own
   installed APK at `http://<ip>:47800/update/apk`. When a peer runs a newer build, the others show
   "Update available – from <phone> (home network)" and pull the APK from that phone. So only one
   phone needs to download from the internet. At equal versions the LAN copy is preferred.

Channel (Settings → Updates): *test builds* (pre-releases, default while Trinity is 0.x) or
*stable only*. Checks run 15 s after start and every 6 h, plus *Check for updates*. Peer offers
are re-evaluated every 10 s from the cluster view.

## Verification before installing

`UpdateManager.verify()` refuses the file unless all of these hold:

- size and SHA-256 match the manifest (or the peer's advertised hash)
- it's a valid APK for `io.github.desquerteur.trinity` with a higher `versionCode`
- its signing certificate equals the installed app's certificate

Android checks the signature again on install. A tampered LAN copy can't be installed.

## Installation

Through `PackageInstaller` (session API). On first use Android asks the user to allow "install unknown
apps" for Trinity, and the app opens that screen itself. Android then shows its update dialog, and the user
confirms with one tap. Trinity never installs anything without that tap.

## After the update

Android stops the old process. `PackageReplacedReceiver` (`MY_PACKAGE_REPLACED`) starts the
foreground service again. All settings are persisted in DataStore: system key, membership, roles,
portable mode and appearance. The node therefore rejoins its system and portable mode continues
right away. If Android doesn't allow the microphone foreground type from the background, the node
runs without wake-word listening until Trinity is opened once.

## Releasing (maintainers)

See [BUILD.md §4](BUILD.md#4-publishing-a-release). Always raise `versionCode`.

## Tested

- Unit tests: `UpdatePolicyTest` (release selection, channel, version ordering, peer selection,
  GitHub JSON parsing).
- Emulator (AVD `release-test`, Android 14), 5 Dec 2026:
  - 0.1.1-rc1 (versionCode 2) found v0.1.1 on GitHub 15 s after start. The banner showed
    "Update available: Trinity 0.1.1 · 56 MB · from GitHub". *Install update* opened the "install
    unknown apps" screen. After allowing it, the app downloaded and verified the APK (SHA-256 and
    signing certificate) and opened Android's "Do you want to update this app?" dialog. After
    *Update*, 0.1.1 (versionCode 3) was installed (`INSTALL_SUCCEEDED`).
  - Onboarded node, package replaced: `PackageReplacedReceiver` started the service again.
    Android 14 refused the microphone FGS type from the background, the fallback (specialUse)
    kicked in, and the cluster server, mDNS advertising, STT and the wake word came back with the
    persisted system (same system id, coordinator).
- Not yet tested: LAN transfer between two real phones (needs two devices; the selection logic is
  unit-tested and the `/update/apk` route is plain file serving).
