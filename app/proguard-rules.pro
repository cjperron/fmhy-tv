# Puente JS -> Kotlin (fallback para WebViews sin WebMessageListener)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Rutas de navegación type-safe (kotlinx.serialization)
-keep @kotlinx.serialization.Serializable class com.fmhytv.** { *; }
-keepclassmembers class com.fmhytv.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
