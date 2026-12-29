# ML Kit / TFLite keep rules
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-dontwarn com.google.mlkit.**

# Keep our JSON mapping models (org.json is part of the platform)
-keepclassmembers class com.mkkh01.livegametranslator.** {
    <init>(...);
}
