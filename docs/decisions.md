# Decisions

## Loader inside ZApp (2026-12-05)

ZApp is the main app; the previously standalone universal Unity
Loader became a drawer section ("Loader") inside ZApp instead of the
other way around. The proven hosting engine was ported from the
private subway-loader project (HEAD 9a226b7) into
`com.zapp.app.loader`, with JNI symbols renamed to match. Mechanisms
kept exactly as device-proven: asset-pack proxy (any pack name,
install-time `APK_ASSETS` with null paths, 15 s delayed completion),
`getPackageCodePath()` override, child-first GMS/Firebase class
loading with parent-first Play Core/Tasks, `RTLD_GLOBAL` symbol
promotion for mods, ImGui overlay, Cipher API, Canvas-style mod
contract. The application class does not override `getPackageName()`
(framework startup reads manifest meta-data by package name; only the
player activity reports the game package).

UI follows the approved mockup: border frame below the floating menu
button, 5% side margins, 15% bottom area outside the border for the
library import button + dropdown, 5-column grid of real APK icons,
tap a game box to launch (no launch button). Detection results are
cached to a local JSON file for instant rendering, then rescanned in
parallel in the background; a decisive native-library check skips
opening APK zips.

## Release signing and repository

A new release keystore was generated before the first release build.
The keystore file and passwords are stored outside the repository
(local restricted directory + GitHub Actions secrets) and are never
committed. The repository is public at the user's request; it
contains no keystore, no passwords, and no game APKs/fixtures.
ApplicationId stays `com.zapp.app`; users uninstall the old build and
install the release-signed APK for a consistent signature.

## Language

All code, comments, strings, log messages, and docs in this
repository are English. Indonesian strings inherited from the loader
project were translated; a grep sweep verifies this.

## Build choices

- minSdk raised 24 → 26 (loader hosting requirement), targetSdk 34
  (hosted Unity behavior is proven there), compileSdk 35.
- Release minification disabled: the loader reflects into game
  classes and JNI names must stay stable.
- CI builds the Rust dumper JNI library (`libTools.so`, aarch64,
  API 26 linker) and copies it into `jniLibs/arm64-v8a` before the
  Gradle build, following the dumper workspace's own workflow pattern.
- The dead AntiSplit-M submodule reference and nested dumper CI were
  removed; the root CI is the single workflow.

## License situation

The Rust workspace declares MIT in `Cargo.toml` with no standalone
LICENSE file in the source provided. The Kotlin side arrived with no
license statement; none is invented here. See README "License notes".
