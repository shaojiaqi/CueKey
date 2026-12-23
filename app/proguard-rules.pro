# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.aireply.keyboard.model.**$$serializer { *; }
-keepclassmembers class com.aireply.keyboard.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.aireply.keyboard.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
