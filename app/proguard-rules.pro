# ============================================================================
# CallVault R8 / ProGuard Optimization & Shrinking Configuration
# ============================================================================

# 1. Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class * { *; }

# 2. Room Database
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
-keep class * extends androidx.room.RoomDatabase {
    <methods>;
}
-keep class com.callvault.app.data.local.CallVaultDatabase_Impl { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class * implements androidx.room.EntityDeletionOrUpdateAdapter { *; }
-keep class * implements androidx.room.EntityInsertionAdapter { *; }
-keep class com.callvault.app.data.local.entity.** { *; }

# 3. Dagger / Hilt
-dontwarn dagger.hilt.internal.aggregatedroot.codegen.**
-dontwarn com.google.errorprone.annotations.**
-keep class * extends dagger.hilt.android.HiltAndroidApp { *; }
-keep,allowobfuscation,allowshrinking interface * extends dagger.hilt.internal.GeneratedComponent
-keep,allowobfuscation,allowshrinking interface * extends dagger.hilt.internal.ComponentEntryPoint
-keepclassmembers,allowobfuscation class * {
    @javax.inject.Inject <init>(...);
    @javax.inject.Inject <fields>;
    @javax.inject.Inject <methods>;
}
-keep class dagger.hilt.** { *; }
-keep class androidx.hilt.work.** { *; }

# 4. WorkManager & Workers
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.callvault.app.worker.** { *; }

# 5. OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-keepattributes Signature, Exceptions

# 6. Google Identity & Credential Manager
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class com.google.android.gms.auth.api.** { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.android.gms.**

# 7. AndroidX Biometric & Security Crypto
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**

# 8. CallVault Domain & App Models
-keep class com.callvault.app.domain.model.** { *; }
-keep class com.callvault.app.domain.profile.** { *; }
-keep class com.callvault.app.ui.navigation.Screen* { *; }

# 9. Suppress innocuous R8 warnings
-dontwarn java.lang.invoke.**
