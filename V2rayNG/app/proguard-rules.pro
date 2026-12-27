# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# SilcoNG release (R8): keep reflection/JNI/serialization surfaces.
# SourceFile,LineNumberTable: keep stack traces deobfuscatable with the
# mapping.txt CI uploads as an artifact (see .github/workflows/build.yml).
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable
# Enum constant names are persisted (MMKV settings store enum .name and
# read it back with valueOf) and some double as protocol strings
# (EConfigType.name.lowercase()); renaming a constant or its class would
# silently break stored settings and generated core config after update.
-keep enum com.v2ray.ang.** { *; }
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
# CI patches go.Seq's static initializer to call NativeLibLoader.load by
# name (see build.yml/test.yml); R8 must not rename or remove it.
-keep class com.v2ray.ang.core.NativeLibLoader { *; }
# JNI: libhev-socks5-tunnel resolves these by their exact
# Java_com_v2ray_ang_service_TProxyService_* symbol names.
-keep class com.v2ray.ang.service.TProxyService { native <methods>; }
# Named as strings in res/xml/shortcuts.xml (main and fdroid flavors).
-keep class com.v2ray.ang.ui.shortcut.Sc*Activity { *; }
-keep class com.v2ray.ang.dto.** { *; }
-keep class com.v2ray.ang.handler.SubscriptionUpdater$UpdateTask { *; }
-keep class com.v2ray.ang.handler.EmergencyHealthWorker$Task { *; }
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context,androidx.work.WorkerParameters); }
-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keep class ca.psiphon.** { *; }
-keep class com.tencent.mmkv.** { *; }
-keep class com.google.gson.** { *; }
-keepclassmembers class * { @com.google.gson.annotations.SerializedName <fields>; }
-dontwarn go.**
-dontwarn libv2ray.**
