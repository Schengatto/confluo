# Matrix Rust SDK (UniFFI + JNA + rustls-platform-verifier)
-keep class org.matrix.rustcomponents.** { *; }
-keep class uniffi.** { *; }
-keep class org.matrix.rustsdk.** { *; }
-keep,includedescriptorclasses class org.rustls.platformverifier.** { *; }

# JNA reflection (Structure, Library, Callback, PointerType) under R8 full mode
-keep class com.sun.jna.** { *; }
-keep class * extends com.sun.jna.Structure { *; }
-keep class * extends com.sun.jna.PointerType { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn java.awt.**

# WebView @JavascriptInterface bridges (e.g. SubitoWebViewDialog)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class it.farnararo.confluo.**$$serializer { *; }
-keepclassmembers class it.farnararo.confluo.** {
    *** Companion;
}
