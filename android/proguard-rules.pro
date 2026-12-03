# The performance test (Settings → About) looks at the UI thread's stack and tells what the time went to by the names of the classes in it
# (Compose, Coil, text layout, this app): so the names stay. R8 still removes and optimizes; only the renaming is off (costs a few hundred KB of dex).
-dontobfuscate

# kotlinx.serialization: keep the generated serializers of the library classes
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class app.ytlite.data.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.ytlite.data.**$$serializer { *; }

# OkHttp / Okio
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

