# EtherScope :wear Standalone R8 / ProGuard rules
-keepattributes Exceptions,InnerClasses,Signature,Deprecated,SourceFile,LineNumberTable,*Annotation*,EnclosingMethod
-keepparameternames
-renamesourcefileattribute SourceFile

# Keep Wearable Data Layer listeners, ForegroundService, MainActivity & enums
-keep class * extends com.google.android.gms.wearable.WearableListenerService { *; }
-keep class com.google.android.gms.wearable.** { *; }
-keep class com.etherscope.wear.AnchorService { *; }
-keep class com.etherscope.wear.WearMainActivity { *; }
-keep enum com.etherscope.wear.** { *; }

-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

-dontwarn com.google.errorprone.annotations.**
