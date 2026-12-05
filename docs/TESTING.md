# Testing

## Install

1. Uninstall the old ZApp / Unity Loader build if its signature
   differs (the release APK is signed with the new release keystore).
2. Install the release APK from CI artifacts.
3. Open ZApp, open the drawer, tap **Loader**.

## Loader checks

1. First open may scan for a few seconds; the grid then shows
   installed Unity games as real APK icons, 5 per row, inside the
   border frame. Reopening Loader renders instantly from cache.
2. Bottom bar (outside the border): **Import Library** imports a mod
   `.so` (try the CI-built `libhellomod.so`); the dropdown selects
   the active library, or "No library".
3. Tap a game box to launch it directly. Subway Surfers is the
   proven case: it should reach the main menu with the ImGui overlay,
   and Hello Mod should appear when selected as the library.
4. Other Unity games are best-effort. If one fails, capture the full
   log; `stage=` log lines name the hosting stage that died last
   (game-environment, game-provider, game-application, classloader,
   asset-pack-proxy, player-activity, ...). Switching games restarts
   the app process first, by design.
5. Do not test competitive online / anti-cheat games in the loader.

## Regression checks

- Dashboard, Hex Editor, Il2Cpp Dumper, and Settings sections still
  open from the drawer.
- Il2Cpp Dumper runs (the CI-built `libTools.so` is packaged).
