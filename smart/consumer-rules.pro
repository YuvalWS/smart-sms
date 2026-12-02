# Rules and targets are stored as JSON through kotlinx.serialization; keep their serializers in release builds.
-keepclassmembers class app.smsmanager.engine.** {
    *** Companion;
}
-keepclasseswithmembers class app.smsmanager.engine.** {
    kotlinx.serialization.KSerializer serializer(...);
}
