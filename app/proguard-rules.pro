# Matrix Rust SDK (UniFFI + JNA)
-keep class org.matrix.rustcomponents.** { *; }
-keep class org.matrix.rustsdk.Android { *; }
-keep,includedescriptorclasses class org.rustls.platformverifier.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
}

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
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

# UnifiedPush connector (usa Tink per le chiavi Web Push)
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
