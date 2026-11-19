# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# kotlinx.serialization keeps generated serializers via annotations
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class top.cxykevin.alkaid0.android.**$$serializer { *; }
-keepclassmembers class top.cxykevin.alkaid0.android.** {
    *** Companion;
}
-keepclasseswithmembers class top.cxykevin.alkaid0.android.** {
    kotlinx.serialization.KSerializer serializer(...);
}
