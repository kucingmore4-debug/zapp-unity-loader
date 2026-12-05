package com.zapp.app.loader;

import android.util.Log;

import dalvik.system.DexClassLoader;

// Child-first only where loader/game copies would otherwise mix versions.
// Play Core stays parent-first: AssetPackProxy owns that singleton. GMS
// Tasks also stays parent-first: the proxy returns loader Task objects to
// the game wrapper, so both sides must share one Task class.
final class GameClassLoader extends DexClassLoader {
    private static final String TAG = "GameClassLoader";
    private static final String[] SENTINELS = {
            "com.google.android.gms.common.internal.BaseGmsClient",
            "com.google.android.gms.common.api.GoogleApi",
            "com.google.android.gms.tasks.Tasks",
            "com.google.firebase.FirebaseApp",
            "com.google.android.play.core.assetpacks.AssetPackManager",
            "com.google.android.play.core.assetpacks.d",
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

    private static boolean childFirst(String name) {
        if (name.startsWith("com.google.android.gms.tasks.")) {
            return false;
        }
        return name.startsWith("com.google.android.gms.")
                || name.startsWith("com.google.firebase.");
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
