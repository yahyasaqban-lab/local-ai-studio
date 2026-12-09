# Keep JNI native methods and callback interfaces
-keep class com.localaistudio.app.engine.LlamaNative {
    native <methods>;
}
-keep interface com.localaistudio.app.engine.TokenCallback {
    *;
}

# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.localaistudio.app.data.**$$serializer { *; }
-keepclassmembers class com.localaistudio.app.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.localaistudio.app.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
