package com.zapp.app.loader;

import android.util.Log;

import dalvik.system.DexClassLoader;

// Child-first for game code: ZApp bundles AndroidX, Material, Kotlin
// stdlib and more, and parent-first loading shadowed the game's own
// copies with loader versions, which crashes games built against
// different versions (NoSuchMethodError / NoSuchFieldError inside
// SDKs). Game classes therefore resolve from the game dex first.
//
// Parent-first exceptions, where class identity must be shared with
// the loader or the framework:
// - framework/boot packages (java.*, android.*, ...)
// - Play Core asset packs: AssetPackProxy owns that singleton and
//   its interface identity must match the game wrapper's
// - GMS Tasks: the proxy returns loader Task objects to the game
// - the loader's own package
final class GameClassLoader extends DexClassLoader {
    private static final String TAG = "GameClassLoader";
    private static final String[] SENTINELS = {
            "com.google.android.gms.common.internal.BaseGmsClient",
            "com.google.android.gms.common.api.GoogleApi",
            "com.google.android.gms.tasks.Tasks",
            "com.google.firebase.FirebaseApp",
            "com.google.android.play.core.assetpacks.AssetPackManager",
            "com.google.android.play.core.assetpacks.d",
            "androidx.startup.InitializationProvider",
            "androidx.core.content.FileProvider",
            "kotlin.Unit",
            "com.applovin.sdk.AppLovinSdk",
    };

    GameClassLoader(String dexPath, String optimizedDirectory,
                    String librarySearchPath, ClassLoader parent) {
        super(dexPath, optimizedDirectory, librarySearchPath, parent);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {
        if (!childFirst(name)) {
            return super.loadClass(name, resolve);
        }
        synchronized (this) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                try {
                    loaded = findClass(name);
                } catch (ClassNotFoundException e) {
                    return super.loadClass(name, resolve);
                }
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    private static final String[] PARENT_FIRST = {
            "java.", "javax.", "android.", "dalvik.", "sun.", "jdk.",
            "org.json.", "org.w3c.", "org.xml.",
            "com.google.android.play.core.assetpacks.",
            "com.google.android.gms.tasks.",
            "com.zapp.app.",
    };

    private static boolean childFirst(String name) {
        for (String prefix : PARENT_FIRST) {
            if (name.startsWith(prefix)) return false;
        }
        return true;
    }

    void logSentinels() {
        for (String name : SENTINELS) {
            try {
                Class<?> loaded = loadClass(name);
                String source = loaded.getClassLoader() == this
                        ? "game dex" : "loader dex";
                Log.i(TAG, "sentinel " + name + " from " + source);
            } catch (Throwable e) {
                Log.w(TAG, "sentinel " + name + " failed: " + e);
            }
        }
    }
}
