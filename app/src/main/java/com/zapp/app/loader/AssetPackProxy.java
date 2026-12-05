package com.zapp.app.loader;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.activity.result.ActivityResultLauncher;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.TaskCompletionSource;
import com.google.android.gms.tasks.Tasks;
import com.google.android.play.core.assetpacks.AssetLocation;
import com.google.android.play.core.assetpacks.AssetPackExtractionService;
import com.google.android.play.core.assetpacks.AssetPackLocation;
import com.google.android.play.core.assetpacks.AssetPackManager;
import com.google.android.play.core.assetpacks.AssetPackState;
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener;
import com.google.android.play.core.assetpacks.AssetPackStates;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Fix 6: Fix 5 used dynamic proxies. Proxy.newProxyInstance resolves the
// parameter types of EVERY method of the proxied interface, and
// AssetPackManager.showCellularDataConfirmation takes an
// androidx.activity.result.ActivityResultLauncher, which the loader APK
// did not contain, so install threw NoClassDefFoundError before d.a was
// set. Hand-written implementations only resolve the types of methods
// actually called, so the launcher-typed method can exist uncalled. The
// androidx.activity dependency is added too, so the class is present in
// the APK and the pre-flight audit below can prove it at install time.
//
// Fix 8: assetsPath() must be null, exactly like real Play Core. For
// install-time packs real Play Core returns a shared location
// (storage=APK_ASSETS, path=null, assetsPath=null) — verified in the
// asset-delivery 2.1.0/2.2.0 AAR bytecode. Returning the bare APK path
// made native Unity build Application.streamingAssetsPath as
// "file://" + apkPath (libunity status handler 0x706954), so
// Addressables loaded file://<base.apk>/aa/settings.json and 404'd.
// Null alone does NOT make Unity fall back (Fix 10, on-device log
// 05_12-12-35): the native handler stores "file://" + "" as
// streamingAssetsPath, so Addressables requested file:///aa/settings.json
// and 404'd. In the real game this works by timing: Addressables reads
// the jar:file://<apk>!/assets fallback and caches RuntimePath before
// the Play Core IPC callback lands and overwrites the path. Our proxy
// answers instantly, so the overwrite lands first. Fix 8 delayed only
// the streaming pack, but the data pack's immediate completion fired
// the handler, which queried getPackLocation for BOTH packs. So every
// pack's getPackStates completion is delayed 15 s: Addressables
// read settings.json ~5.9 s after the getPackStates calls in that log,
// and bootstrap under the loader is slowed by broken Firebase.
public final class AssetPackProxy {
    private static final String TAG = "AssetPackProxy";
    // AssetPackLocation.packStorageMethod(): 1 = APK_ASSETS, an install-time
    // pack inside the base APK. AssetPackState status 4 = COMPLETED.
    private static final int STORAGE_APK_ASSETS = 1;
    private static final int STATUS_COMPLETED = 4;
    private static final long STATE_DELAY_MS = 15_000;

    private AssetPackProxy() {}

    public static boolean install(String gameApkPath) {
        try {
            File apk = new File(gameApkPath);
            if (!apk.isFile()) {
                Log.w(TAG, "install failed: game APK not a file: " + gameApkPath);
                return false;
            }
            long apkSize = apk.length();
            preflight();
            ManagerImpl manager = new ManagerImpl(apkSize);
            // d.a(Context) returns field a if already set, else creates the
            // real factory; setting the field first wins the race.
            Class<?> holderClass = Class.forName("com.google.android.play.core.assetpacks.d");
            Field singleton = holderClass.getDeclaredField("a");
            singleton.setAccessible(true);
            singleton.set(null, new FactoryImpl(manager));
            Log.i(TAG, "installed: d.a set, install-time packs APK_ASSETS"
                    + " assetsPath=null path=null (real Play Core value),"
                    + " game APK " + gameApkPath + " size=" + apkSize);
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "install failed, Unity will see Fix 3 behaviour", e);
            return false;
        }
    }

    // Pre-flight: prove the class that killed Fix 5 is in the APK, and
    // that every parameter/return type of the proxied interfaces resolves.
    // Diagnostic only: a missing type is logged, install still proceeds,
    // because the concrete classes never call the affected methods.
    private static void preflight() {
        try {
            Class.forName("androidx.activity.result.ActivityResultLauncher");
            Log.i(TAG, "preflight: ActivityResultLauncher present");
        } catch (Throwable e) {
            Log.w(TAG, "preflight: ActivityResultLauncher MISSING", e);
        }
        audit(AssetPackManager.class);
        try {
            audit(Class.forName("com.google.android.play.core.assetpacks.a"));
        } catch (Throwable e) {
            Log.w(TAG, "preflight: factory interface audit failed", e);
        }
    }

    private static void audit(Class<?> iface) {
        for (Method m : iface.getDeclaredMethods()) {
            try {
                m.getParameterTypes();
                m.getReturnType();
            } catch (Throwable e) {
                Log.w(TAG, "preflight: unresolvable type in "
                        + iface.getSimpleName() + "." + m.getName(), e);
            }
        }
        Log.i(TAG, "preflight: " + iface.getSimpleName() + " audit done");
    }

    // Implements com.google.android.play.core.assetpacks.a: a() returns the
    // manager, b(...) is a logged no-op.
    private static final class FactoryImpl
            implements com.google.android.play.core.assetpacks.a {
        private final AssetPackManager manager;

        FactoryImpl(AssetPackManager manager) {
            this.manager = manager;
        }

        @Override
        public AssetPackManager a() {
            Log.i(TAG, "factory a() -> manager");
            return manager;
        }

        @Override
        public void b(AssetPackExtractionService service) {
            Log.i(TAG, "factory b() ignored");
        }
    }

    private static final class ManagerImpl implements AssetPackManager {
        private final long apkSize;
        // Any pack name is answered as an install-time pack: Unity games
        // may use custom pack names beyond UnityData/StreamingAssets.
        private final Map<String, AssetPackLocation> locations =
                Collections.synchronizedMap(new HashMap<>());

        ManagerImpl(long apkSize) {
            this.apkSize = apkSize;
        }

        private AssetPackLocation locationFor(String packName) {
            synchronized (locations) {
                AssetPackLocation loc = locations.get(packName);
                if (loc == null) {
                    loc = location();
                    locations.put(packName, loc);
                }
                return loc;
            }
        }

        // Real Play Core install-time location: APK_ASSETS with null
        // path/assetsPath ("read it from the APK"). See class comment.
        private AssetPackLocation location() {
            return new AssetPackLocation() {
                @Override public int packStorageMethod() { return STORAGE_APK_ASSETS; }
                @Override public String assetsPath() { return null; }
                @Override public String path() { return null; }
            };
        }

        private AssetPackStates states(List<String> packNames) {
            Map<String, AssetPackState> map = new HashMap<>();
            if (packNames != null) {
                for (String pack : packNames) {
                    locationFor(pack);
                    map.put(pack, AssetPackState.a(pack, STATUS_COMPLETED, 0,
                            apkSize, apkSize, 100.0, 0, "", ""));
                }
            }
            final Map<String, AssetPackState> states = Collections.unmodifiableMap(map);
            final long total = apkSize * Math.max(1, map.size());
            return new AssetPackStates() {
                @Override public long totalBytes() { return total; }
                @Override public Map<String, AssetPackState> packStates() { return states; }
            };
        }

        @Override
        public AssetPackLocation getPackLocation(String packName) {
            AssetPackLocation loc = packName != null ? locationFor(packName) : null;
            Log.i(TAG, "getPackLocation(" + packName + ") -> "
                    + (loc == null ? "null"
                            : "APK_ASSETS assetsPath=null path=null"));
            return loc;
        }

        @Override
        public Map<String, AssetPackLocation> getPackLocations() {
            Map<String, AssetPackLocation> copy;
            synchronized (locations) {
                copy = new HashMap<>(locations);
            }
            Log.i(TAG, "getPackLocations() -> " + copy.keySet());
            return copy;
        }

        // Every pack delayed: any pack's completion fires the native
        // handler, which overwrites streamingAssetsPath (see class
        // comment). The firing log line's timestamp vs the settings.json
        // request tells whether bootstrap waited for pack states.
        @Override
        public Task<AssetPackStates> getPackStates(List<String> packNames) {
            Log.i(TAG, "getPackStates(" + packNames + ") -> COMPLETED delayed "
                    + STATE_DELAY_MS + "ms (callback must not"
                    + " overwrite streamingAssetsPath before Addressables"
                    + " reads it)");
            TaskCompletionSource<AssetPackStates> source =
                    new TaskCompletionSource<>();
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                Log.i(TAG, "delayed getPackStates completion firing for "
                        + packNames);
                source.setResult(states(packNames));
            }, STATE_DELAY_MS);
            return source.getTask();
        }

        @Override
        public Task<AssetPackStates> fetch(List<String> packNames) {
            // Same delayed COMPLETED as getPackStates: an instant fetch
            // callback could overwrite streamingAssetsPath just as early.
            Log.i(TAG, "fetch(" + packNames + ") -> COMPLETED delayed "
                    + STATE_DELAY_MS + "ms");
            TaskCompletionSource<AssetPackStates> source =
                    new TaskCompletionSource<>();
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                Log.i(TAG, "delayed fetch completion firing for " + packNames);
                source.setResult(states(packNames));
            }, STATE_DELAY_MS);
            return source.getTask();
        }

        @Override
        public Task<Void> removePack(String packName) {
            Log.i(TAG, "removePack(" + packName + ") -> completed null");
            return Tasks.forResult(null);
        }

        @Override
        public AssetPackStates cancel(List<String> packNames) {
            Log.i(TAG, "cancel(" + packNames + ") -> COMPLETED states");
            return states(packNames);
        }

        @Override
        public Task<Integer> showCellularDataConfirmation(Activity activity) {
            Log.i(TAG, "showCellularDataConfirmation(activity) -> completed 0");
            return Tasks.forResult(0);
        }

        @Override
        public boolean showCellularDataConfirmation(
                ActivityResultLauncher launcher) {
            Log.i(TAG, "showCellularDataConfirmation(launcher) -> false");
            return false;
        }

        @Override
        public void registerListener(AssetPackStateUpdateListener listener) {
            Log.i(TAG, "registerListener no-op");
        }

        @Override
        public void unregisterListener(AssetPackStateUpdateListener listener) {
            Log.i(TAG, "unregisterListener no-op");
        }

        @Override
        public void clearListeners() {
            Log.i(TAG, "clearListeners no-op");
        }

        @Override
        public AssetLocation getAssetLocation(String packName, String assetPath) {
            Log.i(TAG, "getAssetLocation(" + packName + ", " + assetPath + ") -> null");
            return null;
        }
    }
}
