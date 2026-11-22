# Keep SQLCipher JNI-referenced classes and methods intact under R8 minification.
-keep class net.zetetic.** { *; }

# Release builds must not log meal descriptions, photo file names, paths, or key material. Rather than
# auditing every message, strip android.util.Log calls entirely.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}
