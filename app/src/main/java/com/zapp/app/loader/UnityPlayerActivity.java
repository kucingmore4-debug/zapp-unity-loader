package com.zapp.app.loader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.PixelFormat;
import android.os.Bundle;
import android.os.Parcel;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;


import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

public class UnityPlayerActivity extends Activity {
    private static final String TAG = "UnityPlayerActivity";

    private Object unityPlayer;
    private View unityPlayerView;
    private SurfaceView overlayView;
    private ImGUI imgui;
    private EditText textInput;
    private boolean keyboardShown;
    private final int[] overlayLocation = new int[2];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (LoaderApplication.gameOrientation
                != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            setRequestedOrientation(LoaderApplication.gameOrientation);
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFormat(PixelFormat.RGBX_8888);
        Log.i(TAG, "stage=player-activity onCreate game="
                + LoaderApplication.gamePackage);
        try {
            createUnityPlayer();
            Log.i(TAG, "stage=player-activity UnityPlayer created");
        } catch (Throwable e) {
            Log.e(TAG, "Failed to create UnityPlayer", e);
            new AlertDialog.Builder(this)
                    .setTitle("Loader failed")
                    .setMessage("Game: " + LoaderApplication.gamePackage
                            + "\nStage: create UnityPlayer\n"
                            + android.util.Log.getStackTraceString(e))
                    .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }
        try {
            LoaderHostActivity.lateInitUserLibs();
        } catch (Throwable ignored) {
        }
    }

    private void createUnityPlayer() throws Exception {
        PackageManager pm = getPackageManager();
        ApplicationInfo gameInfo = pm.getApplicationInfo(
                LoaderApplication.gamePackage, PackageManager.GET_META_DATA);
        String libPath = LoaderApplication.gameLibPath != null
                ? LoaderApplication.gameLibPath : gameInfo.nativeLibraryDir;
        ClassLoader loader = LoaderApplication.gameClassLoader;
        if (loader == null) {
            loader = LoaderApplication.newGameClassLoader(this, gameInfo, libPath);
            LoaderApplication.gameClassLoader = loader;
        }
        unityPlayer = createPlayerInstance(loader);
        Log.i(TAG, "stage=player-instance " + unityPlayer.getClass().getName());
        unityPlayerView = (View) unityPlayer;
        unityPlayerView.requestFocus();

        FrameLayout root = new FrameLayout(this);
        root.addView(unityPlayerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlayView = new SurfaceView(this);
        overlayView.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        overlayView.setZOrderOnTop(true);
        imgui = new ImGUI();
        overlayView.getHolder().addCallback(imgui);
        root.addView(overlayView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        textInput = new EditText(this);
        textInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        textInput.setImeOptions(EditorInfo.IME_FLAG_NO_FULLSCREEN);
        textInput.setAlpha(0f);
        textInput.addTextChangedListener(new TextWatcher() {
            private String prev = "";
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void afterTextChanged(Editable e) {
                String now = e.toString();
                if (now.length() > prev.length()) {
                    for (int i = prev.length(); i < now.length(); i++) {
                        ImGUI.submitUnicodeEvent(now.charAt(i));
                    }
                } else if (now.length() < prev.length()) {
                    for (int i = 0; i < prev.length() - now.length(); i++) {
                        ImGUI.submitKeyEvent(KeyEvent.KEYCODE_DEL, true);
                        ImGUI.submitKeyEvent(KeyEvent.KEYCODE_DEL, false);
                    }
                }
                prev = now;
            }
        });
        root.addView(textInput, new FrameLayout.LayoutParams(1, 1));
        setContentView(root);
        ImGUI.setClipboardService((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE));
    }

    // Unity up to 2022: UnityPlayer(Context). Unity 2023.2+/6 may
    // only ship UnityPlayerForActivityOrService(Context, lifecycle).
    private Object createPlayerInstance(ClassLoader loader) throws Exception {
        try {
            Class<?> playerClass = loader.loadClass("com.unity3d.player.UnityPlayer");
            Constructor<?> ctor = playerClass.getConstructor(Context.class);
            return ctor.newInstance(this);
        } catch (ClassNotFoundException e) {
            Log.w(TAG, "UnityPlayer class absent, trying "
                    + "UnityPlayerForActivityOrService");
        }
        Class<?> playerClass = loader.loadClass(
                "com.unity3d.player.UnityPlayerForActivityOrService");
        Class<?> lifecycleClass = loader.loadClass(
                "com.unity3d.player.IUnityPlayerLifecycleEvents");
        Object lifecycle = java.lang.reflect.Proxy.newProxyInstance(
                loader, new Class<?>[]{lifecycleClass},
                (proxy, method, args) -> {
                    Log.i(TAG, "unity lifecycle event " + method.getName());
                    return null;
                });
        Constructor<?> ctor = playerClass.getConstructor(Context.class, lifecycleClass);
        return ctor.newInstance(this, lifecycle);
    }

    @Override
    public Context getApplicationContext() {
        android.app.Application gameApp = LoaderApplication.gameApplication;
        return gameApp != null ? gameApp : super.getApplicationContext();
    }

    @Override
    public ClassLoader getClassLoader() {
        ClassLoader game = LoaderApplication.gameClassLoader;
        return game != null ? game : super.getClassLoader();
    }

    @Override
    public String getPackageName() {
        return LoaderApplication.gamePackage;
    }

    // Native Unity mounts the APK returned by getPackageCodePath() as
    // its data archive and reads assets/bin/Data/unity_app_guid from
    // it (libunity 0x711de4 -> 0x715790 -> VFS zip-mount). The default
    // returns the loader's own APK, which has no guid, so return the
    // game APK instead. Same trap as getPackageName() above.
    @Override
    public String getPackageCodePath() {
        String gameApk = LoaderApplication.gameApkPath;
        String path = gameApk != null ? gameApk : super.getPackageCodePath();
        Log.i(TAG, "getPackageCodePath() -> " + path);
        return path;
    }

    @Override
    public Resources getResources() {
        Resources game = LoaderApplication.gameRes;
        return game != null ? game : super.getResources();
    }

    @Override
    public AssetManager getAssets() {
        Resources game = LoaderApplication.gameRes;
        return game != null ? game.getAssets() : super.getAssets();
    }

    // getPackageName() returns the game package, so the default
    // getExternalFilesDir()/getObbDir() would resolve to the game's external
    // dirs (/sdcard/Android/data/<game-package>/..., .../obb/...),
    // which this UID cannot write (scoped storage). Unity checks free space
    // and extracts resources through these paths, so return the loader's
    // own dirs instead: super.* resolves against the loader package, not
    // the overridden getPackageName(). Exception: getObbDir() returns the
    // game's obb dir when the probe found a main.*.obb there, because
    // native Unity builds the OBB path from it and only then can read it.
    @Override
    public File getExternalFilesDir(String type) {
        File dir = super.getExternalFilesDir(type);
        Log.i(TAG, "getExternalFilesDir(" + type + ") -> " + dir);
        return dir;
    }

    @Override
    public File getExternalCacheDir() {
        File dir = super.getExternalCacheDir();
        Log.i(TAG, "getExternalCacheDir() -> " + dir);
        return dir;
    }

    @Override
    public File getObbDir() {
        if (AssetPackProbe.gameObbHasMain) {
            File gameObb = new File(android.os.Environment.getExternalStorageDirectory(),
                    "Android/obb/" + LoaderApplication.gamePackage);
            Log.i(TAG, "getObbDir() -> game obb (main.*.obb present): " + gameObb);
            return gameObb;
        }
        File dir = super.getObbDir();
        Log.i(TAG, "getObbDir() -> loader obb (no game main.*.obb): " + dir);
        return dir;
    }

    @Override
    public File[] getExternalMediaDirs() {
        File[] dirs = super.getExternalMediaDirs();
        if (dirs != null) {
            for (File dir : dirs) Log.i(TAG, "getExternalMediaDirs() -> " + dir);
        }
        return dirs;
    }

    @Override
    public ApplicationInfo getApplicationInfo() {
        try {
            return doctoredGameInfo(getPackageManager(), LoaderApplication.gamePackage,
                    getFilesDir().getParentFile(), LoaderApplication.gameLibPath);
        } catch (PackageManager.NameNotFoundException e) {
            return super.getApplicationInfo();
        }
    }

    // Copy of the game's ApplicationInfo with dataDir/nativeLibraryDir
    // pointed at loader-owned paths. The split arrays are re-set explicitly:
    // native Unity reads the asset-pack splits from splitPublicSourceDirs,
    // so they must survive even if parceling ever drops them.
    static ApplicationInfo doctoredGameInfo(PackageManager pm, String gamePackage,
            File loaderDataDir, String libPath) throws PackageManager.NameNotFoundException {
        ApplicationInfo gameInfo = pm.getApplicationInfo(gamePackage, PackageManager.GET_META_DATA);
        Parcel parcel = Parcel.obtain();
        gameInfo.writeToParcel(parcel, 0);
        parcel.setDataPosition(0);
        ApplicationInfo copy = ApplicationInfo.CREATOR.createFromParcel(parcel);
        parcel.recycle();
        if (loaderDataDir != null) copy.dataDir = loaderDataDir.getAbsolutePath();
        if (libPath != null) copy.nativeLibraryDir = libPath;
        copy.sourceDir = gameInfo.sourceDir;
        copy.publicSourceDir = gameInfo.publicSourceDir;
        copy.splitSourceDirs = gameInfo.splitSourceDirs;
        copy.splitPublicSourceDirs = gameInfo.splitPublicSourceDirs;
        copy.splitNames = gameInfo.splitNames;
        return copy;
    }

    private Method playerMethod(String name, Class<?>... params) {
        if (unityPlayer == null) return null;
        try {
            return unityPlayer.getClass().getMethod(name, params);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private void callPlayer(String name, Object... args) {
        Class<?>[] params = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            params[i] = args[i].getClass();
            if (args[i] instanceof Boolean) params[i] = boolean.class;
            if (args[i] instanceof Integer) params[i] = int.class;
        }
        Method m = playerMethod(name, params);
        if (m == null) return;
        try {
            m.invoke(unityPlayer, args);
        } catch (Throwable e) {
            Log.w(TAG, "UnityPlayer." + name + " failed", e);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return super.onTouchEvent(event);
    }

    private void setKeyboardShown(boolean show) {
        if (textInput == null || show == keyboardShown) return;
        keyboardShown = show;
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        if (show) {
            textInput.requestFocus();
            imm.showSoftInput(textInput, InputMethodManager.SHOW_IMPLICIT);
        } else {
            imm.hideSoftInputFromWindow(textInput.getWindowToken(), 0);
            ImGUI.clearTextFocus();
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL
                || (action == MotionEvent.ACTION_POINTER_UP
                    && event.getActionIndex() == 0)) {
            ImGUI.submitButtonEvent(0, false);
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_UP) {
            float x = event.getRawX();
            float y = event.getRawY();
            if (overlayView != null) {
                overlayView.getLocationOnScreen(overlayLocation);
                x -= overlayLocation[0];
                y -= overlayLocation[1];
            }
            ImGUI.submitPositionEvent(x, y);
            if (action == MotionEvent.ACTION_DOWN) ImGUI.submitButtonEvent(0, true);
            if (action == MotionEvent.ACTION_UP) {
                ImGUI.submitButtonEvent(0, false);
                setKeyboardShown(ImGUI.wantsKeyboard());
            }
        }
        if (ImGUI.wantsMouse()) return true;
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_HOVER_MOVE
                || action == MotionEvent.ACTION_HOVER_ENTER
                || action == MotionEvent.ACTION_SCROLL) {
            float x = event.getRawX();
            float y = event.getRawY();
            if (overlayView != null) {
                overlayView.getLocationOnScreen(overlayLocation);
                x -= overlayLocation[0];
                y -= overlayLocation[1];
            }
            ImGUI.submitPositionEvent(x, y);
            if (action == MotionEvent.ACTION_SCROLL && ImGUI.wantsMouse()) {
                ImGUI.submitScrollEvent(event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                        event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                return true;
            }
            if (action != MotionEvent.ACTION_SCROLL && ImGUI.wantsMouse()) return true;
        }
        return unityPlayerView != null && unityPlayerView.dispatchGenericMotionEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_DOWN && keyboardShown) {
            setKeyboardShown(false);
            return true;
        }
        ImGUI.submitKeyEvent(event.getKeyCode(), event.getAction() == KeyEvent.ACTION_DOWN);
        int unicode = event.getUnicodeChar();
        if (unicode != 0 && event.getAction() == KeyEvent.ACTION_DOWN) {
            ImGUI.submitUnicodeEvent((char) unicode);
        }
        if (unityPlayerView != null && unityPlayerView.dispatchKeyEvent(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (unityPlayerView != null && unityPlayerView.onKeyDown(keyCode, event)) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (unityPlayerView != null && unityPlayerView.onKeyUp(keyCode, event)) return true;
        return super.onKeyUp(keyCode, event);
    }

    // Player lifecycle method names differ across Unity versions;
    // call the first variant that exists.
    private void callPlayerFirstOf(String... names) {
        for (String name : names) {
            if (playerMethod(name) != null) {
                callPlayer(name);
                return;
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        callPlayerFirstOf("pause", "onPause");
    }

    @Override
    protected void onResume() {
        super.onResume();
        callPlayerFirstOf("resume", "onResume");
        callPlayer("checkResumePlayer");
    }

    @Override
    protected void onStart() {
        super.onStart();
        callPlayer("onStart");
    }

    @Override
    protected void onStop() {
        super.onStop();
        callPlayer("onStop");
    }

    @Override
    protected void onDestroy() {
        Log.i(TAG, "stage=player-activity onDestroy game="
                + LoaderApplication.gamePackage);
        callPlayerFirstOf("destroy", "onDestroy");
        GameEnvironment.restoreFrameworkApplication();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        callPlayer("windowFocusChanged", hasFocus);
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        callPlayer("lowMemory");
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) callPlayer("lowMemory");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        callPlayer("onActivityResult", requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (unityPlayer == null) return;
        try {
            Method m = unityPlayer.getClass().getMethod("onRequestPermissionsResult",
                    int.class, String[].class, int[].class);
            m.invoke(unityPlayer, requestCode, permissions, grantResults);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        callPlayer("configurationChanged", newConfig);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        callPlayer("newIntent", intent);
    }
}
