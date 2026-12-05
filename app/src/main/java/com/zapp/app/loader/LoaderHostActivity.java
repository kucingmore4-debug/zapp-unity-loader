package com.zapp.app.loader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.util.Log;
import android.widget.Toast;

import com.zapp.app.R;

import java.io.File;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.zapp.app.loader.elfmod.ElfRefcountLoader;

public class LoaderHostActivity extends Activity {
    private static final String TAG = "LoaderHostActivity";

    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("loader_configs", Context.MODE_PRIVATE);
        boolean pendingAutoLaunch = prefs.getBoolean("pending_auto_launch", false);
        if (pendingAutoLaunch) {
            prefs.edit().remove("pending_auto_launch").apply();
        }
        if (!GameRuntime.isCurrentLaunch(getIntent()) && !pendingAutoLaunch) {
            GameRuntime.returnToManager(this);
            return;
        }
        // Unity native code initializes once per process. Hosting a
        // second, different game in the same process crashes inside
        // libunity, so restart the process and auto-launch the newly
        // selected game there.
        String selected = prefs.getString("selected_game_package",
                prefs.getString("subway_package_name", "com.kiloo.subwaysurf"));
        String initialized = GameRuntime.initializedPackage();
        if (initialized != null && !initialized.equals(selected)) {
            Log.i(TAG, "stage=process-restart switching game " + initialized
                    + " -> " + selected);
            prefs.edit().putBoolean("pending_auto_launch", true).apply();
            Intent restart = new Intent(this, LoaderHostActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            android.app.PendingIntent pending = android.app.PendingIntent.getActivity(
                    this, 0, restart,
                    android.app.PendingIntent.FLAG_CANCEL_CURRENT
                            | android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.AlarmManager alarms = (android.app.AlarmManager)
                    getSystemService(Context.ALARM_SERVICE);
            if (alarms != null) {
                alarms.set(android.app.AlarmManager.RTC,
                        System.currentTimeMillis() + 150, pending);
            }
            finish();
            Runtime.getRuntime().exit(0);
            return;
        }
        try {
            final java.util.List<String>[] failures = new java.util.List[1];
            GameRuntime.initialize(() -> failures[0] = initializeGame());
            if (failures[0] == null || failures[0].isEmpty()) {
                launchGame();
            } else {
                String msg = String.join("\n", failures[0]);
                new AlertDialog.Builder(this)
                        .setTitle(R.string.mods_failed_title)
                        .setMessage(msg)
                        .setPositiveButton("Continue", (d, w) -> launchGame())
                        .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                        .setNeutralButton("Copy", (d, w) -> copyToClipboard(msg))
                        .setCancelable(false)
                        .show();
            }
        } catch (PackageManager.NameNotFoundException e) {
            String pkg = LoaderApplication.gamePackage;
            toast(getString(R.string.game_not_installed, pkg != null ? pkg : "?"));
            finish();
        } catch (Throwable e) {
            Log.e(TAG, "initializeGame failed", e);
            String trace = "Game: " + LoaderApplication.gamePackage
                    + "\nStage: initializeGame\n"
                    + android.util.Log.getStackTraceString(e);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.loader_failed_title)
                    .setMessage(trace)
                    .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                    .setNeutralButton("Copy", (d, w) -> copyToClipboard(trace))
                    .setCancelable(false)
                    .show();
        }
    }

    private void launchGame() {
        startActivity(new Intent(this, UnityPlayerActivity.class));
        finish();
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Unity Loader error", text));
    }

    private java.util.List<String> initializeGame() throws Exception {
        prefs = getSharedPreferences("loader_configs", Context.MODE_PRIVATE);
        String gamePackage = prefs.getString("selected_game_package",
                prefs.getString("subway_package_name", "com.kiloo.subwaysurf"));
        LoaderApplication.gamePackage = gamePackage;

        PackageManager pm = getPackageManager();
        Log.i(TAG, "stage=initialize start game=" + gamePackage);
        PackageInfo info = queryGameInfo(pm, gamePackage);
        // Pre-launch identity check: cross-package data was observed
        // on device (another game's APK/splits/native libs returned
        // under the selected package). Re-query once on mismatch,
        // then abort instead of hosting the wrong game.
        String identityError = identityError(pm, gamePackage, info);
        if (identityError != null) {
            Log.w(TAG, "stage=identity-check mismatch, re-querying: "
                    + identityError);
            info = queryGameInfo(pm, gamePackage);
            identityError = identityError(pm, gamePackage, info);
        }
        if (identityError != null) {
            throw new IOException("Game data mismatch for " + gamePackage
                    + ": " + identityError
                    + ". Refusing to host the wrong game; reopen the"
                    + " Loader list and try again.");
        }
        Log.i(TAG, "stage=identity-check ok game=" + gamePackage
                + " sourceDir=" + info.applicationInfo.sourceDir
                + " splits=" + java.util.Arrays.toString(
                        info.applicationInfo.splitSourceDirs)
                + " nativeLibraryDir="
                + info.applicationInfo.nativeLibraryDir);
        LoaderApplication.gamePackage = info.packageName;
        CharSequence label = pm.getApplicationLabel(info.applicationInfo);
        LoaderApplication.gameLabel = label != null ? label.toString() : info.packageName;
        LoaderApplication.gameOrientation = detectOrientation(pm, info);
        LoaderApplication.loaderRes = getResources();
        LoaderApplication.gameVersionName = info.versionName;
        LoaderApplication.gameVersionCode = info.versionCode;
        Log.i(TAG, "Game " + LoaderApplication.gameLabel + " "
                + info.packageName + " " + info.versionName
                + " (" + info.versionCode + ") orientation="
                + LoaderApplication.gameOrientation);
        logMissingPermissions(pm, info);
        logStorageDiagnostics();
        // Fix 5: seed Play Core's singleton with a proxy that resolves the
        // Unity packs to the game base APK, before UnityPlayer is created.
        // Only for games with asset-pack evidence: a non-config split
        // (Subway's gpdeku pack). Games without Play Asset Delivery
        // splits keep the real Play Core, whose quick error lets Unity
        // fall back to APK assets; the proxy's delayed completion can
        // stall or break those games instead.
        if (hasAssetPackEvidence(info.applicationInfo)) {
            Log.i(TAG, "stage=asset-pack-proxy install (asset-pack split present)");
            AssetPackProxy.install(info.applicationInfo.sourceDir);
        } else {
            Log.i(TAG, "stage=asset-pack-proxy skipped (no asset-pack split)");
        }
        // Fix 4 probes (split/zip/guid/parcel checks). The dead PlayCore
        // prime that threw SecurityException is gone.
        AssetPackProbe.probe(this, info);

        String libPath = resolveLibPath(info.applicationInfo);
        String elfLibPath = resolveElfLibPath(info.applicationInfo, libPath);
        LoaderApplication.gameLibPath = elfLibPath;
        LoaderApplication.gameApkPath = info.applicationInfo.sourceDir;
        Log.i(TAG, "libPath=" + libPath + " elfLibPath=" + elfLibPath);

        File modsDir = new File(getFilesDir(), "mods");
        File configDir = new File(getFilesDir(), "config");
        if (!configDir.isDirectory() && !configDir.mkdirs()) {
            throw new IOException("Failed to create config directory");
        }

        Log.i(TAG, "stage=classloader start");
        initGameClassLoader(info.applicationInfo, elfLibPath);
        Log.i(TAG, "stage=classloader done");

        GameEnvironment.install(this, info, LoaderApplication.gameClassLoader);

        Log.i(TAG, "stage=native-loader loadLibrary");
        System.loadLibrary("loader");
        Log.i(TAG, "stage=native-loader loaded, settle start");

        settle(
                info.versionCode,
                configDir.getAbsolutePath(),
                LoaderApplication.gameRes.getAssets(),
                info.applicationInfo.sourceDir,
                prefs.getBoolean("hide_loader_menu", false)
        );

        Log.i(TAG, "stage=settle done, mods start");
        ElfRefcountLoader modLoader = new ElfRefcountLoader(elfLibPath, modsDir);
        modLoader.load();
        completeModInitialization();
        GameRuntime.markInitialized(info.packageName);
        Log.i(TAG, "stage=initialize done game=" + info.packageName);
        return modLoader.getLoadFailures();
    }


    private PackageInfo queryGameInfo(PackageManager pm, String gamePackage)
            throws PackageManager.NameNotFoundException {
        return pm.getPackageInfo(gamePackage,
                PackageManager.GET_SHARED_LIBRARY_FILES
                        | PackageManager.GET_ACTIVITIES
                        | PackageManager.GET_PERMISSIONS
                        | PackageManager.GET_PROVIDERS
                        | PackageManager.GET_META_DATA);
    }

    // Null when every identity signal agrees on gamePackage: the
    // PackageInfo fields, the install-path segments, and the package
    // declared in each APK's own manifest (base + splits).
    private String identityError(PackageManager pm, String gamePackage,
                                 PackageInfo info) {
        if (info == null || !gamePackage.equals(info.packageName)) {
            return "PackageInfo package is "
                    + (info != null ? info.packageName : null);
        }
        ApplicationInfo app = info.applicationInfo;
        if (app == null || !gamePackage.equals(app.packageName)) {
            return "ApplicationInfo package is "
                    + (app != null ? app.packageName : null);
        }
        java.util.List<String> apks = new java.util.ArrayList<>();
        apks.add(app.sourceDir);
        if (app.splitSourceDirs != null) {
            apks.addAll(java.util.Arrays.asList(app.splitSourceDirs));
        }
        for (String apk : apks) {
            if (!UnityGameDetector.pathBelongsToPackage(apk, gamePackage)) {
                return "APK path belongs to another package: " + apk;
            }
            PackageInfo archive = pm.getPackageArchiveInfo(apk, 0);
            if (archive == null || !gamePackage.equals(archive.packageName)) {
                return "APK manifest package is "
                        + (archive != null ? archive.packageName : null)
                        + " for " + apk;
            }
        }
        if (app.nativeLibraryDir != null
                && !UnityGameDetector.pathBelongsToPackage(
                        app.nativeLibraryDir, gamePackage)) {
            return "nativeLibraryDir belongs to another package: "
                    + app.nativeLibraryDir;
        }
        return null;
    }

    // Asset-pack splits are named after the pack (UnityDataAssetPack,
    // StreamingAssetsAssetPack, Subway's gpdeku); config splits are
    // density/ABI/language and do not count.
    private boolean hasAssetPackEvidence(ApplicationInfo appInfo) {
        if (appInfo.splitNames != null) {
            for (String split : appInfo.splitNames) {
                if (split != null && !split.startsWith("config.")) {
                    Log.i(TAG, "asset-pack evidence split=" + split);
                    return true;
                }
            }
        }
        return false;
    }

    private int detectOrientation(PackageManager pm, PackageInfo info) {
        if (info.activities == null) {
            return android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        }
        Intent launch = pm.getLaunchIntentForPackage(info.packageName);
        String launcher = launch != null && launch.getComponent() != null
                ? launch.getComponent().getClassName() : null;
        android.content.pm.ActivityInfo fallback = null;
        for (android.content.pm.ActivityInfo activity : info.activities) {
            if (activity.name.equals(launcher)) return activity.screenOrientation;
            if (activity.name.toLowerCase().contains("unity") && fallback == null) {
                fallback = activity;
            }
        }
        return fallback != null ? fallback.screenOrientation
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    }

    private void logMissingPermissions(PackageManager pm, PackageInfo game) {
        try {
            PackageInfo loader = pm.getPackageInfo(getPackageName(),
                    PackageManager.GET_PERMISSIONS);
            java.util.Set<String> have = new java.util.HashSet<>();
            if (loader.requestedPermissions != null) {
                have.addAll(java.util.Arrays.asList(loader.requestedPermissions));
            }
            if (game.requestedPermissions != null) {
                for (String permission : game.requestedPermissions) {
                    if (!have.contains(permission)) {
                        Log.w(TAG, "Permission outside loader manifest, game may "
                                + "degrade: " + permission);
                    }
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "permission check failed: " + e);
        }
    }

    // Free space + writability for every dir Unity/the game may use. The
    // game-owned paths are only probed (exists/canWrite), never written:
    // this UID cannot write them, and the log proves whether a storage
    // failure is a full disk or a permission wall.
    private void logStorageDiagnostics() {
        logDirStorage("filesDir", getFilesDir());
        logDirStorage("cacheDir", getCacheDir());
        logDirStorage("externalFilesDir", getExternalFilesDir(null));
        logDirStorage("externalCacheDir", getExternalCacheDir());
        logDirStorage("obbDir", getObbDir());
        File il2cppDir = new File(getFilesDir(), "il2cpp");
        Log.i(TAG, "Storage il2cpp dir " + il2cppDir + " mkdirs=" + (il2cppDir.mkdirs() || il2cppDir.isDirectory()));
        String gamePackage = LoaderApplication.gamePackage;
        logDirStorage("gameDataDir", new File("/data/data/" + gamePackage));
        File extRoot = Environment.getExternalStorageDirectory();
        logDirStorage("gameExternalFilesDir", new File(extRoot, "Android/data/" + gamePackage + "/files"));
        logDirStorage("gameObbDir", new File(extRoot, "Android/obb/" + gamePackage));
    }

    private void logDirStorage(String label, File dir) {
        if (dir == null) {
            Log.i(TAG, "Storage " + label + ": null");
            return;
        }
        try {
            StatFs sf = new StatFs(dir.getAbsolutePath());
            Log.i(TAG, "Storage " + label + " " + dir + " exists=" + dir.exists()
                    + " canWrite=" + dir.canWrite()
                    + " free=" + (sf.getAvailableBytes() / 1048576) + "MB"
                    + " total=" + (sf.getTotalBytes() / 1048576) + "MB");
        } catch (Throwable e) {
            Log.i(TAG, "Storage " + label + " " + dir + " exists=" + dir.exists()
                    + " canWrite=" + dir.canWrite() + " stat failed: " + e);
        }
    }

    private void initGameClassLoader(ApplicationInfo gameInfo, String libPath)
            throws Exception {
        dalvik.system.DexClassLoader gameLoader =
                LoaderApplication.newGameClassLoader(this, gameInfo, libPath);
        LoaderApplication.gameClassLoader = gameLoader;
        Class<?> playerClass = gameLoader.loadClass("com.unity3d.player.UnityPlayer");
        try {
            gameLoader.loadClass("com.unity3d.player.NativeLoader");
        } catch (ClassNotFoundException e) {
            Log.w(TAG, "NativeLoader absent in this Unity version, continuing");
        }
        Log.i(TAG, "Game classes ready: " + playerClass.getName());
    }

    private String resolveLibPath(ApplicationInfo appInfo) throws IOException {
        File libDir = new File(appInfo.nativeLibraryDir);
        if (libDir.exists()) {
            File[] files = libDir.listFiles();
            if (files != null && files.length > 0) {
                Log.i(TAG, "Using nativeLibraryDir: " + appInfo.nativeLibraryDir);
                return appInfo.nativeLibraryDir;
            }
        }
        String apkDirectPath = tryGetApkDirectPath(appInfo);
        if (apkDirectPath != null) return apkDirectPath;
        Log.w(TAG, "Libs are compressed, falling back to extraction");
        return extractLibrariesFromApk(appInfo);
    }

    private String tryGetApkDirectPath(ApplicationInfo appInfo) {
        java.util.List<String> apks = new java.util.ArrayList<>();
        if (appInfo.splitSourceDirs != null) {
            apks.addAll(java.util.Arrays.asList(appInfo.splitSourceDirs));
        }
        apks.add(appInfo.sourceDir);
        for (String apk : apks) {
            if (areLibsStoredUncompressed(apk)) return apk + "!/lib/arm64-v8a";
        }
        return null;
    }

    private boolean areLibsStoredUncompressed(String apkPath) {
        try (ZipFile zipFile = new ZipFile(apkPath)) {
            java.util.Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.getName().startsWith("lib/arm64-v8a/")
                        && entry.getName().endsWith(".so")) {
                    return entry.getMethod() == ZipEntry.STORED;
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "areLibsStoredUncompressed failed: " + e.getMessage());
        }
        return false;
    }

    
    private File extractedLibDir() throws IOException {
        String pkg = LoaderApplication.gamePackage != null
                ? LoaderApplication.gamePackage : "unknown";
        File dir = new File(new File(getFilesDir(), "extracted_libs"),
                pkg.replaceAll("[^A-Za-z0-9._-]", "_"));
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Failed to create extraction directory");
        }
        return dir;
    }

    private String resolveElfLibPath(ApplicationInfo appInfo, String mainLibPath)
            throws IOException {
        if (!mainLibPath.contains("!/lib")) return mainLibPath;
        File extractDir = extractedLibDir();
        String key = LoaderApplication.gamePackage + ":"
                + LoaderApplication.gameVersionCode;
        File marker = new File(extractDir, "libunity.so");
        if (marker.exists() && key.equals(prefs.getString("extracted_game", ""))) {
            return extractDir.getAbsolutePath();
        }
        extractAllArm64Libs(appInfo, extractDir);
        prefs.edit().putString("extracted_game", key).apply();
        return extractDir.getAbsolutePath();
    }

    private String extractLibrariesFromApk(ApplicationInfo appInfo) throws IOException {
        File extractDir = extractedLibDir();
        extractAllArm64Libs(appInfo, extractDir);
        return extractDir.getAbsolutePath();
    }

    // Merge arm64 libraries from base + every split: Unity, il2cpp and
    // game-specific libraries may live in different APK files.
    private void extractAllArm64Libs(ApplicationInfo appInfo, File extractDir)
            throws IOException {
        java.util.List<String> apks = new java.util.ArrayList<>();
        apks.add(appInfo.sourceDir);
        if (appInfo.splitSourceDirs != null) {
            apks.addAll(java.util.Arrays.asList(appInfo.splitSourceDirs));
        }
        boolean foundUnity = false;
        for (String apkPath : apks) {
            try (ZipFile zipFile = new ZipFile(apkPath)) {
                java.util.Enumeration<? extends ZipEntry> entries = zipFile.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!name.startsWith("lib/arm64-v8a/")
                            || !name.endsWith(".so")) continue;
                    String fileName = name.substring(name.lastIndexOf('/') + 1);
                    if ("libunity.so".equals(fileName)) foundUnity = true;
                    File dest = new File(extractDir, fileName);
                    try (java.io.InputStream in = zipFile.getInputStream(entry);
                         java.io.FileOutputStream out =
                                 new java.io.FileOutputStream(dest)) {
                        byte[] buf = new byte[8192];
                        int read;
                        while ((read = in.read(buf)) != -1) out.write(buf, 0, read);
                    }
                    dest.setExecutable(true);
                    dest.setReadable(true);
                }
            } catch (IOException e) {
                Log.w(TAG, "cannot extract libs from " + apkPath + ": " + e);
            }
        }
        if (!foundUnity) {
            throw new IOException("lib/arm64-v8a/libunity.so not found for "
                    + LoaderApplication.gamePackage);
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    public static native void settle(
            int gameVersionCode,
            String configDir,
            android.content.res.AssetManager gameAssets,
            String gameApkPath,
            boolean hideLoaderMenu);

    private static native void completeModInitialization();

    public static native void lateInitUserLibs();
}
