# Keep kotlinx.serialization serializers & runtime metadata
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class dev.decibelle.**$$serializer { *; }
-keepclassmembers class dev.decibelle.** {
    *** Companion;
}
-keepclasseswithmembers class dev.decibelle.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep enum dev.decibelle.** { *; }

# Keep Shizuku IPC / AIDL provider & binder callbacks
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Keep Android service/tile/listener entry points
-keep class dev.decibelle.app.audio.DecibelleAudioService { *; }
-keep class dev.decibelle.app.audio.DecibelleNotificationListener { *; }
-keep class dev.decibelle.app.tile.DecibelleTileService { *; }
