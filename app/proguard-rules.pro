# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.cuekey.keyboard.model.**$$serializer { *; }
-keepclassmembers class com.cuekey.keyboard.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.cuekey.keyboard.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
