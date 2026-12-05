# ZApp

Android app (Kotlin + Java + C++ + Rust) for Unity game analysis and
mod loading. Dark navy / violet-magenta "Vice Neon" design.

## Sections

Drawer sections:

- **Dashboard** — recent activity and shortcuts.
- **Hex Editor** — open and edit binary files on device.
- **Il2Cpp Dumper** — Rust dumper engine (`il2cpp/` workspace, JNI
  `libTools.so`) that turns `libil2cpp.so` + `global-metadata.dat`
  into `dump.cs` and related outputs.
- **Loader** — universal Unity game loader. Detects installed Unity
  games from APK evidence, shows them as a 5-column icon grid inside a
  border frame, and launches a game by tapping its box. The bottom bar
  imports mod libraries (`.so`) and selects the active one from a
  dropdown. The game runs hosted in-process (no root, no injection
  into another app's process) with an ImGui overlay and a Cipher
  scan/patch/hook API for mods.
- **Settings** — app settings.

## Loader design

- Detection is evidence-based (arm64 `libunity.so`, `libil2cpp.so` /
  `libmain.so`, `unity_app_guid`, `boot.config` in base + split APKs),
  cached locally so the list renders instantly, then rescanned in the
  background in parallel with a cheap native-library pre-filter.
- Hosting mechanisms proven on device with Subway Surfers: Play Core
  asset-pack proxy for games with asset-pack splits (any pack name,
  install-time location, delayed completion), `getPackageCodePath()`
  returning the game APK, the game's Application subclass and
  ContentProviders instantiated before UnityPlayer, child-first game
  class loading with parent-first framework/Play Core asset
  packs/GMS Tasks, mod
  symbol resolution via `RTLD_GLOBAL` promotion + `DT_NEEDED`.
- Mod contract (Canvas-style): a mod `.so` embeds `.config` JSON
  metadata, exports `Start()` returning a `Draw(bool*)` function, and
  optionally `InitLate()` after il2cpp is ready. See
  `docs/example-mod/` for the Hello Mod example, built by CI.

## Limits (honest)

- Unity games only, arm64-v8a only. Unreal/custom engines unsupported.
- Offline games work best. Google login, Firebase, ads, and Play
  Games do not work under the loader: they verify the package name
  and signing certificate, which are ZApp's, not the game's.
- Online / anti-cheat / Play Integrity games may refuse to run or ban
  accounts. Do not use the loader for competitive online games.
- Android permissions are fixed at install time and cannot be added
  per game; a game needing one outside the manifest set degrades.
- Only Subway Surfers is device-proven so far; other Unity games are
  best-effort until tested on a device.

## Build

CI (`.github/workflows/ci.yml`) builds everything: the Rust dumper
JNI library, the native loader library, the signed release APK, and
the example mod. Release signing secrets live in GitHub Actions
secrets; the keystore is never committed.

Local release build: create a git-ignored `keystore.properties` in the
project root with `storeFile`, `storePassword`, `keyAlias`,
`keyPassword`, build `libTools.so` into
`app/src/main/jniLibs/arm64-v8a/` (see `il2cpp/README.md`), then run
`./gradlew :app:assembleRelease`.

## License notes

The Rust workspace in `il2cpp/` declares MIT in its `Cargo.toml`
(there is no standalone LICENSE file in the source this project was
built from). The Kotlin app side arrived without a license statement;
no license is claimed for it here. Keep existing attribution.
