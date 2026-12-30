# ==========================================================
# Apple Music Stats - R8 / ProGuard Rules
# ==========================================================

# 1. Preserve WebView @JavascriptInterface classes and methods
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.applemusicstats.app.ui.webview.** { *; }

# 2. Kotlinx Serialization rules
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.applemusicstats.app.data.model.**$$serializer { *; }
-keepclassmembers class com.applemusicstats.app.data.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.applemusicstats.app.data.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.applemusicstats.app.data.model.** { *; }

# 3. OkHttp3 & Kotlin Coroutines safety
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep useful stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
