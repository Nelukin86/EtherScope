# EtherScope R8 / ProGuard optimization & keep rules
-keepattributes Exceptions,InnerClasses,Signature,Deprecated,SourceFile,LineNumberTable,*Annotation*,EnclosingMethod
-keepparameternames
-renamesourcefileattribute SourceFile

# Core domain models, enums, and parsers (used by JSON/CSV export and cross-module serialization)
-keep class com.etherscope.core.** { *; }
-keep enum com.etherscope.ui.** { *; }

# Shizuku AIDL & privileged UserService (instantiated via reflection in Shizuku server process)
-keep interface com.etherscope.sensors.IShizukuWifiService { *; }
-keep class com.etherscope.sensors.IShizukuWifiService** { *; }
-keep class com.etherscope.sensors.ShizukuWifiUserService {
    public <init>();
    public <init>(android.content.Context);
    *;
}
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# Google Play Services Wearable & ARCore 6DoF JNI / Dynamite rules
-keep class * extends com.google.android.gms.wearable.WearableListenerService { *; }
-keep class com.google.android.gms.wearable.** { *; }
-keep class com.google.ar.core.** { *; }
-keep class com.google.vr.dynamite.client.** { *; }
-dontwarn com.google.ar.core.**
-dontwarn com.google.vr.dynamite.client.**
-dontwarn com.google.errorprone.annotations.**
