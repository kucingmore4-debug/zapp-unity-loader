package com.zapp.app.loader;

public class LibrarySelectorListener {
    public static native void onModLibrary(
            String path,
            boolean displaysUI,
            String displayName,
            String author,
            String description,
            String version,
            boolean selfManagedUI);
}
