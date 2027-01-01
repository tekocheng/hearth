-keepattributes *Annotation*, Signature, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.dev.hearth.data.model.** { *; }
-keep,includedescriptorclasses class com.dev.hearth.data.model.**$$serializer { *; }
-keepclassmembers class com.dev.hearth.data.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.dev.hearth.data.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.dev.hearth.ui.HearthViewModel {
    public <init>(android.app.Application);
}
# JSch resolves crypto/kex/signature implementations dynamically by class name.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.bouncycastle.**
