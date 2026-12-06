-keep class com.example.turboboost.UserService { *; }
-keep class com.example.turboboost.IUserService { *; }
-keep class com.example.turboboost.IUserService$Stub { *; }
-keep class com.example.turboboost.IUserService$Stub$Proxy { *; }
-keepclassmembers class * extends com.example.turboboost.IUserService$Stub {
    public <init>(...);
}

-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class dev.rikka.shizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**
-dontwarn org.lsposed.hiddenapibypass.**

-keep class com.example.turboboost.App { *; }
-keep class com.example.turboboost.CrashHandler { *; }
-keep class com.example.turboboost.SplashScreen { *; }
-keep class com.example.turboboost.SettingsScreen { *; }
-keep class com.example.turboboost.LauncherScreen { *; }
-keep class com.example.turboboost.ThemePalette { *; }
-keep class com.example.turboboost.ThemePalette$Theme { *; }
-keep class com.example.turboboost.GameProfile { *; }
-keep class com.example.turboboost.SenseFinderScreen { *; }
-keep class com.example.turboboost.DeviceCompatMatrix { *; }
-keep class com.example.turboboost.BlurryGraphicsEngine { *; }
-keep class com.example.turboboost.DisplayStretchEngine { *; }

-keepattributes Signature
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
