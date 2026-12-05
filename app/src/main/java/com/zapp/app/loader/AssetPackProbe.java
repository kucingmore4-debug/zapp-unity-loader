package com.zapp.app.loader;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.InputStream;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

// Play Asset Delivery diagnostics (Fix 4). Never throws: every step is
// logged and failures fall back to the previous behaviour.
public final class AssetPackProbe {
    private static final String TAG = "AssetPackProbe";
    private static final String GUID = "assets/bin/Data/unity_app_guid";
    private static final String METADATA = "assets/bin/Data/Managed/Metadata/global-metadata.dat";

    // Set by probeGameObbDir(); UnityPlayerActivity.getObbDir() returns
    // the game obb dir only when a main.*.obb is actually present there.
    public static volatile boolean gameObbHasMain = false;

    private AssetPackProbe() {}

    public static void probe(Activity activity, PackageInfo gameInfo) throws Exception {
        ApplicationInfo appInfo = gameInfo.applicationInfo;
        logSplits(appInfo);
        probeSplitZipEntries(appInfo);
        probeSystemGameAssets(activity, gameInfo.packageName);
        buildSplitEnrichedGameResources(activity, gameInfo);
        checkParcelCopySplits(activity, gameInfo);
        probeGameObbDir(gameInfo.packageName);
    }

    private static void logSplits(ApplicationInfo appInfo) {
        Log.i(TAG, "splitNames=" + Arrays.toString(appInfo.splitNames));
        logSplitPaths("splitSourceDirs", appInfo.splitSourceDirs);
        logSplitPaths("splitPublicSourceDirs", appInfo.splitPublicSourceDirs);
        Log.i(TAG, "sourceDir=" + appInfo.sourceDir + " publicSourceDir=" + appInfo.publicSourceDir);
    }

    private static void logSplitPaths(String label, String[] paths) {
        if (paths == null) {
            Log.i(TAG, label + "=null");
            return;
        }
        for (String path : paths) {
            File f = new File(path);
            Log.i(TAG, label + " " + path + " exists=" + f.exists()
                    + " canRead=" + f.canRead() + " len=" + f.length());
        }
    }

    // Which APK file actually contains the Unity data? Only a ZipFile probe
    // answers it; the base APK alone does not prove the packs are splits.
    private static void probeSplitZipEntries(ApplicationInfo appInfo) {
        probeZipEntries("base", appInfo.sourceDir);
        if (appInfo.splitSourceDirs != null) {
            for (String split : appInfo.splitSourceDirs) probeZipEntries("split", split);
        }
    }

    private static void probeZipEntries(String kind, String apkPath) {
        try (ZipFile zip = new ZipFile(apkPath)) {
            ZipEntry guid = zip.getEntry(GUID);
            ZipEntry meta = zip.getEntry(METADATA);
            Log.i(TAG, "zip " + kind + " " + apkPath + " guid="
                    + (guid == null ? "absent" : "present size=" + guid.getSize())
                    + " metadata=" + (meta == null ? "absent" : "present size=" + meta.getSize()));
        } catch (Throwable e) {
            Log.i(TAG, "zip " + kind + " " + apkPath + " unreadable: " + e);
        }
    }

    // Does the system's Resources for the game see the guid? That is the
    // AssetManager Unity's native code reads through (JNI getAssets).
    private static void probeSystemGameAssets(Activity activity, String gamePackage) {
        try {
            Resources res = activity.getPackageManager().getResourcesForApplication(gamePackage);
            Log.i(TAG, "system gameRes guid: " + readGuid(res.getAssets()));
        } catch (Throwable e) {
            Log.i(TAG, "system gameRes failed: " + e);
        }
    }

    private static String readGuid(AssetManager assets) {
        try (InputStream in = assets.open("bin/Data/unity_app_guid")) {
            byte[] buf = new byte[64];
            int n = in.read(buf);
            return n > 0 ? "present bytes=" + n + " head=" + new String(buf, 0, n) : "empty";
        } catch (Throwable e) {
            return "absent (" + e.getMessage() + ")";
        }
    }

    // The system's game Resources may not include the asset-pack splits.
    // Build our own AssetManager with the base APK + every game split added
    // explicitly, and use it only if it can actually open the guid.
    private static void buildSplitEnrichedGameResources(Activity activity, PackageInfo gameInfo)
            throws Exception {
        ApplicationInfo appInfo = gameInfo.applicationInfo;
        Resources systemRes = activity.getPackageManager()
                .getResourcesForApplication(gameInfo.packageName);
        try {
            AssetManager am = newAssetManagerWithPaths(appInfo);
            Resources enriched = new Resources(am,
                    activity.getResources().getDisplayMetrics(),
                    activity.getResources().getConfiguration());
            String probe = readGuid(enriched.getAssets());
            Log.i(TAG, "enriched gameRes guid: " + probe);
            if (probe.startsWith("present")) {
                LoaderApplication.gameRes = enriched;
                Log.i(TAG, "enriched gameRes adopted");
            } else {
                LoaderApplication.gameRes = systemRes;
                Log.i(TAG, "enriched gameRes rejected, keeping system gameRes");
            }
        } catch (Throwable e) {
            LoaderApplication.gameRes = systemRes;
            Log.i(TAG, "enriched gameRes failed, keeping system gameRes: " + e);
        }
    }

    // AssetManager() and addAssetPath() are hidden APIs: absent from the
    // compile SDK stub, present at runtime. Reflection is the only way to
    // build an AssetManager with extra APK paths.
    private static AssetManager newAssetManagerWithPaths(ApplicationInfo appInfo) throws Exception {
        java.lang.reflect.Constructor<AssetManager> ctor =
                AssetManager.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        AssetManager am = ctor.newInstance();
        java.lang.reflect.Method add =
                AssetManager.class.getDeclaredMethod("addAssetPath", String.class);
        add.setAccessible(true);
        Log.i(TAG, "addAssetPath base cookie=" + add.invoke(am, appInfo.sourceDir));
        if (appInfo.splitSourceDirs != null) {
            for (String split : appInfo.splitSourceDirs) {
                Log.i(TAG, "addAssetPath split " + split + " cookie=" + add.invoke(am, split));
            }
        }
        return am;
    }

    // UnityPlayerActivity hands native Unity a parcel copy of the game
    // ApplicationInfo. Log whether the split arrays survive the round-trip.
    private static void checkParcelCopySplits(Activity activity, PackageInfo gameInfo) {
        try {
            ApplicationInfo copy = UnityPlayerActivity.doctoredGameInfo(
                    activity.getPackageManager(), gameInfo.packageName,
                    activity.getFilesDir().getParentFile(), LoaderApplication.gameLibPath);
            Log.i(TAG, "parcel copy splitNames=" + Arrays.toString(copy.splitNames)
                    + " splitSourceDirs=" + Arrays.toString(copy.splitSourceDirs)
                    + " splitPublicSourceDirs=" + Arrays.toString(copy.splitPublicSourceDirs));
        } catch (Throwable e) {
            Log.i(TAG, "parcel copy check failed: " + e);
        }
    }

    // Read-only listing of the game obb dir: native Unity builds
    // <obb>/main.<version>.<package>.obb from getObbDir(), so this settles
    // whether an OBB exists at all before getObbDir() is ever asked.
    private static void probeGameObbDir(String gamePackage) {
        File obbDir = new File(Environment.getExternalStorageDirectory(),
                "Android/obb/" + gamePackage);
        File[] files = obbDir.listFiles();
        if (files == null) {
            Log.i(TAG, "game obb dir " + obbDir + " not listable");
            return;
        }
        boolean hasMain = false;
        for (File f : files) {
            Log.i(TAG, "game obb entry " + f.getName() + " size=" + f.length());
            if (f.getName().startsWith("main.") && f.getName().endsWith(".obb")) {
                hasMain = true;
            }
        }
        gameObbHasMain = hasMain;
        Log.i(TAG, "game obb has main.*.obb=" + hasMain);
    }
}
