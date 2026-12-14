# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in the Android SDK's default proguard-android-optimize.txt.

# Keep Supabase / Ktor serialization
-keep class com.mesamanager.native_app.data.model.** { *; }
-keepattributes *Annotation*
-keepattributes Signature
-dontwarn kotlinx.serialization.**
