# Keep rules for MY AI release APK builds
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# Firestore data models & POJO serialization
-keep class com.example.data.** { *; }
-keepclassmembers class com.example.data.** { *; }

# Accessibility service bound by Android OS
-keep class com.example.actions.MyAiAccessibilityService { *; }

# Firebase Auth, Firestore, App Check, and AI Logic
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**

# Credential Manager & Google Identity Services
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.flow.**

# LiteRT-LM on-device LLM runtime
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# Vosk & JNA offline speech recognition
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn org.vosk.**

# ML Kit on-device vision
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
