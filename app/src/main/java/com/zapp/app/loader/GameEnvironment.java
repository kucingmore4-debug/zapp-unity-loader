package com.zapp.app.loader;

import android.app.Activity;
import android.app.Application;
import android.content.ContentProvider;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;

// Recreates the parts of a normal game process start that hosting used
// to skip: the game's Application subclass and its ContentProviders
// (FirebaseInitProvider, androidx.startup, ad SDK providers, ...).
// Subway tolerated their absence; many smaller Unity games crash
// without them because SDKs initialize there, or game code casts
// getApplication() to its own Application subclass.
//
// Every stage is guarded: a provider or Application that throws is
// logged and hosting continues, matching the previous behaviour for
// that game instead of failing the whole launch.
final class GameEnvironment {
    private static final String TAG = "GameEnvironment";

    private static Application originalApplication;
    private static Object activityThread;
    private static Object loadedApk;

    private GameEnvironment() {}

    // Context seen by the game Application, its providers, and SDKs
    // they initialize: game package/resources/assets/class loader, but
    // loader-owned files/cache/external dirs (this UID cannot write
    // the game's own data dirs under scoped storage).
    static final class GameContext extends ContextWrapper {
        private final String gamePackage;
        private final String gameApkPath;
        private final ClassLoader gameClassLoader;
        Application gameApplication;

        GameContext(Context base, String gamePackage, String gameApkPath,
                ClassLoader gameClassLoader) {
            super(base);
            this.gamePackage = gamePackage;
            this.gameApkPath = gameApkPath;
            this.gameClassLoader = gameClassLoader;
        }

        @Override public String getPackageName() { return gamePackage; }

        @Override public String getPackageCodePath() {
            return gameApkPath != null ? gameApkPath : super.getPackageCodePath();
        }

        @Override public Resources getResources() {
            Resources game = LoaderApplication.gameRes;
            return game != null ? game : super.getResources();
        }

        @Override public AssetManager getAssets() {
            Resources game = LoaderApplication.gameRes;
            return game != null ? game.getAssets() : super.getAssets();
        }

        @Override public ClassLoader getClassLoader() {
            return gameClassLoader != null ? gameClassLoader : super.getClassLoader();
        }

        @Override public Context getApplicationContext() {
            return gameApplication != null ? gameApplication : super.getApplicationContext();
        }

        @Override public ApplicationInfo getApplicationInfo() {
            try {
                return UnityPlayerActivity.doctoredGameInfo(getPackageManager(),
                        gamePackage, getFilesDir().getParentFile(),
                        LoaderApplication.gameLibPath);
            } catch (PackageManager.NameNotFoundException e) {
                return super.getApplicationInfo();
            }
        }

        // External dirs resolve against the loader package, not the
        // game package reported above: super.* uses the base context.
        @Override public File getExternalFilesDir(String type) {
            return getBaseContext().getExternalFilesDir(type);
        }

        @Override public File getExternalCacheDir() {
            return getBaseContext().getExternalCacheDir();
        }

        @Override public File getObbDir() {
            if (AssetPackProbe.gameObbHasMain) {
                return new File(android.os.Environment.getExternalStorageDirectory(),
                        "Android/obb/" + gamePackage);
            }
            return getBaseContext().getObbDir();
        }
    }

    static void install(Activity host, PackageInfo info, ClassLoader gameClassLoader) {
        String gamePackage = info.packageName;
        Log.i(TAG, "stage=game-environment start game=" + gamePackage
                + " applicationClass=" + info.applicationInfo.className
                + " providers=" + (info.providers == null ? 0 : info.providers.length));
        GameContext context = new GameContext(host.getApplicationContext(),
                gamePackage, info.applicationInfo.sourceDir, gameClassLoader);
        Application app = createApplication(info, gameClassLoader);
        if (app == null) {
            Log.w(TAG, "stage=game-environment no game Application, continuing");
            return;
        }
        context.gameApplication = app;
        LoaderApplication.gameApplication = app;
        LoaderApplication.gameContext = context;
        attach(app, context);
        installProviders(info, gameClassLoader, context);
        try {
            Log.i(TAG, "stage=game-application onCreate " + app.getClass().getName());
            app.onCreate();
            Log.i(TAG, "stage=game-application onCreate done");
        } catch (Throwable e) {
            Log.e(TAG, "game Application.onCreate failed, continuing", e);
        }
        swapFrameworkApplication(host, app);
        Log.i(TAG, "stage=game-environment done game=" + gamePackage);
    }

    private static Application createApplication(PackageInfo info,
            ClassLoader gameClassLoader) {
        String className = info.applicationInfo.className;
        try {
            if (className == null || className.isEmpty()) {
                Log.i(TAG, "game declares no Application subclass, using plain Application");
                return new Application();
            }
            Class<?> clazz = gameClassLoader.loadClass(className);
            Object instance = clazz.getDeclaredConstructor().newInstance();
            if (!(instance instanceof Application)) {
                Log.w(TAG, "game application class is not an Application: " + className);
                return new Application();
            }
            Log.i(TAG, "game Application instantiated: " + className
                    + " from " + (clazz.getClassLoader() == gameClassLoader
                            ? "game dex" : "loader dex"));
            return (Application) instance;
        } catch (Throwable e) {
            Log.e(TAG, "cannot instantiate game Application " + className
                    + ", falling back to plain Application", e);
            return new Application();
        }
    }

    private static void attach(Application app, Context context) {
        try {
            Method attach = ContextWrapper.class.getDeclaredMethod(
                    "attachBaseContext", Context.class);
            attach.setAccessible(true);
            attach.invoke(app, context);
            Log.i(TAG, "stage=game-application attachBaseContext done");
        } catch (Throwable e) {
            Log.e(TAG, "game Application attachBaseContext failed", e);
        }
    }

    // Android installs providers after Application attach and before
    // Application.onCreate, highest initOrder first. Providers are not
    // registered with the system (their authorities belong to the game
    // package); attachInfo runs their onCreate, which is where SDK
    // initialization happens.
    private static void installProviders(PackageInfo info,
            ClassLoader gameClassLoader, Context context) {
        if (info.providers == null || info.providers.length == 0) {
            Log.i(TAG, "stage=game-providers none declared");
            return;
        }
        ProviderInfo[] providers = info.providers.clone();
        Arrays.sort(providers, Comparator.comparingInt(
                (ProviderInfo p) -> p.initOrder).reversed());
        for (ProviderInfo provider : providers) {
            if (!provider.enabled) {
                Log.i(TAG, "stage=game-provider skip disabled " + provider.name);
                continue;
            }
            try {
                Class<?> clazz = gameClassLoader.loadClass(provider.name);
                Object instance = clazz.getDeclaredConstructor().newInstance();
                if (!(instance instanceof ContentProvider)) {
                    Log.w(TAG, "stage=game-provider not a ContentProvider: "
                            + provider.name);
                    continue;
                }
                Log.i(TAG, "stage=game-provider install " + provider.name
                        + " authority=" + provider.authority
                        + " initOrder=" + provider.initOrder);
                ((ContentProvider) instance).attachInfo(context, provider);
                Log.i(TAG, "stage=game-provider installed " + provider.name);
            } catch (Throwable e) {
                Log.e(TAG, "stage=game-provider failed " + provider.name
                        + ", continuing", e);
            }
        }
    }

    // Point the framework's application references at the game
    // Application so Activity.getApplication() and
    // Context.getApplicationContext() return it, as in a normal game
    // process. Guarded reflection; failure only loses that identity,
    // hosting continues. The loader Application object itself is kept
    // for restoreFrameworkApplication().
    private static void swapFrameworkApplication(Activity host, Application gameApp) {
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Method current = threadClass.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            activityThread = current.invoke(null);
            Field initial = threadClass.getDeclaredField("mInitialApplication");
            initial.setAccessible(true);
            Object currentApp = initial.get(activityThread);
            if (originalApplication == null && currentApp instanceof Application) {
                originalApplication = (Application) currentApp;
            }
            initial.set(activityThread, gameApp);

            Object base = host.getApplicationContext();
            // LoaderApplication's base is a ContextImpl holding the
            // LoadedApk; unwrap one level if needed.
            Object contextImpl = base instanceof ContextWrapper
                    ? ((ContextWrapper) base).getBaseContext() : base;
            Field packageInfo = contextImpl.getClass().getDeclaredField("mPackageInfo");
            packageInfo.setAccessible(true);
            loadedApk = packageInfo.get(contextImpl);
            Field application = loadedApk.getClass().getDeclaredField("mApplication");
            application.setAccessible(true);
            application.set(loadedApk, gameApp);
            Log.i(TAG, "stage=framework-application swapped to "
                    + gameApp.getClass().getName());
        } catch (Throwable e) {
            Log.w(TAG, "stage=framework-application swap failed, "
                    + "getApplication() keeps returning the loader", e);
        }
    }

    // Restore the loader Application when the hosted game exits, so
    // ZApp's own screens keep their normal identity.
    static void restoreFrameworkApplication() {
        if (originalApplication == null) return;
        try {
            if (activityThread != null) {
                Field initial = activityThread.getClass()
                        .getDeclaredField("mInitialApplication");
                initial.setAccessible(true);
                initial.set(activityThread, originalApplication);
            }
            if (loadedApk != null) {
                Field application = loadedApk.getClass()
                        .getDeclaredField("mApplication");
                application.setAccessible(true);
                application.set(loadedApk, originalApplication);
            }
            Log.i(TAG, "stage=framework-application restored to loader");
        } catch (Throwable e) {
            Log.w(TAG, "stage=framework-application restore failed", e);
        }
    }
}
