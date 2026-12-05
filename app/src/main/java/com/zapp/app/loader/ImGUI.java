package com.zapp.app.loader;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.AssetManager;
import android.view.Surface;
import android.view.SurfaceHolder;


import java.util.concurrent.LinkedBlockingQueue;

public class ImGUI implements SurfaceHolder.Callback {
    static ClipboardManager clipboard;
    static final ImGUIThread thread = new ImGUIThread();

    static {
        thread.setName("imgui dispatch thread");
        thread.start();
    }

    public static void setClipboardService(ClipboardManager service) {
        clipboard = service;
    }

    public static String getClipboard() {
        if (clipboard == null || !clipboard.hasPrimaryClip()) return "";
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return "";
        CharSequence data = clip.getItemAt(0).coerceToText(null);
        return data != null ? data.toString() : "";
    }

    public static void setClipboard(String data) {
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("ImGui paste", data));
    }

    public static native void init(Surface surface, float fontSize, float scale,
                                   AssetManager loaderAssets, boolean enableDroidSans);
    public static native void resurface(Surface surface);
    public static native void shutdown();
    public static native void submitPositionEvent(float x, float y);
    public static native void submitButtonEvent(int btn, boolean pressed);
    public static native void submitScrollEvent(float x, float y);
    public static native void submitUnicodeEvent(char codepoint);
    public static native void submitKeyEvent(int key, boolean down);
    public static native void clearTextFocus();
    public static native boolean wantsKeyboard();
    public static native boolean wantsMouse();

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        thread.pushRunnable(() -> {
            if (thread.hasInitialized) {
                resurface(holder.getSurface());
            } else {
                thread.hasInitialized = true;
                init(holder.getSurface(), 14 * LoaderApplication.loaderRes.getDisplayMetrics().scaledDensity,
                        1.2f * LoaderApplication.loaderRes.getDisplayMetrics().density,
                        LoaderApplication.loaderRes.getAssets(), true);
            }
        });
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        shutdown();
    }

    static class ImGUIThread extends Thread {
        LinkedBlockingQueue<Runnable> runnables = new LinkedBlockingQueue<>();
        volatile boolean hasInitialized = false;

        public void pushRunnable(Runnable runnable) {
            runnables.add(runnable);
        }

        @Override
        public void run() {
            try {
                while (true) runnables.take().run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
