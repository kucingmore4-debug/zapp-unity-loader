package com.zapp.app.loader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import java.util.UUID;

public final class GameRuntime {
    private static final String LAUNCH_SESSION = "zapp.loader.launch_session";
    private static final String SESSION = UUID.randomUUID().toString();
    private static final Initialization INITIALIZATION = new Initialization();
    private static volatile String initializedPackage;

    private GameRuntime() {}

    public static Intent launchIntent(Context context) {
        return new Intent(context, LoaderHostActivity.class)
                .putExtra(LAUNCH_SESSION, SESSION);
    }

    public static boolean isCurrentLaunch(Intent intent) {
        return intent != null && SESSION.equals(intent.getStringExtra(LAUNCH_SESSION));
    }

    public static void initialize(Initializer initializer) throws Throwable {
        INITIALIZATION.run(initializer);
    }

    public static boolean isReady() {
        return INITIALIZATION.isReady() && LoaderApplication.gameRes != null;
    }

    public static String initializedPackage() {
        return initializedPackage;
    }

    public static void markInitialized(String gamePackage) {
        initializedPackage = gamePackage;
    }

    public static void returnToManager(Activity activity) {
        activity.startActivity(new Intent(activity, com.zapp.app.MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        activity.finish();
    }

    @FunctionalInterface
    public interface Initializer {
        void run() throws Throwable;
    }

    static final class Initialization {
        private enum State { NEW, INITIALIZING, READY, FAILED }

        private State state = State.NEW;
        private Throwable failure;

        synchronized void run(Initializer initializer) throws Throwable {
            if (state == State.READY) return;
            if (state == State.FAILED) throw failure;
            if (state == State.INITIALIZING) {
                throw new IllegalStateException("Reentrant game initialization");
            }
            state = State.INITIALIZING;
            try {
                initializer.run();
                state = State.READY;
            } catch (Throwable error) {
                failure = error;
                state = State.FAILED;
                throw error;
            }
        }

        synchronized boolean isReady() {
            return state == State.READY;
        }
    }
}
