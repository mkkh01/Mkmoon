# ArabGame Translate - proguard rules
# Keep ML Kit and coroutines working in release builds
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
