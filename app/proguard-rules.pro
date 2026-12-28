# Keep readable open-source (GPLv3) symbol names so antivirus scanners do not flag "obfuscated"
# while retaining full R8 dead-code shrinking & resource shrinking.
-dontobfuscate

# Keep JNI native methods and bridge class
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.retrosnes.emulator.core.NativeCoreBridge { *; }
-keep class com.retrosnes.emulator.core.** { *; }

# Keep headless Azahar RF JNI bridge classes, fields, enums, and static callbacks
-keep class org.citra.citra_emu.** { *; }
-keepclassmembers class org.citra.citra_emu.** { *; }

# Keep custom Views instantiated from XML layouts (GLSurf, TouchOverlayView, RetroCanvasView, etc.)
-keep public class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
    public void set*(...);
}

# Keep ViewBinding generated classes
-keep class * implements androidx.viewbinding.ViewBinding { *; }

# Keep AppCompat per-app locale service declared in AndroidManifest
-keep class androidx.appcompat.app.AppLocalesMetadataHolderService { *; }

# Keep PocketBuddy public API & models
-keep class com.superfrank.pocketbuddy.** { *; }

# Suppress benign missing-class warnings if Compose/AndroidX optional deps are stripped
-dontwarn java.lang.invoke.StringConcatFactory
