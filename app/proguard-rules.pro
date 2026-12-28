-keep class rikka.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }
-keep class rikka.shizuku.provider.** { *; }
-keep class rikka.shizuku.aidl.** { *; }
-keep class rikka.shizuku.IShizukuService { *; }
-keep class rikka.shizuku.IShellProvider { *; }
-dontwarn rikka.shizuku.**
# The app calls org.tukaani.xz directly to decompress payloads. R8 already
# keeps everything reachable from our code and strips the unused XZ classes;
# only suppress warnings for optional/transitive dependencies it references.
-dontwarn org.tukaani.**
