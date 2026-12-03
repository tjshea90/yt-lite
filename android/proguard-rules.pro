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


# ComposeA11y (leaves Compose's screen-reader work out while no screen reader is on) reaches two fields and two methods of Compose by name; a Compose
# update that moves them makes ComposeA11yTest fail, and these rules keep R8 from renaming or dropping them in the meantime
-keepnames class androidx.compose.ui.platform.AndroidComposeView
-keepnames class androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat
-keepclassmembers class androidx.compose.ui.platform.AndroidComposeView {
    private androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat composeAccessibilityDelegate;
}
-keepclassmembers class androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat {
    private java.util.List enabledServices;
    public final boolean isEnabled$ui_release();
    public final void onSemanticsChange$ui_release();
}
