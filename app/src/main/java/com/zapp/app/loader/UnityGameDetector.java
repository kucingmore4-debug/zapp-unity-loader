package com.zapp.app.loader;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

// Detects installed Unity games from APK evidence, not package names.
// QUERY_ALL_PACKAGES is used because a picker cannot know game packages
// in advance; this is a sideloaded loader, not a Play-distributed app.
public final class UnityGameDetector {
    private static final String TAG = "UnityGameDetector";

    public static final class Game {
        public final String packageName;
        public final String label;
        public final String versionName;
        public final long versionCode;
        public final Drawable icon;
        public final int orientation;
        public final boolean supported;
        public final String unsupportedReason;
        public final List<String> missingPermissions;
        public final String evidence;
        public final long lastUpdateTime;
        public final String sourceDir;

        public Game(String packageName, String label, String versionName, long versionCode,
             Drawable icon, int orientation, boolean supported,
             String unsupportedReason, List<String> missingPermissions,
             String evidence, long lastUpdateTime, String sourceDir) {
            this.packageName = packageName;
            this.label = label;
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.icon = icon;
            this.orientation = orientation;
            this.supported = supported;
            this.unsupportedReason = unsupportedReason;
            // Defensive copy: callers must never share a mutable list
            // across packages.
            this.missingPermissions = java.util.Collections.unmodifiableList(
                    new ArrayList<>(missingPermissions));
            this.evidence = evidence;
            this.lastUpdateTime = lastUpdateTime;
            this.sourceDir = sourceDir;
        }
    }

    private static final class Evidence {
        boolean arm64Unity;
        boolean otherAbiUnity;
        boolean il2cpp;
        boolean main;
        boolean guid;
        boolean bootConfig;

        boolean isUnity() {
            return arm64Unity || otherAbiUnity || guid || bootConfig
                    || (il2cpp && main);
        }

        String describe() {
            List<String> parts = new ArrayList<>();
            if (arm64Unity) parts.add("libunity arm64");
            if (otherAbiUnity) parts.add("libunity non-arm64");
            if (il2cpp) parts.add("libil2cpp");
            if (main) parts.add("libmain");
            if (guid) parts.add("unity_app_guid");
            if (bootConfig) parts.add("boot.config");
            return String.join(", ", parts);
        }
    }

    // PackageManager metadata queries are serialized. On the test
    // device, concurrent getPackageInfo/getApplicationIcon calls from
    // the scan pool returned cross-package data (one game's splits,
    // permissions and native libraries under another game's package
    // name, logged 2026-12-05). Zip evidence scanning stays parallel;
    // only the PackageManager section is locked.
    private static final Object PM_LOCK = new Object();

    private UnityGameDetector() {}

    // True when an install path's directory segment belongs to pkg,
    // e.g. /data/app/~~x==/<pkg>-<suffix>==/base.apk.
    public static boolean pathBelongsToPackage(String path, String pkg) {
        return path != null && pkg != null
                && path.contains("/" + pkg + "-");
    }

    public static List<Game> detect(Context context) {
        PackageManager pm = context.getPackageManager();
        Set<String> loaderPermissions = requestedPermissions(pm, context.getPackageName());
        List<Game> games = java.util.Collections.synchronizedList(new ArrayList<>());
        Set<String> seenPackages = java.util.Collections.synchronizedSet(new HashSet<>());
        List<ApplicationInfo> apps;
        try {
            apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
        } catch (Throwable e) {
            Log.e(TAG, "getInstalledApplications failed", e);
            return games;
        }
        // Parallel scan: opening APK zips is the slow part, and most
        // installed apps are not Unity games at all.
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(4);
        for (ApplicationInfo app : apps) {
            if (app.packageName.equals(context.getPackageName())) continue;
            boolean system = (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean updatedSystem =
                    (app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            if (system && !updatedSystem) continue;
            pool.execute(() -> inspectApp(pm, loaderPermissions, app, games, seenPackages));
        }
        pool.shutdown();
        try {
            pool.awaitTermination(120, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        games.sort(Comparator
                .comparing((Game g) -> !g.supported)
                .thenComparing(g -> g.label.toLowerCase()));
        return games;
    }

    private static void inspectApp(PackageManager pm,
                                   Set<String> loaderPermissions,
                                   ApplicationInfo app, List<Game> games,
                                   Set<String> seenPackages) {
        // Snapshot identity first: never trust a mutable framework
        // object to keep pointing at the same package.
        String pkg = app.packageName;
        if (pkg == null || !seenPackages.add(pkg)) return;
        try {
            Evidence evidence = inspect(pm, app);
            if (!evidence.isUnity()) return;
            Game game;
            synchronized (PM_LOCK) {
                PackageInfo info = pm.getPackageInfo(pkg,
                        PackageManager.GET_ACTIVITIES
                                | PackageManager.GET_PERMISSIONS
                                | PackageManager.GET_META_DATA);
                // Identity validation: every field must agree on the
                // package, and the base APK's own manifest must too.
                // A mismatch means mixed cross-package data; skip the
                // entry instead of listing/hosting the wrong game.
                if (!pkg.equals(info.packageName)
                        || info.applicationInfo == null
                        || !pkg.equals(info.applicationInfo.packageName)) {
                    Log.w(TAG, "skip " + pkg + ": PackageInfo identity mismatch info="
                            + info.packageName);
                    return;
                }
                String sourceDir = info.applicationInfo.sourceDir;
                if (!pathBelongsToPackage(sourceDir, pkg)) {
                    Log.w(TAG, "skip " + pkg + ": sourceDir belongs to another package: "
                            + sourceDir);
                    return;
                }
                PackageInfo archive = pm.getPackageArchiveInfo(sourceDir, 0);
                if (archive == null || !pkg.equals(archive.packageName)) {
                    Log.w(TAG, "skip " + pkg + ": APK manifest package mismatch archive="
                            + (archive != null ? archive.packageName : null)
                            + " sourceDir=" + sourceDir);
                    return;
                }
                boolean arm64 = evidence.arm64Unity
                        || "arm64-v8a".equals(primaryCpuAbi(app));
                String reason = arm64 ? "" : "no arm64-v8a Unity library";
                List<String> missing = new ArrayList<>();
                if (info.requestedPermissions != null) {
                    for (String permission : info.requestedPermissions) {
                        if (!loaderPermissions.contains(permission)) {
                            missing.add(permission);
                        }
                    }
                }
                CharSequence label = pm.getApplicationLabel(info.applicationInfo);
                Drawable icon = null;
                try {
                    icon = pm.getApplicationIcon(pkg);
                } catch (Throwable ignored) {
                }
                long code = android.os.Build.VERSION.SDK_INT >= 28
                        ? info.getLongVersionCode() : info.versionCode;
                game = new Game(pkg,
                        label != null ? label.toString() : pkg,
                        info.versionName != null ? info.versionName : "",
                        code, icon, orientation(pm, info), arm64, reason,
                        missing, evidence.describe(), info.lastUpdateTime,
                        sourceDir);
            }
            games.add(game);
            Log.i(TAG, "detected " + game.packageName + " " + game.versionName
                    + " supported=" + game.supported
                    + " evidence=" + game.evidence
                    + " missingPermissions=" + game.missingPermissions);
        } catch (Throwable e) {
            Log.w(TAG, "skip " + pkg + ": " + e);
        }
    }

    // Hidden in the SDK stub, present at runtime on ApplicationInfo.
    private static String primaryCpuAbi(ApplicationInfo app) {
        try {
            Object value = ApplicationInfo.class
                    .getField("primaryCpuAbi").get(app);
            return value != null ? value.toString() : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private static Set<String> requestedPermissions(PackageManager pm, String pkg) {
        Set<String> out = new HashSet<>();
        try {
            PackageInfo info = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            if (info.requestedPermissions != null) {
                out.addAll(Arrays.asList(info.requestedPermissions));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int orientation(PackageManager pm, PackageInfo info) {
        if (info.activities == null) return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        Intent launch = pm.getLaunchIntentForPackage(info.packageName);
        String launcher = launch != null && launch.getComponent() != null
                ? launch.getComponent().getClassName() : null;
        ActivityInfo fallback = null;
        for (ActivityInfo activity : info.activities) {
            if (activity.name.equals(launcher)) return activity.screenOrientation;
            String lower = activity.name.toLowerCase();
            if (lower.contains("unity") && fallback == null) fallback = activity;
        }
        return fallback != null ? fallback.screenOrientation
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    }

    private static Evidence inspect(PackageManager pm, ApplicationInfo app) {
        Evidence evidence = new Evidence();
        if (app.nativeLibraryDir != null) {
            File dir = new File(app.nativeLibraryDir);
            File[] files = dir.listFiles();
            if (files != null) {
                boolean arm64 = primaryCpuAbi(app) == null
                        || "arm64-v8a".equals(primaryCpuAbi(app));
                for (File file : files) {
                    if ("libunity.so".equals(file.getName()) && !arm64) {
                        evidence.otherAbiUnity = true;
                    } else {
                        noteLibrary(evidence, file.getName(), arm64);
                    }
                }
            }
        }
        // Cheap pre-filter: decisive native-dir evidence means the APK
        // zips do not need opening at all.
        if (evidence.arm64Unity && (evidence.il2cpp || evidence.main)) {
            return evidence;
        }
        // Zip entry names cover extractNativeLibs=false and split APKs.
        // Stop scanning an APK once its Unity evidence is decisive.
        List<String> apks = new ArrayList<>();
        if (app.sourceDir != null) apks.add(app.sourceDir);
        if (app.splitSourceDirs != null) apks.addAll(Arrays.asList(app.splitSourceDirs));
        for (String apk : apks) {
            scanApk(evidence, apk);
            if (evidence.arm64Unity && (evidence.guid || evidence.bootConfig)) break;
        }
        return evidence;
    }

    private static void noteLibrary(Evidence evidence, String name, boolean extracted) {
        if ("libunity.so".equals(name)) {
            if (extracted) evidence.arm64Unity = true;
        } else if ("libil2cpp.so".equals(name)) {
            evidence.il2cpp = true;
        } else if ("libmain.so".equals(name)) {
            evidence.main = true;
        }
    }

    private static void scanApk(Evidence evidence, String apkPath) {
        if (apkPath == null) return;
        try (ZipFile zip = new ZipFile(apkPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.equals("assets/bin/Data/unity_app_guid")) {
                    evidence.guid = true;
                } else if (name.equals("assets/bin/Data/boot.config")) {
                    evidence.bootConfig = true;
                } else if (name.startsWith("lib/") && name.endsWith(".so")) {
                    String[] parts = name.split("/");
                    if (parts.length == 3) {
                        boolean arm64 = "arm64-v8a".equals(parts[1]);
                        if ("libunity.so".equals(parts[2])) {
                            if (arm64) evidence.arm64Unity = true;
                            else evidence.otherAbiUnity = true;
                        } else if (arm64) {
                            noteLibrary(evidence, parts[2], false);
                        }
                    }
                }
                if (evidence.arm64Unity && evidence.guid && evidence.il2cpp) break;
            }
        } catch (Throwable e) {
            Log.w(TAG, "cannot scan " + apkPath + ": " + e);
        }
    }
}
