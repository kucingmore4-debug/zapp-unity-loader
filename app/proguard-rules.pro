# Keep app entry points only; default rules cover the rest.
-keep class com.zapp.app.MainActivity { *; }

# The native dumper calls these by name through JNI.
-keep class com.zapp.app.il2cpp.** { *; }


# Loader JNI entry points and hosted-game reflection stay unobfuscated.
-keep class com.zapp.app.loader.** { *; }
