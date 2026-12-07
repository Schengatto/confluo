# Matrix Rust SDK (UniFFI + JNA)
-keep class org.matrix.rustcomponents.** { *; }
-keep class org.matrix.rustsdk.Android { *; }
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
-keep,includedescriptorclasses class it.farnararo.beeper.**$$serializer { *; }
-keepclassmembers class it.farnararo.beeper.** {
    *** Companion;
}
