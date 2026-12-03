# kotlinx.serialization: keep generated serializers for the saved config and credentials.
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class app.lumen.core.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.lumen.core.model.**$$serializer { *; }
-keepclasseswithmembers class app.lumen.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
