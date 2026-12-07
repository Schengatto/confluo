# Matrix Rust SDK (UniFFI + JNA)
-keep class org.matrix.rustcomponents.** { *; }
-keep class uniffi.** { *; }
-keep class org.matrix.rustsdk.Android { *; }
-keep,includedescriptorclasses class org.rustls.platformverifier.** { *; }

-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-keepclassmembers class * implements com.sun.jna.Library { *; }
-keepclassmembers class * implements com.sun.jna.Callback { *; }
-dontwarn com.sun.jna.**
-dontwarn java.awt.**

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
