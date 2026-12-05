package com.zapp.app.loader;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Resources;
import android.util.Log;

import java.io.File;

import dalvik.system.DexClassLoader;

public class LoaderApplication extends Application {
    private static final String TAG = "LoaderApplication";
    public static String gamePackage;
    public static Resources gameRes;
    public static Resources loaderRes;
    public static String gameLabel = "";
    public static String gameVersionName = "";
    public static int gameVersionCode = 0;
    public static String gameLibPath;
    public static String gameApkPath;
    public static ClassLoader gameClassLoader;
    // Game Application instance + its context, created by
    // GameEnvironment before UnityPlayer. Null until hosting starts.
    public static Application gameApplication;
    public static Context gameContext;
    public static int gameOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;

    // Do not override getPackageName() here: framework startup uses it
    // to read this app's manifest meta-data. Only the player activity
    // reports the game package.

    // Same override as in UnityPlayerActivity: native Unity may call
    // getPackageCodePath() on the application context instead of the
    // activity. Falls back to the loader APK until LoaderHostActivity
    // sets gameApkPath.
    @Override
    public String getPackageCodePath() {
        String path = gameApkPath != null ? gameApkPath : super.getPackageCodePath();
        Log.i(TAG, "getPackageCodePath() -> " + path);
        return path;
    }

    public static DexClassLoader newGameClassLoader(
            Context context, ApplicationInfo gameInfo, String libPath) {
        String dexPath = gameInfo.sourceDir;
        if (gameInfo.splitSourceDirs != null) {
            for (String split : gameInfo.splitSourceDirs) {
                dexPath += File.pathSeparator + split;
            }
        }
        File dexOut = new File(new File(context.getCodeCacheDir(), "game_dex"),
                gameInfo.packageName.replaceAll("[^A-Za-z0-9._-]", "_"));
        dexOut.mkdirs();
        GameClassLoader loader = new GameClassLoader(
                dexPath, dexOut.getAbsolutePath(), libPath, context.getClassLoader());
        loader.logSentinels();
        return loader;
    }
}
