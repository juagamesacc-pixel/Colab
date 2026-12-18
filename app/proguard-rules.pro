# Preserve line numbers and source filenames for stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Application entry points & Android components
-keep public class com.jua.colab.ColabMcpApplication
-keep public class com.jua.colab.MainActivity
-keep public class com.jua.colab.service.ColabMcpForegroundService
-keep public class * extends androidx.lifecycle.ViewModel
-keep public class * extends androidx.lifecycle.AndroidViewModel

# Kotlinx Serialization
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.jua.colab.**$$serializer { *; }
-keepclassmembers class com.jua.colab.** {
    *** Companion;
}
-keepclasseswithmembers class com.jua.colab.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Ktor CIO & Coroutines
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**

# OkHttp, Retrofit & Moshi
-dontwarn okhttp3.**
-dontwarn okio.**
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-keepattributes Signature,Exceptions

# Room
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# AppAuth & Google Play Services Auth
-keep class net.openid.appauth.** { *; }
-dontwarn net.openid.appauth.**
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.android.gms.**

# AndroidX Security Crypto & Tink
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn java.lang.invoke.**
